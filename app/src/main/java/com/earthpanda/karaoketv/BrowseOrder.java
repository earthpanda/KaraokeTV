package com.earthpanda.karaoketv;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** One query, including the results waiting for the last source page. */
final class BrowseOrder {
    private final Set<String> displayed = new HashSet<>();
    private final LinkedHashMap<String, CatalogStore.Song> deferred = new LinkedHashMap<>();

    void clear() {
        displayed.clear();
        deferred.clear();
    }

    void append(List<CatalogStore.Song> rows, List<CatalogStore.Song> page, boolean lastPage) {
        for (CatalogStore.Song song : page) {
            String key = song.key();
            if ("kugou".equals(song.source)) key = key.toLowerCase(Locale.ROOT);
            if (displayed.contains(key)) continue;
            if (song.hasVideoReference) {
                deferred.remove(key);
                displayed.add(key);
                rows.add(song);
            } else {
                deferred.putIfAbsent(key,song);
            }
        }
        if (lastPage) {
            rows.addAll(deferred.values());
            displayed.addAll(deferred.keySet());
            deferred.clear();
        }
    }
}
