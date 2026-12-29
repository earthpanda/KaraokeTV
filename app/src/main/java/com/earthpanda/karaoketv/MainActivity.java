package com.earthpanda.karaoketv;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.ai.playback.PlaybackErrorCode;
import com.ai.playback.PlaybackFailure;
import com.ai.playback.PlaybackPhase;

import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A 1920 x 1080 pt Android TV interface backed by an online catalog and a per-song media result.
 *
 * 播放链路：选择歌曲/点歌 → 读取或解析该歌曲的 {@link SongMedia}（视频/歌词/伴奏状态与失败原因）
 * → 可用时交给 {@link LocalVideoPlayer}；不可用或暂时失败时在播放页显示原因与可执行操作。
 */
public final class MainActivity extends Activity {
    private static final int WHITE = Color.rgb(247, 243, 252);
    private static final int MUTED = Color.rgb(171, 163, 181);
    private static final int PURPLE = Color.rgb(215, 196, 255);
    private static final int FOCUS_ACCENT = 0xff9ecff2;
    private static final int BG = Color.rgb(17, 17, 25);
    private static final int OK = Color.rgb(166, 227, 181);
    private static final int WARN = Color.rgb(232, 201, 138);
    private static final int BAD = Color.rgb(224, 163, 163);
    /** 在线 MV 地址是带时效的临时地址；超过该时长在播放前重新解析。 */
    private static final long ONLINE_URL_TTL_MS = 20 * 60 * 1000L;

    private final ArrayList<CatalogStore.Song> queue = new ArrayList<>();
    private final HashSet<String> failedQueueKeys = new HashSet<>();
    private final ConcurrentHashMap<String, SongMedia> mediaCache = new ConcurrentHashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService queueIo = Executors.newSingleThreadExecutor();
    private final ExecutorService lyricIo = Executors.newSingleThreadExecutor();
    private CatalogStore catalog;
    private QueueStore queueStore;
    private boolean queueReady = false;
    private LocalVideoPlayer localPlayer;
    private List<CatalogStore.Song> items = new ArrayList<>();
    private FrameLayout root;
    private float scale = 1f;
    private int insetX, insetY;
    private String page = "home", previous = "home", query = "";
    private CatalogStore.Song current;
    private CatalogStore.Song pendingVideoSong, playingSong;
    private CatalogStore.Song pendingLyricsSong;
    private SongMedia playingMedia;
    private int offset = 0;
    private MicSession micSession;
    private android.app.Dialog micDialog, removeMicDialog;
    private TextView micEntry, micAction, micVerify;
    private MicPanel homeMics, expandedMics;
    private MicRoster.Seat[] micSeats = new MicRoster.Seat[MicRoster.CAPACITY];
    private MicRoster.Seat removingSeat;
    private String micState = "";
    private Bitmap micCode;
    private boolean pairingStopped;
    private volatile int queryGeneration = 0;
    /** 媒体解析/播放请求的作废计数：切歌、返回、选择另一首歌或新请求时递增，旧结果据此丢弃。 */
    private int mediaGeneration = 0;
    private int lyricGeneration = 0;
    private String lyricSongKey = "";
    private String lyricIssue = "";
    private LyricTimeline lyricTimeline;
    /** 正在后台查询在线 MV 的歌曲 key（用于详情页显示“正在查询”）。 */
    private String resolvingSongKey = null;
    /** 播放页状态行文案（来自解析结果、SDK 阶段回调和失败信息）。 */
    private String playbackStatus = "";
    private boolean loading = false, hasNext = false;
    private boolean keepContentDuringLoad = false;
    private String status = "正在准备曲库";
    private boolean drawer = false;
    private boolean activityStarted = false;
    private View desiredFocus;
    private EditText searchInput;
    private FrameLayout searchResults;
    private Runnable pendingSearch;
    private FrameLayout playerControls, queuePanel;
    private View queueShade, progressFill;
    private TextView progressText, playerTitleView, playerSubtitleView, playerStatusView;
    private TextView lyricView, detailLyricsView, detailSingableView;
    private long lastProgressSecond = Long.MIN_VALUE, lastDurationSecond = Long.MIN_VALUE;
    private boolean controlsVisible=true, controlsBeforeQueue=true;
    private final Handler uiHandler=new Handler(Looper.getMainLooper());
    private final Runnable hideControls=() -> {
        if(page.equals("player") && !drawer && localPlayer.isPlaying()) setPlayerControls(false);
    };
    private final Runnable progressTick=new Runnable() {
        @Override public void run() {
            if(!page.equals("player")) return;
            if(progressText!=null && progressFill!=null) {
                long duration=localPlayer.durationMs(), position=localPlayer.positionMs();
                if (position/1000 != lastProgressSecond || duration/1000 != lastDurationSecond) {
                    lastProgressSecond=position/1000; lastDurationSecond=duration/1000;
                    progressText.setText(formatTime(position)+"  /  "+formatTime(duration));
                    FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)progressFill.getLayoutParams();
                    lp.width=pt(duration>0?Math.max(1,(int)(1590*Math.min(1d,(double)position/duration))):1);
                    progressFill.setLayoutParams(lp);
                }
                updateLyricLine(position);
            }
            uiHandler.postDelayed(this,250);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.setFocusableInTouchMode(true);
        catalog = new CatalogStore(this);
        queueStore = new QueueStore(this);
        localPlayer = new LocalVideoPlayer(this, new LocalVideoPlayer.Events() {
            @Override public void onNotice(String message) { toast(message); }
            @Override public void onPhase(PlaybackPhase phase, PlaybackFailure failure) { handlePlayerPhase(phase, failure); }
            @Override public void onAudioTracks(int count, int selectedIndex) { handleAudioTracks(count, selectedIndex); }
        });
        setContentView(root);
        final SharedPreferences legacyPrefs = getPreferences(MODE_PRIVATE);
        io.execute(() -> { try { catalog.migrateLegacyVideos(legacyPrefs); } catch (Exception ignored) { } });
        restoreQueue();
        root.post(() -> {
            updateScale();
            refreshSongs("nav-home");
        });
    }

    /** 后台线程调用：把列表歌曲的媒体结果读入内存缓存（没有记录时即待确认状态）。 */
    private void cacheMediaFor(List<CatalogStore.Song> songs) {
        for (CatalogStore.Song song : songs) {
            if (mediaCache.containsKey(song.key())) continue;
            try { mediaCache.putIfAbsent(song.key(), catalog.loadMedia(song)); } catch (Exception ignored) { }
        }
    }
    private SongMedia mediaFor(CatalogStore.Song song) {
        if (song == null) return null;
        SongMedia media = mediaCache.get(song.key());
        if (media == null) {
            SongMedia pending = SongMedia.pending(song);
            SongMedia existing = mediaCache.putIfAbsent(song.key(), pending);
            media = existing == null ? pending : existing;
        }
        return media;
    }
    private void persistMedia(SongMedia media) {
        if (media == null) return;
        final SongMedia snapshot = media.copy();
        io.execute(() -> {
            try { catalog.saveMedia(snapshot); }
            catch (Exception error) { runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast("信息保存失败，重新打开后可能需要重新选择文件"); }); }
        });
    }

    private void restoreQueue() {
        queueIo.execute(() -> {
            try {
                List<CatalogStore.Song> restored = queueStore.load();
                cacheMediaFor(restored);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    queue.clear(); queue.addAll(restored); queueReady = true;
                    if (drawer) redrawQueue("q-first");
                    else {
                        View button = root.findViewWithTag("queue");
                        if (button instanceof TextView) ((TextView) button).setText("☷  已点  " + queue.size());
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> { if (!isFinishing()) toast("已点列表读取失败，请重新打开应用"); });
            }
        });
    }

    private void persistQueue() {
        final List<CatalogStore.Song> snapshot = new ArrayList<>(queue);
        queueIo.execute(() -> {
            try { queueStore.save(snapshot); }
            catch (Exception error) { runOnUiThread(() -> { if (!isFinishing()) toast("已点列表保存失败"); }); }
        });
    }

    private void refreshSongs(String wanted) {
        final int generation=++queryGeneration;
        final String searchQuery=page.equals("search")?query:"";
        final int searchOffset=offset;
        keepContentDuringLoad="retry".equals(wanted) && !items.isEmpty();
        loading=true; status="正在连接曲库…"; render(wanted);
        io.execute(() -> {
            try {
                List<CatalogStore.Song> result=KugouSource.fetch(searchQuery,searchOffset/6+1,6);
                catalog.saveKugou(result);
                cacheMediaFor(result);
                runOnUiThread(() -> {
                    if(isFinishing() || generation!=queryGeneration) return;
                    hasNext=result.size()==6;
                    items=new ArrayList<>(result);
                    loading=false;status=items.isEmpty()?"没有匹配的歌曲":"在线";
                    View focused=root.findFocus();
                    String tag=focused!=null && focused.getTag() instanceof String?(String)focused.getTag():wanted;
                    if(tag.equals("next") && !hasNext) tag=searchOffset>0?"prev":"key-A";
                    if(tag.equals("prev") && searchOffset==0) tag=hasNext?"next":"key-A";
                    render(tag);
                });
            } catch(Exception error) {
                List<CatalogStore.Song> cached;
                try { cached=catalog.search(searchQuery,searchOffset,6); }
                catch(Exception ignored) { cached=new ArrayList<>(); }
                cacheMediaFor(cached);
                final List<CatalogStore.Song> offline=cached;
                runOnUiThread(() -> {if(!isFinishing() && generation==queryGeneration){items=new ArrayList<>(offline);hasNext=false;loading=false;status=offline.isEmpty()?"曲库连接失败，请重试":"网络不可用 · 显示本地缓存";render(wanted);}});
            }
        });
    }

    private void updateScale() {
        int w = root.getWidth(), h = root.getHeight();
        scale = Math.min(w / 1920f, h / 1080f);
        insetX = Math.round((w - 1920 * scale) / 2f);
        insetY = Math.round((h - 1080 * scale) / 2f);
    }
    private int pt(float value) { return Math.round(value * scale); }
    private GradientDrawable shape(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(pt(radius)); return d;
    }
    private GradientDrawable outlined(int color, float radius, boolean focus) {
        GradientDrawable d = shape(color, radius);
        if (focus) d.setStroke(pt(3), PURPLE);
        return d;
    }
    private void add(FrameLayout parent, View v, int x, int y, int width, int height) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(pt(width), pt(height));
        lp.leftMargin = pt(x) + (parent == root ? insetX : 0);
        lp.topMargin = pt(y) + (parent == root ? insetY : 0);
        parent.addView(v, lp);
    }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value); t.setTextSize(TypedValue.COMPLEX_UNIT_PX, pt(size));
        t.setTextColor(color); t.setGravity(Gravity.CENTER_VERTICAL);
        t.setIncludeFontPadding(false); t.setSingleLine(true);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }
    private TextView label(FrameLayout parent, String value, int size, int color, boolean bold,
                           int x, int y, int w, int h) {
        TextView t = text(value, size, color, bold);
        add(parent, t, x, y, w, h);
        return t;
    }
    private View box(FrameLayout parent, int color, int radius, int x, int y, int w, int h) {
        View v = new View(this); v.setBackground(shape(color, radius)); add(parent, v, x, y, w, h); return v;
    }
    private TextView button(FrameLayout parent, String title, String id, int x, int y, int w, int h,
                            int color, int size, Runnable action, String wanted) {
        TextView b = text(title, size, WHITE, false);
        b.setPadding(pt(18), 0, pt(12), 0); b.setFocusable(true); b.setFocusableInTouchMode(true); b.setClickable(true); b.setTag(id);
        b.setOnTouchListener((v,event) -> {
            if(event.getActionMasked()==MotionEvent.ACTION_DOWN) v.requestFocusFromTouch();
            return false;
        });
        b.setBackground(outlined(color, 13, false));
        b.setOnFocusChangeListener((v, focus) -> b.setBackground(outlined(focus ? 0xff393247 : color, 13, focus)));
        b.setOnClickListener(v -> action.run());
        add(parent, b, x, y, w, h);
        if (id.equals(wanted)) desiredFocus = b;
        return b;
    }
    private void render(String wanted) {
        micEntry = null;
        homeMics = null;
        root.removeAllViews(); desiredFocus = null; searchInput=null;searchResults=null;
        playerControls=null; playerTitleView=null; playerSubtitleView=null; playerStatusView=null; progressText=null; progressFill=null;
        lyricView=null; detailLyricsView=null; detailSingableView=null;
        if ("player".equals(page)) player(wanted); else {
            sidebar(wanted); top(wanted);
            switch (page) {
                case "home": home(wanted); break;
                case "search": search(wanted); break;
                case "detail": detail(wanted); break;
                case "my": my(wanted); break;
                case "settings": settings(wanted); break;
                default: listing(wanted); break;
            }
        }
        if (drawer) drawQueue(wanted);
        if (desiredFocus != null) desiredFocus.requestFocus();
        else if (drawer) root.findFocus();
    }
    private void navigate(String target) {
        queryGeneration++;
        mediaGeneration++;
        resolvingSongKey = null;
        if(page.equals("search") && !target.equals("search")) hideKeyboard();
        if(page.equals("player") && !target.equals("player")) localPlayer.pause();
        page = target; drawer = false; offset=0;
        String focus=target.equals("singers") || target.equals("category") ? "nav-home" : "nav-" + target;
        if(target.equals("home") || target.equals("search") || target.equals("rank")) refreshSongs(focus); else render(focus);
    }
    private void sidebar(String wanted) {
        box(root, 0xff101016, 0, 0, 0, 246, 1080);
        label(root, "♪  唱 点", 35, WHITE, true, 39, 44, 180, 60);
        String[][] nav = {{"home", "⌂  点歌台"}, {"search", "⌕  搜索"}, {"rank", "▥  排行榜"}, {"my", "♡  我的"}, {"settings", "⚙  设置"}};
        for (int i=0; i<nav.length; i++) {
            final String target = nav[i][0];
            button(root, nav[i][1], "nav-" + target, 24, 170+i*82, 198, 65,
                    page.equals(target) ? 0xff292630 : 0xff101016, 23, () -> navigate(target), wanted);
        }
    }
    private void top(String wanted) {
        label(root, "MUSIC FOR EVERY MOMENT", 16, 0xffae9ac3, false, 310, 55, 550, 38);
        button(root, "☷  已点  " + queue.size(), "queue", 1510, 48, 170, 54, 0xff28232f, 19, () -> { drawer = true; render("q-first"); }, wanted);
        button(root, "▶  演唱画面", "player", 1695, 48, 165, 54, 0xff28232f, 19, this::openPlayer, wanted);
    }
    private void heading(String title, String sub) {
        label(root, title, 38, WHITE, true, 310, 122, 1000, 57);
        label(root, sub, 20, MUTED, false, 310, 185, 1350, 35);
    }
    private void home(String wanted) {
        heading("今晚，想唱什么？", "选一首喜欢的歌，开始你的演唱");
        ImageView art = new ImageView(this); art.setImageResource(com.earthpanda.karaoketv.R.drawable.stage);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP); add(root, art, 310, 245, 626, 238);
        View tint = new View(this); tint.setBackgroundColor(0xb82a2335); add(root, tint, 310, 245, 626, 238);
        label(root, "YOUR STAGE · TONIGHT", 16, PURPLE, false, 350, 266, 600, 32);
        label(root, "把喜欢的歌，唱出来", 36, WHITE, true, 350, 305, 800, 54);
        label(root, "搜歌曲、选歌手，和家人朋友一起唱", 20, 0xffd1c6da, false, 350, 364, 900, 35);
        button(root, "⌕  搜索歌曲", "home-search", 350, 412, 178, 52, 0xff78619a, 20, () -> navigate("search"), wanted);
        homeMics = new MicPanel(this,scale,false,()->{
            if (micCode != null) showMic();
            else if (!micState.startsWith("正在准备")) startMic();
        },this::confirmRemovePhone);
        add(root,homeMics,960,214,900,300);
        if (activityStarted && micSession == null && !pairingStopped) startMic();
        else updateMic();
        if ("home-mic".equals(wanted)) desiredFocus = homeMics.qrTarget;
        if (wanted != null && wanted.startsWith("mic-seat-")) {
            View seat = homeMics.findViewWithTag(wanted);
            desiredFocus = seat != null && seat.isFocusable() ? seat : homeMics.qrTarget;
        }
        label(root, "点歌方式", 25, WHITE, true, 310, 513, 400, 42);
        String[] titles = {"⌕  拼音点歌", "♙  歌手点歌", "▦  分类点歌", "▥  歌曲榜单"};
        String[] sub = {"歌名、拼音快捷查找", "按歌手寻找歌曲", "按语种浏览歌曲", "发现大家喜欢的歌"};
        String[] target = {"search", "singers", "category", "rank"};
        int[] colors = {0xff302b39, 0xff302d39, 0xff29303c, 0xff382d34};
        for (int i=0; i<4; i++) {
            int x=310+i*395; final String next=target[i];
            button(root, titles[i], "tile-"+i, x, 563, 380, 116, colors[i], 25, () -> navigate(next), wanted).setGravity(Gravity.TOP|Gravity.LEFT);
            label(root, sub[i], 16, MUTED, false, x+57, 631, 300, 32);
        }
        label(root, status.startsWith("网络不可用")?"已缓存歌曲":"热门歌曲", 25, WHITE, true, 310, 713, 400, 42);
        boolean cached=status.startsWith("网络不可用");
        label(root, cached?"离线缓存":status, 16, MUTED, false, 800, 713, cached?180:330, 42);
        if(cached && !loading) button(root,"重试","retry",985,710,145,50,0xff51465e,18,()->refreshSongs("retry"),wanted);
        label(root, "发现好歌", 25, WHITE, true, 1175, 713, 400, 42);
        for (int i=0; i<Math.min(4,items.size()); i++) songButton(items.get(i), i, 310, 765+i*66, 820, 59, wanted);
        if(items.isEmpty()) {
            label(root, status, 20, MUTED, false, 330, 770, 780, 60);
            if(!loading) button(root,"重试获取曲库","retry",330,845,290,58,0xff51465e,20,()->refreshSongs("retry"),wanted);
        }
        button(root,"♫   查看歌曲榜单   ›","recommend-0",1175,765,675,256,
                0xff383040,24,()->navigate("rank"),wanted);
    }
    private void songButton(CatalogStore.Song song, int i, int x, int y, int w, int h, String wanted) {
        songButton(root,song,i,x,y,w,h,wanted);
    }
    private void songButton(FrameLayout parent, CatalogStore.Song song, int i, int x, int y, int w, int h, String wanted) {
        button(parent, String.format(Locale.ROOT, "%02d    %s    ·    %s", offset+i+1, song.title, song.singer),
                "song-"+i, x, y, w, h, 0xff202029, 20,
                () -> openDetail(song), wanted);
    }
    private void hideKeyboard() {
        InputMethodManager manager=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        if(manager!=null)manager.hideSoftInputFromWindow(root.getWindowToken(),0);
    }
    private void search(String wanted) {
        heading("搜索歌曲", "输入歌名、歌手或拼音，在这里直接选择歌曲");
        box(root, 0xff22212a, 18, 310, 245, 460, 710);
        searchInput=new EditText(this);
        searchInput.setSingleLine(true);searchInput.setTextSize(TypedValue.COMPLEX_UNIT_PX,pt(23));
        searchInput.setTextColor(WHITE);searchInput.setHintTextColor(MUTED);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setOnEditorActionListener((v,action,event)->{if(pendingSearch!=null)uiHandler.removeCallbacks(pendingSearch);hideKeyboard();requestSearch("");return true;});
        searchInput.setBackground(shape(0xff302e39,9));searchInput.setPadding(pt(12),0,pt(12),0);
        searchInput.setHint("搜索歌曲 / 歌手 / 拼音");searchInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        searchInput.setText(query);searchInput.setSelection(searchInput.length());
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence s,int start,int before,int count) {
                query=s.toString();offset=0;hasNext=false;queryGeneration++;
                loading=true;keepContentDuringLoad=false;status="正在搜索…";
                if(searchResults!=null) drawSearchResults("");
                if(pendingSearch!=null)uiHandler.removeCallbacks(pendingSearch);
                pendingSearch=()->requestSearch("");uiHandler.postDelayed(pendingSearch,300);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        add(root,searchInput,335,265,415,60);
        for (int i=0; i<26; i++) {
            final String key=String.valueOf((char)('A'+i)); int x=335+(i%6)*65, y=350+(i/6)*68;
            button(root, key, "key-"+key, x, y, 57, 55, 0xff37343f, 23,
                    () -> setSearchText(query+key), wanted).setGravity(Gravity.CENTER);
        }
        button(root, "删除", "key-back", 335, 695, 125, 55, 0xff37343f, 20,
                () -> { if(!query.isEmpty())setSearchText(query.substring(0,query.offsetByCodePoints(query.length(),-1))); }, wanted);
        button(root, "清空", "key-clear", 470, 695, 125, 55, 0xff37343f, 20,
                () -> setSearchText(""), wanted);
        searchResults=new FrameLayout(this);searchResults.setBackground(shape(0xff22212a,18));
        add(root,searchResults,795,245,1065,710);drawSearchResults(wanted);
    }
    private void setSearchText(String value) {
        if(searchInput==null)return;
        searchInput.setText(value);searchInput.setSelection(searchInput.length());
    }
    private void drawSearchResults(String wanted) {
        if(searchResults==null)return;
        searchResults.removeAllViews();
        label(searchResults, "搜索结果", 24, WHITE, true, 25, 20, 400, 55);
        if (items.isEmpty() || (loading && !keepContentDuringLoad)) {
            label(searchResults, status, 20, MUTED, false, 30, 105, 900, 60);
            if(!loading && status.contains("失败")) button(searchResults,"重试","retry",30,185,150,55,0xff51465e,20,()->requestSearch("retry"),wanted);
        }
        else {
            boolean cached=status.startsWith("网络不可用");
            label(searchResults, cached?"离线缓存":status, 16, MUTED, false, 645, 25, cached?200:380, 45);
            if(cached && !loading) button(searchResults,"重试","retry",855,20,175,55,0xff51465e,18,()->requestSearch("retry"),wanted);
        }
        if(!loading || keepContentDuringLoad) for(int j=0;j<items.size();j++) songButton(searchResults,items.get(j), j, 25, 90+j*76, 1010, 66, wanted);
        if(offset>0) button(searchResults,"‹ 上一页","prev",25,600,145,60,0xff37343f,19,()->{if(!loading){offset=Math.max(0,offset-6);requestSearch("prev");}},wanted);
        if(hasNext) button(searchResults,"下一页 ›","next",185,600,145,60,0xff37343f,19,()->{if(!loading){offset+=6;requestSearch("next");}},wanted);
    }
    private void requestSearch(String wanted) {
        if(!page.equals("search") || searchResults==null)return;
        final int generation=++queryGeneration;final String searchQuery=query;final int searchOffset=offset;
        keepContentDuringLoad="retry".equals(wanted) && !items.isEmpty();
        loading=true;status="正在连接曲库…";drawSearchResults("");
        io.execute(()->{
            List<CatalogStore.Song> result;boolean online=true;
            try {result=KugouSource.fetch(searchQuery,searchOffset/6+1,6);catalog.saveKugou(result);}
            catch(Exception error) {online=false;try{result=catalog.search(searchQuery,searchOffset,6);}catch(Exception ignored){result=new ArrayList<>();}}
            cacheMediaFor(result);
            final List<CatalogStore.Song> loaded=result;final boolean live=online;
            runOnUiThread(()->{
                if(isFinishing() || generation!=queryGeneration || !page.equals("search") || searchResults==null)return;
                items=new ArrayList<>(loaded);hasNext=live && loaded.size()==6;loading=false;
                status=live?(items.isEmpty()?"没有匹配的歌曲":"在线"):(items.isEmpty()?"曲库连接失败，请重试":"网络不可用 · 显示本地缓存");
                String focus=wanted;
                if(focus.equals("next") && !hasNext)focus=offset>0?"prev":"";
                if(focus.equals("prev") && offset==0)focus=hasNext?"next":"";
                desiredFocus=null;drawSearchResults(focus);
                if(!focus.isEmpty() && desiredFocus!=null)desiredFocus.requestFocus();
            });
        });
    }
    private void listing(String wanted) {
        String title=page.equals("rank")?"排行榜":page.equals("singers")?"歌手点歌":"分类点歌";
        heading(title, page.equals("rank")?(status.startsWith("网络不可用")?"网络不可用，显示已缓存歌曲":"发现大家喜欢的歌曲"):"浏览歌曲");
        box(root, 0xff22212a, 18, 310, 245, 1550, 710);
        if(page.equals("rank")) {
            label(root, status, 20, MUTED, false, 340, 265, 1100, 55);
            if(!loading || keepContentDuringLoad) for(int i=0;i<items.size();i++) songButton(items.get(i),i,340,330+i*80,1485,68,wanted);
            if(!loading && (status.contains("失败") || status.startsWith("网络不可用")))
                button(root,"重试","retry",1570,265,220,55,0xff51465e,19,()->refreshSongs("retry"),wanted);
            if(offset>0) button(root,"‹ 上一页","prev",340,850,160,55,0xff37343f,19,()->{if(!loading){offset=Math.max(0,offset-6);refreshSongs("prev");}},wanted);
            if(hasNext) button(root,"下一页 ›","next",520,850,160,55,0xff37343f,19,()->{if(!loading){offset+=6;refreshSongs("next");}},wanted);
        } else label(root, "暂无可显示的内容", 25, MUTED, false, 340, 265, 1100, 55);
    }

    // ---- 歌曲详情：展示同一份规范化媒体结果 ----

    private void openDetail(CatalogStore.Song song) {
        if (page.equals("search")) hideKeyboard();
        queryGeneration++;
        mediaGeneration++;                 // 丢弃上一首歌尚未完成的解析结果
        resolvingSongKey = null;
        current = song; previous = page; page = "detail";
        render("add");
        SongMedia media = mediaFor(song);
        if (!media.lyricsRef.isEmpty()) loadLyrics(song);
        if (media.videoKind == SongMedia.VideoKind.LOCAL_DOCUMENT && media.videoStatus != SongMedia.Status.AVAILABLE) {
            verifyLocalDocument(song, media, mediaGeneration, false);
        } else if (media.videoStatus == SongMedia.Status.PENDING) {
            resolveOnline(song, false);    // 进入详情自动查询一次，结果显示在详情页
        }
    }
    private static int statusColor(SongMedia.Status status, boolean busy) {
        if (busy) return MUTED;
        if (status == null) return MUTED;
        switch (status) {
            case AVAILABLE: return OK;
            case TEMPORARY_FAILURE: return WARN;
            case UNAVAILABLE: return BAD;
            default: return MUTED;
        }
    }
    private void detail(String wanted) {
        if(current==null){navigate("home");return;}
        final CatalogStore.Song song = current;
        final SongMedia media = mediaFor(song);
        final boolean resolving = song.key().equals(resolvingSongKey);
        heading("歌曲详情", "查看歌曲信息");
        ImageView image = new ImageView(this); image.setImageResource(R.drawable.stage); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        add(root, image, 310, 260, 680, 430);
        label(root, song.title, 42, WHITE, true, 1040, 256, 760, 62);
        StringBuilder meta = new StringBuilder(song.singer);
        if (media.videoKind == SongMedia.VideoKind.ONLINE_VIDEO && !media.version.isEmpty()) meta.append("  ·  来源标记：").append(media.version);
        if (media.durationMs > 0) meta.append("  ·  ").append(SongMedia.formatDuration(media.durationMs));
        label(root, meta.toString(), 22, MUTED, false, 1040, 320, 760, 38);
        int videoColor = media.videoStatus == SongMedia.Status.AVAILABLE && !media.videoPlaybackVerified
                ? MUTED : statusColor(media.videoStatus, resolving);
        label(root, "视频：" + (resolving ? "正在查询在线 MV…" : media.videoText()), 19, videoColor, false, 1040, 370, 810, 34);
        detailLyricsView=label(root, "歌词：" + media.lyricsText(), 19, statusColor(media.lyricsStatus, false), false, 1040, 404, 810, 34);
        label(root, "伴奏：" + media.vocalText(), 19, statusColor(media.vocalStatus, false), false, 1040, 438, 810, 34);
        detailSingableView=label(root, media.singableText(), 19, 0xffe7d8ff, false, 1040, 476, 810, 34);
        button(root, "＋ 点这首歌", "add", 1040, 534, 220, 62, 0xff78619a, 22, () -> {
            if (!queueReady) { toast("已点列表正在恢复，请稍后再试"); return; }
            boolean exists=false; for(CatalogStore.Song s:queue) if(s.key().equals(song.key())) exists=true;
            if (!exists) { queue.add(song); persistQueue(); }
            render("add"); toast(exists ? "已在已点列表中" : "已加入已点");
        }, wanted);
        button(root, "▶  演唱这首歌", "detail-player", 1275, 534, 260, 62, 0xff37323d, 22,
                this::playOrShowCurrent, wanted);
        final boolean linked = media.videoKind == SongMedia.VideoKind.LOCAL_DOCUMENT && !media.videoRef.isEmpty();
        String localLabel = linked
                ? (media.videoStatus == SongMedia.Status.AVAILABLE ? "播放已关联的本地 MV" : "重新选择本地 MV")
                : "选择本地 MV";
        button(root, localLabel, "local-mv", 1040, 614, 340, 62, 0xff37323d, 20, () -> playSongVideo(song), wanted);
        if (linked) button(root, "解除关联", "unlink", 1395, 614, 180, 62, 0xff37323d, 20, () -> unlinkLocal(song), wanted);
        if (media.videoStatus == SongMedia.Status.TEMPORARY_FAILURE && !resolving) {
            button(root, "↻ 重试查询", "retry-resolve", 1590, 614, 200, 62, 0xff51465e, 20, () -> {
                if (song.key().equals(resolvingSongKey)) return;
                resolveOnline(song, false);
            }, wanted);
        }
        button(root, media.lyricsRef.isEmpty()?"选择同步歌词":"重新选择歌词", "choose-lyrics", 1040, 694, 260, 62,
                0xff37323d, 20, () -> pickLyrics(song), wanted);
        if (!media.lyricsRef.isEmpty()) button(root,"解除歌词关联","unlink-lyrics",1315,694,240,62,
                0xff37323d,20,()->unlinkLyrics(song),wanted);
        String candidateEvidence=media.candidateEvidence();
        if (!candidateEvidence.isEmpty()) {
            TextView evidence=label(root,candidateEvidence,18,MUTED,false,1040,775,810,75);
            evidence.setSingleLine(false); evidence.setMaxLines(2); evidence.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
    }
    private void my(String wanted) {
        heading("我的", "收藏与演唱记录");
        button(root, "♡  我的收藏", "mine-fav", 310, 250, 360, 115, 0xff302b39, 24, () -> toast("暂无收藏"), wanted);
        button(root, "◷  最近唱过", "mine-history", 685, 250, 360, 115, 0xff302d39, 24, () -> toast("暂无演唱记录"), wanted);
        button(root, "☷  已点歌曲  " + queue.size(), "mine-queue", 1060, 250, 360, 115, 0xff29303c, 24,
                () -> {drawer=true;render("q-first");}, wanted);
        label(root, "这里会显示你的收藏和演唱记录", 22, MUTED, false, 310, 410, 900, 60);
    }
    private void settings(String wanted) {
        heading("设置", "声音、播放和曲库");
        String[] rows={"手机麦克风        扫码连接", "播放设置        原唱 / 伴唱", "关于"};
        for(int i=0;i<rows.length;i++) button(root, rows[i], "setting-"+i, 310, 245+i*105, 1550, 88,
                0xff25242e, 22, i==0?this::showMic:() -> toast("暂不可用"), wanted);
    }

    private String micLabel() {
        for (MicRoster.Seat seat : micSeats) if (seat != null && seat.occupied()) return micState;
        return "手机麦克风";
    }

    private void showMic() {
        if (micDialog != null) return;
        uiHandler.removeCallbacks(hideControls);
        android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar);
        micDialog = dialog;
        FrameLayout card = new FrameLayout(this);
        card.setBackground(shape(0xff1a2026,24));
        expandedMics = new MicPanel(this,scale,true,()->{
            if (micCode == null && !micState.startsWith("正在准备")) startMic();
            else if (micCode != null) dialog.dismiss();
        }, this::confirmRemovePhone);
        add(card,expandedMics,0,0,1220,640);
        micVerify=button(card,"核对证书","mic-verify",33,656,195,64,0xff304457,22,()->{
            if (micSession == null || expandedMics == null) return;
            boolean showing = expandedMics.toggleDetails(micSession.connectionInfo());
            micVerify.setText(showing ? "返回连接帮助" : "核对证书");
        },null);
        micVerify.setGravity(Gravity.CENTER);
        TextView done=button(card,"返回唱歌","mic-back",775,656,195,64,0xff405c68,22,dialog::dismiss,null);
        done.setGravity(Gravity.CENTER);
        micAction=button(card,"结束连接","mic-stop",990,656,195,64,0xff313743,22,()->{
            if (micCode == null) startMic();
            else { pairingStopped = true; stopMic(); dialog.dismiss(); }
        },null);
        micAction.setGravity(Gravity.CENTER);
        dialog.setContentView(card);
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        dialog.setOnDismissListener(ignored -> {
            micDialog=null;
            expandedMics=null;
            micVerify=null;
            micAction=null;
            scheduleControlsHide();
        });
        dialog.show();
        dialog.getWindow().setLayout(pt(1220),pt(752));
        done.requestFocus();
        if (micSession == null) startMic(); else updateMic();
    }

    private void confirmRemovePhone(MicRoster.Seat seat) {
        if (removeMicDialog != null || micSession == null || !seat.occupied()) return;
        MicSession session = micSession;
        android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar);
        removeMicDialog = dialog;
        removingSeat = seat;
        FrameLayout card = new FrameLayout(this);
        card.setBackground(shape(0xff202730,24));
        label(card,"移除 " + seat.number + " 号麦？",32,WHITE,true,40,29,580,54);
        label(card,seat.name,23,FOCUS_ACCENT,true,40,92,580,42).setEllipsize(android.text.TextUtils.TruncateAt.END);
        label(card,"这部手机将停止传声，重新扫码后可再次加入。",21,MUTED,false,40,140,590,42);
        TextView cancel=button(card,"取消","mic-cancel",40,215,280,65,0xff35414c,22,dialog::dismiss,null);
        cancel.setGravity(Gravity.CENTER);
        button(card,"移除","mic-remove",340,215,280,65,0xff87444a,22,()->{
            if (session == micSession) session.removePhone(seat.client);
            dialog.dismiss();
        },null).setGravity(Gravity.CENTER);
        dialog.setContentView(card);
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        dialog.setOnDismissListener(ignored -> { removingSeat = null; removeMicDialog = null; });
        dialog.show();
        dialog.getWindow().setLayout(pt(660),pt(320));
        cancel.requestFocus();
    }

    private void startMic() {
        stopMic();
        pairingStopped=false;
        micState="正在准备二维码…";
        updateMic();
        micSession=new MicSession(this,(session,code,state,seats,mvVolume)->{
            if (session != micSession) return;
            localPlayer.setMvVolume(mvVolume);
            micState=state;
            micCode=code;
            micSeats=seats;
            updateMic();
        });
        micSession.start();
    }

    private void updateMic() {
        if (removeMicDialog != null && removingSeat != null) {
            MicRoster.Seat now = micSeats[removingSeat.number-1];
            if (now == null || !now.occupied() || !now.client.equals(removingSeat.client)) removeMicDialog.dismiss();
        }
        if (homeMics != null) homeMics.bind(micCode,micState,micSeats);
        if (micEntry != null) micEntry.setText(micLabel());
        if (expandedMics != null) {
            expandedMics.bind(micCode,micState,micSeats);
            if (micCode == null) {
                expandedMics.toggleDetails(null);
                micVerify.setText("核对证书");
            }
            micVerify.setVisibility(micCode != null ? View.VISIBLE : View.GONE);
            micAction.setText(micCode==null?"重试":"结束连接");
            micAction.setEnabled(!micState.startsWith("正在准备"));
        }
    }

    private void stopMic() {
        if (micSession!=null) micSession.close();
        localPlayer.setMvVolume(100);
        micSession=null;
        micSeats=new MicRoster.Seat[MicRoster.CAPACITY];
        micCode=null;
        micState="";
        updateMic();
    }

    // ---- 播放：解析媒体结果 → 交给播放器 ----

    private void openPlayer() {
        queryGeneration++;page="player";drawer=false;controlsVisible=true;render("pause");
        if (playingSong != null && !playingSong.key().equals(lyricSongKey)) loadLyrics(playingSong);
    }
    private void playOrShowCurrent() {
        if (current == null) { openPlayer(); return; }
        if (current == playingSong && localPlayer.hasSource()) { openPlayer(); return; }
        playSong(current);
    }
    private static boolean isFresh(SongMedia media) {
        return media.videoResolvedAtMs > 0 && System.currentTimeMillis() - media.videoResolvedAtMs < ONLINE_URL_TTL_MS;
    }
    private static String playFailureStatus(SongMedia media) {
        if (media.videoStatus == SongMedia.Status.UNAVAILABLE) {
            return "无法播放：" + (media.videoFailDetail.isEmpty() ? "没有可用的视频资源" : media.videoFailDetail) + "；可选择本地 MV 查看原因或重试";
        }
        return "暂时失败：" + (media.videoFailDetail.isEmpty() ? "请重试" : media.videoFailDetail) + "；点“重唱”重试或选择本地 MV";
    }
    private void enterPlayer(CatalogStore.Song song, String statusText) {
        playingSong = song;
        playingMedia = mediaFor(song);
        playbackStatus = statusText;
        page = "player"; drawer = false; controlsVisible = true;
        render("pause");
    }

    /**
     * 一次播放请求：传入当前歌曲，读取/刷新对应的媒体结果并交给播放器。
     * 任何切歌、返回或新请求都会递增 mediaGeneration，使旧歌曲尚未完成的解析结果被丢弃。
     */
    private void playSong(final CatalogStore.Song song) {
        playSong(song, false, false);
    }
    private void playSong(final CatalogStore.Song song, final boolean retryTemporary) {
        playSong(song, retryTemporary, false);
    }
    private void playSong(final CatalogStore.Song song, final boolean retryTemporary, final boolean automatic) {
        if (song == null) return;
        if (!automatic) failedQueueKeys.clear();
        final int token = ++mediaGeneration;
        resolvingSongKey = null;
        final SongMedia media = mediaFor(song);
        loadLyrics(song);
        localPlayer.clearSource();           // 先释放旧播放会话与画面
        playingMedia = media;

        if (media.videoKind == SongMedia.VideoKind.LOCAL_DOCUMENT) {
            if (!automatic && media.videoStatus == SongMedia.Status.UNAVAILABLE) {
                enterPlayer(song, "视频不可用：" + (media.videoFailDetail.isEmpty() ? "文件无法访问，请重新选择" : media.videoFailDetail));
                return;
            }
            enterPlayer(song, "正在验证本地视频…");
            verifyLocalDocument(song, media, token, true);
            return;
        }
        if (media.videoKind == SongMedia.VideoKind.ONLINE_VIDEO && media.videoStatus == SongMedia.Status.AVAILABLE) {
            if (isFresh(media)) {
                playingSong = song;
                playingMedia = media;
                playbackStatus = "正在准备在线视频…";
                localPlayer.openNetwork(media.videoRef);
                page = "player"; drawer = false; controlsVisible = true; render("pause");
            } else {
                enterPlayer(song, "正在刷新在线 MV 地址…");
                resolveOnlineInternal(song, token, true);
            }
            return;
        }
        if (media.videoStatus == SongMedia.Status.TEMPORARY_FAILURE && retryTemporary) {
            enterPlayer(song, "正在重试查询视频…");
            resolveOnlineInternal(song, token, true);
            return;
        }
        if (media.videoStatus == SongMedia.Status.UNAVAILABLE || media.videoStatus == SongMedia.Status.TEMPORARY_FAILURE) {
            enterPlayer(song, playFailureStatus(media));
            if (automatic) advanceAfterFailure(song, token);
            return;
        }
        // 待确认：先向在线来源查询一次，成功则直接开始播放
        enterPlayer(song, "正在查询在线 MV…");
        resolveOnlineInternal(song, token, true);
    }

    private void resolveOnline(final CatalogStore.Song song, final boolean playWhenReady) {
        final int token = ++mediaGeneration;
        resolveOnlineInternal(song, token, playWhenReady);
    }
    private void resolveOnlineInternal(final CatalogStore.Song song, final int token, final boolean playWhenReady) {
        resolvingSongKey = song.key();
        if (page.equals("detail") && current == song) render("add");
        io.execute(() -> {
            final ArrayList<String> trace = new ArrayList<>();
            KugouMvResolver.Result resolved = null;
            SongMedia.FailReason failReason = null;
            String failDetail = null;
            try { resolved = KugouMvResolver.resolve(song, trace); }
            catch (KugouMvResolver.Failure failure) { failReason = failure.reason; failDetail = failure.getMessage(); }
            catch (Exception error) { failReason = SongMedia.FailReason.MEDIA_PARSE_FAILED; failDetail = "MV 解析失败：" + error.getClass().getSimpleName(); }
            appendResolveLog(song, resolved != null
                    ? "OK quality=" + resolved.qualityLabel + " version=" + resolved.versionLabel + " durationMs=" + resolved.durationMs
                    : "FAIL reason=" + failReason + " detail=" + failDetail, trace);
            final KugouMvResolver.Result result = resolved;
            final SongMedia.FailReason reason = failReason;
            final String detail = failDetail;
            runOnUiThread(() -> {
                if (isFinishing() || token != mediaGeneration) return;   // 旧歌曲 / 旧请求的结果直接丢弃
                if (song.key().equals(resolvingSongKey)) resolvingSongKey = null;
                SongMedia media = mediaFor(song);
                boolean ok = result != null;
                if (ok) {
                    String label = buildVideoLabel(result);
                    media.applyOnline(result.url, label, result.durationMs, result.versionLabel, result.mvTitle);
                } else {
                    media.applyOnlineFailure(reason, detail);
                }
                persistMedia(media);
                if (page.equals("detail") && current == song) render("add");
                if (playWhenReady && playingSong == song && page.equals("player")) {
                    if (ok) {
                        playingMedia = media;
                        playbackStatus = "正在准备在线视频…";
                        localPlayer.openNetwork(media.videoRef);
                        render("pause");
                    } else {
                        playbackStatus = playFailureStatus(media);
                        updatePlayerStatusInPlace();
                        advanceAfterFailure(song, token);
                    }
                }
            });
        });
    }
    /** 把每次在线 MV 解析的结果摘要写入应用私有目录 media-resolve.log（只含步骤/状态码/长度，不含地址或凭据）。 */
    private void appendResolveLog(CatalogStore.Song song, String outcome, List<String> trace) {
        try {
            java.io.File file = new java.io.File(getFilesDir(), "media-resolve.log");
            if (file.length() > 40 * 1024) file.delete();
            StringBuilder builder = new StringBuilder();
            builder.append(new java.util.Date()).append(" | ").append(song.key()).append(" | ").append(outcome).append('\n');
            if (trace != null) for (String line : trace) builder.append("    ").append(line).append('\n');
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(file, true)) {
                out.write(builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { }
    }
    private static String buildVideoLabel(KugouMvResolver.Result result) {
        StringBuilder builder = new StringBuilder();
        builder.append(result.versionLabel.isEmpty() ? "MV" : result.versionLabel + " MV");
        builder.append(" · 版本待确认");
        if (result.qualityLabel != null && !result.qualityLabel.isEmpty()) builder.append(" · ").append(result.qualityLabel);
        if (result.durationMs > 0) builder.append(" · ").append(SongMedia.formatDuration(result.durationMs));
        return builder.toString();
    }

    /** 后台验证本地/已授权文件库视频是否仍可访问；验证通过后按需开始播放。 */
    private void verifyLocalDocument(final CatalogStore.Song song, final SongMedia media, final int token, final boolean playIfOk) {
        final Uri uri = documentUri(media.videoRef);
        if (uri == null) {
            media.markLocalFailure(SongMedia.FailReason.FILE_STALE, "关联的视频引用无效，请重新选择");
            persistMedia(media);
            if (playIfOk) {
                playbackStatus = "视频不可用：关联的视频引用无效，请重新选择本地 MV";
                if (page.equals("player")) updatePlayerStatusInPlace(); else enterPlayer(song, playbackStatus);
                advanceAfterFailure(song, token);
            } else if (page.equals("detail") && current == song) render("add");
            return;
        }
        io.execute(() -> {
            String problem = null;
            SongMedia.FailReason failReason = SongMedia.FailReason.NONE;
            try (ParcelFileDescriptor file = getContentResolver().openFileDescriptor(uri, "r")) {
                if (file == null) { problem = "无法打开关联的视频文件，请重新选择"; failReason = SongMedia.FailReason.FILE_STALE; }
            } catch (SecurityException error) {
                problem = "没有访问该视频的权限，请重新选择本地 MV"; failReason = SongMedia.FailReason.PERMISSION;
            } catch (FileNotFoundException error) {
                problem = "关联的视频文件已不存在，请重新选择本地 MV"; failReason = SongMedia.FailReason.FILE_STALE;
            } catch (Exception error) {
                problem = "视频文件读取失败，请重新选择本地 MV"; failReason = SongMedia.FailReason.MEDIA_PARSE_FAILED;
            }
            final String detail = problem;
            final SongMedia.FailReason failure = failReason;
            runOnUiThread(() -> {
                if (isFinishing() || token != mediaGeneration) return;
                if (detail != null) {
                    media.markLocalFailure(failure, detail);
                    persistMedia(media);
                    if (playIfOk) {
                        playbackStatus = "视频不可用：" + detail;
                        if (page.equals("player")) updatePlayerStatusInPlace(); else enterPlayer(song, playbackStatus);
                        advanceAfterFailure(song, token);
                    } else if (page.equals("detail") && current == song) render("add");
                    return;
                }
                media.markLocalAvailable();
                persistMedia(media);
                if (playIfOk) {
                    playingMedia = media;
                    playbackStatus = "正在准备本地视频…";
                    localPlayer.openDocument(uri);
                    page = "player"; drawer = false; controlsVisible = true; render("pause");
                } else if (page.equals("detail") && current == song) render("add");
            });
        });
    }
    private static Uri documentUri(String value) {
        if (value == null || value.isEmpty()) return null;
        Uri uri = Uri.parse(value);
        return "content".equals(uri.getScheme()) ? uri : null;
    }

    // User-selected timed text; file reading and parsing never block playback or the UI thread.
    private void pickLyrics(CatalogStore.Song song) {
        pendingLyricsSong = song;
        try {
            Intent select = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            select.addCategory(Intent.CATEGORY_OPENABLE);
            select.setType("*/*");
            startActivityForResult(select, 1003);
        } catch (Exception error) {
            pendingLyricsSong = null;
            toast("设备没有可用的文件选择器");
        }
    }
    private void unlinkLyrics(CatalogStore.Song song) {
        SongMedia media = mediaFor(song);
        lyricGeneration++;
        if (song.key().equals(lyricSongKey)) { lyricSongKey=""; lyricTimeline=null; lyricIssue=""; updateLyricLine(0); }
        media.lyricsRef=""; media.lyricsKind=SongMedia.LyricsKind.UNVERIFIED;
        media.lyricsStatus=SongMedia.Status.PENDING; media.lyricsNote=""; media.updatedAtMs=System.currentTimeMillis();
        persistMedia(media);
        render("choose-lyrics");
        toast("已解除歌词关联，原文件保留");
    }
    private void updateDetailLyrics(CatalogStore.Song song) {
        if (!page.equals("detail") || current == null || !current.key().equals(song.key())) return;
        SongMedia media = mediaFor(song);
        if (detailLyricsView != null) {
            detailLyricsView.setText("歌词：" + media.lyricsText());
            detailLyricsView.setTextColor(statusColor(media.lyricsStatus, false));
        }
        if (detailSingableView != null) detailSingableView.setText(media.singableText());
    }
    private void loadLyrics(final CatalogStore.Song song) {
        final int generation = ++lyricGeneration;
        lyricSongKey=""; lyricTimeline=null; lyricIssue=""; updateLyricLine(0);
        if (song == null) return;
        final SongMedia media=mediaFor(song);
        final String reference=media.lyricsRef;
        if (reference.isEmpty()) return;
        media.lyricsStatus=SongMedia.Status.PENDING;
        updateDetailLyrics(song);
        lyricIo.execute(() -> {
            LyricTimeline loaded=null;
            String problem=null;
            try {
                Uri uri=documentUri(reference);
                if (uri==null) throw new IllegalArgumentException("歌词文件引用无效，请重新选择");
                try (java.io.InputStream input=getContentResolver().openInputStream(uri)) {
                    if (input==null) throw new FileNotFoundException();
                    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
                    byte[] buffer=new byte[8192]; int count, total=0;
                    while ((count=input.read(buffer))!=-1) {
                        total+=count;
                        if (total>1_000_000) throw new IllegalArgumentException("歌词文件过大");
                        bytes.write(buffer,0,count);
                    }
                    String content=java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString();
                    loaded=LyricTimeline.parse(content);
                }
            } catch (SecurityException | FileNotFoundException error) {
                problem="歌词文件不存在或没有访问权限，请重新选择";
            } catch (java.nio.charset.CharacterCodingException error) {
                problem="歌词文件编码不支持，请选择 UTF-8 文件";
            } catch (IllegalArgumentException error) {
                problem=error.getMessage();
            } catch (Exception error) {
                problem="歌词文件读取失败，请重新选择";
            }
            final LyricTimeline timeline=loaded;
            final String issue=problem;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || generation!=lyricGeneration) return;
                SongMedia currentMedia=mediaFor(song);
                if (!reference.equals(currentMedia.lyricsRef)) return;
                currentMedia.lyricsKind=SongMedia.LyricsKind.SIDE_SYNC;
                currentMedia.lyricsStatus=timeline == null ? SongMedia.Status.TEMPORARY_FAILURE : SongMedia.Status.AVAILABLE;
                currentMedia.lyricsNote=issue==null?"":issue;
                currentMedia.updatedAtMs=System.currentTimeMillis();
                lyricSongKey=song.key(); lyricTimeline=timeline;
                lyricIssue=issue==null?"":issue;
                persistMedia(currentMedia);
                updateDetailLyrics(song);
                updateLyricLine(localPlayer.positionMs());
            });
        });
    }
    private void updateLyricLine(long positionMs) {
        if (lyricView==null) return;
        String line="";
        if (playingSong!=null && playingSong.key().equals(lyricSongKey)) {
            if (lyricTimeline!=null) line=lyricTimeline.at(positionMs);
            else if (!lyricIssue.isEmpty()) line="歌词不可用 · " + lyricIssue;
        }
        if (!line.contentEquals(lyricView.getText())) lyricView.setText(line);
        lyricView.setVisibility(line.isEmpty()?View.GONE:View.VISIBLE);
    }

    private void player(String wanted) {
        if(localPlayer.hasSource()) {
            SurfaceView video=new SurfaceView(this);add(root,video,0,0,1920,1080);localPlayer.attach(video);
            video.setOnClickListener(v -> setPlayerControls(true));
        } else {
            ImageView image=new ImageView(this); image.setImageResource(R.drawable.stage); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            add(root, image, 0, 0, 1920, 1080);
            image.setOnClickListener(v -> setPlayerControls(true));
        }
        lyricView=text("", 30, WHITE, true);
        lyricView.setSingleLine(false); lyricView.setMaxLines(2); lyricView.setGravity(Gravity.CENTER);
        lyricView.setPadding(pt(20),pt(8),pt(20),pt(8)); lyricView.setBackground(shape(0x99090910,12));
        lyricView.setVisibility(View.GONE); add(root,lyricView,260,570,1400,100);
        updateLyricLine(localPlayer.positionMs());
        playerControls=new FrameLayout(this);add(root,playerControls,0,0,1920,1080);
        View scrim=new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00090910,0xb3090910,0xf5090910}));
        add(playerControls,scrim,0,650,1920,430);
        String title,subtitle;
        if (playingSong != null) {
            title = playingSong.title;
            subtitle = playingSong.singer + " · " + (playingMedia == null ? "" : playingMedia.headline());
        } else if (localPlayer.hasSource()) {
            title = "本地视频"; subtitle = "已选择本地文件（未关联歌曲）";
        } else {
            title = "选择一首歌开始播放"; subtitle = "从搜索、榜单或已点列表选择歌曲";
        }
        playerTitleView=text(title,31,WHITE,true);add(playerControls,playerTitleView,76,712,1300,44);
        playerSubtitleView=text(subtitle,19,0xffc8c3cf,false);add(playerControls,playerSubtitleView,76,757,1560,32);
        playerStatusView=text(playbackStatus,19,playbackStatusColor(),false);add(playerControls,playerStatusView,76,791,1600,32);
        box(playerControls,0x80ffffff,4,140,850,1590,8);
        progressFill=box(playerControls,PURPLE,4,140,850,1,8);
        progressText=text("00:00  /  00:00",20,0xffe1dce7,false);
        progressText.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);add(playerControls,progressText,1530,874,200,40);
        String[] names={"▶Ⅱ  播放 / 暂停", "♫  切换音轨", "↺  重唱", "▸▏ 切歌", "☷  已点 " + queue.size()};
        String[] ids={"pause","vocal","restart","skip","queue"};
        for(int i=0;i<names.length;i++) {
            final int n=i;
            button(playerControls,names[i],ids[i],76+i*195,933,180,62,0x882a2632,19,()->{
                if(n==0) localPlayer.toggle();
                else if(n==1) localPlayer.switchTrack();
                else if(n==2) retryOrRestart();
                else if(n==3) skipToNext();
                else if(n==4) openQueue();
                scheduleControlsHide();
            },wanted);
        }
        button(playerControls,"选择本地视频","open-video",1051,933,225,62,0x882a2632,19,this::pickVideo,wanted);
        button(playerControls,"选择同步歌词","open-lyrics",1291,933,225,62,0x882a2632,19,()->{
            if (playingSong==null) toast("请先选择歌曲，再关联歌词"); else pickLyrics(playingSong);
        },wanted);
        TextView close=button(playerControls,"‹","back-home",30,30,64,64,0x99201d27,36,()->navigate("home"),wanted);
        close.setGravity(Gravity.CENTER);close.setPadding(0,0,0,0);close.setContentDescription("返回点歌台");
        micEntry=button(playerControls,micLabel(),"player-mic",1531,933,243,62,0x882a2632,19,this::showMic,wanted);
        label(playerControls,"Menu  已点",18,0xffc8c3cf,false,1785,938,135,50);
        playerControls.setVisibility(controlsVisible?View.VISIBLE:View.GONE);
        lastProgressSecond=Long.MIN_VALUE;lastDurationSecond=Long.MIN_VALUE;
        uiHandler.removeCallbacks(progressTick);uiHandler.post(progressTick);scheduleControlsHide();
    }
    private int playbackStatusColor() {
        String s = playbackStatus == null ? "" : playbackStatus;
        if (s.startsWith("播放失败") || s.startsWith("无法播放") || s.startsWith("视频不可用")) return BAD;
        if (s.startsWith("暂时失败")) return WARN;
        if (s.startsWith("正在播放")) return OK;
        return 0xffd9d3e3;
    }
    /** 只更新播放页里的文字，不重建页面（重建会替换 SurfaceView 并打断当前画面）。 */
    private void updatePlayerStatusInPlace() {
        if (playerStatusView != null && page.equals("player")) {
            playerStatusView.setText(playbackStatus);
            playerStatusView.setTextColor(playbackStatusColor());
        }
        if (playerSubtitleView != null && page.equals("player") && playingSong != null && playingMedia != null) {
            playerSubtitleView.setText(playingSong.singer + " · " + playingMedia.headline());
        }
    }
    /** SDK 真实播放阶段回调：只有收到这些阶段才认为页面状态发生变化。 */
    private void handlePlayerPhase(PlaybackPhase phase, PlaybackFailure failure) {
        if (isFinishing() || phase == null) return;
        switch (phase) {
            case PREPARING: playbackStatus = "正在准备视频…"; break;
            case BUFFERING: playbackStatus = "缓冲中…"; break;
            case PLAYING:
                playbackStatus = "正在播放";
                if (playingMedia != null) playingMedia.videoPlaybackVerified = true;
                break;
            case PAUSED: playbackStatus = "已暂停"; break;
            case ENDED:
                playbackStatus = "播放结束 · 可点“重唱”或“切歌”";
                if (queueReady && playingSong != null && advanceQueue(true)) return;
                break;
            case FAILED:
                playbackStatus = "播放失败：" + describePlaybackFailure(failure) + "；点“重唱”重试或选择本地视频";
                if (playingMedia != null) {
                    playingMedia.videoPlaybackVerified = false;
                    if (playingMedia.videoKind == SongMedia.VideoKind.ONLINE_VIDEO) {
                        playingMedia.videoResolvedAtMs = 0;
                    } else if (playingMedia.videoKind == SongMedia.VideoKind.LOCAL_DOCUMENT) {
                        SongMedia.FailReason reason = failure != null && failure.getCode() == PlaybackErrorCode.UNSUPPORTED_MEDIA
                                ? SongMedia.FailReason.UNSUPPORTED_FORMAT : SongMedia.FailReason.MEDIA_PARSE_FAILED;
                        playingMedia.markLocalFailure(reason, describePlaybackFailure(failure));
                    }
                    persistMedia(playingMedia);
                }
                advanceAfterFailure(playingSong, mediaGeneration);
                break;
            default: return;
        }
        updatePlayerStatusInPlace();
    }
    private static String describePlaybackFailure(PlaybackFailure failure) {
        if (failure == null) return "未知错误";
        PlaybackErrorCode code = failure.getCode();
        if (code == null) return "未知错误";
        switch (code) {
            case SOURCE_IO: return "视频来源读取失败（文件失效或网络不可用）";
            case UNSUPPORTED_MEDIA: return "视频格式不支持";
            case DECODE_FAILED: return "视频解码失败";
            case OUTPUT_FAILED: return "画面输出失败";
            case FOCUS_DENIED: return "音频焦点被占用";
            case INVALID_INPUT: return "输入无效或被明文策略拒绝";
            case COMMAND_REJECTED: return "播放器暂时无法执行";
            default: return "播放器内部错误";
        }
    }
    /** SDK 报告的实际音轨数量：只记录事实，原唱/伴奏对应关系仍保持待确认。 */
    private void handleAudioTracks(int count, int selectedIndex) {
        if (count <= 0) return;
        SongMedia media = playingSong != null ? mediaFor(playingSong) : playingMedia;
        if (media == null) return;
        int beforeTracks = media.audioTrackCount;
        SongMedia.VocalKind beforeKind = media.vocalKind;
        media.setAudioTracks(count);
        if (playingSong != null && (beforeTracks != media.audioTrackCount || beforeKind != media.vocalKind)) {
            persistMedia(media);
            toast(media.vocalNote);
        }
    }
    private void retryOrRestart() {
        if (playingSong != null && (!localPlayer.hasSource() || localPlayer.isFailed())) {
            if (playingMedia != null && playingMedia.videoKind == SongMedia.VideoKind.ONLINE_VIDEO) playingMedia.videoResolvedAtMs = 0;
            playSong(playingSong, true);
            return;
        }
        if (localPlayer.isPreparing()) { toast("视频正在准备，请稍后再试"); return; }
        if (!localPlayer.restart()) toast("请先选择歌曲或本地视频");
    }
    private void skipToNext() {
        if (!queueReady) { toast("已点列表正在恢复，请稍后再试"); return; }
        if (!advanceQueue(false)) toast("已点列表没有下一首");
    }
    /** Keep failed entries for an explicit retry, but do not loop over them automatically. */
    private void advanceAfterFailure(CatalogStore.Song failed, int token) {
        if (!activityStarted || !queueReady || failed==null || !page.equals("player") || !failedQueueKeys.add(failed.key())) return;
        CatalogStore.Song candidate=null;
        for (CatalogStore.Song item:queue) {
            if (!failedQueueKeys.contains(item.key())) { candidate=item; break; }
        }
        if (candidate==null) return;
        final CatalogStore.Song next=candidate;
        uiHandler.post(() -> {
            if (!activityStarted || isFinishing() || isDestroyed() || !page.equals("player") || token!=mediaGeneration
                    || playingSong==null || !playingSong.key().equals(failed.key())) return;
            boolean stillQueued=false;
            for (CatalogStore.Song item:queue) if (item.key().equals(next.key())) { stillQueued=true; break; }
            if (!stillQueued || failedQueueKeys.contains(next.key())) return;
            toast("当前视频播放失败，正在播放下一首；可在已点列表重试");
            playSong(next, false, true);
        });
    }
    /** Remove the finished/current entry, then continue with the first remaining request. */
    private boolean advanceQueue(boolean finished) {
        if (!finished && playingSong != null && queue.size() == 1
                && queue.get(0).key().equals(playingSong.key())) return false;
        if (playingSong != null) {
            for (int i = 0; i < queue.size(); i++) {
                if (queue.get(i).key().equals(playingSong.key())) {
                    queue.remove(i); persistQueue(); break;
                }
            }
        }
        CatalogStore.Song next=null;
        for (CatalogStore.Song item:queue) {
            if (!failedQueueKeys.contains(item.key())) { next=item; break; }
        }
        if (next==null) {
            if (drawer) redrawQueue("q-close");
            else if (playerControls != null) {
                View button = playerControls.findViewWithTag("queue");
                if (button instanceof TextView) ((TextView) button).setText("☷  已点 " + queue.size());
            }
            return false;
        }
        playSong(next, false, true);
        return true;
    }
    private static String formatTime(long ms) {
        long seconds=Math.max(0,ms/1000), minutes=seconds/60;
        return String.format(Locale.ROOT,"%02d:%02d",minutes,seconds%60);
    }
    private void scheduleControlsHide() {
        uiHandler.removeCallbacks(hideControls);
        if(micDialog==null && page.equals("player") && controlsVisible && !drawer && localPlayer.hasSource()) uiHandler.postDelayed(hideControls,5000);
    }
    private void setPlayerControls(boolean show) {
        if(playerControls==null || !page.equals("player")) return;
        controlsVisible=show;playerControls.setVisibility(show?View.VISIBLE:View.GONE);
        if(show) {
            View target=playerControls.findViewWithTag("pause");if(target!=null) target.requestFocus();
            scheduleControlsHide();
        } else root.requestFocus();
    }

    // ---- 本地 / 已授权文件库视频（保留原有入口） ----

    private void playSongVideo(CatalogStore.Song song) {
        if (song == null) return;
        SongMedia media = mediaFor(song);
        boolean linked = media.videoKind == SongMedia.VideoKind.LOCAL_DOCUMENT && !media.videoRef.isEmpty();
        if (linked && media.videoStatus == SongMedia.Status.AVAILABLE) { playSong(song); return; }
        pendingVideoSong = song; pickVideoDocument();
    }
    private void pickVideo() { pendingVideoSong=playingSong;pickVideoDocument(); }
    private void pickVideoDocument() {
        try {
            Intent select=new Intent(Intent.ACTION_OPEN_DOCUMENT);
            select.addCategory(Intent.CATEGORY_OPENABLE); select.setType("video/*");
            startActivityForResult(select, 1002);
        } catch(Exception error) { toast("设备没有可用的文件选择器"); }
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (request==1003) {
            final CatalogStore.Song song=pendingLyricsSong;
            pendingLyricsSong=null;
            if (song!=null && result==RESULT_OK && data!=null && data.getData()!=null) {
                Uri uri=data.getData();
                boolean persisted=true;
                try {
                    int flags=data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
                    getContentResolver().takePersistableUriPermission(uri,flags);
                } catch (RuntimeException error) { persisted=false; }
                SongMedia media=mediaFor(song);
                media.lyricsRef=uri.toString(); media.lyricsKind=SongMedia.LyricsKind.SIDE_SYNC;
                media.lyricsStatus=SongMedia.Status.PENDING; media.lyricsNote=""; media.updatedAtMs=System.currentTimeMillis();
                persistMedia(media);
                if (!persisted) toast("歌词仅在本次选择期间可用，下次需要重新选择");
                if (page.equals("detail") && current!=null && current.key().equals(song.key())) render("choose-lyrics");
                loadLyrics(song);
            }
            return;
        }
        if(request!=1002) return;
        final CatalogStore.Song song = pendingVideoSong;
        pendingVideoSong = null;
        if(result==RESULT_OK && data!=null && data.getData()!=null) {
            Uri uri=data.getData();
            if(song!=null) {
                boolean persisted = true;
                try {
                    int flags=data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
                    getContentResolver().takePersistableUriPermission(uri,flags);
                } catch(SecurityException error) { persisted = false; }
                SongMedia media = mediaFor(song);
                media.setLocalDocument(uri.toString());
                persistMedia(media);
                if (!persisted) toast("视频仅在本次选择期间可用，下次需要重新选择");
                playSong(song);   // 先验证再播放，通过后标记为可用
            } else {
                playingSong=null;playingMedia=null;
                mediaGeneration++;
                localPlayer.clearSource();
                playbackStatus="正在准备本地视频…";
                localPlayer.openDocument(uri);
                page="player"; drawer=false; controlsVisible=true; render("pause");
            }
        }
    }
    private void unlinkLocal(CatalogStore.Song song) {
        SongMedia media=mediaFor(song);
        media.videoKind=SongMedia.VideoKind.NONE; media.videoStatus=SongMedia.Status.PENDING; media.version="";
        media.videoRef=""; media.videoLabel=""; media.videoCandidateTitle=""; media.videoDurationMs=0; media.videoPlaybackVerified=false;
        media.videoFailReason=SongMedia.FailReason.NONE; media.videoFailDetail=""; media.videoResolvedAtMs=0;
        media.updatedAtMs=System.currentTimeMillis();
        persistMedia(media);
        render("local-mv"); toast("已解除关联，原视频文件保留");
        resolveOnline(song, false);
    }

    // ---- 已点队列 ----

    private static String queueActionLabel(SongMedia media, boolean resolving) {
        if (resolving) return "查询中…";
        if (media == null) return "▶ 播放";
        switch (media.videoStatus) {
            case AVAILABLE: return "▶ 播放";
            case TEMPORARY_FAILURE: return "↻ 重试播放";
            case UNAVAILABLE: return "查看原因";
            default: return "▶ 解析播放";
        }
    }
    private void drawQueue(String wanted) {
        if(page.equals("player") && playerControls!=null) {
            for(int i=0;i<playerControls.getChildCount();i++) {
                View child=playerControls.getChildAt(i);if(child.getTag() instanceof String) child.setFocusable(false);
            }
        }
        for (int i=0; i<root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child.isFocusable()) child.setFocusable(false);
        }
        View shade = new View(this);
        queueShade=shade;
        shade.setBackgroundColor(0x66000000); shade.setClickable(true);
        add(root, shade, 0, 0, 1920, 1080);
        FrameLayout layer=new FrameLayout(this); layer.setBackgroundColor(0xf5171722);
        queuePanel=layer;
        add(root,layer,1285,0,635,1080);
        label(layer, "☷  已点歌曲  " + queue.size(), 29, WHITE, true, 38, 35, 550, 55);
        label(layer, "当前演唱在播放页展示", 18, MUTED, false, 38, 100, 550, 35);
        if(queue.isEmpty()) label(layer,"还没有待唱歌曲",21,MUTED,false,38,175,500,60);
        ScrollView scroller = new ScrollView(this); scroller.setFillViewport(true);
        FrameLayout rows = new FrameLayout(this);
        scroller.addView(rows, new android.widget.ScrollView.LayoutParams(pt(585), pt(Math.max(800, queue.size()*155))));
        add(layer, scroller, 25, 160, 585, 800);
        for(int i=0;i<queue.size();i++) {
            final int position=i, y=i*155; final CatalogStore.Song song=queue.get(i);
            final SongMedia media=mediaFor(song);
            box(rows,0xff302c3a,14,0,y,585,142);
            label(rows, (i+1) + "    " + song.title + "  ·  " + song.singer,22,WHITE,true,17,y+8,545,52);
            button(rows,queueActionLabel(media, song.key().equals(resolvingSongKey)), "q-play-"+i, 17,y+72,150,53,0xff51485d,19,()->playSong(song,true),wanted);
            button(rows,"↑ 置顶", i==0?"q-first":"q-top-"+i, 183,y+72,150,53,0xff51485d,19,()->{
                queue.add(0,queue.remove(position));persistQueue();redrawQueue("q-first");
            },wanted);
            button(rows,"⌫ 删除", "q-remove-"+i, 349,y+72,150,53,0xff51485d,19,()->{
                queue.remove(position);failedQueueKeys.remove(song.key());persistQueue();redrawQueue(queue.isEmpty()?"q-close":"q-first");
            },wanted);
        }
        TextView close=button(layer,"×","q-close",535,30,64,64,0xff302c3a,30,this::closeQueue,wanted);
        close.setGravity(Gravity.CENTER);close.setPadding(0,0,0,0);close.setContentDescription("关闭已点列表");
        if(queue.isEmpty() && "q-first".equals(wanted)) desiredFocus=layer.getChildAt(layer.getChildCount()-1);
    }
    private void openQueue() {
        drawer=true;uiHandler.removeCallbacks(hideControls);
        if(page.equals("player")) {
            controlsBeforeQueue=controlsVisible;desiredFocus=null;drawQueue("q-first");
            if(desiredFocus!=null) desiredFocus.requestFocus();
        } else render("q-first");
    }
    private void redrawQueue(String wanted) {
        if(!page.equals("player")) {render(wanted);return;}
        if(queueShade!=null) root.removeView(queueShade);
        if(queuePanel!=null) root.removeView(queuePanel);
        desiredFocus=null;drawQueue(wanted);
        if(desiredFocus!=null) desiredFocus.requestFocus();
    }
    private void closeQueue() {
        drawer=false;
        if(!page.equals("player")) {render("queue");return;}
        if(queueShade!=null) root.removeView(queueShade);
        if(queuePanel!=null) root.removeView(queuePanel);
        queueShade=null;queuePanel=null;
        if(playerControls!=null) {
            for(int i=0;i<playerControls.getChildCount();i++) {
                View child=playerControls.getChildAt(i);
                if(child.getTag() instanceof String) child.setFocusableInTouchMode(true);
            }
            View queueButton=playerControls.findViewWithTag("queue");
            if(queueButton instanceof TextView) ((TextView)queueButton).setText("☷  已点 " + queue.size());
            playerControls.setVisibility(controlsBeforeQueue?View.VISIBLE:View.GONE);
            controlsVisible=controlsBeforeQueue;
            if(controlsVisible && queueButton!=null) queueButton.requestFocus(); else root.requestFocus();
        }
        scheduleControlsHide();
    }
    private void toast(String message) { Toast.makeText(this,message,Toast.LENGTH_SHORT).show(); }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if(event.getAction()==KeyEvent.ACTION_DOWN && page.equals("player") && !drawer) {
            int key=event.getKeyCode();
            boolean navigation=key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER ||
                    key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT ||
                    key==KeyEvent.KEYCODE_DPAD_UP || key==KeyEvent.KEYCODE_DPAD_DOWN;
            if(navigation && !controlsVisible) {setPlayerControls(true);return true;}
            if(navigation) scheduleControlsHide();
        }
        return super.dispatchKeyEvent(event);
    }
    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode==KeyEvent.KEYCODE_MENU) {if(drawer)closeQueue();else openQueue();return true;}
        if (keyCode==KeyEvent.KEYCODE_BACK) {
            if(drawer) closeQueue();
            else if(page.equals("detail")){mediaGeneration++;resolvingSongKey=null;page=previous;render("nav-"+page);}
            else if(!page.equals("home")){if(page.equals("player"))localPlayer.pause();mediaGeneration++;resolvingSongKey=null;page="home";offset=0;refreshSongs("nav-home");}
            else return super.onKeyDown(keyCode,event);
            return true;
        }
        return super.onKeyDown(keyCode,event);
    }
    @Override protected void onStart() {
        super.onStart();
        activityStarted=true;
        if (homeMics != null && micSession == null && !pairingStopped) startMic();
    }
    @Override protected void onStop() {
        activityStarted=false;
        stopMic();
        if (micDialog!=null) micDialog.dismiss();
        uiHandler.removeCallbacks(hideControls);
        localPlayer.pause();
        super.onStop();
    }
    @Override protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        mediaGeneration++;
        localPlayer.close();
        io.shutdown();
        queueIo.shutdown();
        lyricGeneration++;
        lyricIo.shutdown();
        super.onDestroy();
    }
}
