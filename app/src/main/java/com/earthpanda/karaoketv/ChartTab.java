package com.earthpanda.karaoketv;

/** 热门歌曲沿用飙升榜，歌手后展示精选榜单。 */
final class ChartTab {
    final int id;
    final String name;

    private ChartTab(int id, String name) {
        this.id = id;
        this.name = name;
    }

    static final ChartTab[] ALL = {
        new ChartTab(6666, "热门歌曲"),
        new ChartTab(0, "热门歌手"),
        new ChartTab(85432, "百万收藏榜"),
        new ChartTab(33163, "影视金曲榜"),
        new ChartTab(49223, "90后热歌榜"),
        new ChartTab(33165, "粤语金曲榜"),
        new ChartTab(49225, "80后热歌榜"),
        new ChartTab(51341, "民谣榜"),
    };
}
