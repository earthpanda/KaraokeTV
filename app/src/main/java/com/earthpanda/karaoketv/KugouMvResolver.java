package com.earthpanda.karaoketv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 在线 MV 解析：按歌曲的 album_audio_id（或 mvhash 回退）查询 MV 记录，再解析可流的视频地址。
 *
 * <p>实现与酷唱参考项目（KugoKTV, commit a670ee5）的 MV 解析路径一致：两个请求都是匿名公共接口，
 * 不带账号、登录态或用户凭据。这里只负责“解析出属于当前歌曲的媒体结果”，播放交给 {@link LocalVideoPlayer}。
 *
 * <p>返回的结果只包含公开的媒体信息与临时播放地址；地址不写入日志、文档或交接材料。
 * 诊断信息写入调用方传入的 trace（只有状态码、长度和步骤，不含地址、签名或凭据）。
 */
final class KugouMvResolver {
    static final class Result {
        final String url;
        final String videoHash;
        final String qualityLabel;
        final String versionLabel;
        final String mvTitle;
        final long durationMs;
        Result(String url,String videoHash,String qualityLabel,String versionLabel,String mvTitle,long durationMs) {
            this.url=url; this.videoHash=videoHash; this.qualityLabel=qualityLabel;
            this.versionLabel=versionLabel; this.mvTitle=mvTitle; this.durationMs=durationMs;
        }
    }

    /** 带分类的解析失败：reason 对应页面区分的失败原因。 */
    static final class Failure extends Exception {
        final SongMedia.FailReason reason;
        Failure(SongMedia.FailReason reason,String detail) { super(detail); this.reason=reason; }
    }

    private static final String LITE_APP_ID="3116";
    private static final String LITE_CLIENT_VER="11440";
    private static final String LITE_ANDROID_SALT="LnT6xpN3khm36zse0QzvmgTZ3waWdRSA";
    private static final String LITE_SIGN_KEY_SALT="185672dd44712f60bb1736df5a377e82";
    private static final String USER_AGENT="Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi";
    private static final String MID="undefined";
    private static final String DFID="-";
    private static final String USER_ID="0";

    /** 清晰度优先顺序：720P → 1080P → 540P → 432P，先 h264 再 h265/mkv；hash 字段名为 {档位}_hash。 */
    private static final String[][] QUALITY_PREFERENCE={
            {"h264","hd_hash","720P"},{"h264","fhd_hash","1080P"},{"h264","qhd_hash","540P"},{"h264","sd_hash","432P"},
            {"h265","hd_hash","720P"},{"h265","fhd_hash","1080P"},{"h265","qhd_hash","540P"},{"h265","sd_hash","432P"},
            {"mkv","qhd_hash","540P"},{"mkv","sd_hash","432P"}
    };
    private static final String[] KNOWN_VERSION_TAGS={"官方版","现场版","LIVE现场","演唱会","综艺片段","翻唱","自制","伴奏"};

    private KugouMvResolver() { }

    static Result resolve(CatalogStore.Song song, List<String> trace) throws Failure {
        String albumAudioId=song.albumAudioId==null?"":song.albumAudioId.trim();
        String targetHash="";
        String qualityLabel="";
        String versionLabel="";
        String mvTitle=song.title;
        long mvDurationMs=0;

        if(albumAudioId.matches("\\d{1,20}") && !"0".equals(albumAudioId)) {
            JSONObject record=queryMvRecord(albumAudioId,song.title,trace);
            if(record!=null) {
                mvTitle=record.optString("mv_name",song.title);
                for(String[] option:QUALITY_PREFERENCE) {
                    JSONObject box=record.optJSONObject(option[0]);
                    if(box==null) continue;
                    String hash=box.optString(option[1],"");
                    if(isValidHash(hash)) { targetHash=hash.toLowerCase(Locale.ROOT); qualityLabel=option[2]; break; }
                }
                long duration=record.optLong("duration",0);
                if(duration>0) mvDurationMs=duration>36000?duration:duration*1000;
                versionLabel=versionFromTags(record.optJSONArray("tags"));
                note(trace,"record pick quality="+qualityLabel+" version="+versionLabel+" durationMs="+mvDurationMs
                        +" keys="+record.length()+" hasH264="+(record.optJSONObject("h264")!=null)+" hasH265="+(record.optJSONObject("h265")!=null)+" hasMkv="+(record.optJSONObject("mkv")!=null));
            }
        }
        if(targetHash.isEmpty() && isValidHash(song.mvHash)) targetHash=song.mvHash.toLowerCase(Locale.ROOT);
        if(targetHash.isEmpty()) {
            note(trace,"no mv record / hash -> NOT_FOUND");
            throw new Failure(SongMedia.FailReason.NOT_FOUND,"来源未找到该歌曲的 MV 记录");
        }
        String url=queryVideoUrl(targetHash,trace);
        if(qualityLabel.isEmpty()) qualityLabel="MV";
        note(trace,"resolved ok quality="+qualityLabel+" urlLen="+url.length());
        return new Result(url,targetHash,qualityLabel,versionLabel,mvTitle,mvDurationMs);
    }

    /** 第一步：按 album_audio_id 查询 MV 记录；返回 null 表示来源没有这首歌的 MV 记录。 */
    private static JSONObject queryMvRecord(String albumAudioId,String songTitle,List<String> trace) throws Failure {
        String clientTime=String.valueOf(System.currentTimeMillis()/1000);
        TreeMap<String,String> params=new TreeMap<>();
        params.put("appid",LITE_APP_ID);
        params.put("clienttime",clientTime);
        params.put("clientver",LITE_CLIENT_VER);
        params.put("dfid",DFID);
        params.put("mid",MID);
        params.put("uuid","-");
        String dataJson="{\"data\":[{\"album_audio_id\":\""+albumAudioId+"\"}],\"fields\":\"mkv,tags,h264,h265,authors\"}";
        String signature=md5(LITE_ANDROID_SALT+concatForSignature(params)+dataJson+LITE_ANDROID_SALT);
        String address="https://gateway.kugou.com/kmr/v1/audio/mv?"+sortedParams(params)+"&signature="+signature;
        TreeMap<String,String> headers=new TreeMap<>();
        headers.put("Content-Type","application/json; charset=utf-8");
        headers.put("x-router","openapi.kugou.com");
        headers.put("KG-TID","38");
        headers.put("User-Agent",USER_AGENT);
        headers.put("dfid",DFID);
        headers.put("mid",MID);
        headers.put("clienttime",clientTime);
        String body=httpRequest(address,"POST",dataJson.getBytes(StandardCharsets.UTF_8),headers,"MV 查询",trace);
        JSONObject json=parseObject(body,"MV 查询");
        int status=json.optInt("status",0);
        if(status!=1) {
            note(trace,"kmr status="+status+" error_code="+json.optInt("error_code",-1)+" errmsg="+json.optString("errmsg","")+" bodyLen="+body.length());
            throw new Failure(SongMedia.FailReason.MEDIA_PARSE_FAILED,"MV 查询服务返回异常");
        }
        JSONArray outer=json.optJSONArray("data");
        if(outer==null || outer.length()==0) {
            note(trace,"kmr empty error_code="+json.optInt("error_code",-1)+" errmsg="+json.optString("errmsg","")+" bodyLen="+body.length());
            return null;
        }
        JSONArray inner=outer.optJSONArray(0);
        if(inner==null || inner.length()==0) {
            note(trace,"kmr outer="+outer.length()+" inner=0");
            return null;
        }
        // 同一条目下可能返回多条 MV 记录（含推荐位）；优先选名称与歌曲一致且带可用清晰度的记录。
        String want=normalize(songTitle);
        JSONObject best=null;
        int bestScore=-1;
        for(int i=0;i<inner.length();i++) {
            JSONObject candidate=inner.optJSONObject(i);
            if(candidate==null) continue;
            boolean hasHash=findPreferredHash(candidate)!=null;
            String name=normalize(candidate.optString("mv_name",""));
            boolean titleMatch=!want.isEmpty() && !name.isEmpty() && (name.contains(want)||want.contains(name));
            int score=(titleMatch?2:0)+(hasHash?1:0)+(candidate.optInt("is_recommend",0)==1?0:0);
            if(score>bestScore) { bestScore=score; best=candidate; }
        }
        note(trace,"kmr ok inner="+inner.length()+" pickIndex="+indexOfRecord(inner,best)+" score="+bestScore);
        return best;
    }

    private static int indexOfRecord(JSONArray inner,JSONObject record) {
        for(int i=0;i<inner.length();i++) if(inner.optJSONObject(i)==record) return i;
        return -1;
    }

    /** 返回记录里按偏好顺序排第一的清晰度选择（hash+档位），没有可用 hash 时返回 null。 */
    private static String[] findPreferredHash(JSONObject record) {
        for(String[] option:QUALITY_PREFERENCE) {
            JSONObject box=record.optJSONObject(option[0]);
            if(box==null) continue;
            String hash=box.optString(option[1],"");
            if(isValidHash(hash)) return new String[]{hash.toLowerCase(Locale.ROOT),option[2]};
        }
        return null;
    }

    private static String normalize(String value) {
        if(value==null) return "";
        return value.replaceAll("[\\s()（）·\\-_/\\\\]", "").toLowerCase(Locale.ROOT);
    }

    /** 第二步：用 MV 文件 hash 解析可流式播放的地址（http/https 由来源决定，CDN 仅提供 HTTP）。 */
    private static String queryVideoUrl(String hash,List<String> trace) throws Failure {
        String clientTime=String.valueOf(System.currentTimeMillis()/1000);
        String key=md5(hash+LITE_SIGN_KEY_SALT+LITE_APP_ID+MID+USER_ID);
        TreeMap<String,String> params=new TreeMap<>();
        params.put("appid",LITE_APP_ID);
        params.put("backupdomain","1");
        params.put("clienttime",clientTime);
        params.put("clientver",LITE_CLIENT_VER);
        params.put("cmd","123");
        params.put("dfid",DFID);
        params.put("ext","mp4");
        params.put("hash",hash);
        params.put("ismp3","0");
        params.put("key",key);
        params.put("mid",MID);
        params.put("pid","1");
        params.put("type","1");
        params.put("uuid","");
        String signature=md5(LITE_ANDROID_SALT+concatForSignature(params)+LITE_ANDROID_SALT);
        String address="https://gateway.kugou.com/v2/interface/index?"+sortedParams(params)+"&signature="+signature;
        TreeMap<String,String> headers=new TreeMap<>();
        headers.put("x-router","trackermv.kugou.com");
        headers.put("User-Agent",USER_AGENT);
        headers.put("dfid",DFID);
        headers.put("mid",MID);
        headers.put("clienttime",clientTime);
        String body=httpRequest(address,"GET",null,headers,"MV 地址解析",trace);
        JSONObject json=parseObject(body,"MV 地址解析");
        int status=json.optInt("status",0);
        if(status!=1) {
            note(trace,"index status="+status+" error_code="+json.optInt("error_code",-1)+" errmsg="+json.optString("errmsg","")+" bodyLen="+body.length());
            throw new Failure(SongMedia.FailReason.MEDIA_PARSE_FAILED,"MV 地址解析服务返回异常");
        }
        JSONObject data=json.optJSONObject("data");
        JSONObject entry=data==null?null:data.optJSONObject(hash);
        if(entry==null) {
            note(trace,"index data missing key status="+status+" bodyLen="+body.length());
            throw new Failure(SongMedia.FailReason.MEDIA_PARSE_FAILED,"MV 地址解析结果为空");
        }
        String downUrl=entry.optString("downurl","");
        if(downUrl.isEmpty()) {
            JSONArray backup=entry.optJSONArray("backupdownurl");
            if(backup!=null && backup.length()>0) downUrl=backup.optString(0,"");
        }
        downUrl=downUrl.replace("\\/","/").trim();
        if(downUrl.isEmpty()) {
            note(trace,"index entry has no url keys="+entry.length());
            throw new Failure(SongMedia.FailReason.MEDIA_PARSE_FAILED,"MV 地址解析结果为空");
        }
        String lower=downUrl.toLowerCase(Locale.ROOT);
        if(!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new Failure(SongMedia.FailReason.MEDIA_PARSE_FAILED,"MV 地址格式不受支持");
        }
        try {
            URL parsed=new URL(downUrl);
            note(trace,"index ok scheme="+parsed.getProtocol()+" host="+parsed.getHost());
        } catch(Exception ignored) { note(trace,"index ok (url unparsed)"); }
        return downUrl;
    }

    private static String versionFromTags(JSONArray tags) {
        if(tags==null) return "";
        for(String known:KNOWN_VERSION_TAGS) {
            for(int i=0;i<tags.length();i++) {
                JSONObject tag=tags.optJSONObject(i);
                if(tag!=null && known.equals(tag.optString("tag_name",""))) return known;
            }
        }
        return "";
    }

    private static boolean isValidHash(String value) {
        return value!=null && value.matches("[0-9a-fA-F]{32,64}");
    }

    private static void note(List<String> trace,String line) {
        if(trace!=null) trace.add(line);
    }

    // ---- HTTP 与签名工具 ----

    private static String sortedParams(TreeMap<String,String> params) {
        StringBuilder builder=new StringBuilder();
        for(Map.Entry<String,String> entry:params.entrySet()) {
            if(builder.length()>0) builder.append('&');
            builder.append(entry.getKey()).append('=').append(encode(entry.getValue()));
        }
        return builder.toString();
    }

    /** 签名使用未编码的原始值按 key 排序拼接，与参考项目一致。 */
    private static String concatForSignature(TreeMap<String,String> params) {
        StringBuilder builder=new StringBuilder();
        for(Map.Entry<String,String> entry:params.entrySet()) builder.append(entry.getKey()).append('=').append(entry.getValue());
        return builder.toString();
    }

    private static String httpRequest(String address,String method,byte[] body,TreeMap<String,String> headers,String what,List<String> trace) throws Failure {
        HttpURLConnection connection=null;
        try {
            connection=(HttpURLConnection)new URL(address).openConnection();
            connection.setRequestMethod(method);
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(false);
            for(Map.Entry<String,String> header:headers.entrySet()) connection.setRequestProperty(header.getKey(),header.getValue());
            if(body!=null) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                try(OutputStream output=connection.getOutputStream()) { output.write(body); }
            }
            int code=connection.getResponseCode();
            note(trace,what+" http="+code);
            if(code!=200) {
                String detail=(code==403||code==401)?"MV 服务拒绝访问（HTTP "+code+"）":"MV 服务请求失败（HTTP "+code+"）";
                throw new Failure(SongMedia.FailReason.NETWORK,detail);
            }
            try(InputStream input=connection.getInputStream()) {
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                byte[] buffer=new byte[8192];
                int n,total=0;
                while((n=input.read(buffer))!=-1) {
                    total+=n;
                    if(total>2_000_000) throw new Failure(SongMedia.FailReason.MEDIA_PARSE_FAILED,what+"响应过大");
                    bytes.write(buffer,0,n);
                }
                return bytes.toString("UTF-8");
            }
        } catch(Failure failure) {
            throw failure;
        } catch(SocketTimeoutException error) {
            note(trace,what+" timeout");
            throw new Failure(SongMedia.FailReason.NETWORK,"网络请求超时，请重试");
        } catch(UnknownHostException error) {
            note(trace,what+" unknown-host");
            throw new Failure(SongMedia.FailReason.NETWORK,"网络不可用，请检查网络后重试");
        } catch(ConnectException error) {
            note(trace,what+" connect-failed");
            throw new Failure(SongMedia.FailReason.NETWORK,"无法连接 MV 服务，请重试");
        } catch(Exception error) {
            note(trace,what+" exception="+error.getClass().getSimpleName());
            throw new Failure(SongMedia.FailReason.MEDIA_PARSE_FAILED,what+"失败："+error.getClass().getSimpleName());
        } finally {
            if(connection!=null) connection.disconnect();
        }
    }

    private static JSONObject parseObject(String body,String what) throws Failure {
        try { return new JSONObject(body); }
        catch(Exception error) { throw new Failure(SongMedia.FailReason.MEDIA_PARSE_FAILED,what+"响应无法解析"); }
    }

    private static String encode(String value) {
        try { return URLEncoder.encode(value==null?"":value,"UTF-8"); }
        catch(Exception error) { return ""; }
    }

    private static String md5(String text) {
        try {
            byte[] digest=MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder(digest.length*2);
            for(byte b:digest) hex.append(String.format(Locale.ROOT,"%02x",b&0xff));
            return hex.toString();
        } catch(Exception error) { throw new IllegalStateException("MD5 unavailable",error); }
    }
}