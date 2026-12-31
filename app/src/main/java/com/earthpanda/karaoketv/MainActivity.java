package com.earthpanda.karaoketv;

import android.app.Activity;
import com.example.appupdater.DiscoveryCard;
import com.example.appupdater.DiscoveryPanel;
import com.example.appupdater.DiscoverySession;
import com.example.appupdater.DiscoveryStyle;
import com.example.appupdater.TvUpdates;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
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
import android.view.WindowManager;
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
import androidx.annotation.NonNull;
import androidx.leanback.widget.VerticalGridView;
import androidx.leanback.widget.HorizontalGridView;
import androidx.recyclerview.widget.RecyclerView;
import android.util.LruCache;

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
    private static final int FOCUS_SURFACE = 0xff34424d;
    private static final int COVER_COLUMNS = 6;
    private static final int COVER_WIDTH = 225, COVER_HEIGHT = 265, COVER_GAP = 15;
    private static final int COVER_INSET = 10, COVER_IMAGE = COVER_WIDTH - 2 * COVER_INSET;
    private static final int COVER_RADIUS = 10;
    private static final int BG = Color.rgb(17, 17, 25);
    private static final int OK = Color.rgb(166, 227, 181);
    private static final int WARN = Color.rgb(232, 201, 138);
    private static final int BAD = Color.rgb(224, 163, 163);
    /** 在线 MV 地址是带时效的临时地址；超过该时长在播放前重新解析。 */
    private static final long ONLINE_URL_TTL_MS = 20 * 60 * 1000L;

    private final ArrayList<CatalogStore.Song> queue = new ArrayList<>();
    private final ArrayList<CatalogStore.Song> favorites = new ArrayList<>();
    private final HashSet<String> failedQueueKeys = new HashSet<>();
    private final ConcurrentHashMap<String, SongMedia> mediaCache = new ConcurrentHashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService queueIo = Executors.newSingleThreadExecutor();
    private final ExecutorService lyricIo = Executors.newSingleThreadExecutor();
    private final ExecutorService imageIo = Executors.newFixedThreadPool(2);
    private final ExecutorService artistSearchIo = Executors.newSingleThreadExecutor();
    private final LruCache<Integer, Bitmap> artistImages = new LruCache<Integer, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(Integer key, Bitmap value) { return value.getByteCount(); }
    };
    private CatalogStore catalog;
    private SongSearch songSearch;
    private QueueStore queueStore;
    private QueueStore favoritesStore;
    private boolean queueReady = false;
    private boolean favoritesReady = false;
    private LocalVideoPlayer localPlayer;
    private LocalVideos localVideos;
    private FrameLayout root;
    private SurfaceView playbackSurface;
    private long exitDeadline;
    private Toast exitPrompt;
    private DiscoverySession discovery;
    private TvUpdates updates;
    private DiscoveryPanel discoveryPanel;
    private float scale = 1f;
    private int insetX, insetY;
    private String page = "home", previous = "home", query = "";
    private SingEntry directEntry;
    private boolean initialPageReady;
    private CatalogStore.Song current;
    private CatalogStore.Song pendingVideoSong, playingSong;
    private CatalogStore.Song pendingLyricsSong;
    private SongMedia playingMedia;
    private int recommendIndex;
    private HorizontalGridView recommendTabs;
    private FrameLayout recommendPanel;
    private boolean enterChartWhenReady;
    private int selectedArtist = -1;
    private String artistOrigin = "recommend";
    private boolean searchArtistsMode = false;
    private final ArrayList<Integer> searchArtistMatches = new ArrayList<>();
    private String searchArtistQuery = "";
    private String searchArtistMessage = "输入歌手名或拼音开始搜索";
    private int searchArtistReturnPosition = 0;
    private VerticalGridView searchArtistGrid;
    private TextView searchArtistStatus;
    private Runnable pendingSearchInput, pendingSearchTab;
    private boolean browseIsSearchData = false;
    private final ArrayList<CatalogStore.Song> browseSongs = new ArrayList<>();
    private static final int PAGE_SIZE = SongSearch.SIZE;
    private static final int MAX_BROWSE_PAGES = 100;
    private final BrowseOrder browseOrder = new BrowseOrder();
    private int browseNextPage = 1;
    private boolean browseCached, browseNeedsNextPage;
    private boolean browseLoading = false, browseHasMore = true;
    private String browseMessage = "";
    private String browseQuery = "";
    private TextView browseStatusView, browseRetry;
    private LoadingView resultsLoading, playbackLoading;
    private boolean waitingForSearch, loadingArtists, queueFailed, favoritesFailed;

    private LoadingView loadingCard(FrameLayout parent, int centerX, int centerY, boolean visible) {
        LoadingView card = new LoadingView(this, scale);
        int size = LoadingView.SIZE;
        add(parent, card, centerX - size / 2, centerY - size / 2, size, size);
        card.setLoading(visible);
        return card;
    }
    private int browsePanelHeight;
    private VerticalGridView browseGrid;
    private VerticalGridView artistGrid;
    private int artistPreferredColumn = -1;
    private SongAdapter browseAdapter;
    private FrameLayout homeQueue;
    private VerticalGridView homeQueueGrid;
    private VerticalGridView favoriteGrid;
    private SongAdapter favoriteAdapter;
    private TextView homeStatus;
    private MicSession micSession;
    private android.app.Dialog micDialog, removeMicDialog;
    private TextView micAction;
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
    // A pending source or buffer has no status label until playback resumes or fails.
    private String playbackStatus = "";
    private boolean drawer = false;
    private View beforeQueue;
    private VerticalGridView drawerGrid;
    private long sidebarRightDownTime = -1L;
    private boolean activityStarted = false;
    private View desiredFocus;
    private EditText searchInput;
    private FrameLayout searchResults;
    private Runnable pendingSidebarTab, pendingRecommendTab;
    private long sidebarMoveDownTime = -1L;
    private long sidebarActivateDownTime = -1L;
    private String sidebarActivateTarget;
    private FrameLayout playerControls, queuePanel;
    private View queueShade;
    private PlaybackTimeline timeline;
    private TextView progressText, playerTitleView, playerSubtitleView, playerStatusView;
    private TextView lyricView, detailLyricsView, detailSingableView;
    private long lastProgressSecond = Long.MIN_VALUE, lastDurationSecond = Long.MIN_VALUE;
    private boolean controlsVisible=true, controlsBeforeQueue=true;
    private final Handler uiHandler=new Handler(Looper.getMainLooper());
    private final Runnable hideControls=() -> {
        if(page.equals("player") && !drawer && localPlayer.isPlaying() && (timeline==null || !timeline.interacting())) setPlayerControls(false);
    };
    private final Runnable progressTick=new Runnable() {
        @Override public void run() {
            if(page.equals("home") && homeStatus!=null) {
                String time=localPlayer.hasSource()?"  ·  "+formatTime(localPlayer.positionMs())+" / "+formatTime(localPlayer.durationMs()):"";
                homeStatus.setText((playbackStatus==null?"":playbackStatus)+time);
                uiHandler.postDelayed(this,1000);return;
            }
            if(!page.equals("player")) return;
            if(timeline!=null && controlsVisible && !drawer) {
                long position=localPlayer.positionMs();
                if (localPlayer.canSeek()!=(timeline.getVisibility()==View.VISIBLE)) refreshControls();
                timeline.sync(position,localPlayer.durationMs());
            }
            updateLyricLine(localPlayer.positionMs());
            uiHandler.postDelayed(this,250);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        updates = new TvUpdates(this, "earthpanda/KaraokeTV", BuildConfig.DISCOVERY_ORIGIN);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.setFocusableInTouchMode(true);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) -> {
            if (pendingCursor != null && !pendingCursor.grid.hasFocus()) pendingCursor.cancel();
            boolean inSidebar = isSidebarItem(newFocus);
            if (inSidebar != isSidebarItem(oldFocus)) {
                View current = root.findViewWithTag("nav-" + (page.equals("artist") ? artistOrigin : page));
                if (current != null) current.setActivated(!inSidebar);
            }
            if (newFocus == root || newFocus == null) scheduleFocusRecovery();
        });
        catalog = new CatalogStore(this);
        songSearch = new SongSearch(catalog);
        queueStore = new QueueStore(this);
        favoritesStore = new QueueStore(this, "favorite_songs");
        localPlayer = new LocalVideoPlayer(this, new LocalVideoPlayer.Events() {
            @Override public void onNotice(String message) { toast(message); }
            @Override public void onPhase(PlaybackPhase phase, PlaybackFailure failure) { handlePlayerPhase(phase, failure); }
            @Override public void onAudioTracks(int count, int selectedIndex) { handleAudioTracks(count, selectedIndex); }
        });
        localVideos = new LocalVideos(this);
        setContentView(root);
        final SharedPreferences legacyPrefs = getPreferences(MODE_PRIVATE);
        io.execute(() -> { try { catalog.migrateLegacyVideos(legacyPrefs); } catch (Exception ignored) { } });
        restoreQueue();
        restoreFavorites();
        root.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            updateScale();
            initialPageReady = true;
            if (!openEntry(getIntent())) render("nav-home");
        });
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (initialPageReady) openEntry(intent);
    }

    private boolean openEntry(Intent intent) {
        if (!Intent.ACTION_VIEW.equals(intent.getAction())) return false;
        SingEntry entry = SingEntry.find(intent.getStringExtra(SingEntry.EXTRA));
        if (entry == null) return false;
        int artist = entry.artist == null ? -1 : java.util.Arrays.asList(ArtistCatalog.NAMES).indexOf(entry.artist);
        if (entry.artist != null && artist < 0) return false;
        directEntry = entry;
        if (micDialog != null) micDialog.dismiss();
        if (searchInput != null) hideKeyboard();
        if (pendingSearchInput != null) uiHandler.removeCallbacks(pendingSearchInput);
        pendingSearchInput = null;
        waitingForSearch = false;
        queryGeneration++;
        mediaGeneration++;
        resolvingSongKey = null;
        drawer = false;
        page = entry.page;
        // Rebuild the destination even when a previous tab is still attached.
        recommendPanel = null;
        if (entry.artist != null) {
            selectedArtist = artist;
            artistOrigin = "recommend";
            recommendIndex = SingEntry.ARTISTS.tab;
            startBrowse(entry.artist, "artist-list");
        } else if (entry.tab >= 0) {
            recommendIndex = entry.tab;
            navigate(page);
            if (artistGrid != null) artistGrid.requestFocus();
            else if (recommendTabs != null) recommendTabs.requestFocus();
        } else if (entry == SingEntry.SEARCH) {
            query = "";
            searchArtistsMode = false;
            navigate(page);
            searchInput.requestFocus();
        } else {
            render("nav-home");
        }
        return true;
    }

    /** 后台线程调用：把列表歌曲的媒体结果读入内存缓存（没有记录时即待确认状态）。 */
    private void cacheMediaFor(List<CatalogStore.Song> songs) {
        for (CatalogStore.Song song : songs) {
            if (song.source.equals("local") || mediaCache.containsKey(song.key())) continue;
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
        if (media == null || media.source.equals("local")) return;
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
                    localVideos.refresh();
                    if (browseAdapter != null) browseAdapter.notifyDataSetChanged();
                    if (favoriteAdapter != null) favoriteAdapter.notifyDataSetChanged();
                    if (page.equals("home") && homeQueue != null) drawHomeQueue();
                    if (drawer) redrawQueue("q-first");
                    else {
                        View button = root.findViewWithTag("queue");
                        if (button instanceof TextView) ((TextView) button).setText("☷  已点  " + queue.size());
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    queueFailed = true;
                    if (homeQueue != null) drawHomeQueue();
                    if (drawer) redrawQueue("q-close");
                    toast("已点列表读取失败，请重新打开应用");
                });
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

    private void restoreFavorites() {
        queueIo.execute(() -> {
            try {
                List<CatalogStore.Song> restored = favoritesStore.load();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    favorites.clear(); favorites.addAll(restored); favoritesReady = true;
                    localVideos.refresh();
                    updateHomeActions();
                    if (browseAdapter != null) browseAdapter.notifyDataSetChanged();
                    if (page.equals("my")) render("nav-my");
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    favoritesFailed = true;
                    if (page.equals("my")) render("nav-my");
                    toast("收藏读取失败，请重新打开应用");
                });
            }
        });
    }

    private void persistFavorites() {
        final List<CatalogStore.Song> snapshot = new ArrayList<>(favorites);
        queueIo.execute(() -> {
            try { favoritesStore.save(snapshot); }
            catch (Exception error) { runOnUiThread(() -> { if (!isFinishing()) toast("收藏保存失败"); }); }
        });
    }

    private int songIndex(List<CatalogStore.Song> list, CatalogStore.Song song) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).key().equals(song.key())) return i;
        return -1;
    }
    private boolean isCurrent(CatalogStore.Song song) {
        return playingSong != null && playingSong.key().equals(song.key());
    }
    private int firstWaitingIndex() {
        for (int i = 0; i < queue.size(); i++) if (!isCurrent(queue.get(i))) return i;
        return -1;
    }
    private void refreshSongStates() {
        localVideos.refresh();
        if (browseAdapter != null) browseAdapter.notifyDataSetChanged();
        if (drawer) {
            if (page.equals("home") && homeQueue != null) drawHomeQueue();
            redrawQueue("q-first");
        } else if (page.equals("home") && homeQueue != null) drawHomeQueue();
    }
    private void refreshPinnedRows(VerticalGridView grid, CatalogStore.Song song) {
        if (grid == null || !(grid.getAdapter() instanceof SongAdapter)) return;
        SongAdapter adapter = (SongAdapter) grid.getAdapter();
        int from = songIndex(adapter.songs, song);
        if (from <= 0) return;
        // Keep focus on the same slot while the songs in those slots change.
        adapter.songs.add(0, adapter.songs.remove(from));
        adapter.notifyItemRangeChanged(0, from + 1, "queue-order");
    }
    private void pinSong(CatalogStore.Song song) {
        int from = songIndex(queue, song);
        int first = firstWaitingIndex();
        if (!queueReady || isCurrent(song) || first < 0 || from <= first) return;
        CatalogStore.Song displaced = queue.get(first);
        queue.add(first, queue.remove(from));
        failedQueueKeys.remove(song.key());
        persistQueue();
        refreshPinnedRows(homeQueueGrid, song);
        refreshPinnedRows(drawerGrid, song);
        refreshQueueActions(browseAdapter, song, displaced);
        refreshQueueActions(favoriteAdapter, song, displaced);
        toast("已排为下一首");
    }
    private void addToQueue(CatalogStore.Song song) { addToQueue(song,false); }
    private void addToQueue(CatalogStore.Song song, boolean remote) {
        if (!queueReady) { if (queueFailed) toast("已点列表读取失败"); return; }
        if (isCurrent(song)) { toast("这首歌正在播放"); return; }
        if (songIndex(queue, song) >= 0) { toast("已在已点列表中"); return; }
        queue.add(song);
        failedQueueKeys.remove(song.key());
        persistQueue();
        boolean preparing = playingSong != null && playbackStatus == null;
        if (!preparing && !localPlayer.canContinue()) {
            playSong(song);
            return;
        }
        if (remote) {
            updateFavoriteRow(browseGrid,song);
            localVideos.refresh();
            if (page.equals("home") && homeQueue!=null) {
                if (homeQueueGrid!=null && homeQueueGrid.getAdapter() instanceof SongAdapter) {
                    SongAdapter adapter=(SongAdapter)homeQueueGrid.getAdapter();
                    adapter.songs.add(song);
                    adapter.notifyItemInserted(adapter.songs.size()-1);
                    TextView count=homeQueue.findViewWithTag("home-count");
                    if(count!=null) count.setText(adapter.songs.size()+" 首待唱");
                } else drawHomeQueue();
            }
            if (drawer) {
                if (drawerGrid!=null && drawerGrid.getAdapter() instanceof SongAdapter) {
                    SongAdapter adapter=(SongAdapter)drawerGrid.getAdapter();
                    adapter.songs.add(song);
                    adapter.notifyItemInserted(adapter.songs.size()-1);
                    TextView count=queuePanel.findViewWithTag("drawer-count");
                    if(count!=null) count.setText("待唱  "+adapter.songs.size());
                } else redrawQueue("q-close");
            }
            return;
        }
        refreshSongStates();
        toast("已加入已点");
    }
    private boolean removeWaitingRow(VerticalGridView grid,CatalogStore.Song song,boolean home) {
        if (grid==null || !(grid.getAdapter() instanceof SongAdapter)) return false;
        SongAdapter adapter=(SongAdapter)grid.getAdapter();
        int position=songIndex(adapter.songs,song);
        if (position<0 || adapter.songs.size()==1) return false;
        adapter.songs.remove(position);
        adapter.notifyItemRemoved(position);
        if (position==0) adapter.notifyItemChanged(0,"queue-order");
        TextView count=home ? homeQueue.findViewWithTag("home-count") : queuePanel.findViewWithTag("drawer-count");
        if (count!=null) count.setText(home ? adapter.songs.size()+" 首待唱" : "待唱  "+adapter.songs.size());
        return true;
    }
    private void refreshQueueActions(SongAdapter adapter, CatalogStore.Song song, CatalogStore.Song displaced) {
        if (adapter == null) return;
        int pinned = songIndex(adapter.songs, song);
        int previous = songIndex(adapter.songs, displaced);
        if (pinned >= 0) adapter.notifyItemChanged(pinned, "queue-order");
        if (previous >= 0 && previous != pinned) adapter.notifyItemChanged(previous, "queue-order");
    }
    private void removeFromQueue(CatalogStore.Song song) {
        if (!queueReady || isCurrent(song)) return;
        int index = songIndex(queue, song);
        if (index < 0) return;
        queue.remove(index); failedQueueKeys.remove(song.key());
        persistQueue(); refreshSongStates(); toast("已从已点移除");
    }
    private void toggleFavorite(CatalogStore.Song song) {
        if (!favoritesReady) { if (favoritesFailed) toast("收藏读取失败"); return; }
        int index = songIndex(favorites, song);
        if (index >= 0) favorites.remove(index); else favorites.add(song);
        persistFavorites();
        updateHomeActions();
        localVideos.refresh();
        updateFavoriteRow(browseGrid,song);
        updateFavoriteRow(homeQueueGrid,song);
        updateFavoriteRow(drawerGrid,song);
        if (page.equals("my")) {
            if (favoriteAdapter==null || favorites.isEmpty()) {
                if (!drawer) render("nav-my");
            } else if (index>=0) {
                VerticalGridView grid=favoriteGrid;
                boolean restore=grid.hasFocus() && !drawer;
                favoriteAdapter.notifyItemRemoved(index);
                if (restore) {
                    int next=Math.min(index,favorites.size()-1);
                    favoriteAdapter.preferredAction="row-favorite";
                    grid.setSelectedPosition(next);
                    grid.postOnAnimation(()->{
                        if (favoriteGrid!=grid || drawer || next>=favorites.size() || !grid.hasFocus()) return;
                        RecyclerView.ViewHolder holder=grid.findViewHolderForAdapterPosition(next);
                        if (holder!=null && grid.getSelectedPosition()==next) favoriteAdapter.focusAction(holder.itemView);
                    });
                }
            } else favoriteAdapter.notifyItemInserted(favorites.size()-1);
        }
        toast(index >= 0 ? "已取消收藏" : "已收藏");
    }

    private void updateFavoriteRow(VerticalGridView grid,CatalogStore.Song song) {
        if (grid==null || !(grid.getAdapter() instanceof SongAdapter)) return;
        SongAdapter adapter=(SongAdapter)grid.getAdapter();
        int position=songIndex(adapter.songs,song);
        if (position>=0) adapter.notifyItemChanged(position,"favorite");
    }

    private final class PlayingIndicator extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean current, playing, visible;
        PlayingIndicator() { super(MainActivity.this); setFocusable(false); }
        void update(boolean isCurrent, boolean isPlaying) {
            if (isCurrent) setContentDescription(currentSongState());
            else if (current) setContentDescription(null);
            if (current == isCurrent && playing == isPlaying) return;
            current = isCurrent; playing = isPlaying;
            paint.setColor(playing ? 0xffb6d8ed : 0xff768a94);
            invalidate();
        }
        @Override public void onVisibilityAggregated(boolean isVisible) {
            super.onVisibilityAggregated(isVisible);
            visible = isVisible;
            if (visible && current && playing) invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!current) return;
            // Derive each bar from frame time so a missed frame cannot slow the animation.
            long time = getDrawingTime();
            float x = (getWidth() - 23 * scale) * .5f;
            float bottom = getHeight();
            for (int i = 0; i < 3; i++) {
                double period = i == 0 ? 720 : i == 1 ? 510 : 630;
                float h = playing ? 16 + 9 * (float) Math.sin(time * (2 * Math.PI / period) + i * 2.1) : 15;
                canvas.drawRoundRect(x, bottom - h * scale, x + 5 * scale, bottom, 2 * scale, 2 * scale, paint);
                x += 9 * scale;
            }
            if (playing && visible) postInvalidateOnAnimation();
        }
    }

    // A second key can arrive before Leanback has laid out the previously requested row.
    private ListCursor pendingCursor;
    private final class ListCursor implements Runnable {
        private final VerticalGridView grid;
        private int target = RecyclerView.NO_POSITION;
        private boolean scheduled;

        ListCursor(VerticalGridView grid) {
            this.grid = grid;
            grid.setOnKeyInterceptListener(event -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                int key = event.getKeyCode();
                boolean vertical = key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_DPAD_UP;
                boolean horizontal = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
                if (!vertical && !(horizontal && grid == artistGrid)) {
                    if (scheduled) { grid.removeCallbacks(this); run(); }
                    return false;
                }
                View focus = grid.findFocus();
                View row = focus == null ? null : grid.findContainingItemView(focus);
                int actual = row == null ? RecyclerView.NO_POSITION : grid.getChildAdapterPosition(row);
                int count = grid.getAdapter().getItemCount();
                int position = target >= 0 && target < count ? target : actual;
                if (position < 0 || position >= count) return false;
                int columns = grid == artistGrid ? COVER_COLUMNS : 1;
                int column = position % columns;
                int next;
                if (horizontal) {
                    artistPreferredColumn = -1;
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT && column == 0) {
                        cancel();
                        root.findViewWithTag("nav-recommend").requestFocus();
                        return true;
                    }
                    if (key == KeyEvent.KEYCODE_DPAD_RIGHT && (column == columns-1 || position == count-1)) return true;
                    next = position + (key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                } else {
                    if (columns > 1 && artistPreferredColumn < 0) artistPreferredColumn = column;
                    int start = position - column + (key == KeyEvent.KEYCODE_DPAD_DOWN ? columns : -columns);
                    if (start < 0) {
                        if (actual != position) return true;
                        cancel();
                        if (grid != artistGrid) return false;
                        artistPreferredColumn = -1;
                        recommendTabs.requestFocus();
                        return true;
                    }
                    if (start >= count) return grid == artistGrid || actual != position;
                    next = Math.min(start + (columns == 1 ? 0 : artistPreferredColumn), count-1);
                }
                pendingCursor = this;
                target = next;
                if (!scheduled) {
                    scheduled = true;
                    grid.postOnAnimation(this);
                }
                return true;
            });
            grid.setOnTouchListener((v,event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    cancel();
                    if (grid == artistGrid) artistPreferredColumn = -1;
                }
                return false;
            });
            grid.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
                if (target >= 0 && !scheduled && grid.hasFocus()) focusTarget();
            });
        }

        private void cancel() {
            if (pendingCursor == this) pendingCursor = null;
            if (scheduled) grid.removeCallbacks(this);
            scheduled = false;
            target = RecyclerView.NO_POSITION;
        }

        private boolean focusTarget() {
            RecyclerView.ViewHolder holder = grid.findViewHolderForAdapterPosition(target);
            if (holder == null) return false;
            if (holder.itemView.hasFocus() || holder.itemView.requestFocus()) {
                cancel();
                return true;
            }
            return false;
        }

        @Override public void run() {
            scheduled = false;
            if (!grid.isAttachedToWindow() || !grid.hasFocus() || !hasWindowFocus() ||
                    target < 0 || target >= grid.getAdapter().getItemCount()) {
                cancel();
                return;
            }
            if (!focusTarget()) grid.setSelectedPosition(target);
        }
    }

    private SongRowView.Icons songIcons;
    private final class SongAdapter extends RecyclerView.Adapter<SongAdapter.Holder> {
        private final List<CatalogStore.Song> songs;
        private final int width;
        private String preferredAction = "row-play";
        private boolean restoringAction;

        // Keep the requested action across rows that temporarily lack it.
        private boolean focusAction(View row) {
            View action = row.findViewWithTag(preferredAction);
            if (action != null && action.getVisibility() != View.VISIBLE &&
                    ("row-add".equals(preferredAction) || "row-remove".equals(preferredAction))) {
                action = row.findViewWithTag("row-add".equals(preferredAction) ? "row-remove" : "row-add");
            }
            if (action != null && action.getVisibility() == View.VISIBLE && action.requestFocus()) return true;
            restoringAction = true;
            try { return row.findViewWithTag("row-play").requestFocus(); }
            finally { restoringAction = false; }
        }

        SongAdapter(List<CatalogStore.Song> songs, int width) { this.songs = songs; this.width = width; }
        @Override public int getItemCount() { return songs.size(); }
        final class Holder extends RecyclerView.ViewHolder {
            final SongRowView row;
            final View play, add, top, remove, favorite;
            final PlayingIndicator indicator;
            CatalogStore.Song song;
            Holder(SongRowView line) {
                super(line);
                row = line;
                play = line.play; add = line.add; top = line.top; remove = line.remove; favorite = line.favorite;
                play.setOnClickListener(v -> {
                    if (song == null) return;
                    if (isCurrent(song) && localPlayer.isPlaying()) togglePlayback();
                    else playSong(song);
                });
                line.textBlock.setOnClickListener(v -> play.performClick());
                add.setOnClickListener(v -> { if (song != null) { play.requestFocus(); addToQueue(song); } });
                top.setOnClickListener(v -> {
                    if (song == null) return;
                    // Outside the queue the pinned song stays here and loses its pin action.
                    if (line.getParent() != homeQueueGrid && line.getParent() != drawerGrid) play.requestFocus();
                    pinSong(song);
                });
                remove.setOnClickListener(v -> { if (song != null) { play.requestFocus(); removeFromQueue(song); } });
                favorite.setOnClickListener(v -> { if (song != null) toggleFavorite(song); });
                for (View action : line.actions) {
                    action.setOnKeyListener((v, key, event) -> handleSongActionKey(this, v, key, event));
                    action.setOnFocusChangeListener((v, focused) -> {
                        if (focused && !restoringAction) preferredAction = (String) v.getTag();
                        line.invalidate();
                    });
                }
                indicator = new PlayingIndicator();
                add(line, indicator, line.queueX, 41, line.buttonSize, 26);
            }
            void updatePlayback(boolean selected, boolean binding) {
                boolean playing = selected && localPlayer.isPlaying();
                if (binding || indicator.playing != playing) {
                    play.setContentDescription((playing ? "暂停 " : "播放 ") + song.title + "，" + song.singer);
                    row.setPlaying(playing);
                }
                indicator.update(selected, playing);
            }
        }
        @NonNull @Override public Holder onCreateViewHolder(@NonNull android.view.ViewGroup parent, int viewType) {
            if (songIcons == null) songIcons = new SongRowView.Icons(MainActivity.this, Math.max(1, pt(46)));
            SongRowView frame = new SongRowView(MainActivity.this, songIcons, scale, width, FOCUS_SURFACE, WHITE, MUTED) {
                @Override protected boolean onRequestFocusInDescendants(int direction, android.graphics.Rect rect) {
                    return focusAction(this);
                }
            };
            frame.translucent = parent == drawerGrid;
            frame.setLayoutParams(new RecyclerView.LayoutParams(pt(width), pt(108)));
            return new Holder(frame);
        }
        private void setAction(View view, boolean visible) {
            view.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        }
        @Override public void onBindViewHolder(@NonNull Holder h, int position) {
            CatalogStore.Song song = songs.get(position); h.song = song;
            boolean currentSong = isCurrent(song);
            int queued = songIndex(queue, song);
            h.row.textBlock.setContentDescription(song.title + "，" + song.singer);
            setAction(h.add, queueReady && !currentSong && queued < 0);
            setAction(h.top, queueReady && !currentSong && queued >= 0 && queued != firstWaitingIndex());
            setAction(h.remove, queueReady && !currentSong && queued >= 0);
            setAction(h.favorite, favoritesReady);
            boolean starred = songIndex(favorites, song) >= 0;
            h.row.bind(song.title, song.singer, currentSong ? 0xffb6d8ed : WHITE, starred);
            h.add.setContentDescription("添加 " + song.title);
            h.top.setContentDescription("将 " + song.title + " 排为下一首");
            h.remove.setContentDescription("从已点删除 " + song.title);
            h.favorite.setContentDescription((starred ? "取消收藏 " : "收藏 ") + song.title);
            h.indicator.setVisibility(currentSong ? View.VISIBLE : View.INVISIBLE);
            h.updatePlayback(currentSong, true);
        }
        private boolean handleSongActionKey(Holder holder, View focused, int key, KeyEvent event) {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (!(holder.itemView.getParent() instanceof VerticalGridView)) return false;
            VerticalGridView grid = (VerticalGridView) holder.itemView.getParent();
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION) return false;
            if (key == KeyEvent.KEYCODE_DPAD_UP && position == 0) {
                View target = null;
                if (drawer) target = root.findViewWithTag("q-close");
                else if (grid == browseGrid && page.equals("recommend")) target = recommendTabs;
                else if (grid == browseGrid && page.equals("search")) target = root.findViewWithTag("search-songs");
                if (target != null) target.requestFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && position == getItemCount() - 1) {
                if (grid == browseGrid && !browseLoading) {
                    if (browseRetry != null && browseRetry.isShown()) browseRetry.requestFocus();
                    else if (browseHasMore) loadBrowsePage();
                }
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                View[] actions = holder.row.actions;
                int current = -1;
                for (int i = 0; i < actions.length; i++) if (actions[i] == focused) { current = i; break; }
                int step = key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                for (int i = current + step; current >= 0 && i >= 0 && i < actions.length; i += step) {
                    if (actions[i].getVisibility() == View.VISIBLE && actions[i].isFocusable()) {
                        preferredAction = (String) actions[i].getTag();
                        actions[i].requestFocus();
                        return true;
                    }
                }
                if (grid == browseGrid && page.equals("artist") && !drawer) {
                    if (event.getRepeatCount()==0) showReturnHint();
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && (focused == holder.play || focused == holder.top)) {
                View target = null;
                if (drawer) target = root.findViewWithTag("q-close");
                else if (grid == browseGrid && page.equals("recommend")) target = root.findViewWithTag("nav-recommend");
                else if (grid == browseGrid && page.equals("search")) target = root.findViewWithTag("nav-search");
                else if (grid == favoriteGrid) target = root.findViewWithTag("nav-my");
                else if (grid == homeQueueGrid) {
                    target = root.findViewWithTag("home-recommend");
                    if (target == null) target = root.findViewWithTag("home-video");
                }
                if (target != null) target.requestFocus();
                return true;
            }
            return false;
        }
        @Override public void onViewRecycled(@NonNull Holder h) { h.indicator.update(false, false); super.onViewRecycled(h); }
        @Override public void onViewAttachedToWindow(@NonNull Holder holder) {
            int position=holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || holder.song == null) return;
            boolean selected = isCurrent(holder.song);
            if (selected != holder.indicator.current) onBindViewHolder(holder,position);
            else holder.updatePlayback(selected, false);
        }
        void updateVisiblePlayback(RecyclerView view) {
            for (int i=0;i<view.getChildCount();i++) {
                RecyclerView.ViewHolder holder=view.getChildViewHolder(view.getChildAt(i));
                if (holder instanceof SongAdapter.Holder) {
                    SongAdapter.Holder h=(SongAdapter.Holder)holder;
                    if (h.song!=null) {
                        boolean selected=isCurrent(h.song);
                        int position=h.getBindingAdapterPosition();
                        if (selected != h.indicator.current && position != RecyclerView.NO_POSITION) onBindViewHolder(h, position);
                        else h.updatePlayback(selected, false);
                    }
                }
            }
        }
    }

    private static final int[] PORTRAITS = {
        R.drawable.artist_01, R.drawable.artist_02, R.drawable.artist_03, R.drawable.artist_04, R.drawable.artist_05,
        R.drawable.artist_06, R.drawable.artist_07, R.drawable.artist_08, R.drawable.artist_09, R.drawable.artist_10,
        R.drawable.artist_11, R.drawable.artist_12, R.drawable.artist_13, R.drawable.artist_14, R.drawable.artist_15,
        R.drawable.artist_16, R.drawable.artist_17, R.drawable.artist_18, R.drawable.artist_19, R.drawable.artist_20,
        R.drawable.artist_21, R.drawable.artist_22, R.drawable.artist_23, R.drawable.artist_24, R.drawable.artist_25,
        R.drawable.artist_26, R.drawable.artist_27, R.drawable.artist_28, R.drawable.artist_29, R.drawable.artist_30,
        R.drawable.artist_31, R.drawable.artist_32, R.drawable.artist_33, R.drawable.artist_34, R.drawable.artist_35,
        R.drawable.artist_36, R.drawable.artist_37, R.drawable.artist_38, R.drawable.artist_39, R.drawable.artist_40,
        R.drawable.artist_41, R.drawable.artist_42, R.drawable.artist_43, R.drawable.artist_44, R.drawable.artist_45,
        R.drawable.artist_46, R.drawable.artist_47, R.drawable.artist_48, R.drawable.artist_49, R.drawable.artist_50,
        R.drawable.artist_51, R.drawable.artist_52, R.drawable.artist_53, R.drawable.artist_54, R.drawable.artist_55,
        R.drawable.artist_56, R.drawable.artist_57, R.drawable.artist_58, R.drawable.artist_59, R.drawable.artist_60,
        R.drawable.artist_61, R.drawable.artist_62, R.drawable.artist_63, R.drawable.artist_64, R.drawable.artist_65,
        R.drawable.artist_66, R.drawable.artist_67, R.drawable.artist_68, R.drawable.artist_69, R.drawable.artist_70,
        R.drawable.artist_71, R.drawable.artist_72, R.drawable.artist_73, R.drawable.artist_74, R.drawable.artist_75,
        R.drawable.artist_76, R.drawable.artist_77, R.drawable.artist_78, R.drawable.artist_79, R.drawable.artist_80,
        R.drawable.artist_81, R.drawable.artist_82, R.drawable.artist_83, R.drawable.artist_84, R.drawable.artist_85,
        R.drawable.artist_86, R.drawable.artist_87, R.drawable.artist_88, R.drawable.artist_89, R.drawable.artist_90,
        R.drawable.artist_91, R.drawable.artist_92, R.drawable.artist_93, R.drawable.artist_94, R.drawable.artist_95,
        R.drawable.artist_96, R.drawable.artist_97, R.drawable.artist_98, R.drawable.artist_99, R.drawable.artist_100,
        R.drawable.artist_101, R.drawable.artist_102, R.drawable.artist_103, R.drawable.artist_104, R.drawable.artist_105,
        R.drawable.artist_106, R.drawable.artist_107, R.drawable.artist_108, R.drawable.artist_109, R.drawable.artist_110,
        R.drawable.artist_111, R.drawable.artist_112, R.drawable.artist_113, R.drawable.artist_114, R.drawable.artist_115,
        R.drawable.artist_116, R.drawable.artist_117, R.drawable.artist_118, R.drawable.artist_119, R.drawable.artist_120,
        R.drawable.artist_121, R.drawable.artist_122, R.drawable.artist_123, R.drawable.artist_124, R.drawable.artist_125,
        R.drawable.artist_126, R.drawable.artist_127, R.drawable.artist_128, R.drawable.artist_129, R.drawable.artist_130,
        R.drawable.artist_131, R.drawable.artist_132, R.drawable.artist_133, R.drawable.artist_134, R.drawable.artist_135
    };

    // Crop to the largest displayed square once, before uploading the cached bitmap.
    private Bitmap artistBitmap(int index, int side) {
        int id = PORTRAITS[index];
        Bitmap cached = artistImages.get(id);
        if (cached != null) return cached;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeResource(getResources(), id, options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.min(options.outWidth, options.outHeight) / options.inSampleSize >= 2 * side)
            options.inSampleSize *= 2;
        Bitmap source = BitmapFactory.decodeResource(getResources(), id, options);
        if (source == null) return null;
        Bitmap square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        float factor = (float) side / Math.min(source.getWidth(), source.getHeight());
        float align = index < 20 && index != 6 ? .5f : .12f;
        Canvas canvas = new Canvas(square);
        canvas.translate((side - source.getWidth() * factor) / 2, (side - source.getHeight() * factor) * align);
        canvas.scale(factor, factor);
        canvas.drawBitmap(source, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
        square.prepareToDraw();
        artistImages.put(id, square);
        return square;
    }

    private void loadArtistImage(ImageView view, int index) {
        view.setTag(index);
        Bitmap cached = artistImages.get(PORTRAITS[index]);
        view.setImageBitmap(cached);
        if (cached != null) return;
        int side = Math.max(1, pt(COVER_IMAGE));
        imageIo.execute(() -> {
            Bitmap bitmap = artistBitmap(index, side);
            uiHandler.post(() -> {
                if (!isDestroyed() && Integer.valueOf(index).equals(view.getTag())) view.setImageBitmap(bitmap);
            });
        });
    }

    private void drawCoverCard(Canvas canvas, Paint paint, int width, int height, boolean focused) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(focused ? FOCUS_SURFACE : 0xff1b1e20);
        canvas.drawRoundRect(0, 0, width, height, pt(12), pt(12), paint);
        if (focused) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(pt(2));
            paint.setColor(FOCUS_ACCENT);
            canvas.drawRoundRect(pt(1), pt(1), width - pt(1), height - pt(1), pt(12), pt(12), paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private final class ArtistCard extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final int side = Math.max(1, pt(COVER_IMAGE));
        private volatile int index = -1;
        private android.graphics.BitmapShader portraitShader;

        private void setPortrait(Bitmap image) {
            portraitShader = image == null ? null : new android.graphics.BitmapShader(image,
                    android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
            invalidate();
        }

        ArtistCard() {
            super(MainActivity.this);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(pt(20));
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            setOnFocusChangeListener((v, focused) -> invalidate());
        }

        void bind(int position) {
            index = position;
            setContentDescription(ArtistCatalog.NAMES[position] + "，查看歌曲");
            setPortrait(artistImages.get(PORTRAITS[position]));
            if (portraitShader != null) return;
            imageIo.execute(() -> {
                if (index != position) return;
                Bitmap result = artistBitmap(position, side);
                uiHandler.post(() -> {
                    if (index == position && !isDestroyed()) {
                        setPortrait(result);
                    }
                });
            });
        }

        @Override protected void onDraw(Canvas canvas) {
            if (index < 0) return;
            drawCoverCard(canvas, paint, getWidth(), getHeight(), isFocused());
            if (portraitShader != null) {
                canvas.save();
                canvas.translate(pt(COVER_INSET), pt(COVER_INSET));
                paint.setShader(portraitShader);
                canvas.drawRoundRect(0, 0, side, side, pt(COVER_RADIUS), pt(COVER_RADIUS), paint);
                paint.setShader(null);
                canvas.restore();
            }
            paint.setColor(WHITE);
            canvas.drawText(ArtistCatalog.NAMES[index], getWidth() / 2f,
                    pt(239) - (paint.ascent() + paint.descent()) / 2f, paint);
        }
        void recycle() {
            index = -1;
            portraitShader = null;
        }
    }

    private final class ArtistAdapter extends RecyclerView.Adapter<ArtistAdapter.Holder> {
        final class Holder extends RecyclerView.ViewHolder {
            final ArtistCard card;
            Holder(ArtistCard view) {
                super(view); card=view;
                card.setFocusable(true);card.setFocusableInTouchMode(true);card.setClickable(true);
                card.setDefaultFocusHighlightEnabled(false);
                card.setOnTouchListener((v,event)->{
                    if(event.getActionMasked()==MotionEvent.ACTION_DOWN) v.requestFocusFromTouch();
                    return false;
                });
                card.setOnClickListener(v->{
                    int position=getBindingAdapterPosition();if(position==RecyclerView.NO_POSITION)return;
                    selectedArtist=position;artistOrigin="recommend";page="artist";startBrowse(ArtistCatalog.NAMES[position],"artist-list");
                });
            }
        }
        @NonNull @Override public Holder onCreateViewHolder(@NonNull android.view.ViewGroup parent,int type) {
            ArtistCard card=new ArtistCard();card.setLayoutParams(new RecyclerView.LayoutParams(pt(COVER_WIDTH),pt(COVER_HEIGHT)));return new Holder(card);
        }
        @Override public int getItemCount(){return ArtistCatalog.NAMES.length;}
        @Override public void onBindViewHolder(@NonNull Holder holder,int position){
            holder.card.bind(position);
        }
        @Override public void onViewRecycled(@NonNull Holder holder) {
            holder.card.recycle();
            super.onViewRecycled(holder);
        }
    }

    private final class SearchArtistAdapter extends RecyclerView.Adapter<SearchArtistAdapter.Holder> {
        final class Holder extends RecyclerView.ViewHolder {
            final FrameLayout row; final ImageView image; final TextView name;
            Holder(FrameLayout view) {
                super(view); row = view; applySongRowBackground(row, false);
                image = new ImageView(MainActivity.this); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                GradientDrawable circle = new GradientDrawable(); circle.setShape(GradientDrawable.OVAL); circle.setColor(0xff30373b);
                image.setBackground(circle); image.setClipToOutline(true); add(row, image, 18, 18, 72, 72);
                name = label(row, "", 23, WHITE, false, 108, 0, 1200, 108);
                row.setFocusable(true); row.setFocusableInTouchMode(true); row.setClickable(true);
                row.setDefaultFocusHighlightEnabled(false);
                row.setOnTouchListener((v,event)->{ if (event.getActionMasked()==MotionEvent.ACTION_DOWN) v.requestFocusFromTouch(); return false; });
                row.setOnFocusChangeListener((v,focused)->applySongRowBackground(row, focused));
                row.setOnKeyListener((v,key,event)->{
                    if (event.getAction()!=KeyEvent.ACTION_DOWN) return false;
                    int position=getBindingAdapterPosition(); if (position==RecyclerView.NO_POSITION) return true;
                    if (key==KeyEvent.KEYCODE_DPAD_UP && position==0) {
                        View tab=root.findViewWithTag("search-artists"); if (tab!=null) tab.requestFocus(); return true;
                    }
                    if (key==KeyEvent.KEYCODE_DPAD_DOWN && position==getItemCount()-1) return true;
                    if (key==KeyEvent.KEYCODE_DPAD_LEFT) { View nav=root.findViewWithTag("nav-search"); if (nav!=null) nav.requestFocus(); return true; }
                    return key==KeyEvent.KEYCODE_DPAD_RIGHT;
                });
                row.setOnClickListener(v->{
                    int position=getBindingAdapterPosition(); if (position==RecyclerView.NO_POSITION) return;
                    selectedArtist=searchArtistMatches.get(position); searchArtistReturnPosition=position;
                    artistOrigin="search"; hideKeyboard(); page="artist";
                    startBrowse(ArtistCatalog.NAMES[selectedArtist],"artist-list");
                });
            }
        }
        @NonNull @Override public Holder onCreateViewHolder(@NonNull android.view.ViewGroup parent,int type) {
            FrameLayout row=new FrameLayout(MainActivity.this);
            row.setLayoutParams(new RecyclerView.LayoutParams(pt(1530),pt(108))); return new Holder(row);
        }
        @Override public int getItemCount(){ return searchArtistMatches.size(); }
        @Override public void onBindViewHolder(@NonNull Holder holder,int position) {
            int index=searchArtistMatches.get(position); String name=ArtistCatalog.NAMES[index];
            holder.name.setText(name); holder.row.setContentDescription(name+"，查看歌曲");
            loadArtistImage(holder.image,index);
        }
        @Override public void onViewRecycled(@NonNull Holder holder) {
            holder.image.setTag(null); holder.image.setImageDrawable(null); super.onViewRecycled(holder);
        }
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
        if (focus) d.setStroke(pt(2), FOCUS_ACCENT);
        return d;
    }
    private InsetDrawable songRowBackground(boolean focused) {
        return new InsetDrawable(shape(focused ? FOCUS_SURFACE : 0xff1b1e20, 10), 0, pt(6), 0, pt(6));
    }
    private void applySongRowBackground(FrameLayout row, boolean focused) {
        row.setBackground(songRowBackground(focused));
        row.setPadding(0, 0, 0, 0);
    }
    private void add(FrameLayout parent, View v, int x, int y, int width, int height) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(pt(width), pt(height));
        if (parent == root && !page.equals("player") && x >= 310 && y >= 100) { x += 25; y -= 75; }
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
        b.setDefaultFocusHighlightEnabled(false);
        b.setOnTouchListener((v,event) -> {
            if(event.getActionMasked()==MotionEvent.ACTION_DOWN) v.requestFocusFromTouch();
            return false;
        });
        b.setBackground(outlined(color, 13, false));
        b.setOnFocusChangeListener((v, focus) -> b.setBackground(outlined(focus ? FOCUS_SURFACE : color, 10, focus)));
        b.setOnClickListener(v -> action.run());
        add(parent, b, x, y, w, h);
        if (id.equals(wanted)) desiredFocus = b;
        return b;
    }
    private final Runnable recoverFocus = () -> {
        if (!activityStarted || !hasWindowFocus() || isFinishing() || isDestroyed() || micDialog != null) return;
        if (root.hasFocus() && !root.isFocused()) return;
        if (drawer) {
            View close = root.findViewWithTag("q-close");
            if (close != null) close.requestFocus();
            return;
        }
        if (page.equals("player")) {
            if (controlsVisible && playerControls != null) {
                View pause = playerControls.findViewWithTag("pause");
                if (pause != null) pause.requestFocus();
            }
            return;
        }
        if (page.equals("detail")) {
            View add = root.findViewWithTag("add");
            if (add != null && add.requestFocus()) return;
        }
        if (page.equals("search") && searchResults != null) focusSearchResults();
        if (!root.hasFocus() || root.isFocused()) focusPageContent();
        if (!root.hasFocus() || root.isFocused()) {
            View nav = root.findViewWithTag("nav-" + (page.equals("artist") ? artistOrigin : page));
            if (nav != null) nav.requestFocus();
        }
    };
    private void scheduleFocusRecovery() {
        uiHandler.removeCallbacks(recoverFocus);
        uiHandler.post(recoverFocus);
    }
    // Keep the output attached when switching between the stage and fullscreen.
    private void preparePlaybackSurface(boolean rebuild) {
        if (!rebuild && (playbackSurface!=null || !localPlayer.hasSource())) return;
        if (!localPlayer.hasSource()) {
            root.removeAllViews();
            playbackSurface=null;
            return;
        }
        boolean fullscreen=page.equals("player");
        boolean stage=page.equals("home");
        int width=pt(fullscreen?1920:900), height=pt(fullscreen?1080:506);
        int left=insetX+pt(fullscreen?0:335), top=insetY+pt(fullscreen?0:75);
        if (playbackSurface==null) {
            if (rebuild) root.removeAllViews();
            playbackSurface=new SurfaceView(this);
            playbackSurface.getHolder().setFixedSize(pt(1920),pt(1080));
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(width,height);
            lp.leftMargin=left;
            lp.topMargin=top;
            root.addView(playbackSurface,0,lp);
            localPlayer.attach(playbackSurface);
        } else {
            root.removeViews(1,root.getChildCount()-1);
            FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)playbackSurface.getLayoutParams();
            if ((fullscreen || stage) && (lp.width!=width || lp.height!=height)) {
                lp.width=width;
                lp.height=height;
                lp.leftMargin=left;
                lp.topMargin=top;
                playbackSurface.setLayoutParams(lp);
            }
        }
        if (!fullscreen) {
            playbackSurface.setOnClickListener(null);
            playbackSurface.setClickable(false);
        }
        if (!fullscreen && !stage) {
            View cover=new View(this);
            cover.setBackgroundColor(BG);
            cover.setClickable(true);
            root.addView(cover,1,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT));
        }
    }
    private void render(String wanted) {
        discoveryPanel = null;
        localVideos.detach();
        if (!page.equals("home")) resetExitPrompt();
        if (pendingSidebarTab != null) { uiHandler.removeCallbacks(pendingSidebarTab); pendingSidebarTab = null; }
        cancelRecommendSwitch();
        if (pendingSearchTab != null) { uiHandler.removeCallbacks(pendingSearchTab); pendingSearchTab = null; }
        recommendTabs=null; recommendPanel=null;
        homeMics = null;
        resultsLoading = playbackLoading = null;
        preparePlaybackSurface(true); desiredFocus = null; searchInput=null;searchResults=null;
        browseGrid=null; browseAdapter=null; artistGrid=null; searchArtistGrid=null; favoriteGrid=null; favoriteAdapter=null; browseStatusView=null; browseRetry=null; homeQueue=null; homeQueueGrid=null; homeStatus=null;
        playerControls=null; playerTitleView=null; playerSubtitleView=null; playerStatusView=null; progressText=null; timeline=null;
        lyricView=null; detailLyricsView=null; detailSingableView=null;
        if ("player".equals(page)) player(wanted); else {
            sidebar(wanted);
            switch (page) {
                case "home": home(wanted); break;
                case "search": search(wanted); break;
                case "recommend": recommend(wanted); break;
                case "artist": artistSongs(wanted); break;
                case "detail": detail(wanted); break;
                case "local": add(root,localVideos.create(scale),335,0,1524,1080); break;
                case "my": my(wanted); break;
                case "discover":
                    if (discovery == null) discovery = new DiscoverySession(this, BuildConfig.DISCOVERY_ORIGIN, BuildConfig.DISCOVERY_SIGNERS);
                    discoveryPanel = new DiscoveryPanel(this, discovery, scale,
                            () -> {
                                View item = root.findViewWithTag("nav-discover");
                                if (item != null) item.requestFocus();
                            }, new DiscoveryStyle(FOCUS_ACCENT, WHITE, MUTED, 0xff20212b, FOCUS_SURFACE,
                                    COVER_IMAGE, COVER_RADIUS, COVER_COLUMNS, Typeface.DEFAULT,
                                    new DiscoveryCard(COVER_WIDTH, COVER_HEIGHT, COVER_GAP, this::drawCoverCard)));
                    add(root, discoveryPanel, 335, 0, 1524, 1080);
                    break;
                case "settings": settings(wanted); break;
                default: home(wanted); break;
            }
        }
        if (drawer) drawQueue(wanted);
        if (desiredFocus != null) desiredFocus.requestFocus();
        if (!root.hasFocus() || root.isFocused()) scheduleFocusRecovery();
    }
    private void navigate(String target) {
        if (directEntry != null && !directEntry.page.equals(target)) directEntry = null;
        queryGeneration++;
        if(page.equals("search") && !target.equals("search")) {
            hideKeyboard();
            if (pendingSearchInput != null) { uiHandler.removeCallbacks(pendingSearchInput); pendingSearchInput = null; }
        }
        page = target; drawer = false;
        String focus="nav-" + target;
        if (target.equals("recommend") && recommendIndex != 1) startBrowse("", focus);
        else if (target.equals("search")) {
            if (query.trim().isEmpty()) {
                resetBrowseResults(); browseIsSearchData=false; browseMessage="输入歌名或歌手开始搜索";
                searchArtistMatches.clear(); searchArtistQuery=""; searchArtistMessage="输入歌手名或拼音开始搜索";
            }
            render(focus);
            if (!query.trim().isEmpty()) requestSearch("");
        }
        else render(focus);
    }
    private void sidebar(String wanted) {
        box(root, 0xff101016, 0, 0, 0, 273, 1080);
        box(root, 0xff23272b, 0, 272, 0, 1, 1080);
        label(root, "♪  唱 点", 35, WHITE, true, 39, 44, 180, 60);
        String[][] nav = {{"search", "搜索"}, {"home", "唱一唱"}, {"recommend", "推荐"}, {"local", "本地"}, {"my", "我的"}, {"discover", "发现"}, {"settings", "设置"}};
        int[] icons = {R.drawable.nav_search, R.drawable.nav_sing, R.drawable.nav_recommend, R.drawable.player_folder, R.drawable.nav_favorite, R.drawable.nav_discover, R.drawable.nav_settings};
        ColorStateList navColors = new ColorStateList(new int[][]{{android.R.attr.state_focused}, {android.R.attr.state_activated}, {}},
                new int[]{FOCUS_ACCENT, FOCUS_ACCENT, 0xff969696});
        for (int i=0; i<nav.length; i++) {
            final int index = i;
            final String target = nav[i][0];
            int y = i == nav.length-1 ? 952 : 170 + i * 82;
            boolean active = page.equals(target) || (page.equals("artist") && target.equals(artistOrigin));
            TextView navButton = button(root, nav[i][1], "nav-" + target, 27, y, 228, 65,
                    0xff101016, 23, () -> {
                        if (page.equals("artist") || page.equals("detail")) showReturnHint();
                        else navigate(target);
                    }, wanted);
            if (page.equals("artist") || page.equals("detail")) navButton.setFocusable(false);
            Drawable icon = getResources().getDrawable(icons[i], getTheme()).mutate();
            icon.setBounds(0, 0, pt(27), pt(27));
            navButton.setCompoundDrawables(icon, null, null, null);
            navButton.setCompoundDrawablePadding(pt(15)); navButton.setCompoundDrawableTintList(navColors);
            navButton.setTextColor(navColors);
            navButton.setContentDescription(nav[i][1]);
            navButton.setOnFocusChangeListener(null);
            StateListDrawable background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_focused}, outlined(FOCUS_SURFACE, 10, true));
            background.addState(new int[]{android.R.attr.state_activated}, shape(0xff262f36, 10));
            background.addState(new int[]{}, shape(0xff101016, 10));
            navButton.setBackground(background);
            navButton.setActivated(active && !isSidebarItem(root.findFocus()));
            navButton.setOnKeyListener((v, key, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int next = index + (key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                    if (next >= 0 && next < nav.length) {
                        View item = root.findViewWithTag("nav-" + nav[next][0]);
                        if (item != null) item.requestFocus();
                    }
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (!page.equals(target) && !(page.equals("artist") && target.equals(artistOrigin))) {
                        navigate(target);
                        root.post(() -> { if (page.equals(target)) focusPageContent(); });
                    } else focusPageContent();
                    return true;
                }
                return false;
            });
        }
    }
    private boolean focusSongGrid(VerticalGridView grid) {
        if (grid == null || grid.getAdapter() == null || grid.getAdapter().getItemCount() == 0) return false;
        ((SongAdapter) grid.getAdapter()).preferredAction = "row-play";
        int selected = Math.max(0, grid.getSelectedPosition());
        RecyclerView.ViewHolder holder = grid.findViewHolderForAdapterPosition(selected);
        if (holder != null) {
            View play = holder.itemView.findViewWithTag("row-play");
            if (play != null && play.requestFocus()) return true;
        }
        return grid.requestFocus();
    }
    private void focusPageContent() {
        View target = null;
        switch (page) {
            case "search": target = searchInput; break;
            case "recommend": target = recommendTabs; break;
            case "artist": if (focusSongGrid(browseGrid)) return; target = browseRetry; break;
            case "local": localVideos.focus(); return;
            case "my": if (focusSongGrid(favoriteGrid)) return; break;
            case "discover": if (discoveryPanel != null) discoveryPanel.enter(); return;
            case "settings": target = root.findViewWithTag("setting-0"); break;
            case "home":
                target = root.findViewWithTag("home-search");
                if (target == null) target = root.findViewWithTag("home-video");
                break;
        }
        if (target != null && target.isFocusable() && target.getVisibility() == View.VISIBLE) target.requestFocus();
    }
    private void heading(String title, String sub) {
        label(root, title, 38, WHITE, true, 310, 122, 1000, 57);
        label(root, sub, 20, MUTED, false, 310, 185, 1350, 35);
    }
    private void home(String wanted) {
        if (!localPlayer.hasSource()) {
            ImageView art=new ImageView(this); art.setImageResource(R.drawable.stage); art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            add(root,art,310,150,900,506);
            if (playingSong == null) {
                label(root,"舞台已经准备好",32,WHITE,true,360,348,800,55).setGravity(Gravity.CENTER);
                label(root,"选择一首想唱的歌",21,0xffd0d9d4,false,360,411,800,40).setGravity(Gravity.CENTER);
            }
        }
        if (playingSong != null || localPlayer.hasSource()) {
            // Keep focus and touch on the stage without changing the shared video surface.
            View stage = new View(this);
            stage.setTag("home-video");
            stage.setContentDescription("全屏播放");
            stage.setFocusable(true);
            stage.setFocusableInTouchMode(true);
            stage.setDefaultFocusHighlightEnabled(false);
            GradientDrawable border = new GradientDrawable();
            border.setStroke(pt(5), FOCUS_ACCENT);
            stage.setOnFocusChangeListener((v, focused) -> v.setBackground(focused ? border : null));
            stage.setOnClickListener(v -> openPlayer());
            add(root, stage, 310, 150, 900, 506);
            if ("home-video".equals(wanted)) desiredFocus = stage;
        }
        playbackLoading = loadingCard(root, 760, 403, playbackStatus == null);
        if(playingSong==null && !localPlayer.hasSource()) {
            button(root,"搜索歌曲","home-search",310,702,440,82,0xff365365,23,()->navigate("search"),wanted).setGravity(Gravity.CENTER);
            button(root,"浏览推荐","home-recommend",770,702,440,82,0xff222d38,23,()->{recommendIndex=0;navigate("recommend");},wanted).setGravity(Gravity.CENTER);
        } else {
            label(root,playingSong==null?"本地视频":playingSong.title+"  ·  "+playingSong.singer,23,WHITE,true,315,704,600,39)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END);
            homeStatus=label(root,playbackStatus,17,MUTED,false,315,745,600,31);
            homeAction("home-toggle", 938, this::togglePlayback, wanted);
            homeAction("home-next", 1032, this::skipToNext, wanted);
            if (playingSong != null) homeAction("home-heart", 1126, () -> toggleFavorite(playingSong), wanted);
            updateHomeActions();
        }
        homeMics = new MicPanel(this,scale,false,()->{
            if (micCode != null || !micConfigured() || micReconnecting()) showMic();
            else if (!micState.startsWith("正在准备")) startMic();
        },this::confirmRemovePhone);
        add(root,homeMics,310,831,900,300);
        bindHomeMicKeys();
        if (activityStarted && micSession == null && !pairingStopped) startMic();
        else updateMic();
        if ("home-mic".equals(wanted)) desiredFocus = homeMics.qrTarget;
        if (wanted != null && wanted.startsWith("mic-seat-")) {
            View seat = homeMics.findViewWithTag(wanted);
            desiredFocus = seat != null && seat.isFocusable() ? seat : homeMics.qrTarget;
        }
        homeQueue=new FrameLayout(this);
        GradientDrawable panel=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xff1d2630,0xff171d25,0xff171b22});
        panel.setCornerRadius(pt(22));
        homeQueue.setBackground(panel);
        add(root,homeQueue,1240,150,620,981);drawHomeQueue();
        uiHandler.removeCallbacks(progressTick);
        if (homeStatus != null) uiHandler.post(progressTick);
    }
    private void focusHomeQueue() {
        if (focusSongGrid(homeQueueGrid)) return;
        View action=root.findViewWithTag("queue-empty-action");
        if (action!=null) action.requestFocus();
    }
    private void homeAction(String id, int x, Runnable action, String wanted) {
        ImageView icon = new ImageView(this);
        icon.setTag(id);
        icon.setFocusableInTouchMode(true);
        icon.setDefaultFocusHighlightEnabled(false);
        icon.setPadding(pt(16),pt(16),pt(16),pt(16));
        icon.setOnClickListener(v -> action.run());
        boolean heart = id.equals("home-heart");
        icon.setColorFilter(heart ? 0xffff4059 : 0xffabbfcc);
        icon.setOnFocusChangeListener((v, focused) -> {
            icon.setBackground(focused ? shape(FOCUS_ACCENT,42) : null);
            if (!heart) icon.setColorFilter(focused ? 0xff102231 : 0xffabbfcc);
        });
        if (id.equals("home-next")) {
            icon.setImageResource(R.drawable.player_next);
            icon.setContentDescription("下一首");
        }
        add(root,icon,x,701,84,84);
        if (id.equals(wanted)) desiredFocus=icon;
    }
    private void updateHomeActions() {
        if (!page.equals("home") || root==null) return;
        ImageView toggle=root.findViewWithTag("home-toggle");
        if (toggle==null) return;
        boolean playing=localPlayer.isPlaying();
        toggle.setImageResource(playing ? R.drawable.player_pause : R.drawable.player_play);
        toggle.setContentDescription(playing ? "暂停" : "播放");
        ImageView heart=root.findViewWithTag("home-heart");
        if (heart!=null && playingSong!=null) {
            boolean saved=songIndex(favorites,playingSong)>=0;
            heart.setImageResource(saved ? R.drawable.song_action_favorite_filled : R.drawable.song_action_favorite);
            heart.setContentDescription(saved ? "取消收藏" : "收藏");
        }
        TextView state=root.findViewWithTag("queue-current-state");
        if (state!=null) state.setText(currentSongState());
    }
    private String currentSongState() {
        if (localPlayer.isPlaying()) return "正在播放";
        if (localPlayer.isPaused()) return "已暂停";
        return localPlayer.isFailed() || playbackStatusColor()==BAD ? "播放失败" : "当前播放";
    }
    private void bindHomeMicKeys() {
        View stage=root.findViewWithTag("home-video");
        String[] controls = stage==null ? new String[]{"home-search","home-recommend"}
                : playingSong==null ? new String[]{"home-toggle","home-next"}
                : new String[]{"home-toggle","home-next","home-heart"};
        View first = root.findViewWithTag(controls[0]);
        View nav = root.findViewWithTag("nav-home");
        View code = homeMics.qrTarget;
        if (stage!=null) stage.setOnKeyListener((v,key,event)->{
            if (event.getAction()!=KeyEvent.ACTION_DOWN) return false;
            if (key==KeyEvent.KEYCODE_DPAD_DOWN) return first.requestFocus();
            if (key==KeyEvent.KEYCODE_DPAD_LEFT) return nav.requestFocus();
            if (key==KeyEvent.KEYCODE_DPAD_RIGHT) { focusHomeQueue(); return true; }
            return key==KeyEvent.KEYCODE_DPAD_UP;
        });
        View.OnKeyListener toPanel = (v,key,event)->{
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) return code.requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_UP) {
                if (stage!=null) stage.requestFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && controls[controls.length-1].equals(v.getTag())) {
                focusHomeQueue();
                return true;
            }
            return key == KeyEvent.KEYCODE_DPAD_LEFT && v == first && nav.requestFocus();
        };
        for (String tag : controls) root.findViewWithTag(tag).setOnKeyListener(toPanel);
        code.setOnKeyListener((v,key,event)->{
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_UP) return first.requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) return nav.requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (!homeMics.focusFirstPhone()) focusHomeQueue();
                return true;
            }
            return key == KeyEvent.KEYCODE_DPAD_DOWN;
        });
    }
    private VerticalGridView songGrid(List<CatalogStore.Song> songs, int width, boolean pageable) {
        VerticalGridView grid = new VerticalGridView(this);
        grid.setDefaultFocusHighlightEnabled(false);
        grid.setNumColumns(1); grid.setHasFixedSize(true); grid.setItemViewCacheSize(8);
        grid.setItemAnimator(null);
        grid.getRecycledViewPool().setMaxRecycledViews(0, 10);
        grid.setWindowAlignment(VerticalGridView.WINDOW_ALIGN_LOW_EDGE);
        grid.setClipChildren(false); grid.setClipToPadding(false);
        SongAdapter adapter = new SongAdapter(songs, width); grid.setAdapter(adapter);
        new ListCursor(grid);
        if (pageable) { browseGrid = grid; browseAdapter = adapter; }
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView view, int dx, int dy) {
                if (!pageable || view != browseGrid || dy <= 0 || browseLoading || !browseHasMore) return;
                int last = -1;
                for (int i = 0; i < view.getChildCount(); i++) last = Math.max(last, view.getChildAdapterPosition(view.getChildAt(i)));
                if (last >= songs.size() - 4) loadBrowsePage();
            }
        });
        return grid;
    }
    private void drawHomeQueue() {
        if (homeQueue == null) return;
        boolean hadFocus = homeQueue.hasFocus(); int position = 0;
        if (hadFocus && homeQueueGrid != null) {
            View focus = homeQueueGrid.findFocus();
            if (focus != null) {
                View item = homeQueueGrid.findContainingItemView(focus);
                if (item != null) position = Math.max(0, homeQueueGrid.getChildAdapterPosition(item));
            }
        }
        final int previousPosition = position;
        homeQueue.removeAllViews();
        homeQueueGrid = null;
        ArrayList<CatalogStore.Song> waiting = new ArrayList<>();
        for (CatalogStore.Song song : queue) if (!isCurrent(song)) waiting.add(song);
        ImageView listIcon=new ImageView(this);
        listIcon.setImageResource(R.drawable.player_queue);
        listIcon.setColorFilter(FOCUS_ACCENT);
        add(homeQueue,listIcon,32,33,34,34);
        label(homeQueue,"已点列表",29,WHITE,true,80,22,300,56);
        if (!waiting.isEmpty()) {
            TextView count=label(homeQueue,waiting.size()+" 首待唱",20,FOCUS_ACCENT,false,437,28,151,44);
            count.setTag("home-count");
            count.setGravity(Gravity.CENTER);
            count.setBackground(shape(0xff2c3d4c,22));
        }
        box(homeQueue,0x1affffff,1,32,98,556,2);
        boolean active = playingSong!=null || localPlayer.hasSource();
        int listTop = active ? 266 : 106;
        if (active) {
            box(homeQueue,0xff263a49,16,25,120,570,132);
            label(homeQueue,currentSongState(),20,FOCUS_ACCENT,true,48,132,520,32).setTag("queue-current-state");
            label(homeQueue,playingSong==null?"本地视频":playingSong.title,26,WHITE,true,48,164,520,43)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (playingSong!=null) label(homeQueue,playingSong.singer,20,0xffbacad6,false,48,207,520,32)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        if (waiting.isEmpty()) {
            if (!queueReady && !queueFailed) { loadingCard(homeQueue,310,502,true); return; }
            if (!active) {
                ImageView record=new ImageView(this);
                record.setImageResource(R.drawable.queue_record);
                add(homeQueue,record,125,293,370,194);
            }
            label(homeQueue,queueFailed?"已点列表读取失败":"还没有待唱歌曲",30,WHITE,true,20,515,580,52)
                    .setGravity(Gravity.CENTER);
            label(homeQueue,queueFailed?"请重试，已点歌曲会保留":"选中歌曲旁的 ＋ 即可加入列表",21,0xffaab8c6,false,20,578,580,40)
                    .setGravity(Gravity.CENTER);
            TextView action=button(homeQueue,queueFailed?"重新加载":"去点歌","queue-empty-action",
                    198,660,224,68,0xff304353,23,()->{
                        if (queueFailed) {
                            queueFailed=false;
                            restoreQueue();
                            drawHomeQueue();
                        } else navigate("search");
                    },"");
            action.setGravity(Gravity.CENTER);
            action.setPadding(0,0,0,0);
            action.setOnKeyListener((v,key,event)->{
                if (event.getAction()!=KeyEvent.ACTION_DOWN) return false;
                if (key==KeyEvent.KEYCODE_DPAD_LEFT) {
                    View previous=root.findViewWithTag(root.findViewWithTag("home-video")==null?"home-recommend":"home-video");
                    if (previous!=null) previous.requestFocus();
                    return true;
                }
                return key==KeyEvent.KEYCODE_DPAD_RIGHT || key==KeyEvent.KEYCODE_DPAD_UP || key==KeyEvent.KEYCODE_DPAD_DOWN;
            });
            if (hadFocus) action.requestFocus();
            return;
        }
        homeQueueGrid = songGrid(waiting, 570, false);
        homeQueueGrid.setWindowAlignment(VerticalGridView.WINDOW_ALIGN_BOTH_EDGE);
        add(homeQueue, homeQueueGrid, 25, listTop, 570, 970-listTop);
        if (hadFocus) homeQueueGrid.post(() -> {
            if (homeQueueGrid != null && page.equals("home")) {
                homeQueueGrid.setSelectedPosition(Math.min(previousPosition, waiting.size() - 1));
                homeQueueGrid.requestFocus();
            }
        });
    }

    private void resetBrowseResults() {
        browseSongs.clear();
        browseOrder.clear();
        browseCached = browseNeedsNextPage = browseLoading = browseHasMore = false;
        browseNextPage = 1;
    }
    private void startBrowse(String value, String wanted) {
        queryGeneration++;
        browseIsSearchData = page.equals("search");
        browseQuery = value == null ? "" : value.trim();
        resetBrowseResults();
        browseHasMore = true;
        waitingForSearch = false;
        browseMessage = page.equals("search") && browseQuery.isEmpty() ? "输入歌名或歌手开始搜索" : "";
        if (page.equals("search") && searchResults != null) drawSearchResults(wanted);
        else if (page.equals("recommend") && recommendPanel != null) showRecommendContent(wanted);
        else render(wanted);
        if (!(page.equals("search") && browseQuery.isEmpty())) loadBrowsePage();
    }
    private void loadBrowsePage() {
        if (browseLoading || !browseHasMore) return;
        final int generation = queryGeneration, requestedPage = browseNextPage;
        final String requestedQuery = browseQuery, requestedScreen = page;
        final int rankId = requestedScreen.equals("recommend") ? ChartTab.ALL[recommendIndex].id : 0;
        browseNeedsNextPage = false;
        browseLoading = true; browseMessage = ""; updateBrowseStatus();
        io.execute(() -> {
            if (generation != queryGeneration) return;
            SongSearch.Result result=songSearch.load(requestedQuery,requestedPage,rankId,requestedScreen.equals("artist"));
            if (generation != queryGeneration) return;
            final boolean online=result.online;
            final int sourceCount=result.rawCount;
            final List<CatalogStore.Song> loaded=result.songs;
            cacheMediaFor(loaded);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || generation != queryGeneration || !page.equals(requestedScreen)) return;
                boolean replaceCache = browseCached && online && requestedPage == 1;
                if (replaceCache) {
                    browseSongs.clear();
                    browseOrder.clear();
                }
                int oldSize = browseSongs.size();
                boolean limited = online && sourceCount >= PAGE_SIZE && requestedPage >= MAX_BROWSE_PAGES;
                if (online) {
                    browseOrder.append(browseSongs, loaded, sourceCount < PAGE_SIZE || limited);
                } else if (requestedPage == 1 && oldSize == 0) {
                    // An offline snapshot is separate from the live pagination cursor.
                    new BrowseOrder().append(browseSongs, loaded, true);
                }
                int added = browseSongs.size() - oldSize;
                browseLoading = false;
                if (online) browseNextPage = requestedPage + 1;
                browseCached = !online && requestedPage == 1 && !browseSongs.isEmpty();
                browseHasMore = online && sourceCount >= PAGE_SIZE && !limited;
                int firstScreen = (browsePanelHeight + 107) / 108;
                browseNeedsNextPage = browseHasMore && (added <= 0 || browseSongs.size() < firstScreen);
                if (!online) browseMessage = browseSongs.isEmpty() ? "加载失败，请重试" : "网络不可用，可重试";
                else if (limited) browseMessage = "结果较多，请缩小搜索范围";
                else browseMessage = browseSongs.isEmpty() && !browseHasMore ? "没有找到歌曲" : "";
                if (browseAdapter != null) {
                    if (replaceCache) browseAdapter.notifyDataSetChanged();
                    else if (added > 0) browseAdapter.notifyItemRangeInserted(oldSize, added);
                }
                if (browseNeedsNextPage && activityStarted) loadBrowsePage();
                else updateBrowseStatus();
                if (requestedScreen.equals("artist") && oldSize==0 && browseGrid!=null
                        && (!browseSongs.isEmpty() || !browseHasMore)) {
                    VerticalGridView grid=browseGrid;
                    grid.post(() -> {
                        if (grid==browseGrid && page.equals("artist") && !drawer && micDialog==null && !grid.hasFocus())
                            focusPageContent();
                    });
                }
                if (rankId != 0 && enterChartWhenReady && (!browseSongs.isEmpty() || !browseHasMore)) {
                    enterChartWhenReady = false;
                    HorizontalGridView tabs = recommendTabs;
                    tabs.post(() -> {
                        if (tabs == recommendTabs && tabs.hasFocus() && generation == queryGeneration
                                && tabs.getSelectedPosition() == recommendIndex) focusRecommendList();
                    });
                }
            });
        });
    }
    private void updateBrowseStatus() {
        if (resultsLoading != null) resultsLoading.setLoading(browseSongs.isEmpty() &&
                (browseLoading || (page.equals("search") && waitingForSearch)));
        if (browseStatusView != null) browseStatusView.setText(browseMessage);
        boolean failed = !browseLoading && (browseMessage.contains("失败") || browseMessage.contains("网络不可用"));
        boolean bottomNotice = !browseSongs.isEmpty() && !browseLoading && !browseMessage.isEmpty();
        if (browseStatusView != null) {
            browseStatusView.setVisibility(browseSongs.isEmpty() || bottomNotice ? View.VISIBLE : View.INVISIBLE);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) browseStatusView.getLayoutParams();
            int top = pt(bottomNotice ? browsePanelHeight - 50 : 0);
            if (params.topMargin != top) { params.topMargin = top; browseStatusView.setLayoutParams(params); }
        }
        if (browseRetry != null) {
            browseRetry.setVisibility(failed ? View.VISIBLE : View.INVISIBLE);
            browseRetry.setFocusable(failed); browseRetry.setFocusableInTouchMode(failed); browseRetry.setClickable(failed);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) browseRetry.getLayoutParams();
            int top = pt(bottomNotice ? browsePanelHeight - 50 : 0);
            if (params.topMargin != top) { params.topMargin = top; browseRetry.setLayoutParams(params); }
        }
        if (browseGrid != null) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) browseGrid.getLayoutParams();
            int height = pt(browsePanelHeight - (bottomNotice ? 60 : 0));
            if (params.topMargin != 0 || params.height != height) {
                params.topMargin = 0; params.height = height; browseGrid.setLayoutParams(params);
            }
        }
    }
    private void browsePanel(FrameLayout parent, int width, int height, String wanted) {
        parent.removeAllViews();
        browsePanelHeight=height;
        browseGrid=songGrid(browseSongs,width-20,true);
        add(parent,browseGrid,0,0,width-20,height);
        resultsLoading = loadingCard(parent, width / 2, height / 2, false);
        browseStatusView=label(parent,browseMessage,18,MUTED,false,0,0,width-230,50);
        browseRetry=button(parent,"↻ 重试","browse-retry",width-180,0,165,50,0xff354046,18,()->{
            if (!browseSongs.isEmpty() && browseGrid!=null) browseGrid.requestFocus();
            browseHasMore=true; loadBrowsePage();
        },wanted);
        updateBrowseStatus();
    }
    private boolean moveTab(View current, int key, View first, View second, String nav) {
        if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (current == second) first.requestFocus();
            else root.findViewWithTag(nav).requestFocus();
        } else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (current == first) second.requestFocus();
        } else return false;
        return true;
    }

    private void recommend(String wanted) {
        heading("推荐", "发现喜欢的歌曲和歌手");
        recommendTabs = new HorizontalGridView(this);
        recommendTabs.setNumRows(1);
        recommendTabs.setRowHeight(pt(60));
        recommendTabs.setHorizontalSpacing(pt(15));
        recommendTabs.setHasFixedSize(true);
        recommendTabs.setItemAnimator(null);
        recommendTabs.setDefaultFocusHighlightEnabled(false);
        recommendTabs.setAdapter(new RecommendAdapter());
        recommendTabs.setSelectedPosition(recommendIndex);
        add(root,recommendTabs,310,240,1530,60);
        recommendPanel = new FrameLayout(this);
        add(root,recommendPanel,310,320,1550,805);
        showRecommendContent(wanted);
    }

    private void showRecommendContent(String wanted) {
        recommendPanel.removeAllViews();
        artistGrid=null; browseGrid=null; browseAdapter=null;
        resultsLoading=null; browseRetry=null; browseStatusView=null;
        if (recommendIndex == 1) {
            VerticalGridView grid = new VerticalGridView(this); artistGrid=grid; grid.setNumColumns(COVER_COLUMNS); grid.setHasFixedSize(true);
            artistPreferredColumn = -1;
            grid.setDefaultFocusHighlightEnabled(false);
            grid.setItemAnimator(null);
            grid.getRecycledViewPool().setMaxRecycledViews(0, 18);
            grid.setHorizontalSpacing(pt(COVER_GAP)); grid.setVerticalSpacing(pt(COVER_GAP)); grid.setItemViewCacheSize(12);
            grid.setClipChildren(false); grid.setClipToPadding(false); grid.setAdapter(new ArtistAdapter());
            new ListCursor(grid);
            add(recommendPanel,grid,0,15,1550,790);
            if ("artist-return".equals(wanted) && selectedArtist >= 0) grid.post(() -> {
                if (artistGrid == grid && page.equals("recommend")) { grid.setSelectedPosition(selectedArtist); grid.requestFocus(); }
            });
        } else {
            browsePanel(recommendPanel,1550,805,wanted);
        }
    }

    private void focusRecommendList() {
        if (recommendIndex == 1) {
            if (artistGrid != null) artistGrid.requestFocus();
        } else if (!focusSongGrid(browseGrid)) {
            if (browseRetry != null && browseRetry.getVisibility() == View.VISIBLE) browseRetry.requestFocus();
            else enterChartWhenReady = browseLoading;
        }
    }

    private void cancelRecommendSwitch() {
        if (pendingRecommendTab != null) uiHandler.removeCallbacks(pendingRecommendTab);
        pendingRecommendTab = null;
        enterChartWhenReady = false;
    }

    private void selectRecommendTab(int index) {
        cancelRecommendSwitch();
        if (index < 0 || recommendTabs == null || recommendIndex == index) return;
        int previous = recommendIndex;
        recommendIndex = index;
        for (int pos : new int[]{previous, index}) {
            RecyclerView.ViewHolder item = recommendTabs.findViewHolderForAdapterPosition(pos);
            if (item != null) item.itemView.setActivated(pos == index);
        }
        if (index == 1) {
            queryGeneration++;
            showRecommendContent(null);
        } else startBrowse("", null);
    }

    private final class RecommendAdapter extends RecyclerView.Adapter<RecommendAdapter.Tab> {
        final class Tab extends RecyclerView.ViewHolder {
            final TextView title;
            Tab(TextView view) {
                super(view);
                title = view;
                title.setGravity(Gravity.CENTER);
                title.setPadding(pt(24),0,pt(24),0);
                title.setMinWidth(pt(176));
                title.setLayoutParams(new RecyclerView.LayoutParams(RecyclerView.LayoutParams.WRAP_CONTENT,pt(60)));
                title.setFocusable(true);
                title.setFocusableInTouchMode(true);
                title.setDefaultFocusHighlightEnabled(false);
                android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
                bg.addState(new int[]{android.R.attr.state_focused}, outlined(FOCUS_SURFACE,10,true));
                bg.addState(new int[]{android.R.attr.state_activated}, shape(0xff262f36,10));
                bg.addState(new int[]{}, shape(0xff101019,10));
                title.setBackground(bg);
                title.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_focused}, {android.R.attr.state_activated}, {}},
                        new int[]{FOCUS_ACCENT, FOCUS_ACCENT, 0xff969696}));
                title.setOnTouchListener((v,event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) v.requestFocusFromTouch();
                    return false;
                });
                title.setOnClickListener(v -> selectRecommendTab(getBindingAdapterPosition()));
                title.setOnFocusChangeListener((v,focused) -> {
                    cancelRecommendSwitch();
                    int pos = getBindingAdapterPosition();
                    if (!focused || pos < 0 || pos == recommendIndex) return;
                    pendingRecommendTab = () -> {
                        pendingRecommendTab = null;
                        if (title.isAttachedToWindow() && title.hasFocus() && getBindingAdapterPosition() == pos)
                            selectRecommendTab(pos);
                    };
                    uiHandler.postDelayed(pendingRecommendTab,200);
                });
                title.setOnKeyListener((v,key,event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    int pos = getBindingAdapterPosition();
                    if (pos < 0) return false;
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        int next = pos + (key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                        if (next < 0) root.findViewWithTag("nav-recommend").requestFocus();
                        else if (next < getItemCount()) {
                            RecyclerView.ViewHolder item = recommendTabs.findViewHolderForAdapterPosition(next);
                            if (item != null) item.itemView.requestFocus();
                            else recommendTabs.setSelectedPosition(next);
                        }
                        return true;
                    }
                    if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                        selectRecommendTab(pos);
                        focusRecommendList();
                        return true;
                    }
                    return key == KeyEvent.KEYCODE_DPAD_UP;
                });
            }
        }
        @NonNull @Override public Tab onCreateViewHolder(@NonNull android.view.ViewGroup parent,int type) {
            return new Tab(text("",21,WHITE,false));
        }
        @Override public int getItemCount() { return ChartTab.ALL.length; }
        @Override public void onBindViewHolder(@NonNull Tab holder,int position) {
            holder.title.setText(ChartTab.ALL[position].name);
            holder.title.setActivated(position == recommendIndex);
        }
    }
    private void showReturnHint() {
        if (page.equals("artist") && directEntry != null && directEntry.artist != null) toast("按返回键退出");
        else toast(page.equals("artist") ? "请先按返回键回到歌手列表" : "请先按返回键回到上一级");
    }
    private void artistSongs(String wanted) {
        if (selectedArtist < 0 || selectedArtist >= ArtistCatalog.NAMES.length) { navigate("recommend"); return; }
        heading(ArtistCatalog.NAMES[selectedArtist], directEntry != null && directEntry.artist != null
                ? "按返回键退出" : "按返回键回到歌手列表");
        ImageView portrait=new ImageView(this);portrait.setScaleType(ImageView.ScaleType.CENTER_CROP);
        portrait.setBackground(shape(0xff30373b,14));portrait.setClipToOutline(true);loadArtistImage(portrait,selectedArtist);
        add(root,portrait,310,225,185,185);
        label(root,"歌曲",26,WHITE,true,310,425,600,50);
        FrameLayout panel=new FrameLayout(this);add(root,panel,310,490,1550,635);browsePanel(panel,1550,635,wanted);
    }
    private void hideKeyboard() {
        InputMethodManager manager=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        if(manager!=null)manager.hideSoftInputFromWindow(root.getWindowToken(),0);
    }
    private void search(String wanted) {
        searchInput=new EditText(this);
        searchInput.setDefaultFocusHighlightEnabled(false);
        searchInput.setSingleLine(true);searchInput.setTextSize(TypedValue.COMPLEX_UNIT_PX,pt(23));
        searchInput.setTextColor(WHITE);searchInput.setHintTextColor(MUTED);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setOnEditorActionListener((v,action,event)->{
            if (action == EditorInfo.IME_ACTION_SEARCH || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) { submitSearch(); return true; }
            return false;
        });
        searchInput.setBackground(shape(0xff1b1d20,10));searchInput.setPadding(pt(24),0,pt(24),0);
        searchInput.setOnFocusChangeListener((v,focus)->v.setBackground(outlined(focus?FOCUS_SURFACE:0xff1b1d20,10,focus)));
        searchInput.setHint("搜索歌曲、歌手或拼音");searchInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        searchInput.setText(query);searchInput.setSelection(searchInput.length());
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence s,int start,int before,int count) {
                query=s.toString();
                queryGeneration++; resetBrowseResults(); browseIsSearchData=false;
                browseQuery=""; searchArtistMatches.clear(); searchArtistQuery="";
                boolean empty=query.trim().isEmpty();
                waitingForSearch = !empty;
                loadingArtists = false;
                browseMessage=empty?"输入歌名或歌手开始搜索":"";
                searchArtistMessage=empty?"输入歌手名或拼音开始搜索":"";
                if (pendingSearchInput!=null) { uiHandler.removeCallbacks(pendingSearchInput); pendingSearchInput=null; }
                if (searchResults!=null) drawSearchResults("");
                if (!empty) {
                    final String requested=query.trim();
                    pendingSearchInput=()->{ pendingSearchInput=null; if (page.equals("search") && requested.equals(query.trim())) requestSearch(""); };
                    uiHandler.postDelayed(pendingSearchInput,250);
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        add(root,searchInput,310,122,1368,78);
        TextView searchButton=button(root,"","search-button",1690,122,170,78,0xff1b1d20,22,this::submitSearch,wanted);
        Drawable icon=getResources().getDrawable(R.drawable.nav_search,getTheme()).mutate();
        icon.setBounds(0,0,pt(36),pt(36)); icon.setTint(WHITE);
        searchButton.setPadding(pt(67),0,pt(67),0); searchButton.setGravity(Gravity.CENTER);
        searchButton.setCompoundDrawables(icon,null,null,null); searchButton.setContentDescription("搜索");
        TextView songsTab=button(root,"歌曲","search-songs",310,240,120,60,searchArtistsMode?0xff101019:0xff262f36,21,
                ()->selectSearchTab(false),wanted);
        TextView artistsTab=button(root,"歌手","search-artists",445,240,120,60,searchArtistsMode?0xff262f36:0xff101019,21,
                ()->selectSearchTab(true),wanted);
        configureSearchTab(songsTab,false); configureSearchTab(artistsTab,true);
        View.OnKeyListener toTabs=(v,key,event)->{
            if (event.getAction()!=KeyEvent.ACTION_DOWN) return false;
            if (key==KeyEvent.KEYCODE_DPAD_UP) return true;
            if (v==searchButton && key==KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            if (v==searchButton && key==KeyEvent.KEYCODE_DPAD_LEFT) return searchInput.requestFocus();
            if (key!=KeyEvent.KEYCODE_DPAD_DOWN) return false;
            View tab=root.findViewWithTag(searchArtistsMode?"search-artists":"search-songs"); if (tab!=null) tab.requestFocus();
            return true;
        };
        searchInput.setOnKeyListener((v,key,event)->{
            if (event.getAction()==KeyEvent.ACTION_DOWN && key==KeyEvent.KEYCODE_DPAD_RIGHT && searchInput.getSelectionStart()==searchInput.length()) return searchButton.requestFocus();
            if (event.getAction()==KeyEvent.ACTION_DOWN && key==KeyEvent.KEYCODE_DPAD_LEFT && searchInput.getSelectionStart()==0) {
                View nav=root.findViewWithTag("nav-search"); if (nav!=null) nav.requestFocus(); return true;
            }
            return toTabs.onKey(v,key,event);
        });
        searchButton.setOnKeyListener(toTabs);
        View.OnKeyListener tabKeys=(v,key,event)->{
            if (event.getAction()!=KeyEvent.ACTION_DOWN) return false;
            if (key==KeyEvent.KEYCODE_DPAD_UP) { searchInput.requestFocus(); return true; }
            if (key==KeyEvent.KEYCODE_DPAD_DOWN) {
                boolean artists=v==artistsTab;
                if (artists!=searchArtistsMode) { selectSearchTab(artists); root.post(()->{ if (page.equals("search") && searchArtistsMode==artists) focusSearchResults(); }); }
                else focusSearchResults();
                return true;
            }
            return moveTab(v, key, songsTab, artistsTab, "nav-search");
        };
        songsTab.setOnKeyListener(tabKeys); artistsTab.setOnKeyListener(tabKeys);
        searchResults=new FrameLayout(this);
        add(root,searchResults,310,330,1550,795);drawSearchResults(wanted);
    }
    private void submitSearch() {
        if (searchInput == null || query.trim().isEmpty()) return;
        hideKeyboard();
        View button=root.findViewWithTag("search-button"); if (button!=null) button.requestFocus();
        if (pendingSearchInput!=null) { uiHandler.removeCallbacks(pendingSearchInput); pendingSearchInput=null; }
        requestSearch("");
    }
    private void focusSearchResults() {
        if (searchArtistsMode) {
            if (searchArtistGrid!=null && searchArtistGrid.getAdapter()!=null && searchArtistGrid.getAdapter().getItemCount()>0) searchArtistGrid.requestFocus();
        } else if (!focusSongGrid(browseGrid) && browseRetry!=null && browseRetry.getVisibility()==View.VISIBLE) browseRetry.requestFocus();
    }
    private void configureSearchTab(TextView tab, boolean artists) {
        boolean selected=searchArtistsMode==artists;
        tab.setPadding(0, 0, 0, 0);
        tab.setGravity(Gravity.CENTER);
        tab.setActivated(selected);
        tab.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_focused}, {android.R.attr.state_activated}, {}},
                new int[]{FOCUS_ACCENT, FOCUS_ACCENT, 0xff969696}));
        tab.setOnFocusChangeListener((v,focused)->{
            updateSearchTabSurface(tab);
            if (pendingSearchTab!=null) { uiHandler.removeCallbacks(pendingSearchTab); pendingSearchTab=null; }
            if (focused && searchArtistsMode!=artists) {
                pendingSearchTab=()->{
                    pendingSearchTab=null;
                    if (tab.isAttachedToWindow() && tab.hasFocus() && page.equals("search")) selectSearchTab(artists);
                };
                uiHandler.postDelayed(pendingSearchTab,200);
            }
        });
    }
    private void updateSearchTabSurface(TextView tab) {
        int color = tab.hasFocus() ? FOCUS_SURFACE : tab.isActivated() ? 0xff262f36 : 0xff101019;
        tab.setBackground(outlined(color, 10, tab.hasFocus()));
    }
    private void selectSearchTab(boolean artists) {
        if (pendingSearchTab!=null) { uiHandler.removeCallbacks(pendingSearchTab); pendingSearchTab=null; }
        if (!page.equals("search") || searchArtistsMode==artists) return;
        if (pendingSearchInput!=null) { uiHandler.removeCallbacks(pendingSearchInput); pendingSearchInput=null; }
        hideKeyboard(); queryGeneration++;
        if (browseLoading && browseSongs.isEmpty()) browseIsSearchData = false;
        if (browseLoading && browseIsSearchData) browseNeedsNextPage = true;
        if (loadingArtists) searchArtistQuery = "";
        browseLoading = loadingArtists = waitingForSearch = false;
        if (browseIsSearchData && !browseSongs.isEmpty() && browseHasMore) browseMessage="";
        searchArtistsMode=artists;
        TextView songsTab = root.findViewWithTag("search-songs");
        TextView artistsTab = root.findViewWithTag("search-artists");
        songsTab.setActivated(!artists);
        artistsTab.setActivated(artists);
        (artists ? artistsTab : songsTab).requestFocus();
        updateSearchTabSurface(songsTab);
        updateSearchTabSurface(artistsTab);
        String current=query.trim();
        boolean ready=artists ? current.equals(searchArtistQuery)
                : browseIsSearchData && current.equals(browseQuery);
        if (current.isEmpty() || ready) {
            drawSearchResults("");
            if (!artists && browseNeedsNextPage) loadBrowsePage();
        } else requestSearch("");
    }
    private void drawSearchResults(String wanted) {
        if(searchResults==null)return;
        if (!searchArtistsMode) {
            searchArtistGrid=null; searchArtistStatus=null; browsePanel(searchResults,1550,795,wanted); return;
        }
        searchResults.removeAllViews(); browseGrid=null; browseAdapter=null; browseStatusView=null; browseRetry=null;
        VerticalGridView grid=new VerticalGridView(this); searchArtistGrid=grid;
        grid.setDefaultFocusHighlightEnabled(false); grid.setNumColumns(1); grid.setHasFixedSize(true); grid.setItemViewCacheSize(8);
        grid.setClipChildren(false); grid.setClipToPadding(false); grid.setAdapter(new SearchArtistAdapter());
        add(searchResults,grid,0,0,1530,795);
        resultsLoading = loadingCard(searchResults, 775, 397, waitingForSearch || loadingArtists);
        searchArtistStatus=label(searchResults,searchArtistMessage,18,MUTED,false,0,0,1300,50);
        searchArtistStatus.setVisibility(searchArtistMatches.isEmpty()?View.VISIBLE:View.INVISIBLE);
    }
    private void requestSearch(String wanted) {
        if(!page.equals("search") || searchResults==null)return;
        final String requested=query.trim();
        if (requested.isEmpty()) return;
        if (!searchArtistsMode) { startBrowse(requested,wanted); return; }
        final int generation=++queryGeneration;
        waitingForSearch=false;
        loadingArtists=true;
        searchArtistQuery=requested; searchArtistMatches.clear(); searchArtistMessage=""; drawSearchResults("");
        artistSearchIo.execute(()->{
            List<Integer> result; boolean ok=true;
            try { result=ArtistCatalog.search(requested); } catch (Exception error) { result=new ArrayList<>(); ok=false; }
            final List<Integer> matches=result; final boolean success=ok;
            runOnUiThread(()->{
                if (isFinishing() || isDestroyed() || generation!=queryGeneration || !page.equals("search") || !searchArtistsMode || !requested.equals(query.trim())) return;
                loadingArtists = false;
                if (resultsLoading != null) resultsLoading.setLoading(false);
                searchArtistMatches.clear(); searchArtistMatches.addAll(matches);
                searchArtistMessage=success?(matches.isEmpty()?"没有找到已收录的歌手":""):"歌手资料读取失败，请按搜索重试";
                if (searchArtistGrid!=null && searchArtistGrid.getAdapter()!=null) searchArtistGrid.getAdapter().notifyDataSetChanged();
                if (searchArtistStatus!=null) { searchArtistStatus.setText(searchArtistMessage); searchArtistStatus.setVisibility(matches.isEmpty()?View.VISIBLE:View.INVISIBLE); }
            });
        });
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
        if (resolving) loadingCard(root, 650, 475, true);
        else label(root, "视频：" + media.videoText(), 19, videoColor, false, 1040, 370, 810, 34);
        detailLyricsView=label(root, "歌词：" + media.lyricsText(), 19, statusColor(media.lyricsStatus, false), false, 1040, 404, 810, 34);
        label(root, "伴奏：" + media.vocalText(), 19, statusColor(media.vocalStatus, false), false, 1040, 438, 810, 34);
        detailSingableView=label(root, media.singableText(), 19, 0xffe7d8ff, false, 1040, 476, 810, 34);
        button(root, "＋ 点这首歌", "add", 1040, 534, 220, 62, 0xff78619a, 22,
                () -> addToQueue(song), wanted);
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
        heading("我的", "收藏的歌曲");
        if (favorites.isEmpty()) {
            if (!favoritesReady && !favoritesFailed) { loadingCard(root, 1085, 600, true); return; }
            label(root,favoritesFailed?"收藏读取失败":"还没有收藏的歌曲",26,MUTED,false,600,400,800,60);
            if (favoritesFailed) return;
            label(root,"选择歌曲右侧的 ♡ 即可收藏",19,MUTED,false,600,470,800,40);
        } else {
            favoriteGrid=songGrid(favorites,1510,false);favoriteAdapter=(SongAdapter)favoriteGrid.getAdapter();
            add(root,favoriteGrid,310,235,1530,890);
        }
    }
    private void settings(String wanted) {
        heading("设置", "声音、播放和曲库");
        String[] rows={micConfigured() ? "手机麦克风        扫码连接" : "手机麦克风        暂未开放",
                "播放设置        原唱 / 伴唱", "关于", "图片署名", "检查更新        当前版本 " + BuildConfig.VERSION_NAME};
        for (int i=0; i<rows.length; i++) {
            final int index = i;
            button(root, rows[i], "setting-"+i, 310, 245+i*105, 1550, 88,
                0xff25242e, 22, i==0?this::showMic:i==3?this::showArtistCredits:i==4?updates::checkNow:() -> toast("暂不可用"), wanted)
                .setOnKeyListener((v,key,event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT) return root.findViewWithTag("nav-settings").requestFocus();
                    if (key == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
                    if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                    int next = index + (key == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                    if (next >= 0 && next < rows.length) root.findViewWithTag("setting-"+next).requestFocus();
                    return true;
                });
        }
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
            if (micCode == null && micConfigured() && !micReconnecting() && !micState.startsWith("正在准备")) startMic();
            else if (micCode != null) dialog.dismiss();
        }, this::confirmRemovePhone);
        add(card,expandedMics,0,0,1220,640);
        android.content.SharedPreferences sound = getSharedPreferences("mic_tuning", MODE_PRIVATE);
        TextView room = label(card, "", 23, WHITE, true, 130, 656, 255, 64);
        room.setGravity(Gravity.CENTER);
        java.util.function.IntConsumer changeRoom = delta -> {
            int value = Math.max(0, Math.min(100, sound.getInt("tv_room", 0) + delta));
            if (delta != 0) {
                sound.edit().putInt("tv_room", value).apply();
                if (micSession != null) micSession.setRoom(value);
            }
            room.setText(value == 0 ? "电视混响  关" : "电视混响  " + value + "%");
        };
        changeRoom.accept(0);
        TextView less = button(card,"−","mic-room-less",34,656,94,64,0xff313743,30,
                () -> changeRoom.accept(-5),null);
        TextView more = button(card,"＋","mic-room-more",386,656,94,64,0xff313743,28,
                () -> changeRoom.accept(5),null);
        less.setGravity(Gravity.CENTER);
        more.setGravity(Gravity.CENTER);
        less.setContentDescription("降低电视混响");
        more.setContentDescription("增加电视混响");
        room.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        TextView done=button(card,"返回唱歌","mic-back",775,656,195,64,0xff405c68,22,dialog::dismiss,null);
        done.setGravity(Gravity.CENTER);
        micAction=button(card,"结束连接","mic-stop",990,656,195,64,0xff313743,22,()->{
            if (micCode == null && !micReconnecting()) startMic();
            else { pairingStopped = true; stopMic(); dialog.dismiss(); }
        },null);
        micAction.setGravity(Gravity.CENTER);
        dialog.setContentView(card);
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        dialog.setOnDismissListener(ignored -> {
            micDialog=null;
            expandedMics=null;
            micAction=null;
            scheduleControlsHide();
        });
        dialog.show();
        dialog.getWindow().setLayout(pt(1220),pt(752));
        done.requestFocus();
        if (micSession == null) startMic(); else updateMic();
    }

    private boolean micConfigured() { return !getString(R.string.mic_origin).isEmpty(); }
    private boolean micReconnecting() { return micSession != null && micSession.reconnecting(); }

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
        if (!micConfigured()) {
            micState=MicPanel.UNCONFIGURED;
            updateMic();
            return;
        }
        micState="正在准备二维码…";
        updateMic();
        PhoneSongs songs=new PhoneSongs(songSearch,localVideos.getIndex(), new PhoneSongs.Host() {
            @Override public String add(CatalogStore.Song song) {
                if (!activityStarted || !queueReady) return "电视暂未就绪";
                if (isCurrent(song)) return "正在播放";
                if (songIndex(queue,song)>=0) return "已在列表";
                if (queue.size()>=500) return "已点列表已满";
                addToQueue(song,true);
                return "已点";
            }
            @Override public String playChoice(CatalogStore.Song song,int generation) {
                if (!activityStarted || !queueReady) return "电视暂未就绪";
                if (mediaGeneration!=generation) return "当前歌曲已切换，请重新确认";
                playSong(song);
                return "已请求播放";
            }
            @Override public String queueAction(CatalogStore.Song song,String action,int generation) {
                if (!activityStarted || !queueReady) return "电视暂未就绪";
                int position=queue.indexOf(song);
                if (position<0 || isCurrent(song)) return "列表已更新，请重试";
                if ("remove".equals(action)) {
                    boolean first=position==firstWaitingIndex();
                    queue.remove(position);
                    failedQueueKeys.remove(song.key());
                    persistQueue();
                    localVideos.refresh();
                    int next=firstWaitingIndex();
                    CatalogStore.Song promoted=first && next>=0 ? queue.get(next) : song;
                    if (browseAdapter!=null) refreshQueueActions(browseAdapter,song,promoted);
                    if (favoriteAdapter!=null) refreshQueueActions(favoriteAdapter,song,promoted);
                    if (page.equals("home") && homeQueue!=null && !removeWaitingRow(homeQueueGrid,song,true))
                        drawHomeQueue();
                    if (drawer && !removeWaitingRow(drawerGrid,song,false)) redrawQueue("q-close");
                    return "已从待唱列表移除";
                }
                if ("play".equals(action)) return playChoice(song,generation);
                if (position==firstWaitingIndex()) return "已是下一首";
                pinSong(song);
                return "已排为下一首";
            }
            @Override public PhoneSongs.Snapshot read(int offset) {
                PhoneSongs.Snapshot result=new PhoneSongs.Snapshot();
                result.current=playingSong;
                result.generation=mediaGeneration;
                result.state=currentSongState();
                for(CatalogStore.Song song:queue) {
                    if(isCurrent(song)) continue;
                    if(result.count++ >= offset && result.waiting.size()<PhoneSongs.SIZE) result.waiting.add(song);
                }
                return result;
            }
        });
        micSession=new MicSession(this,songs,(session,code,state,seats,mvVolume)->{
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
        if (playerControls!=null) {
            View mic=playerControls.findViewWithTag("player-mic");
            if (mic!=null) mic.setContentDescription(micLabel());
        }
        if (expandedMics != null) {
            expandedMics.bind(micCode,micState,micSeats);
            micAction.setVisibility(micConfigured() ? View.VISIBLE : View.GONE);
            micAction.setText(micCode == null && !micReconnecting() ? "重试" : "结束连接");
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

    private void showArtistCredits() {
        try (java.io.InputStream input=getResources().openRawResource(R.raw.artist_credits)) {
            java.io.ByteArrayOutputStream output=new java.io.ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;
            while((n=input.read(buffer))!=-1)output.write(buffer,0,n);
            new android.app.AlertDialog.Builder(this).setTitle("图片署名")
                    .setMessage(output.toString("UTF-8"))
                    .setPositiveButton("关闭",null).show();
        } catch(Exception error) { toast("图片署名暂不可用"); }
    }

    // ---- 播放：解析媒体结果 → 交给播放器 ----

    private void openPlayer() {
        if (!page.equals("home")) return;
        queryGeneration++;page="player";drawer=false;controlsVisible=true;render("pause");
        if (playingSong != null && !playingSong.key().equals(lyricSongKey)) loadLyrics(playingSong);
    }
    private void playOrShowCurrent() {
        if (current != null) playSong(current);
    }
    private static boolean isFresh(SongMedia media) {
        return media.videoResolvedAtMs > 0 && System.currentTimeMillis() - media.videoResolvedAtMs < ONLINE_URL_TTL_MS;
    }
    private static String playFailureStatus(SongMedia media) {
        if (media.videoStatus == SongMedia.Status.UNAVAILABLE) {
            return "无法播放：" + (media.videoFailDetail.isEmpty() ? "没有可用的视频资源" : media.videoFailDetail) + "，按播放键重试";
        }
        return "暂时失败：" + (media.videoFailDetail.isEmpty() ? "请重试" : media.videoFailDetail) + "，按播放键重试";
    }
    private void selectPlayback(CatalogStore.Song song, String statusText) {
        playingSong = song;
        playingMedia = mediaFor(song);
        playbackStatus = statusText;
        refreshPlaybackPresentation();
    }
    private void refreshPlaybackPresentation() {
        VerticalGridView queueGrid = drawer ? drawerGrid : homeQueueGrid;
        int position = queueGrid!=null && queueGrid.hasFocus() ? queueGrid.getSelectedPosition() : -1;
        if (page.equals("player") || page.equals("home")) {
            View focused=root.findFocus();
            String tag=focused!=null && focused.getTag() instanceof String?(String)focused.getTag():"";
            render(drawer ? "q-close" : position>=0 ? "home-video" : tag);
        } else {
            // Attach the video behind the content without detaching the focused list.
            preparePlaybackSurface(false);
            updatePlayerStatusInPlace();
            if (drawer) redrawQueue("q-close");
        }
        VerticalGridView updated = drawer ? drawerGrid : homeQueueGrid;
        if (position>=0 && updated!=null && updated.getAdapter().getItemCount()>0) {
            updated.setSelectedPosition(Math.min(position,updated.getAdapter().getItemCount()-1));
            updated.requestFocus();
        }
    }

    /**
     * 一次播放请求：传入当前歌曲，读取/刷新对应的媒体结果并交给播放器。
     * 任何切歌、返回或新请求都会递增 mediaGeneration，使旧歌曲尚未完成的解析结果被丢弃。
     */
    private void playSong(final CatalogStore.Song song) {
        if (isCurrent(song)) {
            if (localPlayer.canContinue()) {
                if (localPlayer.isPaused()) localPlayer.toggle();
                return;
            }
            if (playbackStatus == null) return;
        }
        playSong(song, true, false);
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
        clearPlaybackSource();
        playingMedia = media;

        if ("local".equals(song.source)) {
            selectPlayback(song,null);
            io.execute(() -> {
                try {
                    Uri uri=localVideos.getIndex().resolve(song.sourceId);
                    runOnUiThread(() -> {
                        if (mediaGeneration!=token || isDestroyed() || isFinishing()) return;
                        media.setLocalDocument(uri.toString());
                        verifyLocalDocument(song,media,token,true);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (mediaGeneration!=token || isDestroyed() || isFinishing()) return;
                        playbackStatus=e instanceof SecurityException ? "请重新授权访问本地视频" : "本地视频不可用，请检查设备或重新扫描";
                        toast(playbackStatus);
                        updatePlayerStatusInPlace();
                        advanceAfterFailure(song,token);
                    });
                }
            });
            return;
        }
        if (media.videoKind == SongMedia.VideoKind.LOCAL_DOCUMENT) {
            if (!automatic && !retryTemporary && media.videoStatus == SongMedia.Status.UNAVAILABLE) {
                selectPlayback(song, "视频不可用：" + (media.videoFailDetail.isEmpty() ? "文件无法访问，请重新选择" : media.videoFailDetail));
                return;
            }
            selectPlayback(song, null);
            verifyLocalDocument(song, media, token, true);
            return;
        }
        if (media.videoKind == SongMedia.VideoKind.ONLINE_VIDEO && media.videoStatus == SongMedia.Status.AVAILABLE) {
            if (isFresh(media)) {
                playingSong = song;
                playingMedia = media;
                playbackStatus = null;
                localPlayer.openNetwork(media.videoRef);
                refreshPlaybackPresentation();
            } else {
                selectPlayback(song, null);
                resolveOnlineInternal(song, token, true);
            }
            return;
        }
        if (retryTemporary && (media.videoStatus == SongMedia.Status.TEMPORARY_FAILURE || media.videoStatus == SongMedia.Status.UNAVAILABLE)) {
            selectPlayback(song, null);
            resolveOnlineInternal(song, token, true);
            return;
        }
        if (media.videoStatus == SongMedia.Status.UNAVAILABLE || media.videoStatus == SongMedia.Status.TEMPORARY_FAILURE) {
            selectPlayback(song, playFailureStatus(media));
            if (automatic) advanceAfterFailure(song, token);
            return;
        }
        // 待确认：先向在线来源查询一次，成功则直接开始播放
        selectPlayback(song, null);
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
                if (playWhenReady && playingSong == song) {
                    if (ok) {
                        playingMedia = media;
                        playbackStatus = null;
                        localPlayer.openNetwork(media.videoRef);
                        refreshPlaybackPresentation();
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
                updatePlayerStatusInPlace();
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
                        updatePlayerStatusInPlace();
                        advanceAfterFailure(song, token);
                    } else if (page.equals("detail") && current == song) render("add");
                    return;
                }
                media.markLocalAvailable();
                persistMedia(media);
                if (playIfOk) {
                    playingMedia = media;
                    playbackStatus = null;
                    localPlayer.openDocument(uri);
                    refreshPlaybackPresentation();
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

    private boolean canPickDocument(String mimeType) {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mimeType).resolveActivity(getPackageManager()) != null;
    }
    private void player(String wanted) {
        if(localPlayer.hasSource()) {
            playbackSurface.setFocusable(false);
            playbackSurface.setOnClickListener(v -> setPlayerControls(true));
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
        playbackLoading = loadingCard(root, 960, 540, playbackStatus == null);
        playerControls=new FrameLayout(this);add(root,playerControls,0,0,1920,1080);
        View scrim=new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00090910,0xb3090910,0xf5090910}));
        add(playerControls,scrim,0,650,1920,430);
        String title = playingSong != null ? playingSong.title : localPlayer.hasSource() ? "本地视频" : "选择一首歌开始播放";
        playerTitleView=label(playerControls,title,42,WHITE,true,88,700,1660,62);
        playerSubtitleView=label(playerControls,playingSong==null?"":playingSong.singer,25,0xffced7df,false,90,766,850,40);
        playerStatusView=label(playerControls,"",22,WHITE,false,90,805,1720,38);
        progressText=label(playerControls,"",23,WHITE,false,1512,766,318,40);
        progressText.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        timeline=new PlaybackTimeline(this,localPlayer,this::showProgress,this::scheduleControlsHide);
        timeline.setPadding(pt(15),0,pt(15),0);
        add(playerControls,timeline,75,842,1770,66);
        String[] names={"播放","重唱","切歌","切换音轨","手机麦克风","同步歌词","本地视频","已点列表"};
        String[] ids={"pause","restart","skip","vocal","player-mic","open-lyrics","open-video","queue"};
        int[] icons={R.drawable.player_play,R.drawable.player_restart,R.drawable.player_next,R.drawable.player_track,
                R.drawable.player_mic,R.drawable.player_lyrics,R.drawable.player_folder,R.drawable.player_queue};
        Runnable[] actions={this::togglePlayback,this::retryOrRestart,this::skipToNext,localPlayer::switchTrack,this::showMic,
                ()->pickLyrics(playingSong),this::pickVideo,this::openQueue};
        boolean localVideo=playingSong!=null && playingSong.source.equals("local");
        int rightSlots=0;
        for(int i=0;i<ids.length;i++) {
            if (ids[i].equals("open-lyrics") && (playingSong==null || !canPickDocument("*/*"))) continue;
            if (localVideo && (ids[i].equals("open-video") || ids[i].equals("open-lyrics"))) continue;
            if (ids[i].equals("open-video") && !canPickDocument("video/*")) continue;
            ImageView icon=new ImageView(this);
            int x=i<3?90+i*110:1744-(localVideo?2-rightSlots++:7-i)*104;
            icon.setTag(ids[i]);
            icon.setContentDescription(names[i]);
            icon.setImageResource(icons[i]);
            icon.setPadding(pt(22),pt(22),pt(22),pt(22));
            icon.setFocusableInTouchMode(true);
            icon.setDefaultFocusHighlightEnabled(false);
            final Runnable action=actions[i];
            icon.setOnClickListener(v->{action.run();scheduleControlsHide();});
            icon.setOnFocusChangeListener((v,focused)->stylePlayerIcon(icon,focused));
            stylePlayerIcon(icon,false);
            icon.setOnKeyListener((v,key,event)->{
                if (key==KeyEvent.KEYCODE_DPAD_DOWN) return true;
                if (key!=KeyEvent.KEYCODE_DPAD_UP) return false;
                if (event.getAction()==KeyEvent.ACTION_DOWN && timeline.isShown()) {
                    timeline.returnTo=v;
                    timeline.requestFocus();
                }
                return true;
            });
            add(playerControls,icon,x,930,86,86);
            if (ids[i].equals(wanted)) desiredFocus=icon;
            if (i==0) timeline.returnTo=icon;
        }
        if ("timeline".equals(wanted)) desiredFocus=timeline;
        refreshControls();
        if (desiredFocus==null || desiredFocus.getVisibility()!=View.VISIBLE)
            desiredFocus=playerControls.findViewWithTag("pause");
        playerControls.setVisibility(controlsVisible?View.VISIBLE:View.GONE);
        lastProgressSecond=Long.MIN_VALUE;lastDurationSecond=Long.MIN_VALUE;
        uiHandler.removeCallbacks(progressTick);uiHandler.post(progressTick);scheduleControlsHide();
    }
    private void showProgress(long position) {
        long duration=localPlayer.durationMs();
        if (progressText==null || (position/1000==lastProgressSecond && duration/1000==lastDurationSecond)) return;
        lastProgressSecond=position/1000;
        lastDurationSecond=duration/1000;
        progressText.setText(formatTime(position)+"   /   "+formatTime(duration));
    }
    private void stylePlayerIcon(ImageView view,boolean focused) {
        view.setBackground(shape(focused?FOCUS_ACCENT:0x70313c48,43));
        view.setColorFilter(focused?0xff102231:0xffd6e1eb);
    }
    private void refreshControls() {
        if (playerControls==null || timeline==null) return;
        ImageView play=playerControls.findViewWithTag("pause");
        boolean failed=localPlayer.isFailed() || !localPlayer.hasSource() && playbackStatus!=null;
        boolean playing=localPlayer.isPlaying();
        play.setImageResource(failed?R.drawable.player_restart:playing?R.drawable.player_pause:R.drawable.player_play);
        play.setContentDescription(failed?"重试":playing?"暂停":"播放");
        playerStatusView.setText(playing || "已暂停".equals(playbackStatus)?"":playbackStatus);
        playerStatusView.setTextColor(playbackStatusColor());
        View tracks=playerControls.findViewWithTag("vocal");
        boolean multi=localPlayer.trackCount()>1;
        tracks.setVisibility(multi?View.VISIBLE:View.GONE);
        View restart=playerControls.findViewWithTag("restart");
        restart.setVisibility(failed?View.GONE:View.VISIBLE);
        View skip=playerControls.findViewWithTag("skip");
        boolean next=false;
        for (CatalogStore.Song item:queue) if (!isCurrent(item)) {next=true;break;}
        skip.setVisibility(next?View.VISIBLE:View.GONE);
        skip.setTranslationX(failed?-pt(110):0);
        boolean seekable=localPlayer.canSeek();
        timeline.setVisibility(seekable?View.VISIBLE:View.INVISIBLE);
        progressText.setVisibility(seekable?View.VISIBLE:View.INVISIBLE);
        int right=1744;
        for (String tag:new String[]{"queue","open-video","open-lyrics","player-mic","vocal"}) {
            View icon=playerControls.findViewWithTag(tag);
            if (icon==null || icon.getVisibility()!=View.VISIBLE) continue;
            icon.setTranslationX(pt(right)-((FrameLayout.LayoutParams)icon.getLayoutParams()).leftMargin);
            right-=104;
        }
        if (timeline.returnTo.getVisibility()!=View.VISIBLE) timeline.returnTo=play;
    }
    private int playbackStatusColor() {
        String s = playbackStatus == null ? "" : playbackStatus;
        if (s.startsWith("播放失败") || s.startsWith("无法播放") || s.startsWith("视频不可用")) return BAD;
        if (s.startsWith("暂时失败")) return WARN;
        if (s.startsWith("正在播放")) return OK;
        return 0xffd9d3e3;
    }
    /** 只刷新播放状态，保留当前焦点和控制栏。 */
    private void updatePlayerStatusInPlace() {
        localVideos.refresh();
        if (playbackLoading != null) playbackLoading.setLoading(playbackStatus == null);
        if (!page.equals("player") && !page.equals("home") && playbackStatusColor()==BAD)
            toast(playbackStatus);
        if (page.equals("player")) refreshControls();
        if (homeStatus != null && page.equals("home")) {
            homeStatus.setText(playbackStatus);
            updateHomeActions();
        }
        if (browseGrid != null && browseAdapter != null) browseAdapter.updateVisiblePlayback(browseGrid);
        if (favoriteGrid != null && favoriteAdapter != null) favoriteAdapter.updateVisiblePlayback(favoriteGrid);
    }
    private void keepScreenOnForPlayback(boolean active) {
        int flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        if (active && activityStarted && !isFinishing()) getWindow().addFlags(flag);
        else getWindow().clearFlags(flag);
    }
    private void clearPlaybackSource() {
        localPlayer.clearSource();
        keepScreenOnForPlayback(false);
    }
    /** SDK 真实播放阶段回调：只有收到这些阶段才认为页面状态发生变化。 */
    private void handlePlayerPhase(PlaybackPhase phase, PlaybackFailure failure) {
        if (isFinishing() || phase == null) return;
        keepScreenOnForPlayback(phase == PlaybackPhase.PLAYING || phase == PlaybackPhase.BUFFERING
                || phase == PlaybackPhase.PREPARING);
        switch (phase) {
            case PREPARING: playbackStatus = null; break;
            case BUFFERING: playbackStatus = null; break;
            case PLAYING:
                playbackStatus = "正在播放";
                if (playingMedia != null) playingMedia.videoPlaybackVerified = true;
                break;
            case PAUSED: playbackStatus = "已暂停"; break;
            case ENDED:
                playbackStatus = "播放结束";
                if (queueReady && playingSong != null && advanceQueue(true)) return;
                break;
            case FAILED:
                if (page.equals("player") && !drawer) setPlayerControls(true);
                playbackStatus = "播放失败：" + describePlaybackFailure(failure) + "，按播放键重试";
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
        refreshControls();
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
    private void togglePlayback() {
        if (localPlayer.isFailed() || !localPlayer.hasSource() && playbackStatus!=null) retryOrRestart();
        else if (localPlayer.hasSource()) localPlayer.toggle();
    }
    private void retryOrRestart() {
        if (playingSong != null && (!localPlayer.hasSource() || localPlayer.isFailed())) {
            if (playingMedia != null && playingMedia.videoKind == SongMedia.VideoKind.ONLINE_VIDEO) playingMedia.videoResolvedAtMs = 0;
            playSong(playingSong, true);
            return;
        }
        if (localPlayer.isPreparing()) return;
        if (!localPlayer.restart()) toast("请先选择歌曲或本地视频");
    }
    private void skipToNext() {
        if (!queueReady) { if (queueFailed) toast("已点列表读取失败"); return; }
        if (!advanceQueue(false)) toast("已点列表没有下一首");
    }
    /** Keep failed entries for an explicit retry, but do not loop over them automatically. */
    private void advanceAfterFailure(CatalogStore.Song failed, int token) {
        if (!activityStarted || !queueReady || failed==null || !failedQueueKeys.add(failed.key())) return;
        CatalogStore.Song candidate=null;
        for (CatalogStore.Song item:queue) {
            if (!failedQueueKeys.contains(item.key())) { candidate=item; break; }
        }
        if (candidate==null) return;
        final CatalogStore.Song next=candidate;
        uiHandler.post(() -> {
            if (!activityStarted || isFinishing() || isDestroyed() || token!=mediaGeneration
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
                refreshControls();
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
        } else {
            uiHandler.removeCallbacks(hideControls);
            if (timeline != null) timeline.cancelPreview();
            root.requestFocus();
        }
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
        if (request==LocalVideos.TREE) {
            if (result==RESULT_OK && data!=null) localVideos.treeResult(data.getData());
            return;
        }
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
                playSong(song, false, false);   // 新选择的文件需要重新验证和播放
            } else {
                playingSong=null;playingMedia=null;
                mediaGeneration++;
                clearPlaybackSource();
                playbackStatus = null;
                localPlayer.openDocument(uri);
                refreshPlaybackPresentation();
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

    private void drawQueue(String wanted) {
        if(page.equals("player") && playerControls!=null) playerControls.setVisibility(View.INVISIBLE);
        drawerGrid = null;
        View shade = new View(this);
        queueShade=shade;
        shade.setBackgroundColor(0x26000000); shade.setOnClickListener(v->closeQueue());
        add(root, shade, 0, 0, 1920, 1080);
        FrameLayout layer=new FrameLayout(this); layer.setBackgroundColor(0xc510151e); layer.setClickable(true);
        queuePanel=layer;
        add(root,layer,1285,0,635,1080);
        ArrayList<CatalogStore.Song> waiting = new ArrayList<>();
        for (CatalogStore.Song song : queue) if (!isCurrent(song)) waiting.add(song);
        label(layer,"已点列表",32,WHITE,true,38,38,460,50);
        boolean active=playingSong!=null || localPlayer.hasSource();
        if (active) {
            box(layer,0x60406983,18,25,118,585,148);
            label(layer,localPlayer.isFailed()?"播放失败":localPlayer.isPlaying()?"正在演唱":"当前歌曲",20,FOCUS_ACCENT,true,49,132,510,34);
            label(layer,playingSong==null?"本地视频":playingSong.title,27,WHITE,true,49,168,530,46);
            label(layer,playingSong==null?"":playingSong.singer,20,0xffc0ced8,false,49,215,530,36);
        }
        int top=active?346:182;
        label(layer,"待唱  "+waiting.size(),22,0xffc3d0db,true,38,top-62,540,46).setTag("drawer-count");
        if (!queueReady && !queueFailed) loadingCard(layer, 317, 540, true);
        else if(waiting.isEmpty()) label(layer,queueFailed ? "已点列表读取失败" : "还没有待唱歌曲",21,MUTED,false,38,top,500,60);
        else {
            VerticalGridView grid = songGrid(waiting, 585, false);
            drawerGrid = grid;
            add(layer, grid, 25, top, 585, 1080-top);
            if ("q-first".equals(wanted)) desiredFocus = grid;
        }
        TextView close=button(layer,"×","q-close",535,30,64,64,0xff302c3a,30,this::closeQueue,wanted);
        close.setOnKeyListener((v,key,event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) focusSongGrid(drawerGrid);
            return key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN ||
                    key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        close.setGravity(Gravity.CENTER);close.setPadding(0,0,0,0);close.setContentDescription("关闭已点列表");
        if(waiting.isEmpty() && "q-first".equals(wanted)) desiredFocus=close;
    }
    private void openQueue() {
        cancelSidebarTab();
        if (pendingSearchTab != null) uiHandler.removeCallbacks(pendingSearchTab);
        if (pendingRecommendTab != null) uiHandler.removeCallbacks(pendingRecommendTab);
        if (timeline!=null) timeline.cancelPreview();
        beforeQueue = root.findFocus();
        drawer=true;uiHandler.removeCallbacks(hideControls);
        controlsBeforeQueue=controlsVisible;
        desiredFocus=null;drawQueue("q-first");
        if(desiredFocus!=null) desiredFocus.requestFocus();
    }
    private void redrawQueue(String wanted) {
        if(queueShade!=null) root.removeView(queueShade);
        if(queuePanel!=null) root.removeView(queuePanel);
        desiredFocus=null;drawQueue(wanted);
        if(desiredFocus!=null) desiredFocus.requestFocus();
    }
    private void closeQueue() {
        drawer=false;
        if(queueShade!=null) root.removeView(queueShade);
        if(queuePanel!=null) root.removeView(queuePanel);
        queueShade=null;queuePanel=null;drawerGrid=null;
        if (page.equals("my") && (favorites.isEmpty() != (favoriteGrid==null))) {
            beforeQueue=null;
            render("nav-my");
            return;
        }
        View previousFocus = beforeQueue;
        beforeQueue = null;
        if (!page.equals("player")) {
            if (previousFocus != null && previousFocus.isAttachedToWindow() && previousFocus.isShown()
                    && previousFocus.requestFocus()) return;
            if (page.equals("home") && focusSongGrid(homeQueueGrid)) return;
            focusPageContent();
            if (root.findFocus() == null || root.isFocused()) {
                View nav = root.findViewWithTag("nav-" + page);
                if (nav != null) nav.requestFocus();
            }
            return;
        }
        if(playerControls!=null) {
            View queueButton=playerControls.findViewWithTag("queue");
            refreshControls();
            playerControls.setVisibility(controlsBeforeQueue?View.VISIBLE:View.GONE);
            controlsVisible=controlsBeforeQueue;
            if (controlsVisible) {
                if (previousFocus==null || !previousFocus.isShown() || !previousFocus.requestFocus()) queueButton.requestFocus();
            } else root.requestFocus();
        }
        scheduleControlsHide();
    }
    @Override public void onRequestPermissionsResult(int request,String[] names,int[] grants) {
        super.onRequestPermissionsResult(request,names,grants);
        if (request==LocalVideos.REQUEST) localVideos.permissionResult();
    }
    int localCount() { return queue.size(); }
    void localQueue() { openQueue(); }
    int localState(CatalogStore.Song song) {
        return (isCurrent(song) ? (localPlayer.isPlaying()?3:1) : 0)
                | (songIndex(queue,song)>=0?4:0) | (songIndex(favorites,song)>=0?8:0);
    }
    void localAction(CatalogStore.Song song,int action) {
        if (action==0) {
            if (isCurrent(song) && localPlayer.canContinue()) togglePlayback();
            else playSong(song);
        } else if (action==1) {
            if (songIndex(queue,song)>=0 && !isCurrent(song)) removeFromQueue(song);
            else addToQueue(song);
        } else toggleFavorite(song);
    }
    void localVolumesChanged(java.util.Set<String> mounted) {
        failedQueueKeys.removeIf(k -> k.startsWith("local:") && mounted.stream().anyMatch(v -> k.startsWith("local:"+v+":")));
        if (playingSong==null || !playingSong.source.equals("local")) return;
        if (mounted.stream().anyMatch(v -> playingSong.sourceId.startsWith(v+":"))) return;
        int token=++mediaGeneration;
        clearPlaybackSource();
        playbackStatus="存储设备已断开";
        toast(playbackStatus);
        refreshPlaybackPresentation();
        advanceAfterFailure(playingSong,token);
    }
    void localRemoved(String folder) {
        String prefix="local:"+folder;
        if (queue.removeIf(s -> s.key().startsWith(prefix))) persistQueue();
        if (favorites.removeIf(s -> s.key().startsWith(prefix))) persistFavorites();
        failedQueueKeys.removeIf(k -> k.startsWith(prefix));
        mediaCache.keySet().removeIf(k -> k.startsWith(prefix));
        if (playingSong!=null && playingSong.key().startsWith(prefix)) {
            mediaGeneration++;
            clearPlaybackSource();
            playingSong=null;
            playingMedia=null;
            playbackStatus=null;
            if (page.equals("local")) render("nav-local");
            else refreshPlaybackPresentation();
        }
        localVideos.refresh();
    }
    private void toast(String message) { Toast.makeText(this,message,Toast.LENGTH_SHORT).show(); }
    private static boolean isSidebarItem(View view) {
        Object tag = view == null ? null : view.getTag();
        return tag instanceof String && ((String) tag).startsWith("nav-");
    }
    private String focusedSidebarTarget() {
        View focus = root == null ? null : root.findFocus();
        return isSidebarItem(focus) ? ((String) focus.getTag()).substring(4) : null;
    }
    private void cancelSidebarTab() {
        if (pendingSidebarTab != null) { uiHandler.removeCallbacks(pendingSidebarTab); pendingSidebarTab = null; }
    }
    private void scheduleSidebarTab(String target) {
        cancelSidebarTab();
        if (target == null || page.equals(target) || (page.equals("artist") && target.equals(artistOrigin))) return;
        pendingSidebarTab = () -> {
            pendingSidebarTab = null;
            if (hasWindowFocus() && !drawer && micDialog == null && target.equals(focusedSidebarTarget())) navigate(target);
        };
        uiHandler.postDelayed(pendingSidebarTab, 200);
    }
    private void resetExitPrompt() {
        exitDeadline=0;
        if (exitPrompt!=null) { exitPrompt.cancel(); exitPrompt=null; }
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked()==MotionEvent.ACTION_DOWN) resetExitPrompt();
        return super.dispatchTouchEvent(event);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction()==KeyEvent.ACTION_DOWN && event.getKeyCode()!=KeyEvent.KEYCODE_BACK) resetExitPrompt();
        if (page.equals("artist") && !drawer && micDialog==null && (browseGrid==null || !browseGrid.hasFocus())
                && (event.getKeyCode()==KeyEvent.KEYCODE_DPAD_LEFT || event.getKeyCode()==KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0) showReturnHint();
            return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (sidebarRightDownTime == event.getDownTime()) {
                if (event.getAction() == KeyEvent.ACTION_UP) sidebarRightDownTime = -1L;
                return true;
            }
            if (!drawer && event.getAction() == KeyEvent.ACTION_DOWN && focusedSidebarTarget() != null)
                sidebarRightDownTime = event.getDownTime();
        }
        if(event.getAction()==KeyEvent.ACTION_DOWN && page.equals("player") && !drawer) {
            int key=event.getKeyCode();
            boolean navigation=key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER ||
                    key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT ||
                    key==KeyEvent.KEYCODE_DPAD_UP || key==KeyEvent.KEYCODE_DPAD_DOWN;
            if(navigation && !controlsVisible) {setPlayerControls(true);return true;}
            if(navigation) scheduleControlsHide();
        }
        int key = event.getKeyCode();
        if (!page.equals("player") && !drawer && micDialog == null) {
            String target = focusedSidebarTarget();
            if ((key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER)) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && target != null) {
                    cancelSidebarTab();
                    if (event.getRepeatCount() == 0) { sidebarActivateTarget = target; sidebarActivateDownTime = event.getDownTime(); }
                    return true;
                }
                if (event.getAction() == KeyEvent.ACTION_UP && sidebarActivateDownTime == event.getDownTime()) {
                    String selected = sidebarActivateTarget;
                    sidebarActivateTarget = null; sidebarActivateDownTime = -1L;
                    if (selected != null && !event.isCanceled()) {
                        if (!page.equals(selected)) navigate(selected);
                        else if (selected.equals("search") || selected.equals("discover")) focusPageContent();
                    }
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && target != null) {
                    if (discoveryPanel != null) discoveryPanel.cancelEntry();
                    cancelSidebarTab(); sidebarMoveDownTime = event.getDownTime();
                }
                boolean handled = super.dispatchKeyEvent(event);
                if (event.getAction() == KeyEvent.ACTION_UP && sidebarMoveDownTime == event.getDownTime()) {
                    sidebarMoveDownTime = -1L;
                    scheduleSidebarTab(focusedSidebarTarget());
                }
                return handled;
            }
        }
        return super.dispatchKeyEvent(event);
    }
    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode==KeyEvent.KEYCODE_MENU) {
            if (!drawer && discoveryPanel != null && discoveryPanel.hasFocus()) {
                if (event.getRepeatCount()==0) discoveryPanel.manage();
                return true;
            }
            if (event.getRepeatCount()==0) { if(drawer)closeQueue();else openQueue(); }
            return true;
        }
        if (keyCode==KeyEvent.KEYCODE_BACK) {
            if (event.getRepeatCount() > 0) return true;
            if(drawer) closeQueue();
            else if (directEntry != null && directEntry.page.equals(page)) {
                if (searchInput != null) hideKeyboard();
                finish();
            }
            else if (page.equals("player") && controlsVisible) setPlayerControls(false);
            else if (page.equals("player")) {
                uiHandler.removeCallbacks(hideControls);
                page="home";
                render("home-video");
            }
            else if (discoveryPanel != null && discoveryPanel.hasFocus()) {
                discoveryPanel.cancelEntry();
                root.findViewWithTag("nav-discover").requestFocus();
            }
            else if(page.equals("local") && localVideos.back()) return true;
            else if(page.equals("artist")){
                queryGeneration++;
                if (artistOrigin.equals("search")) {
                    page="search"; searchArtistsMode=true; render("search-artists-return");
                    if (searchArtistGrid != null && !searchArtistMatches.isEmpty()) {
                        final VerticalGridView grid=searchArtistGrid;
                        grid.post(() -> {
                            if (page.equals("search") && searchArtistsMode && searchArtistGrid==grid) {
                                grid.setSelectedPosition(Math.min(searchArtistReturnPosition, searchArtistMatches.size()-1)); grid.requestFocus();
                            }
                        });
                    }
                } else { recommendIndex=1; page="recommend"; render("artist-return"); }
            }
            else if(page.equals("detail")){mediaGeneration++;resolvingSongKey=null;page=previous;render("nav-"+page);}
            else if(!page.equals("home")){if(page.equals("search")) hideKeyboard();queryGeneration++;page="home";render("nav-home");}
            else if (event.getEventTime()<exitDeadline) {
                resetExitPrompt();
                return super.onKeyDown(keyCode,event);
            } else {
                resetExitPrompt();
                exitDeadline=event.getEventTime()+2000;
                exitPrompt=Toast.makeText(this,"再按一次返回键退出",Toast.LENGTH_SHORT);
                exitPrompt.show();
            }
            return true;
        }
        return super.onKeyDown(keyCode,event);
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) resetExitPrompt();
        if (focused) {
            if (root != null) scheduleFocusRecovery();
        } else {
            uiHandler.removeCallbacks(recoverFocus);
            if (pendingCursor != null) pendingCursor.cancel();
            sidebarRightDownTime = sidebarMoveDownTime = sidebarActivateDownTime = -1L;
            sidebarActivateTarget = null;
            cancelSidebarTab();
            cancelRecommendSwitch();
            if (pendingSearchTab != null) uiHandler.removeCallbacks(pendingSearchTab);
            pendingRecommendTab = pendingSearchTab = null;
        }
    }
    @Override protected void onResume() {
        super.onResume();
        if (discovery != null) discovery.refreshInstalled();
    }
    @Override protected void onStart() {
        super.onStart();
        updates.onStart();
        activityStarted=true;
        keepScreenOnForPlayback(localPlayer.isPlaying() || localPlayer.isPreparing());
        if (homeMics != null && micSession == null && !pairingStopped) startMic();
        if (waitingForSearch && pendingSearchInput == null && page.equals("search")) requestSearch("");
        else if (browseGrid != null && browseNeedsNextPage) loadBrowsePage();
    }
    @Override protected void onStop() {
        updates.onStop();
        activityStarted=false;
        keepScreenOnForPlayback(false);
        cancelSidebarTab();
        cancelRecommendSwitch();
        if (pendingSearchInput != null) { uiHandler.removeCallbacks(pendingSearchInput); pendingSearchInput = null; }
        if (pendingSearchTab != null) { uiHandler.removeCallbacks(pendingSearchTab); pendingSearchTab = null; }
        stopMic();
        if (micDialog!=null) micDialog.dismiss();
        uiHandler.removeCallbacks(hideControls);
        localPlayer.pause();
        super.onStop();
    }
    @Override protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        mediaGeneration++;
        if (discovery != null) discovery.close();
        updates.close();
        localVideos.destroy();
        localPlayer.close();
        io.shutdown();
        queueIo.shutdown();
        lyricGeneration++;
        lyricIo.shutdown();
        imageIo.shutdownNow();artistImages.evictAll();
        artistSearchIo.shutdownNow();
        super.onDestroy();
    }
}
