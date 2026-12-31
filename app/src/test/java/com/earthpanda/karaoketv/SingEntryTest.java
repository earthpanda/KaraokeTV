package com.earthpanda.karaoketv;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;
import static org.junit.Assert.*;

public class SingEntryTest {
    @Test public void snapshotOnlyLinksToKnownPages() throws Exception {
        String json = new String(Files.readAllBytes(Paths.get("src/main/res/raw/sing_layout.json")), StandardCharsets.UTF_8);
        Matcher ids = Pattern.compile("\"actionId\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        Set<String> seen = new HashSet<>();
        while (ids.find()) {
            SingEntry entry = SingEntry.find(ids.group(1));
            assertNotNull(entry);
            assertTrue(seen.add(entry.id));
            if (entry.artist != null) assertTrue(ArtistCatalog.contains(entry.artist));
        }
        assertEquals(10, seen.size());
        assertEquals(SingEntry.values().length, seen.size());
        assertEquals("粤语金曲榜", ChartTab.ALL[SingEntry.CANTO.tab].name);
        assertEquals("民谣榜", ChartTab.ALL[SingEntry.FOLK.tab].name);
        assertEquals("热门歌曲", ChartTab.ALL[SingEntry.HOT.tab].name);
        assertEquals("热门歌手", ChartTab.ALL[SingEntry.ARTISTS.tab].name);
        assertNull(SingEntry.find("play"));
        assertNull(SingEntry.find(null));
    }
}
