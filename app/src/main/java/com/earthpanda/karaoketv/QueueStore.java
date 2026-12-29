package com.earthpanda.karaoketv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Stores the ordered queue independently of the catalog cache. Called off the UI thread. */
final class QueueStore {
    private final SharedPreferences preferences;

    QueueStore(Context context) {
        this(context, "playback_queue");
    }

    QueueStore(Context context, String name) {
        preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    List<CatalogStore.Song> load() throws Exception {
        JSONArray rows = new JSONArray(preferences.getString("songs", "[]"));
        List<CatalogStore.Song> songs = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String source = row.getString("source"), id = row.getString("id");
            if (source.isEmpty() || id.isEmpty()) throw new IllegalStateException("Invalid queue item");
            songs.add(new CatalogStore.Song(source, id, row.getString("title"), row.optString("singer", ""),
                    row.optString("language", ""), row.optBoolean("video"), row.optString("album", ""),
                    row.optString("mv", ""), row.optLong("duration", 0)));
        }
        return songs;
    }

    void save(List<CatalogStore.Song> songs) throws Exception {
        JSONArray rows = new JSONArray();
        for (CatalogStore.Song song : songs) {
            JSONObject row = new JSONObject();
            row.put("source", song.source); row.put("id", song.sourceId); row.put("title", song.title);
            row.put("singer", song.singer); row.put("language", song.language); row.put("video", song.hasVideoReference);
            row.put("album", song.albumAudioId); row.put("mv", song.mvHash); row.put("duration", song.durationMs);
            rows.put(row);
        }
        if (!preferences.edit().putString("songs", rows.toString()).commit()) {
            throw new IllegalStateException("Queue save failed");
        }
    }
}
