package com.earthpanda.karaoketv;

import com.earthpanda.karaoketv.CatalogStore.Song;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class PhoneSearchTest {
    private static Song song(String id, String artist, boolean mv) {
        return new Song("kugou",id,"曲目"+id,artist,"",mv,"","",0);
    }

    private static List<Song> batch(int start, int count, boolean mv) {
        List<Song> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) rows.add(song("s"+(start+i),"甲",mv));
        return rows;
    }

    @Test public void emptyKeywordBrowsesAllAndOneCharacterFiltersBeforeSongLookup() {
        assertEquals(ArtistCatalog.NAMES.length, ArtistCatalog.browse("").size());
        List<Integer> matches = ArtistCatalog.browse("周");
        assertTrue(matches.size() > 1);
        for (int i : matches) assertTrue(ArtistCatalog.NAMES[i].contains("周"));
        assertFalse(ArtistCatalog.contains("周"));
        assertTrue(ArtistCatalog.contains("周杰伦"));
        assertEquals(ArtistCatalog.browse("周杰伦"), ArtistCatalog.browse("週傑倫"));
        assertEquals(ArtistCatalog.browse("周杰伦"), ArtistCatalog.browse("zjl"));
        assertTrue(ArtistCatalog.browse("无此歌手").isEmpty());
    }

    @Test public void phonesAndTvShareOneRequestButFilterAndPageIndependently() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), resume = new CountDownLatch(1);
        List<Song> rows = batch(1, 24, true);
        rows.add(song("other","甲乙",true));
        rows.add(song("pair","甲、乙",true));
        SongSearch search = new SongSearch((query,page,rank) -> {
            calls.incrementAndGet();
            entered.countDown();
            try { assertTrue(resume.await(4,TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            return new SongSearch.Result(rows,rows.size(),true);
        });
        PhoneSearch a = new PhoneSearch(search::load), b = new PhoneSearch(search::load);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<SongSearch.Result> tv = pool.submit(() -> search.load("甲",1,0,false));
            assertTrue(entered.await(4,TimeUnit.SECONDS));
            Future<PhoneSearch.Page> first = pool.submit(() -> a.load("甲",1,false,()->true));
            Future<PhoneSearch.Page> singer = pool.submit(() -> b.load("甲",1,true,()->true));
            resume.countDown();
            assertEquals(rows,tv.get().songs);
            assertEquals(rows.subList(0,20),first.get().rows);
            assertEquals(rows.subList(0,20),singer.get().rows);
            assertEquals(5,b.load("甲",2,true,()->true).rows.size());
            assertEquals(6,a.load("甲",2,false,()->true).rows.size());
            assertEquals(1,calls.get());
        } finally { resume.countDown(); pool.shutdownNow(); }
    }

    @Test public void recommendedSongsAndArtistKeepSeparateCursorsAndDeferNonMv() {
        List<Song> start = batch(0,29,true);
        Song unmarked = song("extra","甲",false);
        start.add(unmarked);
        PhoneSearch phone = new PhoneSearch((query,page,rank,artist) -> {
            assertEquals(artist ? 0 : ChartTab.ALL[0].id, rank);
            if (page==1) return new SongSearch.Result(start,30,true);
            return new SongSearch.Result(Arrays.asList(start.get(0),song("new","甲",true)),2,true);
        });
        PhoneSearch.Page first = phone.load("",1,false,()->true);
        assertTrue(first.more);
        phone.load("甲",1,true,()->true);
        PhoneSearch.Page last = phone.load("",2,false,()->true);
        assertEquals(20,last.offset);
        assertEquals(11,last.rows.size());
        assertSame(unmarked,last.rows.get(10));
        assertFalse(last.more);
        assertSame(first,phone.load("",1,false,()->true));
        assertEquals(20,phone.load("甲",2,true,()->true).offset);
    }

    @Test public void emptyBatchContinuesWithoutSkippingOrMisnumberingShortPages() {
        PhoneSearch phone = new PhoneSearch((query,page,rank,artist) -> {
            if (page<=3) return new SongSearch.Result(Collections.emptyList(),30,true);
            if (page<=6) return new SongSearch.Result(batch(page,1,true),30,true);
            return new SongSearch.Result(batch(7,2,true),2,true);
        });
        PhoneSearch.Page empty = phone.load("甲",1,true,()->true);
        assertTrue(empty.rows.isEmpty() && empty.more);
        assertEquals(3,phone.load("甲",1,true,()->true).rows.size());
        PhoneSearch.Page end = phone.load("甲",2,true,()->true);
        assertEquals(3,end.offset);
        assertEquals(2,end.rows.size());
        assertFalse(end.more);
    }

    @Test public void offlineSnapshotAndRetryDoNotPolluteLiveResults() {
        AtomicInteger count = new AtomicInteger();
        SongSearch search = new SongSearch((q,p,r) -> count.incrementAndGet()==1
                ? new SongSearch.Result(batch(0,26,false),0,false)
                : new SongSearch.Result(batch(30,8,true),8,true));
        PhoneSearch phone = new PhoneSearch(search::load);
        assertTrue(phone.load("甲",1,false,()->true).offline);
        assertTrue(phone.load("甲",2,false,()->true).offline);
        PhoneSearch.Page fresh = phone.load("甲",1,false,()->true);
        assertFalse(fresh.offline);
        assertEquals(8,fresh.rows.size());
        assertEquals(2,count.get());
    }

    @Test public void scrollingBeyondFourHundredRowsPreservesEarlyChoicesOnlyForThisGuestAndTab() {
        PhoneSearch.Loader loader = (q,p,r,a) -> new SongSearch.Result(batch(30*p,30,true),30,true);
        PhoneSearch phone = new PhoneSearch(loader);
        PhoneSearch.Page first = phone.load("甲",1,false,()->true);
        String token = first.tokens.get(0);
        for (int i=2;i<=23;i++) phone.load("甲",i,false,()->true);
        phone.load("乙",1,true,()->true);
        assertSame(first.rows.get(0),phone.choice(token));
        assertNull(new PhoneSearch(loader).choice(token));
        phone.load("丙",1,false,()->true);
        assertNull(phone.choice(token));
    }

    @Test public void failedOrCancelledLoadsCanRetryTheSameSourcePage() {
        AtomicInteger tries = new AtomicInteger();
        PhoneSearch phone = new PhoneSearch((q,p,r,a) -> {
            assertEquals(1,p);
            boolean ok = tries.incrementAndGet()>1;
            return new SongSearch.Result(ok?batch(0,1,true):Collections.emptyList(),1,ok);
        });
        assertThrows(IllegalStateException.class,()->phone.load("甲",1,false,()->true));
        assertThrows(CancellationException.class,()->phone.load("甲",1,false,()->tries.get()<2));
        assertEquals(1,phone.load("甲",1,false,()->true).rows.size());
        assertEquals(3,tries.get());
    }
}
