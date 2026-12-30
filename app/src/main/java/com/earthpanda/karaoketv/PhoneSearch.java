package com.earthpanda.karaoketv;

import com.earthpanda.karaoketv.CatalogStore.Song;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Per-phone pagination. Only raw source pages are shared with the TV and other phones. */
final class PhoneSearch {
    static final int SIZE = 20;
    private static final int MAX_SOURCE_PAGES = 100;

    interface Loader {
        SongSearch.Result load(String query, int page, int rank, boolean artist);
    }

    static final class Page {
        final List<Song> rows = new ArrayList<>();
        final List<String> tokens = new ArrayList<>();
        int offset;
        boolean more, offline, limited;
    }

    private static final class Cursor {
        final String query;
        final BrowseOrder order = new BrowseOrder();
        final List<Song> ordered = new ArrayList<>();
        final List<Page> pages = new ArrayList<>();
        final ConcurrentHashMap<String, Song> choices = new ConcurrentHashMap<>();
        final long started = System.nanoTime();
        int next = 1, offset;
        boolean more = true, limited;
        volatile boolean offline;
        Cursor(String query) { this.query = query; }
    }

    private final Loader loader;
    private Cursor songs, artistSongs;

    PhoneSearch(Loader loader) { this.loader = loader; }

    // An early row remains selectable after a long scroll. Drop its tokens
    // together with that tab's cursor, without blocking on network I/O.
    synchronized Song choice(String token) {
        Song song = songs == null ? null : songs.choices.get(token);
        return song != null || artistSongs == null ? song : artistSongs.choices.get(token);
    }

    private synchronized Cursor cursor(String query, int page, boolean artist, BooleanSupplier active) {
        if (!active.getAsBoolean()) throw new CancellationException();
        Cursor c = artist ? artistSongs : songs;
        if (c == null || !query.equals(c.query) ||
                (page == 1 && (c.offline || System.nanoTime() - c.started > TimeUnit.MINUTES.toNanos(1)))) {
            if (page != 1) throw new IllegalArgumentException();
            c = new Cursor(query);
            if (artist) artistSongs = c;
            else songs = c;
        }
        return c;
    }

    Page load(String query, int number, boolean artist, BooleanSupplier active) {
        Cursor c = cursor(query, number, artist, active);
        synchronized (c) {
            if (number <= c.pages.size()) return c.pages.get(number - 1);
            if (number != c.pages.size() + 1) throw new IllegalArgumentException();
            int rank = query.isEmpty() ? ChartTab.ALL[0].id : 0;
            long began = System.nanoTime();
            for (int i = 0; i < 3 && c.more && c.ordered.size() - c.offset < SIZE; i++) {
                if (!active.getAsBoolean()) throw new CancellationException();
                if (System.nanoTime() - began > TimeUnit.MILLISECONDS.toNanos(2500)) break;
                SongSearch.Result result = loader.load(query, c.next, rank, artist);
                if (!active.getAsBoolean()) throw new CancellationException();
                if (!result.online) {
                    if (c.next == 1 && !result.songs.isEmpty()) c.offline = true;
                    else if (c.ordered.size() > c.offset) break;
                    else throw new IllegalStateException("Catalog unavailable");
                }
                c.more = result.online && result.rawCount >= SongSearch.SIZE;
                // Bound both visible and deferred tracks per guest on low-memory TVs.
                c.limited = c.more && c.next >= MAX_SOURCE_PAGES;
                if (c.limited) c.more = false;
                c.order.append(c.ordered, result.songs, !c.more);
                c.next++;
            }
            int end = Math.min(c.ordered.size(), c.offset + SIZE);
            Page page = new Page();
            page.offset = c.offset;
            page.rows.addAll(c.ordered.subList(c.offset, end));
            for (Song song : page.rows) {
                String token = UUID.randomUUID().toString();
                c.choices.put(token, song);
                page.tokens.add(token);
            }
            page.more = c.more || end < c.ordered.size();
            page.offline = c.offline;
            page.limited = c.limited && !page.more;
            c.offset = end;
            // Empty intermediate batches continue at the same display page.
            if (!page.rows.isEmpty() || !page.more) c.pages.add(page);
            return page;
        }
    }
}
