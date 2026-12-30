package com.earthpanda.karaoketv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import com.earthpanda.karaoketv.CatalogStore.Song;

/** Shared metadata only. Each view and guest owns its own selection and pagination. */
final class SongSearch {
    static final int SIZE=30;
    static final class Result {
        final List<Song> songs;
        final int rawCount;
        final boolean online;
        final long created=System.nanoTime();
        Result(List<Song> songs,int count,boolean online) {
            this.songs=songs; rawCount=count; this.online=online;
        }
    }
    interface Source {
        Result read(String query, int page, int rank);
    }

    private final Source source;
    private final LinkedHashMap<String,Result> cache = new LinkedHashMap<>(32, .75f, true);
    private final HashMap<String,CompletableFuture<Result>> loading = new HashMap<>();

    SongSearch(CatalogStore catalog) {
        this((query, page, rank) -> readPage(catalog, query, page, rank));
    }

    SongSearch(Source source) { this.source = source; }

    Result load(String query,int page,int rank,boolean artist) {
        Result raw=fetch(query,page,rank);
        if (!artist) return raw;
        List<Song> filtered=new ArrayList<>();
        for(Song song:raw.songs) if(singerMatches(song.singer,query)) filtered.add(song);
        return new Result(filtered,raw.rawCount,raw.online);
    }

    private Result fetch(String query, int page, int rank) {
        String key = rank + "/" + page + "/" + query;
        CompletableFuture<Result> future;
        boolean owner;
        synchronized (cache) {
            Result hit = cache.get(key);
            if (hit != null && System.nanoTime() - hit.created < TimeUnit.MINUTES.toNanos(1)) return hit;
            future = loading.get(key);
            owner = future == null;
            if (owner) {
                future = new CompletableFuture<>();
                loading.put(key, future);
            }
        }
        if (!owner) {
            try { return future.get(17, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (Exception ignored) {}
            return new Result(new ArrayList<>(), 0, false);
        }
        try {
            Result result = source.read(query, page, rank);
            if (result.online) {
                synchronized (cache) {
                    cache.put(key, result);
                    if (cache.size() > 32) cache.remove(cache.keySet().iterator().next());
                }
            }
            future.complete(result);
            return result;
        } catch (RuntimeException e) {
            future.completeExceptionally(e);
            throw e;
        } finally {
            synchronized (cache) { loading.remove(key); }
        }
    }

    private static Result readPage(CatalogStore catalog, String query, int page, int rank) {
        KugouSource.Page data;
        try {
            data = KugouSource.fetch(query, page, SIZE, rank);
        } catch (Exception failure) {
            List<Song> saved = new ArrayList<>();
            if (page == 1 && rank == 0) {
                try { saved = catalog.search(query, 0, SIZE); }
                catch (Exception e) { android.util.Log.w("Catalog", "Cannot read cached songs"); }
            }
            return new Result(saved, 0, false);
        }
        try { catalog.saveKugou(data.songs); }
        catch (Exception e) { android.util.Log.w("Catalog", "Cannot save song metadata"); }
        return new Result(data.songs, data.rawCount, true);
    }

    static boolean singerMatches(String value, String expected) {
        if (value == null || expected == null) return false;
        for (String part : value.split("[,，、/／&＆;；]+")) {
            if (part.trim().equalsIgnoreCase(expected.trim())) return true;
            if ("邓紫棋".equals(expected) && "G.E.M.邓紫棋".equalsIgnoreCase(part.trim())) return true;
        }
        return false;
    }
}
