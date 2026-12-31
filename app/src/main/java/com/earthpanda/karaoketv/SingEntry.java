package com.earthpanda.karaoketv;

/** Public entry points can select a page, never start playback or change the queue. */
enum SingEntry {
    SING("sing", "home"),
    SEARCH("search", "search"),
    ARTISTS("artists", 0),
    HOT("hot", 6666),
    CANTO("canto", 33165),
    FOLK("folk", 51341),
    WANG_FEI("wang-fei", "artist", "王菲"),
    ZHANG_XUEYOU("zhang-xueyou", "artist", "张学友"),
    ZHANG_HUIMEI("zhang-huimei", "artist", "张惠妹"),
    XUE_ZHIQIAN("xue-zhiqian", "artist", "薛之谦");

    static final String EXTRA = "com.gentv.tv.home.ACTION_ID";
    final String id, page, artist;
    final int tab;

    SingEntry(String id, String page) { this(id, page, null); }

    SingEntry(String id, String page, String artist) {
        this.id = id;
        this.page = page;
        this.artist = artist;
        this.tab = -1;
    }

    SingEntry(String id, int chart) {
        this.id = id;
        this.page = "recommend";
        this.artist = null;
        for (int i = 0; i < ChartTab.ALL.length; i++) {
            if (ChartTab.ALL[i].id == chart) {
                tab = i;
                return;
            }
        }
        throw new IllegalStateException("Missing chart " + chart);
    }

    static SingEntry find(String id) {
        for (SingEntry entry : values()) if (entry.id.equals(id)) return entry;
        return null;
    }
}
