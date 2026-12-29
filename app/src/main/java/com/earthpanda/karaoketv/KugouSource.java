package com.earthpanda.karaoketv;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads only the public song-list metadata used by the reference application.
 * album_audio_id / mvhash / duration 只是 MV 查询线索与版本信息，不代表歌曲可播放。
 */
final class KugouSource {
    static final class Page {
        final List<CatalogStore.Song> songs;
        final int rawCount;
        Page(List<CatalogStore.Song> songs, int rawCount) {
            this.songs = songs;
            this.rawCount = rawCount;
        }
    }
    static Page fetch(String keyword, int page, int pageSize, int rankId) throws Exception {
        String address;
        if(rankId > 0) {
            address="http://mobilecdnbj.kugou.com/api/v3/rank/song?pagesize="+pageSize+"&rankid="+rankId+"&page="+page;
        } else {
            address="http://mobilecdn.kugou.com/api/v3/search/song?keyword="+URLEncoder.encode(keyword,"UTF-8")+"&page="+page+"&pagesize="+pageSize;
        }
        HttpURLConnection connection=(HttpURLConnection)new URL(address).openConnection();
        connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
        connection.setInstanceFollowRedirects(false);
        try {
            int code=connection.getResponseCode();
            if(code!=200) throw new IllegalStateException("歌曲列表请求失败：HTTP "+code);
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(InputStream input=connection.getInputStream()) {
                byte[] buffer=new byte[8192]; int n, total=0;
                while((n=input.read(buffer))!=-1) {
                    total+=n; if(total>2_000_000) throw new IllegalStateException("歌曲列表响应过大");
                    bytes.write(buffer,0,n);
                }
            }
            JSONObject json=new JSONObject(bytes.toString("UTF-8"));
            if(json.optInt("status",0)!=1) throw new IllegalStateException("歌曲列表服务暂不可用");
            JSONObject data=json.optJSONObject("data");
            if(data==null) throw new IllegalStateException("歌曲列表响应格式不匹配");
            JSONArray info=data.optJSONArray("info"); if(info==null) info=data.optJSONArray("lists");
            if(info==null) throw new IllegalStateException("歌曲列表响应缺少内容");
            ArrayList<CatalogStore.Song> songs=new ArrayList<>();
            for(int i=0;i<info.length();i++) {
                JSONObject row=info.optJSONObject(i); if(row==null) continue;
                String filename=first(row,"filename","songname","title","FileName");
                String id=first(row,"hash","filehash","FileHash");
                if(filename.isEmpty() || id.isEmpty()) continue;
                String artist=first(row,"singername","SingerName");
                int split=filename.indexOf(" - ");
                String title=split>=0?filename.substring(split+3).trim():filename.trim();
                if(artist.isEmpty() && split>=0) artist=filename.substring(0,split).trim();
                String mvReference=first(row,"mvhash","mv_hash","MvHash");
                boolean hasVideoReference=!mvReference.isEmpty() && !mvReference.matches("0+");
                String albumAudioId=first(row,"album_audio_id","albumAudioId");
                String durationText=first(row,"duration");
                long durationMs=0;
                try {
                    long duration=Long.parseLong(durationText);
                    if(duration>0) durationMs=duration>36000?duration:duration*1000;
                } catch(NumberFormatException ignored) { }
                songs.add(new CatalogStore.Song("kugou",id,title,artist,"",hasVideoReference,
                        albumAudioId,hasVideoReference?mvReference:"",durationMs));
            }
            return new Page(songs, info.length());
        } finally { connection.disconnect(); }
    }
    private static String first(JSONObject row,String... keys) {
        for(String key:keys) { String value=row.optString(key,"").trim(); if(!value.isEmpty() && !value.equals("null")) return value; }
        return "";
    }
}
