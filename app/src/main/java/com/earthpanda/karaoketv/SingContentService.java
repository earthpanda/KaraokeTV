package com.earthpanda.karaoketv;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Serves the public song browser. No network, playback, microphone or account state is needed. */
public final class SingContentService extends Service {
    private HandlerThread worker;
    private Messenger endpoint;
    private String component, layout, row;

    @Override public void onCreate() {
        super.onCreate();
        component = new ComponentName(this, MainActivity.class).flattenToShortString();
        worker = new HandlerThread("Song shortcuts");
        worker.start();
        endpoint = new Messenger(new Handler(worker.getLooper(), this::respond));
    }

    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }

    @Override public void onDestroy() {
        worker.quitSafely();
        super.onDestroy();
    }

    private boolean respond(Message request) {
        if (request.what != 1 || request.replyTo == null) return true;
        try {
            Bundle data = request.getData();
            if (data.getInt("protocolMajor") != 1 || !component.equals(data.getString("component"))) return true;
            String json = data.getInt("layout") >= 1
                    ? layout(data.getInt("layoutWidthDp"), data.getInt("layoutHeightDp")) : row();
            Message response = Message.obtain(null, 2, request.arg1, 0);
            response.getData().putString("snapshot", json);
            request.replyTo.send(response);
        } catch (RemoteException | IOException | JSONException | RuntimeException ignored) {
            // A disconnected reader or malformed request must not affect the player.
        }
        return true;
    }

    private String layout(int width, int height) throws IOException, JSONException {
        if (layout == null) {
            try (InputStream in = getResources().openRawResource(R.raw.sing_layout)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] bytes = new byte[4096];
                for (int n; (n = in.read(bytes)) != -1;) out.write(bytes, 0, n);
                layout = out.toString(StandardCharsets.UTF_8.name());
            }
        }
        // The 1920 × 1080 pt design has a 1722 × 651 pt content area, encoded at 1.5 pt per wire unit.
        if (width <= 0 || height <= 0) return layout;
        double factor = Math.min(width / 1148.0, height / 434.0);
        if (Math.abs(factor - 1) < 0.045) return layout;
        JSONObject adapted = new JSONObject(layout);
        scale(adapted.getJSONObject("layout").getJSONObject("root"), factor);
        return adapted.toString();
    }

    private static void scale(JSONObject node, double factor) throws JSONException {
        for (String name : new String[]{"width","height","size","radius","gap","padding","margin"}) {
            Object value = node.opt(name);
            if (value instanceof Number) node.put(name, ((Number)value).doubleValue() * factor);
            else if (value instanceof JSONArray) {
                JSONArray edges = (JSONArray)value;
                for (int i = 0; i < edges.length(); i++) edges.put(i, edges.getDouble(i) * factor);
            }
        }
        JSONArray children = node.optJSONArray("children");
        if (children != null) {
            for (int i = 0; i < children.length(); i++) scale(children.getJSONObject(i), factor);
        }
    }

    private String row() throws JSONException {
        if (row != null) return row;
        JSONArray items = new JSONArray();
        item(items, SingEntry.SING, "唱一唱", R.drawable.sing_vocal);
        item(items, SingEntry.SEARCH, "搜索点歌", R.drawable.sing_search);
        item(items, SingEntry.ARTISTS, "全部歌手", R.drawable.artist_09);
        item(items, SingEntry.HOT, "热门歌曲", R.drawable.sing_hot);
        item(items, SingEntry.CANTO, "粤语金曲", R.drawable.sing_canto);
        item(items, SingEntry.FOLK, "精选民谣", R.drawable.sing_folk);
        row = new JSONObject().put("protocolMajor", 1).put("template", "media_row")
                .put("snapshotId", "sing-row").put("privacy", "public").put("title", "点歌")
                .put("ttlSeconds", 300).put("items", items)
                .put("background", resource(R.drawable.sing_sky)).toString();
        return row;
    }

    private void item(JSONArray items, SingEntry entry, String title, int image) throws JSONException {
        items.put(new JSONObject().put("id", entry.id).put("actionId", entry.id)
                .put("activity", component).put("title", title).put("image", resource(image)));
    }

    private String resource(int id) { return "android.resource://" + getPackageName() + "/" + id; }
}
