package com.earthpanda.karaoketv;

import java.util.Locale;

/**
 * 规范化媒体结果：同一套结构供歌曲详情、已点队列和播放器使用。
 *
 * <p>约定：
 * <ul>
 *   <li>{@code videoKind/videoRef} 描述“明确的媒体资源引用及类型”，不会把搜索结果的 MV 标识当成可播放结果。</li>
 *   <li>歌词与伴奏各自独立记录状态；视频可以播放不代表存在歌词或可用伴奏。</li>
 *   <li>{@code PENDING} 是待确认，{@code UNAVAILABLE} 是已确认不可用，{@code TEMPORARY_FAILURE} 是暂时失败（可重试）。</li>
 *   <li>本对象只在主线程读写；持久化由 {@link CatalogStore} 在后台线程完成。</li>
 * </ul>
 */
final class SongMedia {
    enum Status { PENDING, AVAILABLE, UNAVAILABLE, TEMPORARY_FAILURE }

    enum VideoKind { NONE, LOCAL_DOCUMENT, CONNECTED_LIBRARY, ONLINE_VIDEO }

    enum FailReason { NONE, NETWORK, PERMISSION, NOT_FOUND, FILE_STALE, UNSUPPORTED_FORMAT, MEDIA_PARSE_FAILED }

    enum LyricsKind { UNVERIFIED, BURNED_IN, SIDE_SYNC, NONE }

    enum VocalKind { UNKNOWN, SEPARATE_TRACKS, LEFT_RIGHT_CHANNEL, SEPARATE_FILE, PROCESSED }

    // ---- 歌曲身份（来源内稳定标识，不能单靠歌名识别） ----
    final String source, sourceSongId, title, singer;
    /** 版本标签（如“官方版”“现场版”），未知时为空串。 */
    String version = "";
    /** 歌曲时长（毫秒），未知为 0。 */
    long durationMs = 0;

    // ---- 视频 ----
    VideoKind videoKind = VideoKind.NONE;
    Status videoStatus = Status.PENDING;
    /** 本地/已连接文件库的 content URI，或在线媒体地址；不写入日志或交接材料。 */
    String videoRef = "";
    /** 面向用户的资源说明，如“官方版 MV · 720P · 04:03”。 */
    String videoLabel = "";
    String videoCandidateTitle = "";
    long videoDurationMs = 0;
    FailReason videoFailReason = FailReason.NONE;
    String videoFailDetail = "";
    /** 在线地址解析时间；地址可能过期，播放前据此判断是否需要重新解析。 */
    long videoResolvedAtMs = 0;
    /** Playback is verified only for the current app session, after the player reports PLAYING. */
    boolean videoPlaybackVerified = false;

    // ---- 歌词 ----
    LyricsKind lyricsKind = LyricsKind.UNVERIFIED;
    Status lyricsStatus = Status.PENDING;
    String lyricsNote = "";
    /** Persisted document reference; the contents remain in the user's selected file. */
    String lyricsRef = "";

    // ---- 原唱 / 伴奏 ----
    VocalKind vocalKind = VocalKind.UNKNOWN;
    Status vocalStatus = Status.PENDING;
    /** 播放器实际检测到的音轨条数，0 表示尚未检测。 */
    int audioTrackCount = 0;
    String vocalNote = "";

    long updatedAtMs = 0;

    SongMedia(String source, String sourceSongId, String title, String singer, String version, long durationMs) {
        this.source = source == null || source.isEmpty() ? "unknown" : source;
        this.sourceSongId = sourceSongId == null ? "" : sourceSongId;
        this.title = title == null ? "" : title;
        this.singer = singer == null || singer.isEmpty() ? "未知歌手" : singer;
        this.version = version == null ? "" : version;
        this.durationMs = Math.max(0, durationMs);
    }

    static SongMedia pending(CatalogStore.Song song) {
        return new SongMedia(song.source, song.sourceId, song.title, song.singer, "", song.durationMs);
    }

    String key() { return source + ":" + sourceSongId; }

    // ---- 状态写入 ----

    /** 将候选视频关联到歌曲，版本与实际播放状态仍须验证。 */
    void applyOnline(String url, String label, long videoDurationMs, String versionLabel, String candidateTitle) {
        this.videoKind = VideoKind.ONLINE_VIDEO;
        this.videoPlaybackVerified = false;
        this.videoRef = url;
        this.videoLabel = label;
        String candidate = candidateTitle == null ? "" : candidateTitle.replaceAll("[\\p{Cntrl}]", " ").trim();
        if (candidate.equalsIgnoreCase("null")) candidate = "";
        if (candidate.codePointCount(0, candidate.length()) > 160) candidate = candidate.substring(0, candidate.offsetByCodePoints(0, 160));
        this.videoCandidateTitle = candidate;
        this.videoDurationMs = Math.max(0, videoDurationMs);
        this.videoStatus = Status.AVAILABLE;
        this.videoFailReason = FailReason.NONE;
        this.videoFailDetail = "";
        this.videoResolvedAtMs = System.currentTimeMillis();
        this.version = versionLabel == null ? "" : versionLabel;
        // 歌词与伴奏保持原判断：视频解析成功不代表歌词存在或伴奏可用。
        this.updatedAtMs = this.videoResolvedAtMs;
    }

    /** 在线来源解析失败：区分暂时失败（网络/解析）与已确认不可用（来源无记录）。 */
    void applyOnlineFailure(FailReason reason, String detail) {
        this.videoKind = VideoKind.NONE;
        this.version = "";
        this.videoPlaybackVerified = false;
        this.videoRef = "";
        this.videoLabel = "";
        this.videoCandidateTitle = "";
        this.videoDurationMs = 0;
        this.videoResolvedAtMs = 0;
        this.videoFailReason = reason == null ? FailReason.MEDIA_PARSE_FAILED : reason;
        this.videoFailDetail = detail == null ? "" : detail;
        this.videoStatus = isTemporary(this.videoFailReason) ? Status.TEMPORARY_FAILURE : Status.UNAVAILABLE;
        this.updatedAtMs = System.currentTimeMillis();
    }

    /** 用户为歌曲选择了本地/已授权文件库视频；真实可用性在验证后才标记。 */
    void setLocalDocument(String uri) {
        this.videoKind = VideoKind.LOCAL_DOCUMENT;
        this.version = "";
        this.videoPlaybackVerified = false;
        this.videoRef = uri == null ? "" : uri;
        this.videoLabel = "本地视频文件";
        this.videoCandidateTitle = "";
        this.videoStatus = Status.PENDING;
        this.videoDurationMs = 0;
        this.videoResolvedAtMs = 0;
        this.videoFailReason = FailReason.NONE;
        this.videoFailDetail = "";
        this.updatedAtMs = System.currentTimeMillis();
    }

    void markLocalAvailable() {
        this.videoStatus = Status.AVAILABLE;
        this.videoFailReason = FailReason.NONE;
        this.videoFailDetail = "";
        this.updatedAtMs = System.currentTimeMillis();
    }

    void markLocalFailure(FailReason reason, String detail) {
        this.videoPlaybackVerified = false;
        this.videoFailReason = reason == null ? FailReason.MEDIA_PARSE_FAILED : reason;
        this.videoFailDetail = detail == null ? "" : detail;
        this.videoStatus = isTemporary(this.videoFailReason) ? Status.TEMPORARY_FAILURE : Status.UNAVAILABLE;
        this.updatedAtMs = System.currentTimeMillis();
    }

    private static boolean isTemporary(FailReason reason) {
        return reason == FailReason.NETWORK || reason == FailReason.PERMISSION || reason == FailReason.MEDIA_PARSE_FAILED;
    }

    void setAudioTracks(int count) {
        if (count <= 0) return;
        this.audioTrackCount = count;
        if (count >= 2) {
            this.vocalKind = VocalKind.SEPARATE_TRACKS;
            this.vocalStatus = Status.PENDING;
            this.vocalNote = "检测到 " + count + " 条音轨；哪条是原唱/伴奏、是否同步尚未确认";
        } else {
            this.vocalKind = VocalKind.UNKNOWN;
            this.vocalStatus = Status.PENDING;
            this.vocalNote = "检测到 1 条音轨；是否为左右声道伴奏尚未确认";
        }
        this.updatedAtMs = System.currentTimeMillis();
    }

    // ---- 面向页面的文案 ----

    private String videoLabelForDisplay() {
        String label=videoLabel.isEmpty() ? (videoKind == VideoKind.ONLINE_VIDEO ? "在线视频" : "本地视频") : videoLabel;
        if (videoKind == VideoKind.ONLINE_VIDEO && !label.contains("版本待确认")) label += " · 版本待确认";
        return label;
    }

    /** Source metadata is evidence for comparison, never proof of the singer or version. */
    String candidateEvidence() {
        if (videoKind != VideoKind.ONLINE_VIDEO || videoStatus != Status.AVAILABLE) return "";
        String candidate=videoCandidateTitle.trim();
        StringBuilder text=new StringBuilder();
        if (candidate.isEmpty()) text.append("来源未提供视频名称");
        else if (normalizedTitle(candidate).equals(normalizedTitle(title))) text.append("来源名称与歌名相同");
        else text.append("来源名称不同：").append(candidate);
        if (durationMs>0 && videoDurationMs>0) {
            long difference=Math.abs(durationMs-videoDurationMs)/1000;
            if (difference>=30) text.append(" · 来源标注时长相差 ").append(difference).append(" 秒");
        }
        return text.append(" · 歌手和版本待确认").toString();
    }

    private static String normalizedTitle(String value) {
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{P}\\p{S}]+", "");
    }

    String videoText() {
        switch (videoStatus) {
            case AVAILABLE:
                return (videoPlaybackVerified ? "已播放 · " : "已找到 · 待播放验证 · ")
                        + videoLabelForDisplay();
            case UNAVAILABLE:
                return "不可用 · " + (videoFailDetail.isEmpty() ? "没有可用的视频资源" : videoFailDetail);
            case TEMPORARY_FAILURE:
                return "暂时失败 · " + (videoFailDetail.isEmpty() ? "请稍后重试" : videoFailDetail);
            default:
                if (videoKind == VideoKind.LOCAL_DOCUMENT) return "待确认 · 等待验证已关联的本地视频";
                return "待确认 · 尚未查询或未关联视频";
        }
    }

    String lyricsText() {
        if (lyricsStatus == Status.TEMPORARY_FAILURE) return "暂时失败 · " + (lyricsNote.isEmpty() ? "可重试" : lyricsNote);
        if (lyricsStatus == Status.PENDING && !lyricsRef.isEmpty()) return "待确认 · 正在验证歌词文件";
        switch (lyricsKind) {
            case BURNED_IN:
                return lyricsStatus == Status.AVAILABLE ? "可用 · 画面内歌词（已确认）" : "待确认 · 画面内歌词未验证";
            case SIDE_SYNC:
                return lyricsStatus == Status.AVAILABLE ? "已加载 · 歌词与视频的同步待确认" : "待确认 · 歌词文件未验证";
            case NONE:
                return lyricsStatus == Status.UNAVAILABLE ? "确认没有可用歌词" : "待确认 · 歌词尚未验证";
            default:
                return "待确认 · 尚未验证是否有画面歌词或独立歌词";
        }
    }

    String vocalText() {
        if (!vocalNote.isEmpty()) return "待确认 · " + vocalNote;
        return "待确认 · 尚未检测音轨；视频可播放不代表有可用伴奏";
    }

    /** 按交接文档第 4 节的判定模型给出可唱状态；没有证据时不标记为可唱或不可唱。 */
    String singableText() {
        if (videoStatus == Status.TEMPORARY_FAILURE || lyricsStatus == Status.TEMPORARY_FAILURE || vocalStatus == Status.TEMPORARY_FAILURE) {
            return "可唱判断：暂时失败，重试后再判断";
        }
        boolean videoOk = videoStatus == Status.AVAILABLE && videoPlaybackVerified;
        boolean lyricsConfirmed = lyricsKind == LyricsKind.BURNED_IN;
        boolean lyricsOk = lyricsStatus == Status.AVAILABLE && lyricsConfirmed;
        boolean lyricsConfirmedNone = lyricsKind == LyricsKind.NONE && lyricsStatus == Status.UNAVAILABLE;
        boolean vocalOk = vocalStatus == Status.AVAILABLE && vocalKind != VocalKind.UNKNOWN;
        if (videoOk && lyricsOk && vocalOk) return "可唱候选：视频、歌词、伴奏均可用，仍需确认版本与同步";
        if (lyricsConfirmedNone) return "暂不可唱：没有可用歌词";
        if (lyricsKind == LyricsKind.SIDE_SYNC && lyricsStatus == Status.AVAILABLE)
            return "待确认：歌词已加载，需核对版本、同步和伴奏";
        if (lyricsOk && !vocalOk) return "伴奏待确认：歌词可用，但没有确认可用伴奏";
        if (videoStatus == Status.UNAVAILABLE) return "待确认：视频不可用，歌词未验证，不能确认可唱";
        if (videoStatus == Status.AVAILABLE && !videoPlaybackVerified) return "待确认：视频已找到，播放、歌词与伴奏尚未验证";
        if (videoStatus == Status.AVAILABLE) return "待确认：视频已播放，但歌词与伴奏未验证，不能标记可唱";
        return "待确认：视频、歌词与伴奏尚未验证，不能标记可唱或不可唱";
    }

    /** 播放页副标题里的来源说明。 */
    String headline() {
        if (videoKind == VideoKind.ONLINE_VIDEO && videoStatus == Status.AVAILABLE) {
            return "在线 · " + videoLabelForDisplay();
        }
        if (videoKind == VideoKind.LOCAL_DOCUMENT) return "本地视频";
        if (videoKind == VideoKind.CONNECTED_LIBRARY) return "已连接文件库视频";
        return "暂无视频资源";
    }

    /** 后台持久化用的快照，避免主线程后续修改与后台序列化竞争。 */
    SongMedia copy() {
        SongMedia c = new SongMedia(source, sourceSongId, title, singer, version, durationMs);
        c.videoKind = videoKind; c.videoStatus = videoStatus; c.videoRef = videoRef; c.videoLabel = videoLabel;
        c.videoCandidateTitle = videoCandidateTitle;
        c.videoDurationMs = videoDurationMs; c.videoFailReason = videoFailReason; c.videoFailDetail = videoFailDetail;
        c.videoResolvedAtMs = videoResolvedAtMs; c.lyricsKind = lyricsKind; c.lyricsStatus = lyricsStatus;
        c.videoPlaybackVerified = videoPlaybackVerified;
        c.lyricsNote = lyricsNote; c.lyricsRef = lyricsRef; c.vocalKind = vocalKind; c.vocalStatus = vocalStatus;
        c.audioTrackCount = audioTrackCount; c.vocalNote = vocalNote; c.updatedAtMs = updatedAtMs;
        return c;
    }

    static String formatDuration(long ms) {
        if (ms <= 0) return "--:--";
        long total = ms / 1000, minutes = total / 60, seconds = total % 60;
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
    }
}
