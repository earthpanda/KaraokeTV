package com.earthpanda.karaoketv;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** One local catalog with a separate identity for each source's song, plus the normalized media result per song. */
final class CatalogStore {
    static final class Song {
        final String source, sourceId, title, singer, language;
        final boolean hasVideoReference;
        /** 在线来源的 MV 查询标识（album_audio_id / mvhash），只是查询线索，不代表可播放。 */
        final String albumAudioId, mvHash;
        /** 歌曲时长（毫秒），未知为 0。 */
        final long durationMs;
        Song(String source, String sourceId, String title, String singer, String language, boolean hasVideoReference,
             String albumAudioId, String mvHash, long durationMs) {
            this.source=source; this.sourceId=sourceId; this.title=title;
            this.singer=singer==null||singer.isEmpty()?"未知歌手":singer;
            this.language=language==null?"":language;
            this.hasVideoReference=hasVideoReference;
            this.albumAudioId=albumAudioId==null?"":albumAudioId;
            this.mvHash=mvHash==null?"":mvHash;
            this.durationMs=Math.max(0,durationMs);
        }
        String key() { return source + ":" + sourceId; }
    }
    private final File database;
    CatalogStore(Context context) { database=new File(context.getFilesDir(), "catalog.db"); }

    private static boolean hasColumn(SQLiteDatabase db, String table, String column) {
        try(Cursor columns=db.rawQuery("PRAGMA table_info("+table+")",null)) {
            while(columns.moveToNext()) if(column.equals(columns.getString(1))) return true;
        }
        return false;
    }
    private static void ensureTrackColumns(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS tracks (_id INTEGER PRIMARY KEY, source TEXT NOT NULL, source_id TEXT NOT NULL, title TEXT NOT NULL, singer TEXT, pinyin_short TEXT, pinyin_full TEXT, language TEXT, hot INTEGER, UNIQUE(source,source_id))");
        if(!hasColumn(db,"tracks","video_reference")) db.execSQL("ALTER TABLE tracks ADD COLUMN video_reference INTEGER NOT NULL DEFAULT 0");
        if(!hasColumn(db,"tracks","album_audio_id")) db.execSQL("ALTER TABLE tracks ADD COLUMN album_audio_id TEXT NOT NULL DEFAULT ''");
        if(!hasColumn(db,"tracks","mv_hash")) db.execSQL("ALTER TABLE tracks ADD COLUMN mv_hash TEXT NOT NULL DEFAULT ''");
        if(!hasColumn(db,"tracks","duration_ms")) db.execSQL("ALTER TABLE tracks ADD COLUMN duration_ms INTEGER NOT NULL DEFAULT 0");
    }
    private static void ensureMediaTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS media ("
                + "source TEXT NOT NULL, source_id TEXT NOT NULL, "
                + "version TEXT NOT NULL DEFAULT '', duration_ms INTEGER NOT NULL DEFAULT 0, "
                + "video_kind TEXT NOT NULL DEFAULT 'NONE', video_status TEXT NOT NULL DEFAULT 'PENDING', "
                + "video_ref TEXT NOT NULL DEFAULT '', video_label TEXT NOT NULL DEFAULT '', video_candidate_title TEXT NOT NULL DEFAULT '', "
                + "video_duration_ms INTEGER NOT NULL DEFAULT 0, video_fail_reason TEXT NOT NULL DEFAULT 'NONE', "
                + "video_fail_detail TEXT NOT NULL DEFAULT '', video_resolved_at INTEGER NOT NULL DEFAULT 0, "
                + "lyrics_kind TEXT NOT NULL DEFAULT 'UNVERIFIED', lyrics_status TEXT NOT NULL DEFAULT 'PENDING', "
                + "lyrics_note TEXT NOT NULL DEFAULT '', lyrics_ref TEXT NOT NULL DEFAULT '', vocal_kind TEXT NOT NULL DEFAULT 'UNKNOWN', "
                + "vocal_status TEXT NOT NULL DEFAULT 'PENDING', audio_track_count INTEGER NOT NULL DEFAULT 0, "
                + "vocal_note TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL DEFAULT 0, "
                + "PRIMARY KEY(source, source_id))");
        if(!hasColumn(db,"media","lyrics_ref")) db.execSQL("ALTER TABLE media ADD COLUMN lyrics_ref TEXT NOT NULL DEFAULT ''");
        if(!hasColumn(db,"media","video_candidate_title")) db.execSQL("ALTER TABLE media ADD COLUMN video_candidate_title TEXT NOT NULL DEFAULT ''");
    }

    void saveKugou(List<Song> songs) {
        if(songs.isEmpty()) return;
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(database,null)) {
            ensureTrackColumns(db);
            db.execSQL("CREATE TABLE IF NOT EXISTS sources (source TEXT PRIMARY KEY, imported_at INTEGER NOT NULL)");
            db.beginTransaction();
            try {
                for(Song song:songs) {
                    ContentValues v=new ContentValues();
                    v.put("source",song.source);v.put("source_id",song.sourceId);
                    v.put("title",song.title);v.put("singer",song.singer);v.put("language",song.language);v.put("hot",0);
                    v.put("video_reference",song.hasVideoReference?1:0);
                    v.put("album_audio_id",song.albumAudioId);v.put("mv_hash",song.mvHash);v.put("duration_ms",song.durationMs);
                    db.insertWithOnConflict("tracks",null,v,SQLiteDatabase.CONFLICT_REPLACE);
                }
                ContentValues info=new ContentValues();info.put("source","kugou");info.put("imported_at",System.currentTimeMillis()/1000);
                db.insertWithOnConflict("sources",null,info,SQLiteDatabase.CONFLICT_REPLACE);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
    }
    List<Song> search(String query, int offset, int limit) {
        List<Song> result=new ArrayList<>();
        if(!database.isFile()) return result;
        String q="%"+query.trim()+"%";
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(database.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            String videoColumn=hasColumn(db,"tracks","video_reference")?"video_reference":"0";
            String albumColumn=hasColumn(db,"tracks","album_audio_id")?"album_audio_id":"''";
            String mvColumn=hasColumn(db,"tracks","mv_hash")?"mv_hash":"''";
            String durationColumn=hasColumn(db,"tracks","duration_ms")?"duration_ms":"0";
            try(Cursor c=db.rawQuery("SELECT source,source_id,title,singer,language,"+videoColumn+","+albumColumn+","+mvColumn+","+durationColumn
                    +" FROM tracks WHERE title LIKE ? OR singer LIKE ? OR pinyin_short LIKE ? OR pinyin_full LIKE ? ORDER BY hot DESC,_id ASC LIMIT ? OFFSET ?",
                    new String[]{q,q,q,q,Integer.toString(limit),Integer.toString(offset)})) {
                while(c.moveToNext()) {
                    result.add(new Song(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),
                            c.getInt(5)!=0,c.getString(6),c.getString(7),c.getLong(8)));
                }
            }
        }
        return result;
    }

    // ---- 每首歌的规范化媒体结果 ----

    /** 读取歌曲的媒体结果；没有记录时返回待确认状态（不把 MV 标识当成可播放）。 */
    SongMedia loadMedia(Song song) {
        SongMedia media=SongMedia.pending(song);
        if(!database.isFile()) return media;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(database.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            if(!tableExists(db,"media")) return media;
            String lyricsRefColumn=hasColumn(db,"media","lyrics_ref")?"lyrics_ref":"''";
            String candidateTitleColumn=hasColumn(db,"media","video_candidate_title")?"video_candidate_title":"''";
            try(Cursor c=db.rawQuery("SELECT version,duration_ms,video_kind,video_status,video_ref,video_label,video_duration_ms,"
                    +"video_fail_reason,video_fail_detail,video_resolved_at,lyrics_kind,lyrics_status,lyrics_note,"
                    +"vocal_kind,vocal_status,audio_track_count,vocal_note,updated_at,"+lyricsRefColumn+","+candidateTitleColumn+" FROM media WHERE source=? AND source_id=?",
                    new String[]{song.source,song.sourceId})) {
                if(!c.moveToNext()) return media;
                media.version=c.getString(0);
                if(c.getLong(1)>0) media.durationMs=c.getLong(1);
                media.videoKind=enumOf(SongMedia.VideoKind.class,c.getString(2),SongMedia.VideoKind.NONE);
                media.videoStatus=enumOf(SongMedia.Status.class,c.getString(3),SongMedia.Status.PENDING);
                media.videoRef=c.getString(4);
                media.videoLabel=c.getString(5);
                media.videoDurationMs=c.getLong(6);
                media.videoFailReason=enumOf(SongMedia.FailReason.class,c.getString(7),SongMedia.FailReason.NONE);
                media.videoFailDetail=c.getString(8);
                media.videoResolvedAtMs=c.getLong(9);
                media.lyricsKind=enumOf(SongMedia.LyricsKind.class,c.getString(10),SongMedia.LyricsKind.UNVERIFIED);
                media.lyricsStatus=enumOf(SongMedia.Status.class,c.getString(11),SongMedia.Status.PENDING);
                media.lyricsNote=c.getString(12);
                media.vocalKind=enumOf(SongMedia.VocalKind.class,c.getString(13),SongMedia.VocalKind.UNKNOWN);
                media.vocalStatus=enumOf(SongMedia.Status.class,c.getString(14),SongMedia.Status.PENDING);
                media.audioTrackCount=c.getInt(15);
                media.vocalNote=c.getString(16);
                media.updatedAtMs=c.getLong(17);
                media.lyricsRef=c.getString(18);
                media.videoCandidateTitle=c.getString(19);
                if(!media.lyricsRef.isEmpty()) media.lyricsStatus=SongMedia.Status.PENDING;
            }
        } catch(Exception ignored) {
            // 读取失败时保持“待确认”，不据此判定资源不可用。
        }
        return media;
    }

    void saveMedia(SongMedia m) {
        if(m==null) return;
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(database,null)) {
            ensureTrackColumns(db);
            ensureMediaTable(db);
            ContentValues v=new ContentValues();
            v.put("source",m.source); v.put("source_id",m.sourceSongId);
            v.put("version",m.version); v.put("duration_ms",m.durationMs);
            v.put("video_kind",m.videoKind.name()); v.put("video_status",m.videoStatus.name());
            v.put("video_ref",m.videoRef); v.put("video_label",m.videoLabel);
            v.put("video_candidate_title",m.videoCandidateTitle);
            v.put("video_duration_ms",m.videoDurationMs);
            v.put("video_fail_reason",m.videoFailReason.name()); v.put("video_fail_detail",m.videoFailDetail);
            v.put("video_resolved_at",m.videoResolvedAtMs);
            v.put("lyrics_kind",m.lyricsKind.name()); v.put("lyrics_status",m.lyricsStatus.name()); v.put("lyrics_note",m.lyricsNote);
            v.put("lyrics_ref",m.lyricsRef);
            v.put("vocal_kind",m.vocalKind.name()); v.put("vocal_status",m.vocalStatus.name());
            v.put("audio_track_count",m.audioTrackCount); v.put("vocal_note",m.vocalNote);
            v.put("updated_at",m.updatedAtMs==0?System.currentTimeMillis():m.updatedAtMs);
            if(db.insertWithOnConflict("media",null,v,SQLiteDatabase.CONFLICT_REPLACE)==-1)
                throw new IllegalStateException("Media insert failed");
        } catch(Exception error) { throw new IllegalStateException("Unable to save media state", error); }
    }

    void deleteMedia(Song song) {
        if(song==null) return;
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(database,null)) {
            ensureTrackColumns(db);
            ensureMediaTable(db);
            db.delete("media","source=? AND source_id=?",new String[]{song.source,song.sourceId});
        } catch(Exception ignored) { }
    }

    /**
     * 旧版本把“歌曲 → 本地视频”的关联存在 SharedPreferences（key 为 video:&lt;source&gt;:&lt;id&gt;）。
     * 迁移到 media 表，已存在的新记录不覆盖。返回迁移条数。
     */
    int migrateLegacyVideos(SharedPreferences prefs) {
        if(prefs==null) return 0;
        int migrated=0;
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(database,null)) {
            ensureTrackColumns(db);
            ensureMediaTable(db);
            Map<String,?> all=prefs.getAll();
            for(Map.Entry<String,?> entry:all.entrySet()) {
                String k=entry.getKey();
                if(!k.startsWith("video:")) continue;
                Object value=entry.getValue();
                if(!(value instanceof String)) continue;
                String key=k.substring("video:".length());
                int split=key.indexOf(':');
                if(split<=0 || split==key.length()-1) continue;
                String source=key.substring(0,split), id=key.substring(split+1);
                try(Cursor exists=db.rawQuery("SELECT 1 FROM media WHERE source=? AND source_id=?",new String[]{source,id})) {
                    if(exists.moveToNext()) continue;
                }
                ContentValues v=new ContentValues();
                v.put("source",source); v.put("source_id",id);
                v.put("video_kind",SongMedia.VideoKind.LOCAL_DOCUMENT.name());
                v.put("video_status",SongMedia.Status.PENDING.name());
                v.put("video_ref",(String)value); v.put("video_label","本地视频文件");
                v.put("updated_at",System.currentTimeMillis());
                db.insertWithOnConflict("media",null,v,SQLiteDatabase.CONFLICT_REPLACE);
                migrated++;
            }
        } catch(Exception ignored) { }
        return migrated;
    }

    private static boolean tableExists(SQLiteDatabase db,String table) {
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{table})) {
            return c.moveToNext();
        }
    }
    private static <E extends Enum<E>> E enumOf(Class<E> type,String value,E fallback) {
        if(value==null || value.isEmpty()) return fallback;
        try { return Enum.valueOf(type,value); } catch(IllegalArgumentException e) { return fallback; }
    }
}
