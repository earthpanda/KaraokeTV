package com.earthpanda.karaoketv

import android.content.ContentUris
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Local identities never depend on the transient row number in the system media provider. */
internal object VideoNames {
    fun dir(path: String) = path.trim('/').let { if (it.isEmpty()) "" else "$it/" }
    fun parts(name: String): Pair<String,String> {
        val base = name.substringBeforeLast('.').trim()
        val split = base.indexOf(" - ")
        return if (split > 0 && split + 3 < base.length)
            base.substring(split + 3).trim() to base.substring(0,split).trim()
        else base.ifEmpty { name } to ""
    }
    fun accepts(name: String, mime: String) = mime.startsWith("video/") ||
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in formats
    private val formats = setOf("mp4","m4v","mkv","avi","mov","ts","mts","m2ts","mpg","mpeg","vob","flv","webm","wmv","3gp","rmvb","asf","divx","dat")
}

internal class VideoIndex(private val app: Context) : SQLiteOpenHelper(app,"local-video.db",null,1) {
    data class Drive(val id:String, val label:String)
    data class Folder(val drive:Drive, val path:String, val tree:String="", val count:Int=0) {
        val key get() = drive.id + ":" + path
        val title get() = path.trimEnd('/').substringAfterLast('/').ifEmpty { drive.label }
        val label get() = drive.label + if (path.isEmpty()) "" else " / " + path.trimEnd('/')
        fun contains(other:Folder) = drive.id == other.drive.id && other.path.startsWith(path)
    }
    data class Clip(val key:String, val folder:Folder, val uri:Uri, val size:Long, val stamp:Long, val duration:Long) {
        val filename get()=key.substringAfter(':').substringAfterLast('/')
        val song by lazy {
            val (title, artist) = VideoNames.parts(filename)
            CatalogStore.Song("local",key,title,artist,"",true,"","",duration)
        }
    }
    private val resolver = app.contentResolver
    init { setWriteAheadLoggingEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE folders(k TEXT PRIMARY KEY, volume TEXT, label TEXT, path TEXT, tree TEXT)")
        db.execSQL("CREATE TABLE clips(k TEXT PRIMARY KEY, folder TEXT, uri TEXT, bytes INTEGER, stamp INTEGER, duration INTEGER)")
        db.execSQL("CREATE INDEX in_folder ON clips(folder,k)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion:Int, newVersion:Int) = Unit

    fun drives():List<Drive> = app.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { volume ->
        if (volume.state !in listOf(Environment.MEDIA_MOUNTED,Environment.MEDIA_MOUNTED_READ_ONLY)) return@mapNotNull null
        if (volume.isPrimary) Drive("external_primary","本机存储")
        else volume.uuid?.let { Drive(it.lowercase(Locale.ROOT),volume.getDescription(app)) }
    }
    fun fromTree(uri:Uri):Folder {
        require(uri.scheme=="content" && Docs.isTreeUri(uri)) { "请选择本地视频文件夹" }
        val id=Docs.getTreeDocumentId(uri)
        if (uri.authority=="com.android.externalstorage.documents") {
            val volume=id.substringBefore(':').lowercase(Locale.ROOT)
            val drive=drives().firstOrNull { it.id==if(volume=="primary") "external_primary" else volume }
                ?: error("无法识别该存储设备")
            return Folder(drive, VideoNames.dir(id.substringAfter(':',"")), uri.toString())
        }
        error("请选择本机存储或外接设备中的文件夹")
    }
    fun folders():List<Folder> = readableDatabase.rawQuery(
        "SELECT volume,label,path,tree,(SELECT count(*) FROM clips c WHERE c.folder=f.k) FROM folders f ORDER BY f.rowid",null
    ).use { c -> buildList { while(c.moveToNext()) add(Folder(Drive(c.getString(0),c.getString(1)),c.getString(2),c.getString(3),c.getInt(4))) } }

    fun page(filter:String?, after:String, limit:Int=60, exact:String?=null):List<Clip> {
        val args=mutableListOf(after)
        var where="c.k>?"
        if(filter!=null){where+=" AND c.folder=?";args.add(filter)}
        if(exact!=null){where+=" AND c.k=?";args.add(exact)}
        return readableDatabase.rawQuery("SELECT c.k,volume,label,path,tree,uri,bytes,stamp,duration FROM clips c JOIN folders f ON f.k=c.folder WHERE $where ORDER BY c.k LIMIT $limit",args.toTypedArray()).use { c ->
            buildList { while(c.moveToNext()) add(Clip(c.getString(0),Folder(Drive(c.getString(1),c.getString(2)),c.getString(3),c.getString(4)),Uri.parse(c.getString(5)),c.getLong(6),c.getLong(7),c.getLong(8))) }
        }
    }

    // Only search filenames. Directory names and storage identifiers stay on the TV.
    fun phonePage(query:String, offset:Int, limit:Int):List<CatalogStore.Song> {
        val sql = "SELECT k,duration FROM clips ORDER BY k"
        return readableDatabase.rawQuery(if(query.isEmpty()) "$sql LIMIT $limit OFFSET $offset" else sql,null).use { c ->
            var skip = if(query.isEmpty()) 0 else offset
            buildList {
                while(size < limit && c.moveToNext()) {
                    val key=c.getString(0)
                    val name=key.substringAfter(':').substringAfterLast('/')
                    if(!name.contains(query,ignoreCase=true)) continue
                    if(skip>0) { skip--; continue }
                    val (title,artist)=VideoNames.parts(name)
                    add(CatalogStore.Song("local",key,title,artist,"",true,"","",c.getLong(1)))
                }
            }
        }
    }

    private val modern get()=Build.VERSION.SDK_INT>=29
    private fun collection(drive:Drive)=if(modern) MediaStore.Video.Media.getContentUri(drive.id) else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    private fun legacyRoot(drive:Drive) = if(drive.id=="external_primary") Environment.getExternalStorageDirectory().absolutePath+"/"
        else "/storage/"+drive.id+"/"
    private fun escapeLike(s:String)=s.replace("\\","\\\\").replace("%","\\%").replace("_","\\_")
    private val dirColumn get()=if(modern) "relative_path" else "_data"
    private fun path(drive:Drive, raw:String):String? {
        if(modern) return VideoNames.dir(raw)
        val root=legacyRoot(drive)
        return if(raw.startsWith(root,true)) VideoNames.dir(raw.drop(root.length).substringBeforeLast('/',"")) else null
    }
    private fun prefix(f:Folder)= (if(modern) "" else legacyRoot(f.drive))+f.path
    private val under get()="$dirColumn LIKE ? ESCAPE '\\'"
    /** One projected cursor, not one provider call per file. */
    suspend fun children(f:Folder):List<String> {
        val ctx=currentCoroutineContext()
        val dirs=sortedSetOf<String>()
        resolver.query(collection(f.drive),arrayOf(dirColumn),under,arrayOf(escapeLike(prefix(f))+"%"),null)?.use { c ->
            while(c.moveToNext()){
                ctx.ensureActive()
                val d=path(f.drive,c.getString(0)?:continue)?:continue
                if(d.startsWith(f.path) && d!=f.path) dirs.add(d.drop(f.path.length).substringBefore('/'))
            }
        } ?: error("无法读取设备目录")
        return dirs.toList()
    }

    private fun verifyVideo(uri:Uri):Long {
        val meta=MediaMetadataRetriever()
        return try {
            meta.setDataSource(app,uri)
            if(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)!="yes") -1L
            else meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0L
        } catch(e:SecurityException){ throw e } catch(_:RuntimeException){ -1L }
        finally { runCatching { meta.release() } }
    }
    private suspend fun media(f:Folder, emit:(Clip)->Unit) {
        val ctx=currentCoroutineContext()
        val base=collection(f.drive)
        val columns=arrayOf("_id",dirColumn,"_display_name","_size","date_modified","duration")
        resolver.query(base,columns,under,arrayOf(escapeLike(prefix(f))+"%"),null)?.use { c ->
            while(c.moveToNext()){
                ctx.ensureActive()
                val d=path(f.drive,c.getString(1)?:continue)?:continue
                val name=c.getString(2)?:continue
                if(!d.startsWith(f.path)||c.getLong(3)<=0||name.startsWith("."))continue
                emit(Clip(f.drive.id+":"+d+name,f,ContentUris.withAppendedId(base,c.getLong(0)),c.getLong(3),c.getLong(4),c.getLong(5)))
            }
        } ?: error("系统媒体库无法读取")
    }
    private suspend fun walk(f:Folder,emit:(Clip)->Unit) {
        val ctx=currentCoroutineContext()
        val tree=Uri.parse(f.tree)
        val dirs=ArrayDeque<Pair<String,String>>()
        val seen=hashSetOf<String>()
        dirs.add(Docs.getTreeDocumentId(tree) to f.path)
        while(dirs.isNotEmpty()){
            ctx.ensureActive()
            val (parent,dir)=dirs.removeFirst()
            if(!seen.add(parent)) continue
            val children=Docs.buildChildDocumentsUriUsingTree(tree,parent)
            resolver.query(children,arrayOf("document_id","_display_name","mime_type","_size","last_modified"),null,null,null)?.use { c ->
                while(c.moveToNext()){
                    ctx.ensureActive()
                    val id=c.getString(0)
                    val name=c.getString(1)?:continue
                    val type=c.getString(2)?:""
                    if(name.startsWith(".")||'/' in name)continue
                    if(type==Docs.Document.MIME_TYPE_DIR) dirs.add(id to dir+name+"/")
                    else if(VideoNames.accepts(name,type)) {
                        val uri=Docs.buildDocumentUriUsingTree(tree,id)
                        emit(Clip(f.drive.id+":"+dir+name,f,uri,c.getLong(3),c.getLong(4),0))
                    }
                }
                check(!c.extras.getBoolean(Docs.EXTRA_LOADING,false)) { "设备尚未准备好，请重试" }
            } ?: error("子目录读取失败，请重试")
        }
    }
    // A scan replaces only the selected subtree. Readers see the previous committed snapshot until success.
    suspend fun scan(folder:Folder,progress:(Int)->Unit):Int {
        val db=writableDatabase
        val ctx=currentCoroutineContext()
        val roots=folders()
        require(roots.none { it.key!=folder.key && it.contains(folder) }) { "已包含在现有文件夹中，请重新扫描上级目录" }
        var count=0
        db.beginTransactionNonExclusive()
        try {
            db.execSQL("CREATE TEMP TABLE IF NOT EXISTS incoming AS SELECT * FROM clips WHERE 0")
            db.execSQL("DELETE FROM incoming")
            db.compileStatement("INSERT INTO incoming VALUES(?,?,?,?,?,?)").use { insert ->
                val write:(Clip)->Unit = write@{ v ->
                    var duration=v.duration
                    if(duration<=0) {
                        duration=db.rawQuery("SELECT duration FROM clips WHERE k=? AND bytes=? AND stamp=?",arrayOf(v.key,v.size.toString(),v.stamp.toString())).use { c ->
                            if(c.moveToFirst() && c.getLong(0)>0) c.getLong(0) else verifyVideo(v.uri)
                        }
                    }
                    if(duration<0)return@write
                    insert.bindString(1,v.key); insert.bindString(2,folder.key);insert.bindString(3,v.uri.toString())
                    insert.bindLong(4,v.size);insert.bindLong(5,v.stamp);insert.bindLong(6,duration)
                    insert.executeInsert()
                    count++
                    if(count==1 || count%25==0) progress(count)
                }
                if(folder.tree.isEmpty())media(folder,write) else walk(folder,write)
            }
            ctx.ensureActive()
            check(count>0) { "没有找到可读取的视频，请检查目录和权限。已有记录已保留" }
            check(drives().any{it.id==folder.drive.id}) { "设备已断开，已有记录已保留" }
            val added=db.rawQuery("SELECT count(*) FROM incoming i WHERE NOT EXISTS (SELECT 1 FROM clips WHERE k=i.k)",null).use {it.moveToFirst();it.getInt(0)}
            db.execSQL("CREATE INDEX temp.by_key ON incoming(k)")
            roots.filter(folder::contains).forEach {
                db.execSQL("DELETE FROM clips WHERE folder=? AND k NOT IN (SELECT k FROM incoming)",arrayOf(it.key))
                if (it.key!=folder.key) db.delete("folders","k=?",arrayOf(it.key))
            }
            db.execSQL("INSERT OR REPLACE INTO folders VALUES(?,?,?,?,?)",arrayOf(folder.key,folder.drive.id,folder.drive.label,folder.path,folder.tree))
            db.execSQL("""INSERT OR REPLACE INTO clips SELECT i.* FROM incoming i
                LEFT JOIN clips c ON i.k=c.k WHERE c.k IS NULL OR c.folder<>i.folder OR
                c.uri<>i.uri OR c.bytes<>i.bytes OR c.stamp<>i.stamp OR c.duration<>i.duration""")
            db.execSQL("DROP TABLE incoming")
            ctx.ensureActive()
            db.setTransactionSuccessful()
            return added
        } finally {db.endTransaction()}
    }
    private fun delete(db:SQLiteDatabase,f:Folder){
        db.delete("clips","folder=?",arrayOf(f.key))
        db.delete("folders","k=?",arrayOf(f.key))
    }
    fun remove(f:Folder){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try {delete(db,f);db.setTransactionSuccessful()} finally {db.endTransaction()}
    }

    /** Check identity again before handing a persisted URI to the player. */
    fun resolve(key:String):Uri {
        val v=page(null,"",1,key).firstOrNull()?:error("视频已移除，请重新扫描")
        val f=v.folder
        check(drives().any{it.id==f.drive.id}) { "设备离线，请接入原设备" }
        if(f.tree.isNotEmpty())return v.uri
        val d=key.substringAfter(':').substringBeforeLast('/',"").let(VideoNames::dir)
        val base=collection(f.drive)
        val where=if(modern)"relative_path=? AND _display_name=?" else "_data=?"
        val args=if(modern)arrayOf(d,v.filename) else arrayOf(legacyRoot(f.drive)+d+v.filename)
        resolver.query(base,arrayOf("_id",dirColumn,"_display_name"),where,args,null)?.use { c ->
            while(c.moveToNext()) if(path(f.drive,c.getString(1))==d && c.getString(2)==v.filename)
                return ContentUris.withAppendedId(base,c.getLong(0))
        }
        error("找不到原视频，请重新扫描")
    }
}
