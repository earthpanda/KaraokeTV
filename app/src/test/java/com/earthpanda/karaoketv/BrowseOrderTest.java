package com.earthpanda.karaoketv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class BrowseOrderTest {
    private CatalogStore.Song song(String id, boolean mv) {
        return new CatalogStore.Song("kugou",id,"同名歌曲","歌手","",mv,"","",0);
    }

    private final BrowseOrder order = new BrowseOrder();
    private final List<CatalogStore.Song> rows = new ArrayList<>();

    @Test public void sharedSearchUsesExactArtistsAndHandlesCollaborations() {
        assertEquals(true,SongSearch.singerMatches("甲、乙 / 丙","乙"));
        assertEquals(true,SongSearch.singerMatches("G.E.M.邓紫棋","邓紫棋"));
        assertEquals(false,SongSearch.singerMatches("甲乙","甲"));
        assertEquals(ArtistCatalog.search("周杰伦"),ArtistCatalog.search("zjl"));
    }

    @Test public void exhaustsMarkedSongsAcrossPagesBeforeAppendingTheRest() {
        CatalogStore.Song a=song("a",false), b=song("b",true), c=song("c",false), d=song("d",true);
        order.append(rows,Arrays.asList(a,b),false);
        assertEquals(Arrays.asList(b),rows);
        order.append(rows,Arrays.asList(c,d),true);
        assertEquals(Arrays.asList(b,d,a,c),rows);
    }

    @Test public void aLaterMvReferenceSupersedesAnUnmarkedDuplicate() {
        CatalogStore.Song a=song("ab",false), b=song("bc",true), marked=song("AB",true);
        order.append(rows,Arrays.asList(a,b),false);
        order.append(rows,Arrays.asList(marked,song("BC",false),b),true);
        assertEquals(Arrays.asList(b,marked),rows);
    }

    @Test public void emptyFinalPageReleasesPendingRowsExactlyOnce() {
        CatalogStore.Song a=song("a",false);
        order.append(rows,Arrays.asList(a),false);
        assertEquals(0,rows.size());
        order.append(rows,java.util.Collections.emptyList(),true);
        order.append(rows,Arrays.asList(a),true);
        assertEquals(Arrays.asList(a),rows);
    }

    @Test public void newQueryDropsPendingRowsAndResetsSeenIds() {
        CatalogStore.Song a=song("a",true);
        order.append(rows,Arrays.asList(a,song("b",false)),false);
        rows.clear();
        order.clear();
        order.append(rows,Arrays.asList(a),true);
        assertEquals(Arrays.asList(a),rows);
    }
}
