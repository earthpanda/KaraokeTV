package com.earthpanda.karaoketv;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;

import com.earthpanda.karaoketv.CatalogStore.Song;

/** The TV owns all playable identifiers. Guests can only add a result issued to them. */
final class PhoneSongs {
    interface Host {
        String add(Song song);
        String queueAction(Song song,String action,int generation);
        Snapshot read(int offset);
    }
    static final int SIZE = 20;
    static final class Snapshot {
        Song current;
        String state;
        int count, generation;
        final List<Song> waiting = new ArrayList<>();
    }
    private final Host host;
    private final VideoIndex index;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12), task -> new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "phone-catalog"));
    private final ExecutorService snapshots=Executors.newSingleThreadExecutor();
    private final LinkedHashMap<String,Page> cache = new LinkedHashMap<>();
    private final ConcurrentMap<String,CompletableFuture<Page>> fetching = new ConcurrentHashMap<>();
    private volatile boolean stopped;

    PhoneSongs(VideoIndex index, Host host) { this.index=index; this.host=host; }
    void close() { stopped=true; pool.shutdownNow(); snapshots.shutdownNow(); }

    private static final class Page {
        final long created = SystemClock.elapsedRealtime();
        final List<Song> rows = new ArrayList<>();
        boolean more;
    }

    private Page online(String query,int page) throws Exception {
        String key=page+"/"+query;
        synchronized(cache) {
            Page hit=cache.get(key);
            if (hit!=null && SystemClock.elapsedRealtime()-hit.created<60000) return hit;
        }
        CompletableFuture<Page> future=new CompletableFuture<>();
        CompletableFuture<Page> prior=fetching.putIfAbsent(key,future);
        if (prior!=null) return prior.get(17,TimeUnit.SECONDS);
        try {
            KugouSource.Page data=KugouSource.fetch(query,page,SIZE,query.isEmpty()?ChartTab.ALL[0].id:0);
            Page result=new Page();
            for (Song song:data.songs) if (song.hasVideoReference) result.rows.add(song);
            for (Song song:data.songs) if (!song.hasVideoReference) result.rows.add(song);
            result.more=data.rawCount>=SIZE;
            synchronized(cache) {
                cache.put(key,result);
                if (cache.size()>32) cache.remove(cache.keySet().iterator().next());
            }
            future.complete(result);
            return result;
        } catch(Exception error) {
            future.completeExceptionally(error);
            throw error;
        } finally { fetching.remove(key,future); }
    }

    private static String shortText(String s) {
        return s.length()>80?s.substring(0,s.offsetByCodePoints(0,Math.min(80,s.codePointCount(0,s.length())))):s;
    }
    private static JSONObject describe(Song song) throws Exception {
        return new JSONObject().put("title",shortText(song.title)).put("artist",shortText(song.singer))
                .put("local","local".equals(song.source));
    }

    final class Guest {
        private final LinkedHashMap<String,Song> choices=new LinkedHashMap<>();
        // Tokens are stable while the same song remains visible. A stale tap never targets a row number.
        private final LinkedHashMap<String,Song> waiting=new LinkedHashMap<>();
        private long lastAdd,lastRead,lastList;
        private volatile boolean gone;
        private volatile int latest;
        void close() { gone=true; }

        void receive(String text, Consumer<byte[]> send) {
            String[] parts=text.split("\n",3);
            if(parts.length!=3 || !parts[0].matches("[0-9]{1,10}")) return;
            String id=parts[0], op=parts[1], body=parts[2];
            Consumer<String> reply=json->{
                if(!gone && !stopped) send.accept((id+"\n"+json).getBytes(StandardCharsets.UTF_8));
            };
            long now=SystemClock.elapsedRealtime();
            try {
                if ("add".equals(op)) {
                    if(now-lastAdd<400) throw new IllegalArgumentException();
                    lastAdd=now;
                    Song song;
                    synchronized(choices) { song=choices.get(body); }
                    if(song==null) { reply.accept("{\"error\":\"请刷新列表后再点歌\"}"); return; }
                    ui.post(()->{
                        if (!gone && !stopped) reply.accept("{\"result\":"+JSONObject.quote(host.add(song))+"}");
                    });
                } else if ("pin".equals(op) || "play".equals(op) || "remove".equals(op)) {
                    if(now-lastAdd<400) throw new IllegalArgumentException();
                    lastAdd=now;
                    String[] args=body.split(":",2);
                    int generation=Integer.parseInt(args[1]);
                    Song song;
                    synchronized(waiting) { song=waiting.get(args[0]); }
                    if(song==null) { reply.accept("{\"error\":\"列表已更新，请重试\"}"); return; }
                    ui.post(()->{
                        if(gone || stopped) return;
                        String result=host.queueAction(song,op,generation);
                        reply.accept("{\"result\":"+JSONObject.quote(result)+"}");
                    });
                } else if ("queue".equals(op)) {
                    if(now-lastRead<250) throw new IllegalArgumentException();
                    lastRead=now;
                    int page=Integer.parseInt(body);
                    if(page<1 || page>10000) throw new IllegalArgumentException();
                    ui.post(()->{
                        if(gone || stopped) return;
                        Snapshot snapshot=host.read((page-1)*SIZE);
                        try {
                            snapshots.execute(()->{
                                try {
                                    JSONArray rows=new JSONArray();
                                    synchronized(waiting) {
                                        LinkedHashMap<String,Song> visible=new LinkedHashMap<>();
                                        for (Song s:snapshot.waiting) {
                                            String token=null;
                                            for (String key:waiting.keySet()) {
                                                if (waiting.get(key)==s) { token=key; break; }
                                            }
                                            if (token==null) token=UUID.randomUUID().toString();
                                            visible.put(token,s);
                                            rows.put(describe(s).put("token",token));
                                        }
                                        waiting.clear();
                                        waiting.putAll(visible);
                                    }
                                    reply.accept(new JSONObject().put("rows",rows).put("total",snapshot.count)
                                            .put("current",snapshot.current==null?null:describe(snapshot.current))
                                            .put("generation",snapshot.generation).put("state",snapshot.state).toString());
                                } catch(Exception error) { reply.accept("{\"error\":\"已点列表读取失败\"}"); }
                            });
                        } catch(RejectedExecutionException e) { reply.accept("{\"error\":\"请稍后重试\"}"); }
                    });
                } else if ("list".equals(op) || "local".equals(op)) {
                    if(now-lastList<180) throw new IllegalArgumentException();
                    lastList=now;
                    String[] args=body.split("\n",2);
                    int page=Integer.parseInt(args[0]);
                    String query=args[1].trim();
                    if(page<1 || page>10000 || query.length()>64) throw new IllegalArgumentException();
                    int request=++latest;
                    pool.execute(()->{
                        if(gone || stopped || request!=latest) return;
                        try {
                            Page data;
                            if("local".equals(op)) {
                                data=new Page();
                                List<Song> rows=index.phonePage(query,(page-1)*SIZE,SIZE+1);
                                data.more=rows.size()>SIZE;
                                data.rows.addAll(rows.subList(0,Math.min(rows.size(),SIZE)));
                            } else data=online(query,page);
                            if(gone || stopped || request!=latest) return;
                            JSONArray rows=new JSONArray();
                            for(Song song:data.rows) {
                                String token=UUID.randomUUID().toString();
                                synchronized(choices) {
                                    choices.put(token,song);
                                    if(choices.size()>400) choices.remove(choices.keySet().iterator().next());
                                }
                                rows.put(describe(song).put("id",token));
                            }
                            reply.accept(new JSONObject().put("rows",rows).put("more",data.more).toString());
                        } catch(Exception error) { reply.accept("{\"error\":\"曲库暂时不可用，请重试\"}"); }
                    });
                } else throw new IllegalArgumentException();
            } catch(RuntimeException e) { reply.accept("{\"error\":\"请稍后重试\"}"); }
        }
    }
}
