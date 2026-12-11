package com.tune10;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

public final class MainActivity extends Activity implements Library.Listener, PlayerService.Listener {
    static final String EXTRA_NOW_PLAYING = "com.tune10.NOW_PLAYING";

    private static final int TAB_HOME = 0, TAB_SONGS = 1, TAB_ALBUMS = 2, TAB_ARTISTS = 3, TAB_FOLDERS = 4;
    private static final String[] TAB_NAMES = {"Trang chủ", "Bài hát", "Album", "Nghệ sĩ", "Thư mục"};
    private static final int ACT_SHUFFLE_ALL = 1, ACT_RESCAN = 2, ACT_SYNC = 3, ACT_SLEEP = 4, ACT_NEW_PLAYLIST = 5,
            ACT_SAVE_QUEUE = 6;
    private static final long SEEK_STEP_MS = 10_000;
    private static final int HOME_SECTION_SIZE = 8;

    static final class Row {
        static final int HEADER = 0, TRACK = 1, GROUP = 2, ACTION = 3, PLAYLIST = 4;
        int type;
        String title, sub, right;
        Track track;
        Library.Group group;
        List<Track> context;
        /** Position in context (what plays when tapped). */
        int index;
        /** Position in the stored playlist, which can differ from index when files are missing. */
        int listIndex = -1;
        long playlistId = -1;
        int glyph;
        int action;
    }

    static final class Page {
        String title, sub;
        List<Row> rows = new ArrayList<>();
        List<Track> tracks = Collections.emptyList();
        boolean isQueue;
        long playlistId = -1;
        /** Shown instead of the generic empty state when this page has no rows. */
        String emptyText;
        int firstPos, top;
    }

    private interface Choice {
        void pick(int index);
    }

    private interface TextChoice {
        void picked(String text);
    }

    private final Handler ui = new Handler();
    private Settings settings;
    private Library lib;
    private ArtCache art;
    private PlayerService svc;
    private boolean bound, npOpen, searchMode, pendingOpenNp, manualRescan;
    private int tab = TAB_HOME;
    private LaptopSync sync;
    private String lastSleepStatus = "";
    private Page root;
    private final ArrayList<Page> stack = new ArrayList<>();
    private String currentPath;
    private int lastQueuePos = -1;
    /** Queue version and position the open queue page was last rebuilt for. */
    private String shownQueue;
    private String nowArtPath;
    private Bitmap nowSharp, nowBlurred;
    private int rawArtAccent = Ui.DEFAULT_ACCENT;
    private ValueAnimator accentAnim;
    private RowAdapter adapter;

    private View rootView, libraryView, topBar, tabsBar, searchBar, crumbBar, emptyView, mini, nowPlaying;
    private TabView[] tabViews;
    private EditText searchInput;
    private TextView scanStatus, crumbTitle, crumbSub, emptyText, emptyAction;
    private TextView miniTitle, miniArtist, npHeader, npTitle, npArtist, npAlbum, npNextLabel, npNext, npPos, npDur;
    private IconView emptyIcon, crumbPlay, miniPlay, npPlay, npShuffle, npRepeat, npLyricsBtn;
    private ListView list;
    private ImageView miniArt, npArt, npBg;
    private View npScrim, npMiddle, npSpacer;
    private LinearLayout npInfo;
    private VinylView npVinyl;
    private LyricsView npLyrics;
    private ProgressLine miniProgress;
    private SeekView npSeek;

    private View eqPanel, eqPresetsScroll, eqBassRow;
    private SwitchView eqSwitch;
    private TextView eqMessage, eqBassValue;
    private LinearLayout eqPresets, eqBands;
    private SeekView eqBass;
    private boolean eqOpen;
    private AudioFx eqFx;
    private final ArrayList<TextView> eqChips = new ArrayList<>();
    private final ArrayList<EqBandView> eqBandViews = new ArrayList<>();

    private View settingsPanel;
    private LinearLayout settingsBody;
    private boolean settingsOpen;
    private final HashMap<String, View> settingsViews = new HashMap<>();
    private String settingsFocusKey;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            svc = ((PlayerService.LocalBinder) binder).service();
            svc.addListener(MainActivity.this);
            if (lib.isLoaded() && !lib.isScanning()) svc.retainOnly(lib.paths());
            onPlayerChanged();
            if (pendingOpenNp) {
                pendingOpenNp = false;
                openNowPlaying();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            svc = null;
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            // Lyrics need a finer clock than the progress bar.
            ui.postDelayed(this, npOpen && settings.lyrics ? 150 : 500);
        }
    };

    // ---- lifecycle ----

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.init(this);
        settings = Settings.load(this);
        Ui.setTheme(settings.theme);
        Ui.textScale = settings.textScale();
        Ui.density = settings.density;
        Ui.accent = targetAccent();
        setContentView(R.layout.activity_main);
        lib = Library.get(this);
        art = ArtCache.get();
        art.init(getApplicationContext().getResources());
        bindViews();
        applyAppearance();
        applyNpStyle();
        applyLyricsVisibility();
        lib.addListener(this);
        lib.start();
        selectTab(TAB_HOME);
        bound = bindService(new Intent(this, PlayerService.class), connection, BIND_AUTO_CREATE);
        pendingOpenNp = getIntent().getBooleanExtra(EXTRA_NOW_PLAYING, false);
        list.requestFocus();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(EXTRA_NOW_PLAYING, false)) {
            if (svc != null) openNowPlaying();
            else pendingOpenNp = true;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        updateSpin();
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(ticker);
        npVinyl.setSpinning(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        lib.removeListener(this);
        if (svc != null) svc.removeListener(this);
        if (bound) unbindService(connection);
        if (accentAnim != null) accentAnim.cancel();
        // A download thread would otherwise keep this activity alive and try to show dialogs on it.
        if (sync != null) sync.cancel();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void bindViews() {
        rootView = findViewById(R.id.root);
        libraryView = findViewById(R.id.library);
        topBar = findViewById(R.id.topBar);
        tabsBar = findViewById(R.id.tabsBar);
        searchBar = findViewById(R.id.searchBar);
        crumbBar = findViewById(R.id.crumbBar);
        emptyView = findViewById(R.id.empty);
        mini = findViewById(R.id.mini);
        nowPlaying = findViewById(R.id.nowPlaying);
        searchInput = (EditText) findViewById(R.id.searchInput);
        scanStatus = (TextView) findViewById(R.id.scanStatus);
        crumbTitle = (TextView) findViewById(R.id.crumbTitle);
        crumbSub = (TextView) findViewById(R.id.crumbSub);
        emptyText = (TextView) findViewById(R.id.emptyText);
        emptyAction = (TextView) findViewById(R.id.emptyAction);
        miniTitle = (TextView) findViewById(R.id.miniTitle);
        miniArtist = (TextView) findViewById(R.id.miniArtist);
        npHeader = (TextView) findViewById(R.id.npHeader);
        npTitle = (TextView) findViewById(R.id.npTitle);
        npArtist = (TextView) findViewById(R.id.npArtist);
        npAlbum = (TextView) findViewById(R.id.npAlbum);
        npNextLabel = (TextView) findViewById(R.id.npNextLabel);
        npNext = (TextView) findViewById(R.id.npNext);
        npPos = (TextView) findViewById(R.id.npPos);
        npDur = (TextView) findViewById(R.id.npDur);
        list = (ListView) findViewById(R.id.list);
        miniArt = (ImageView) findViewById(R.id.miniArt);
        npArt = (ImageView) findViewById(R.id.npArt);
        npBg = (ImageView) findViewById(R.id.npBg);
        npScrim = findViewById(R.id.npScrim);
        npMiddle = findViewById(R.id.npMiddle);
        npSpacer = findViewById(R.id.npSpacer);
        npInfo = (LinearLayout) findViewById(R.id.npInfo);
        npVinyl = (VinylView) findViewById(R.id.npVinyl);
        npLyrics = (LyricsView) findViewById(R.id.npLyrics);
        miniProgress = (ProgressLine) findViewById(R.id.miniProgress);
        npSeek = (SeekView) findViewById(R.id.npSeek);
        settingsPanel = findViewById(R.id.settingsPanel);
        settingsBody = (LinearLayout) findViewById(R.id.settingsBody);

        LinearLayout tabs = (LinearLayout) findViewById(R.id.tabs);
        tabViews = new TabView[TAB_NAMES.length];
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int index = i;
            boolean home = i == TAB_HOME;
            TabView tv = new TabView(this, TAB_NAMES[i], home ? Glyphs.HOME : -1);
            tv.setTag(R.id.no_text_scale, Boolean.TRUE); // the tabs must fit the square screen at any text size
            tv.setOnClickListener(v -> selectTab(index));
            // Home is an icon, so the four text tabs keep their width.
            tabs.addView(tv, home ? new LinearLayout.LayoutParams(Ui.dp(40), ViewGroup.LayoutParams.MATCH_PARENT)
                    : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            tabViews[i] = tv;
        }

        icon(R.id.btnSearch, Glyphs.SEARCH, "Tìm kiếm").scale(0.55f).setOnClickListener(v -> startSearch(""));
        icon(R.id.btnSettings, Glyphs.SETTINGS, "Cài đặt").scale(0.55f).setOnClickListener(v -> openSettings());
        icon(R.id.searchBack, Glyphs.BACK, "Đóng tìm kiếm").setOnClickListener(v -> exitSearch());
        icon(R.id.crumbBack, Glyphs.BACK, "Quay lại").setOnClickListener(v -> popPage());
        icon(R.id.crumbShuffle, Glyphs.SHUFFLE, "Phát ngẫu nhiên").setOnClickListener(v -> playPage(true));
        crumbPlay = icon(R.id.crumbPlay, Glyphs.PLAY, "Phát tất cả").filled(true).scale(0.42f);
        crumbPlay.setOnClickListener(v -> playPage(false));
        icon(R.id.settingsClose, Glyphs.BACK, "Đóng cài đặt").setOnClickListener(v -> closeSettings());
        icon(R.id.settingsInfo, Glyphs.INFO, "Thông tin ứng dụng").scale(0.6f).setOnClickListener(v -> showAbout());

        emptyIcon = icon(R.id.emptyIcon, Glyphs.NOTE, null);
        emptyIcon.setClickable(false);
        emptyIcon.setFocusable(false);
        emptyAction.setOnClickListener(v -> rescan());

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { runSearch(); }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
            playFirstResult();
            return true;
        });

        adapter = new RowAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> onRowClick(adapter.getItem(position)));
        list.setOnItemLongClickListener((parent, view, position, id) -> onRowLongClick(adapter.getItem(position)));
        ((SwipeListView) list).setSwipeHandler(new SwipeListView.SwipeHandler() {
            @Override
            public boolean canSwipe(int position) {
                // Song rows only, and not in the queue, where "remove" would read as "take out of the queue".
                Row r = adapter.getItem(position);
                return r != null && r.type == Row.TRACK && (searchMode || !currentPage().isQueue);
            }

            @Override
            public void onDelete(int position) {
                Row r = adapter.getItem(position);
                if (r != null && r.track != null) confirmDelete(lib.resolve(r.track));
            }
        });

        mini.setOnClickListener(v -> openNowPlaying());
        // Swipe the mini player for next/previous; a tap still opens now playing. The buttons stay put.
        mini.setOnTouchListener(new SwipeToSkip(mini, new SwipeToSkip.Listener() {
            @Override
            public void onNext() {
                if (svc != null) svc.next();
            }

            @Override
            public void onPrevious() {
                if (svc != null) svc.prevTrack();
            }

            @Override
            public void onThrow(boolean next) { }
        }, miniArt, (View) miniTitle.getParent()));
        miniPlay = icon(R.id.miniPlay, Glyphs.PLAY, "Phát/Tạm dừng");
        miniPlay.setOnClickListener(v -> { if (svc != null) svc.toggle(); });
        icon(R.id.miniNext, Glyphs.NEXT, "Bài tiếp").scale(0.42f).setOnClickListener(v -> { if (svc != null) svc.next(); });

        // Now-playing keys are handled in dispatchKeyEvent, so its buttons stay out of trackpad focus.
        noFocus(icon(R.id.npClose, Glyphs.CHEVRON_DOWN, "Thu nhỏ")).setOnClickListener(v -> closeNowPlaying());
        npLyricsBtn = noFocus(icon(R.id.npLyricsBtn, Glyphs.LYRICS, "Lời bài hát").scale(0.5f));
        npLyricsBtn.setOnClickListener(v -> toggleLyrics());
        noFocus(icon(R.id.npQueue, Glyphs.QUEUE, "Hàng chờ")).setOnClickListener(v -> showQueue());
        noFocus(icon(R.id.npEq, Glyphs.EQ, "Bộ chỉnh âm").scale(0.48f)).setOnClickListener(v -> openEq());
        bindEqViews();
        npShuffle = noFocus(icon(R.id.npShuffle, Glyphs.SHUFFLE, "Trộn bài").scale(0.46f));
        npShuffle.setOnClickListener(v -> { if (svc != null) svc.toggleShuffle(); });
        noFocus(icon(R.id.npPrev, Glyphs.PREV, "Bài trước").scale(0.52f))
                .setOnClickListener(v -> { if (svc != null) svc.prev(); });
        npPlay = noFocus(icon(R.id.npPlay, Glyphs.PLAY, "Phát/Tạm dừng").filled(true).scale(0.46f));
        npPlay.setOnClickListener(v -> { if (svc != null) svc.toggle(); });
        noFocus(icon(R.id.npNextBtn, Glyphs.NEXT, "Bài tiếp").scale(0.52f))
                .setOnClickListener(v -> { if (svc != null) svc.next(); });
        npRepeat = noFocus(icon(R.id.npRepeat, Glyphs.REPEAT, "Lặp lại").scale(0.46f));
        npRepeat.setOnClickListener(v -> { if (svc != null) svc.cycleRepeat(); });
        npSeek.setWaveMode(true);
        npSeek.setListener(new SeekView.Listener() {
            @Override
            public void onSeekPreview(long ms) {
                String time = Ui.time(ms);
                if (!time.contentEquals(npPos.getText())) npPos.setText(time);
            }

            @Override
            public void onSeek(long ms) {
                if (svc != null) svc.seekTo(ms);
            }
        });
        npLyrics.setListener(ms -> {
            if (svc != null) svc.seekTo(ms);
        });
        npMiddle.setOnTouchListener(new SwipeToSkip(npMiddle, new SwipeToSkip.Listener() {
            @Override
            public void onNext() {
                if (svc != null) svc.next();
            }

            @Override
            public void onPrevious() {
                if (svc != null) svc.prevTrack();
            }

            @Override
            public void onThrow(boolean next) {
                // On the record style the disc is flicked round the way of the swipe as the card flies.
                if (npVinyl.getVisibility() == View.VISIBLE) npVinyl.kick(next);
            }
        }));
    }

    private IconView icon(int id, int glyph, String label) {
        IconView v = (IconView) findViewById(id);
        v.glyph(glyph);
        if (label != null) v.describe(label);
        return v;
    }

    private static IconView noFocus(IconView v) {
        v.setFocusable(false);
        return v;
    }

    // ---- appearance ----

    private int targetAccent() {
        int raw = settings.accent == Settings.ACCENT_FROM_ART ? rawArtAccent : Ui.ACCENTS[settings.accent];
        return Ui.adaptAccent(raw);
    }

    /** Applies theme colours, text size and list density to everything on screen. */
    private void applyAppearance() {
        Ui.setTheme(settings.theme);
        Ui.textScale = settings.textScale();
        Ui.density = settings.density;
        getWindow().setBackgroundDrawable(new ColorDrawable(Ui.bg));
        Ui.applyTheme(rootView);
        Ui.applyTextScale(rootView);
        for (int i = 0; i < tabViews.length; i++) tabViews[i].setCurrent(i == tab);

        StateListDrawable miniBg = new StateListDrawable();
        miniBg.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(Ui.surfacePressed));
        miniBg.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(Ui.surfaceFocused));
        miniBg.addState(new int[0], new ColorDrawable(Ui.surface));
        mini.setBackground(miniBg);

        GradientDrawable field = new GradientDrawable();
        field.setColor(Ui.surface2);
        field.setCornerRadius(Ui.dpf(18));
        searchInput.setBackground(field);
        searchInput.setTextColor(Ui.text);
        searchInput.setHintTextColor(Ui.text3);
        emptyIcon.color(Ui.text3);

        list.setSelector(listSelector());
        list.setCacheColorHint(Ui.bg);
        // Re-inflate rows so they pick up the new colours, text size and height.
        int first = list.getFirstVisiblePosition();
        View top = list.getChildAt(0);
        int offset = top == null ? 0 : top.getTop();
        list.setAdapter(adapter);
        list.setSelectionFromTop(first, offset);

        applyNpBackground();
        if (accentAnim != null) accentAnim.cancel();
        Ui.accent = targetAccent();
        applyAccentNow();
    }

    private Drawable listSelector() {
        StateListDrawable s = new StateListDrawable();
        s.setExitFadeDuration(120);
        s.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(Ui.pressFill));
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(Ui.focusFill);
        focused.setStroke(Ui.dp(1), Ui.withAlpha(Ui.ring, 0x59));
        s.addState(new int[] {android.R.attr.state_focused}, focused);
        s.addState(new int[] {android.R.attr.state_selected}, new ColorDrawable(Ui.focusFill));
        s.addState(new int[0], new ColorDrawable(0));
        return s;
    }

    private void applyNpStyle() {
        int style = settings.npStyle;
        boolean full = style == Settings.NP_FULL_ART;
        npArt.setVisibility(style == Settings.NP_CLASSIC ? View.VISIBLE : View.GONE);
        npVinyl.setVisibility(style == Settings.NP_VINYL ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) npInfo.getLayoutParams();
        lp.leftMargin = full ? 0 : Ui.dp(14);
        npInfo.setLayoutParams(lp);
        // Full-art: the cover fills the screen and the title sits at the bottom over the scrim.
        npInfo.setGravity(full ? Gravity.BOTTOM : Gravity.TOP);
        npSpacer.setVisibility(full ? View.GONE : View.VISIBLE);
        if (svc != null) onPlayerChanged();
        Track t = svc == null ? null : lib.resolve(svc.current());
        if (t != null) loadNowArt(t);
        applyNpBackground();
        updateSpin();
    }

    private void applyNpBackground() {
        applyNpBackground(false);
    }

    /** Sharp art behind full-art mode, blurred art otherwise (and whenever lyrics are on top). */
    private void applyNpBackground(boolean crossfade) {
        boolean sharp = settings.npStyle == Settings.NP_FULL_ART && !settings.lyrics;
        Drawable next;
        if (sharp && nowSharp != null) {
            next = new android.graphics.drawable.BitmapDrawable(getResources(), nowSharp);
        } else if (sharp) {
            Track t = svc == null ? null : lib.resolve(svc.current());
            next = PlaceholderDrawable.of(t == null ? "" : t.albumOrFolder(), Glyphs.NOTE,
                    PlaceholderDrawable.SHAPE_ROUNDED, 0);
        } else if (nowBlurred != null) {
            next = new android.graphics.drawable.BitmapDrawable(getResources(), nowBlurred);
        } else {
            next = new ColorDrawable(0);
        }
        Drawable old = npBg.getDrawable();
        if (old instanceof android.graphics.drawable.TransitionDrawable) {
            old = ((android.graphics.drawable.TransitionDrawable) old).getDrawable(1);
        }
        if (crossfade && old != null) {
            android.graphics.drawable.TransitionDrawable fade =
                    new android.graphics.drawable.TransitionDrawable(new Drawable[] {old, next});
            fade.setCrossFadeEnabled(true);
            npBg.setImageDrawable(fade);
            fade.startTransition(450);
        } else {
            npBg.setImageDrawable(next);
        }
        int[] alphas = sharp ? new int[] {0x66, 0x10, 0x10, 0xB3, 0xF7}
                : Ui.light ? new int[] {0x8C, 0xBF, 0xF2} : new int[] {0x73, 0xA6, 0xF2};
        int[] colors = new int[alphas.length];
        for (int i = 0; i < alphas.length; i++) colors[i] = (alphas[i] << 24) | Ui.scrim;
        npScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors));
    }

    private void updateSpin() {
        npVinyl.setSpinning(npOpen && settings.npStyle == Settings.NP_VINYL && !settings.lyrics
                && svc != null && svc.isPlaying());
    }

    // ---- pages ----

    private void selectTab(int t) {
        tab = t;
        for (int i = 0; i < tabViews.length; i++) tabViews[i].setCurrent(i == t);
        stack.clear();
        if (searchMode) closeSearchBar();
        root = buildRoot();
        showPage(root);
    }

    private Page currentPage() {
        return stack.isEmpty() ? root : stack.get(stack.size() - 1);
    }

    private Page buildRoot() {
        Page p = new Page();
        switch (tab) {
            case TAB_HOME:
                buildHome(p);
                break;
            case TAB_SONGS: {
                List<Track> all = lib.tracks();
                p.tracks = all;
                if (!all.isEmpty()) {
                    p.rows.add(action(ACT_SHUFFLE_ALL, Glyphs.SHUFFLE, "Phát ngẫu nhiên",
                            Ui.count(all.size(), "bài hát")));
                }
                for (int i = 0; i < all.size(); i++) p.rows.add(trackRow(all.get(i), all, i, all.get(i).subtitle()));
                break;
            }
            case TAB_ALBUMS:
                for (Library.Group g : lib.albums()) p.rows.add(groupRow(g));
                break;
            case TAB_ARTISTS:
                for (Library.Group g : lib.artists()) p.rows.add(groupRow(g));
                break;
            case TAB_FOLDERS:
                if (lib.isLoaded() && !lib.tracks().isEmpty()) {
                    p.rows.add(action(ACT_RESCAN, Glyphs.REFRESH, "Quét lại thư viện",
                            "Tìm nhạc mới trong thẻ nhớ và bộ nhớ máy"));
                }
                for (Library.Group g : lib.folders()) p.rows.add(groupRow(g));
                break;
        }
        return p;
    }

    private void buildHome(Page p) {
        List<Track> all = lib.tracks();
        if (!all.isEmpty()) {
            p.rows.add(action(ACT_SHUFFLE_ALL, Glyphs.SHUFFLE, "Phát ngẫu nhiên", Ui.count(all.size(), "bài hát")));
        }
        p.rows.add(action(ACT_SYNC, Glyphs.DOWNLOAD, "Nhận nhạc từ laptop", "Chép nhạc qua cáp USB"));
        lastSleepStatus = sleepStatus();
        p.rows.add(action(ACT_SLEEP, Glyphs.TIMER, "Hẹn giờ tắt nhạc", lastSleepStatus));

        UserData data = UserData.get(this);
        p.rows.add(header("PLAYLIST"));
        for (UserData.Playlist pl : data.playlists()) p.rows.add(playlistRow(pl));
        p.rows.add(action(ACT_NEW_PLAYLIST, Glyphs.PLUS, "Tạo playlist mới", "Bấm giữ một bài hát để thêm vào playlist"));

        List<Track> recent = resolvePaths(data.recent(HOME_SECTION_SIZE));
        if (!recent.isEmpty()) {
            p.rows.add(header("NGHE GẦN ĐÂY"));
            for (int i = 0; i < recent.size(); i++) p.rows.add(trackRow(recent.get(i), recent, i, recent.get(i).subtitle()));
        }
        java.util.Map<String, Integer> counts = data.mostPlayed(HOME_SECTION_SIZE);
        List<Track> most = resolvePaths(new ArrayList<>(counts.keySet()));
        if (!most.isEmpty()) {
            p.rows.add(header("NGHE NHIỀU NHẤT"));
            for (int i = 0; i < most.size(); i++) {
                Track t = most.get(i);
                p.rows.add(trackRow(t, most, i, counts.get(t.path) + " lần nghe · " + t.artistOrUnknown()));
            }
        }
        List<Track> added = lib.recentlyAdded(HOME_SECTION_SIZE);
        if (!added.isEmpty()) {
            p.rows.add(header("MỚI THÊM"));
            for (int i = 0; i < added.size(); i++) p.rows.add(trackRow(added.get(i), added, i, added.get(i).subtitle()));
        }
    }

    /** Library tracks for stored paths, skipping files that are gone. */
    private List<Track> resolvePaths(List<String> paths) {
        ArrayList<Track> out = new ArrayList<>();
        for (String path : paths) {
            Track t = lib.byPath(path);
            if (t != null) out.add(t);
        }
        return out;
    }

    private String sleepStatus() {
        if (svc == null) return "Tắt";
        if (svc.sleepsAfterTrack()) return "Dừng khi hết bài đang phát";
        long left = svc.sleepRemaining();
        if (left <= 0) return "Tắt";
        return "Tắt nhạc sau " + ((left + 59_999) / 60_000) + " phút";
    }

    private Page playlistPage(long id) {
        UserData data = UserData.get(this);
        Page p = new Page();
        p.playlistId = id;
        p.title = data.playlistName(id);
        List<String> paths = data.playlistPaths(id);
        ArrayList<Track> tracks = new ArrayList<>();
        ArrayList<Integer> positions = new ArrayList<>();
        for (int i = 0; i < paths.size(); i++) {
            Track t = lib.byPath(paths.get(i));
            if (t == null) continue;
            tracks.add(t);
            positions.add(i);
        }
        p.tracks = tracks;
        p.sub = Ui.count(tracks.size(), "bài");
        for (int i = 0; i < tracks.size(); i++) {
            Row r = trackRow(tracks.get(i), tracks, i, tracks.get(i).artistOrUnknown());
            r.listIndex = positions.get(i);
            p.rows.add(r);
        }
        p.emptyText = "Playlist trống.\nBấm giữ một bài hát rồi chọn “Thêm vào playlist”.";
        return p;
    }

    /** Rebuilds the page on top of the stack (playlist or queue) after its contents changed. */
    private void refreshCurrentPage() {
        if (searchMode) return;
        if (stack.isEmpty()) {
            refreshRoot();
            return;
        }
        Page old = currentPage();
        Page fresh;
        if (old.playlistId >= 0) fresh = playlistPage(old.playlistId);
        else if (old.isQueue) fresh = queuePage();
        else return;
        saveScroll();
        fresh.firstPos = old.firstPos;
        fresh.top = old.top;
        stack.set(stack.size() - 1, fresh);
        showPage(fresh);
    }

    private Page groupPage(Library.Group g) {
        Page p = new Page();
        p.title = g.title;
        p.sub = g.subtitle;
        p.tracks = g.tracks;
        for (int i = 0; i < g.tracks.size(); i++) {
            Track t = g.tracks.get(i);
            String sub;
            if (g.kind == Library.Group.ARTIST) sub = t.albumOrFolder();
            else if (g.kind == Library.Group.ALBUM && t.trackNo > 0) sub = t.trackNo + " · " + t.artistOrUnknown();
            else sub = t.artistOrUnknown();
            p.rows.add(trackRow(t, g.tracks, i, sub));
        }
        return p;
    }

    private Page queuePage() {
        Page p = new Page();
        p.isQueue = true;
        p.title = "Hàng chờ";
        if (svc == null) return p;
        List<Track> order = svc.playOrder();
        p.sub = Ui.count(order.size(), "bài") + (svc.isShuffle() ? " · đang trộn" : "");
        int cur = svc.queuePosition();
        p.rows.add(action(ACT_SAVE_QUEUE, Glyphs.PLAYLIST, "Lưu hàng chờ thành playlist", null));
        for (int i = 0; i < order.size(); i++) {
            if (i == cur) p.rows.add(header("ĐANG PHÁT"));
            if (i == cur + 1) p.rows.add(header("TIẾP THEO"));
            Track t = lib.resolve(order.get(i));
            p.rows.add(trackRow(t, order, i, t.artistOrUnknown()));
        }
        p.firstPos = Math.max(0, cur);
        return p;
    }

    private void pushPage(Page p) {
        saveScroll();
        stack.add(p);
        showPage(p);
        list.requestFocus();
    }

    private void popPage() {
        if (stack.isEmpty()) return;
        stack.remove(stack.size() - 1);
        // Home shows history and playlists, which may have changed while a page was open.
        if (stack.isEmpty() && tab == TAB_HOME) refreshRoot();
        else showPage(currentPage());
        list.requestFocus();
    }

    private void saveScroll() {
        Page p = currentPage();
        if (p == null || searchMode) return;
        p.firstPos = list.getFirstVisiblePosition();
        View first = list.getChildAt(0);
        p.top = first == null ? 0 : first.getTop();
    }

    private void showPage(Page p) {
        boolean drilled = !stack.isEmpty();
        topBar.setVisibility(drilled && !searchMode ? View.GONE : View.VISIBLE);
        crumbBar.setVisibility(drilled && !searchMode ? View.VISIBLE : View.GONE);
        if (drilled) {
            crumbTitle.setText(p.title);
            crumbSub.setText(p.sub);
            int v = p.tracks.isEmpty() || p.isQueue ? View.GONE : View.VISIBLE;
            findViewById(R.id.crumbShuffle).setVisibility(v);
            crumbPlay.setVisibility(v);
        }
        adapter.setRows(p.rows);
        list.setSelectionFromTop(p.firstPos, p.top);
        updateEmpty();
        updateScanStatus();
    }

    private void refreshRoot() {
        boolean onRoot = stack.isEmpty() && !searchMode;
        if (onRoot) saveScroll();
        Page old = root;
        root = buildRoot();
        if (old != null) {
            root.firstPos = old.firstPos;
            root.top = old.top;
        }
        if (onRoot) showPage(root);
    }

    private void playPage(boolean shuffled) {
        Page p = currentPage();
        if (svc == null || p.tracks.isEmpty()) return;
        svc.playList(p.tracks, shuffled ? -1 : 0, shuffled);
    }

    private void showQueue() {
        if (svc == null || svc.queueSize() == 0) return;
        if (npOpen) closeNowPlaying();
        if (searchMode) closeSearchBar();
        if (!stack.isEmpty() && currentPage().isQueue) stack.remove(stack.size() - 1);
        pushPage(queuePage());
    }

    // ---- rows ----

    private static Row header(String title) {
        Row r = new Row();
        r.type = Row.HEADER;
        r.title = title;
        return r;
    }

    private static Row action(int action, int glyph, String title, String sub) {
        Row r = new Row();
        r.type = Row.ACTION;
        r.action = action;
        r.glyph = glyph;
        r.title = title;
        r.sub = sub;
        return r;
    }

    private static Row trackRow(Track t, List<Track> context, int index, String sub) {
        Row r = new Row();
        r.type = Row.TRACK;
        r.track = t;
        r.title = t.title;
        r.sub = sub;
        r.right = t.duration > 0 ? Ui.time(t.duration) : "";
        r.context = context;
        r.index = index;
        return r;
    }

    private static Row playlistRow(UserData.Playlist pl) {
        Row r = new Row();
        r.type = Row.PLAYLIST;
        r.playlistId = pl.id;
        r.title = pl.name;
        r.sub = Ui.count(pl.count, "bài");
        return r;
    }

    private static Row groupRow(Library.Group g) {
        Row r = new Row();
        r.type = Row.GROUP;
        r.group = g;
        r.title = g.title;
        r.sub = g.subtitle;
        return r;
    }

    private void onRowClick(Row r) {
        if (r == null) return;
        switch (r.type) {
            case Row.TRACK:
                if (svc == null) return;
                if (currentPage().isQueue && !searchMode) svc.jumpTo(r.index);
                else svc.playList(r.context, r.index, false);
                break;
            case Row.GROUP:
                if (searchMode) closeSearchBar();
                pushPage(groupPage(r.group));
                break;
            case Row.PLAYLIST:
                if (searchMode) closeSearchBar();
                pushPage(playlistPage(r.playlistId));
                break;
            case Row.ACTION:
                onAction(r.action);
                break;
        }
    }

    private void onAction(int action) {
        switch (action) {
            case ACT_SHUFFLE_ALL:
                if (svc != null) svc.playList(lib.tracks(), -1, true);
                break;
            case ACT_RESCAN:
                rescan();
                break;
            case ACT_SYNC:
                startSync(null);
                break;
            case ACT_SLEEP:
                showSleepDialog();
                break;
            case ACT_NEW_PLAYLIST:
                newPlaylist(Collections.<String>emptyList());
                break;
            case ACT_SAVE_QUEUE:
                if (svc == null) return;
                ArrayList<String> paths = new ArrayList<>();
                for (Track t : svc.playOrder()) paths.add(t.path);
                newPlaylist(paths);
                break;
        }
    }

    private boolean onRowLongClick(final Row r) {
        if (r == null) return false;
        if (r.type == Row.PLAYLIST) {
            playlistMenu(r);
            return true;
        }
        if (r.type != Row.TRACK || svc == null) return false;
        final Track t = lib.resolve(r.track);
        final Page page = currentPage();
        final boolean inQueue = page.isQueue && !searchMode;
        final boolean inPlaylist = page.playlistId >= 0 && !searchMode;
        ActionSheet sheet = new ActionSheet(this).header(t.title, t.artistOrUnknown(), t,
                PlaceholderDrawable.of(t.albumOrFolder(), Glyphs.NOTE, PlaceholderDrawable.SHAPE_ROUNDED, Ui.dpf(10)));
        if (inQueue) {
            if (r.index != svc.queuePosition()) {
                sheet.add(Glyphs.CLOSE, "Xóa khỏi hàng chờ", () -> svc.removeAt(r.index));
            }
        } else {
            sheet.add(Glyphs.NEXT, "Phát tiếp theo", () -> { svc.playNext(t); toast("Sẽ phát tiếp: " + t.title); });
            sheet.add(Glyphs.QUEUE, "Thêm vào hàng chờ", () -> { svc.addToQueue(t); toast("Đã thêm vào hàng chờ"); });
        }
        if (inPlaylist) {
            final long id = page.playlistId;
            sheet.add(Glyphs.CLOSE, "Xóa khỏi playlist",
                    () -> { UserData.get(this).removeFromPlaylist(id, r.listIndex); refreshCurrentPage(); });
            if (r.index > 0) {
                final int above = rowForIndex(page, r.index - 1).listIndex;
                sheet.add(Glyphs.CHEVRON_DOWN, 180f, "Chuyển lên",
                        () -> { UserData.get(this).movePlaylistItem(id, r.listIndex, above); refreshCurrentPage(); });
            }
            if (r.index < page.tracks.size() - 1) {
                final int below = rowForIndex(page, r.index + 1).listIndex;
                sheet.add(Glyphs.CHEVRON_DOWN, "Chuyển xuống",
                        () -> { UserData.get(this).movePlaylistItem(id, r.listIndex, below); refreshCurrentPage(); });
            }
        }
        sheet.add(Glyphs.PLAYLIST, "Thêm vào playlist…", () -> addToPlaylist(Collections.singletonList(t.path)));
        sheet.add(Glyphs.ALBUM, "Đến album", () -> openGroup(lib.albumOf(t)));
        sheet.add(Glyphs.PERSON, "Đến nghệ sĩ", () -> openGroup(lib.artistOf(t)));
        sheet.add(Glyphs.EDIT, "Sửa thông tin bài hát", () -> editInfo(t));
        sheet.addDanger(Glyphs.TRASH, "Xóa khỏi máy…", () -> confirmDelete(t));
        sheet.show();
        return true;
    }

    /** The track row playing context position i on a playlist page. */
    private static Row rowForIndex(Page page, int i) {
        for (Row row : page.rows) if (row.type == Row.TRACK && row.index == i) return row;
        return null;
    }

    private void playlistMenu(final Row r) {
        final long id = r.playlistId;
        final List<Track> tracks = resolvePaths(UserData.get(this).playlistPaths(id));
        new ActionSheet(this)
                .header(r.title, Ui.count(tracks.size(), "bài hát"), null,
                        PlaceholderDrawable.of(r.title, Glyphs.PLAYLIST, PlaceholderDrawable.SHAPE_ROUNDED, Ui.dpf(10)))
                .add(Glyphs.PLAY, "Phát", () -> {
                    if (svc != null && !tracks.isEmpty()) svc.playList(tracks, 0, false);
                })
                .add(Glyphs.SHUFFLE, "Phát ngẫu nhiên", () -> {
                    if (svc != null && !tracks.isEmpty()) svc.playList(tracks, -1, true);
                })
                .add(Glyphs.EDIT, "Đổi tên", () -> prompt(Glyphs.EDIT, "Đổi tên playlist", r.title, "Tên playlist",
                        "Lưu", name -> {
                            UserData.get(this).renamePlaylist(id, name);
                            refreshRoot();
                        }))
                .addDanger(Glyphs.TRASH, "Xóa playlist", () -> new CardDialog(this)
                        .dangerIcon(Glyphs.TRASH)
                        .title("Xóa playlist “" + r.title + "”?")
                        .message("Chỉ xóa danh sách, các bài hát vẫn còn trong máy.")
                        .cancel("Hủy")
                        .danger("Xóa", () -> {
                            UserData.get(this).deletePlaylist(id);
                            refreshRoot();
                        })
                        .show())
                .show();
    }

    // ---- dialogs ----

    /** Asks for one line of text; done hears it trimmed, and only if it is not empty. */
    private void prompt(int glyph, String title, String initial, String hint, String confirm,
                        final TextChoice done) {
        CardDialog d = new CardDialog(this).icon(glyph).title(title);
        final EditText input = d.field(null, initial, hint);
        d.cancel("Hủy")
                .primary(confirm, () -> {
                    String text = input.getText().toString().trim();
                    if (!text.isEmpty()) done.picked(text);
                })
                .show();
    }

    private void newPlaylist(final List<String> paths) {
        prompt(Glyphs.PLAYLIST, "Playlist mới", "", "Tên playlist", "Tạo", name -> {
            UserData data = UserData.get(this);
            long id = data.createPlaylist(name);
            if (!paths.isEmpty()) data.addToPlaylist(id, paths);
            toast(paths.isEmpty() ? "Đã tạo “" + name + "”" : "Đã lưu " + paths.size() + " bài vào “" + name + "”");
            refreshRoot();
        });
    }

    /** Picks a playlist for these songs from a card, the new-playlist choice first so it never scrolls away. */
    private void addToPlaylist(final List<String> paths) {
        final List<UserData.Playlist> lists = UserData.get(this).playlists();
        Track one = paths.size() == 1 ? lib.resolve(new Track(paths.get(0))) : null;
        if (one != null && one.title == null) one = null; // not in the library: no title to show
        ActionSheet sheet = new ActionSheet(this).header("Thêm vào playlist",
                one != null ? one.title : Ui.count(paths.size(), "bài hát"), one,
                PlaceholderDrawable.of("playlist", Glyphs.PLAYLIST, PlaceholderDrawable.SHAPE_ROUNDED, Ui.dpf(10)));
        sheet.add(Glyphs.PLUS, "Tạo playlist mới…", () -> newPlaylist(paths));
        for (final UserData.Playlist p : lists) {
            sheet.add(Glyphs.PLAYLIST, p.name, () -> {
                UserData.get(this).addToPlaylist(p.id, paths);
                toast("Đã thêm vào “" + p.name + "”");
                refreshCurrentPage();
            });
        }
        sheet.show();
    }

    private void editInfo(final Track t) {
        CardDialog d = new CardDialog(this).icon(Glyphs.EDIT).title("Sửa thông tin bài hát")
                .subtitle(t.fileName());
        final EditText title = d.field("TÊN BÀI HÁT", t.title, "Tên bài hát");
        final EditText artist = d.field("NGHỆ SĨ", t.artist, "Nghệ sĩ");
        final EditText album = d.field("ALBUM", t.album, "Album");
        d.cancel("Hủy")
                .primary("Lưu", () -> {
                    UserData.get(this).setOverride(t.path, title.getText().toString(),
                            artist.getText().toString(), album.getText().toString());
                    lib.reloadOverrides();
                    toast("Đã lưu. File nhạc gốc không bị thay đổi.");
                })
                .show();
    }

    /**
     * Asks, then deletes the song's file and lyrics. A row opened by swiping stays open while asking: it closes
     * on cancel, or slides away once the file is gone.
     */
    private void confirmDelete(final Track t) {
        final SwipeListView swipe = (SwipeListView) list;
        final boolean[] deleted = {false};
        new CardDialog(this)
                .dangerIcon(Glyphs.TRASH)
                .title("Xóa “" + t.title + "” khỏi máy?")
                .message("File nhạc (và file lời .lrc đi kèm, nếu có) sẽ bị xóa hẳn, không khôi phục được.")
                .cancel("Hủy")
                .danger("Xóa", () -> {
                    java.io.File audio = new java.io.File(t.path);
                    if (!audio.delete() && audio.exists()) {
                        toast("Không xóa được file. Kiểm tra quyền Shared Files của Encore Music.");
                        return;
                    }
                    deleted[0] = true;
                    String name = audio.getName();
                    int dot = name.lastIndexOf('.');
                    new java.io.File(audio.getParentFile(), (dot > 0 ? name.substring(0, dot) : name) + ".lrc")
                            .delete();
                    UserData.get(this).forget(t.path);
                    toast("Đã xóa “" + t.title + "”");
                    swipe.dismissOpenRow(() -> {
                        dropRows(t.path);
                        // Only this file is gone: drop it from the library and the queue, no full rescan.
                        lib.remove(t.path);
                        if (svc != null) {
                            java.util.HashSet<String> queued = new java.util.HashSet<>();
                            for (Track q : svc.playOrder()) queued.add(q.path);
                            queued.remove(t.path);
                            svc.retainOnly(queued);
                        }
                    });
                })
                .onDismiss(() -> {
                    if (!deleted[0]) swipe.closeSwipe();
                })
                .show();
    }

    /** Takes a deleted song's rows out of the list at once; the library update that follows rebuilds the pages. */
    private void dropRows(String path) {
        ArrayList<Row> keep = new ArrayList<>();
        for (Row r : adapter.rows) {
            if (!(r.type == Row.TRACK && r.track != null && path.equals(r.track.path))) keep.add(r);
        }
        adapter.setRows(keep);
    }

    private void showSleepDialog() {
        if (svc == null) return;
        SleepTimerDialog.show(this, svc, message -> {
            toast(message);
            if (tab == TAB_HOME && stack.isEmpty() && !searchMode) refreshRoot();
        });
    }

    // ---- laptop sync ----

    private void startSync(String host) {
        if (sync != null) return;
        final android.content.SharedPreferences prefs = getSharedPreferences("sync", MODE_PRIVATE);
        final CardDialog progress = new CardDialog(this)
                .icon(Glyphs.DOWNLOAD)
                .title("Nhận nhạc từ laptop")
                .subtitle("Đang tìm laptop…")
                .cancelable(false);
        final CardDialog.Progress bar = progress.progress();
        progress.button("Hủy", () -> {
            if (sync != null) sync.cancel();
        }).show();
        sync = new LaptopSync();
        java.util.HashMap<String, String> have = new java.util.HashMap<>();
        for (Track t : lib.tracks()) have.put(LaptopSync.haveKey(t.fileName()), t.path);
        sync.start(host != null ? host : prefs.getString("host", null), have, new LaptopSync.Listener() {
            @Override
            public void onStatus(String text) {
                progress.setSubtitle(text);
            }

            @Override
            public void onFound(String found) {
                prefs.edit().putString("host", found).apply();
                progress.setSubtitle("Đã kết nối " + found);
            }

            @Override
            public void onProgress(int index, int total, String name, int percent) {
                progress.setSubtitle("Đang tải " + (index + 1) + "/" + total + " · " + percent + "%");
                progress.setMessage(name);
                bar.setFraction((index + percent / 100f) / Math.max(1, total));
            }

            @Override
            public void onSaved(String path) {
                // The waveform is measured now, in the background, so it shows at once when the song is played.
                if (!path.toLowerCase().endsWith(".lrc")) {
                    Waveform.get(MainActivity.this).prepare(Collections.singletonList(path));
                    return;
                }
                // "No lyrics" may be remembered for this song; read again, and show them now if it is playing.
                Lyrics.forgetAll();
                Track playing = svc == null ? null : lib.resolve(svc.current());
                if (playing != null) loadLyrics(playing);
            }

            @Override
            public void onDone(int downloaded, int skipped, String error, boolean notFound) {
                sync = null;
                if (isFinishing() || isDestroyed()) return; // its windows are gone: nothing to show on
                progress.dismiss();
                if (notFound) {
                    new CardDialog(MainActivity.this)
                            .dangerIcon(Glyphs.CLOSE)
                            .title("Không tìm thấy laptop")
                            .message(error + "\n\nNếu máy chủ đang chạy, nhập địa chỉ nó in ra (dạng 169.254.x.x).")
                            .cancel("Đóng")
                            .primary("Nhập địa chỉ", () -> prompt(Glyphs.DOWNLOAD, "Địa chỉ laptop",
                                    prefs.getString("host", "169.254."), "169.254.x.x", "Kết nối",
                                    MainActivity.this::startSync))
                            .show();
                    return;
                }
                String summary = downloaded > 0 ? "Đã nhận " + downloaded + " file" : "Không có file mới";
                if (skipped > 0) summary += " · bỏ qua " + skipped + " file đã có";
                toast(error == null ? summary : error + (downloaded > 0 ? "\n" + summary : ""));
                if (downloaded > 0) rescan();
            }
        });
    }

    private void openGroup(Library.Group g) {
        if (g == null) return;
        if (searchMode) closeSearchBar();
        pushPage(groupPage(g));
    }

    private final class RowAdapter extends BaseAdapter {
        private List<Row> rows = Collections.emptyList();
        private final LayoutInflater inflater = LayoutInflater.from(MainActivity.this);
        private final float radius = Ui.dpf(6);

        void setRows(List<Row> r) {
            rows = r;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return rows.size(); }
        @Override public Row getItem(int p) { return p >= 0 && p < rows.size() ? rows.get(p) : null; }
        @Override public long getItemId(int p) { return p; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int p) { return rows.get(p).type == Row.HEADER ? 0 : 1; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int p) { return rows.get(p).type != Row.HEADER; }

        /** Rows are themed and sized once, when inflated; appearance changes re-inflate them. */
        private View inflate(int layout, ViewGroup parent) {
            View v = inflater.inflate(layout, parent, false);
            if (layout == R.layout.row) {
                v.getLayoutParams().height = Ui.dp(Ui.rowHeightDp());
                View artView = v.findViewById(R.id.art);
                artView.getLayoutParams().width = artView.getLayoutParams().height = Ui.dp(Ui.rowArtDp());
                IconView trash = (IconView) v.findViewById(R.id.rowDeleteIcon);
                trash.glyph(Glyphs.TRASH).color(0xFFFFFFFF).scale(0.55f).describe("Xóa khỏi máy");
                // The list handles the tap (SwipeListView), so the icon must not take it.
                trash.setClickable(false);
                trash.setFocusable(false);
            }
            Ui.applyTheme(v);
            Ui.applyTextScale(v);
            return v;
        }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            Row r = rows.get(position);
            if (r.type == Row.HEADER) {
                TextView h = convert != null ? (TextView) convert : (TextView) inflate(R.layout.row_header, parent);
                h.setText(r.title);
                return h;
            }
            View v = convert != null ? convert : inflate(R.layout.row, parent);
            ((SwipeListView) list).resetRow(v);
            ImageView artView = (ImageView) v.findViewById(R.id.art);
            TextView title = (TextView) v.findViewById(R.id.title);
            TextView sub = (TextView) v.findViewById(R.id.sub);
            TextView right = (TextView) v.findViewById(R.id.right);
            title.setText(r.title);
            sub.setText(r.sub);
            right.setText(r.right);
            boolean playing = r.type == Row.TRACK && r.track.path.equals(currentPath);
            title.setTextColor(playing || r.type == Row.ACTION ? Ui.accent : Ui.text);
            int thumb = Ui.dp(Ui.rowArtDp());
            switch (r.type) {
                case Row.TRACK:
                    art.loadTrack(artView, r.track, thumb, radius,
                            PlaceholderDrawable.of(r.track.albumOrFolder(), Glyphs.NOTE,
                                    PlaceholderDrawable.SHAPE_ROUNDED, radius));
                    break;
                case Row.GROUP:
                    Library.Group g = r.group;
                    if (g.kind == Library.Group.FOLDER) {
                        artView.setTag(null);
                        artView.setImageDrawable(PlaceholderDrawable.of(g.title, Glyphs.FOLDER,
                                PlaceholderDrawable.SHAPE_ROUNDED, radius));
                    } else if (g.kind == Library.Group.ARTIST) {
                        art.load(artView, g.tracks.get(0), thumb, ArtCache.CIRCLE, 0,
                                PlaceholderDrawable.of(g.title, Glyphs.PERSON, PlaceholderDrawable.SHAPE_CIRCLE, 0));
                    } else {
                        // An album without art shows the default cover, like its songs.
                        art.loadTrack(artView, g.tracks.get(0), thumb, radius,
                                PlaceholderDrawable.of(g.title, Glyphs.ALBUM, PlaceholderDrawable.SHAPE_ROUNDED,
                                        radius));
                    }
                    break;
                case Row.PLAYLIST:
                    artView.setTag(null);
                    artView.setImageDrawable(PlaceholderDrawable.of(r.title, Glyphs.PLAYLIST,
                            PlaceholderDrawable.SHAPE_ROUNDED, radius));
                    break;
                default:
                    artView.setTag(null);
                    artView.setImageDrawable(PlaceholderDrawable.action(r.glyph, radius));
                    break;
            }
            return v;
        }
    }

    // ---- empty state & scanning ----

    private void updateEmpty() {
        if (adapter.getCount() > 0) {
            emptyView.setVisibility(View.GONE);
            return;
        }
        emptyView.setVisibility(View.VISIBLE);
        emptyAction.setVisibility(View.GONE);
        if (searchMode) {
            String q = searchInput.getText().toString().trim();
            emptyIcon.glyph(Glyphs.SEARCH);
            emptyText.setText(q.isEmpty() ? "Gõ tên bài hát, nghệ sĩ hoặc album.\nKhông cần gõ dấu."
                    : "Không có kết quả cho “" + q + "”");
            return;
        }
        emptyIcon.glyph(Glyphs.NOTE);
        if (currentPage() != null && currentPage().emptyText != null) {
            emptyIcon.glyph(Glyphs.PLAYLIST);
            emptyText.setText(currentPage().emptyText);
        } else if (!lib.tracks().isEmpty()) {
            emptyText.setText("Trống");
        } else if (!lib.isLoaded() || lib.isScanning()) {
            emptyText.setText(lib.status().isEmpty() ? "Đang tìm nhạc…" : lib.status());
        } else {
            List<String> roots = lib.roots();
            emptyText.setText(roots.isEmpty()
                    ? "Không đọc được thẻ nhớ hay bộ nhớ máy."
                    : "Không tìm thấy bài hát nào trong:\n" + TextUtils.join("\n", roots)
                    + "\n\nChép nhạc (MP3, M4A, FLAC, OGG, WAV) vào thẻ nhớ rồi bấm Quét lại.");
            emptyAction.setVisibility(View.VISIBLE);
        }
    }

    private void updateScanStatus() {
        boolean show = lib.isScanning() && !lib.status().isEmpty() && !lib.tracks().isEmpty() && !searchMode;
        scanStatus.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) scanStatus.setText(lib.status());
    }

    private void rescan() {
        manualRescan = true;
        lib.rescan();
        updateEmpty();
    }

    @Override
    public void onLibraryChanged() {
        shownQueue = null; // titles may have changed: the queue page is rebuilt below
        refreshRoot();
        if (!stack.isEmpty() && currentPage().playlistId >= 0) refreshCurrentPage();
        if (searchMode) runSearch();
        if (svc != null) onPlayerChanged();
    }

    @Override
    public void onScanStatus(String status, boolean scanning) {
        // A finished scan is the authoritative file list: forget queued songs that are gone.
        if (!scanning && svc != null) svc.retainOnly(lib.paths());
        updateScanStatus();
        if (adapter.getCount() == 0) updateEmpty();
        if (!scanning && manualRescan) {
            manualRescan = false;
            toast("Đã quét xong: " + Ui.count(lib.tracks().size(), "bài hát"));
        }
    }

    // ---- search ----

    private void startSearch(String initial) {
        if (!searchMode) saveScroll();
        searchMode = true;
        topBar.setVisibility(View.VISIBLE);
        crumbBar.setVisibility(View.GONE);
        tabsBar.setVisibility(View.GONE);
        searchBar.setVisibility(View.VISIBLE);
        scanStatus.setVisibility(View.GONE);
        searchInput.setText(initial);
        searchInput.setSelection(searchInput.length());
        searchInput.requestFocus();
        runSearch();
    }

    /** Leaves search mode without redrawing the page (the caller shows the next one). */
    private void closeSearchBar() {
        searchMode = false;
        searchInput.setText("");
        searchBar.setVisibility(View.GONE);
        tabsBar.setVisibility(View.VISIBLE);
    }

    private void exitSearch() {
        closeSearchBar();
        showPage(currentPage());
        list.requestFocus();
    }

    private void runSearch() {
        if (!searchMode) return;
        String q = searchInput.getText().toString();
        ArrayList<Row> rows = new ArrayList<>();
        if (!q.trim().isEmpty()) {
            List<Library.Group> artists = Library.searchGroups(lib.artists(), q, 3);
            List<Library.Group> albums = Library.searchGroups(lib.albums(), q, 3);
            List<Track> tracks = lib.searchTracks(q, 300);
            if (!artists.isEmpty()) {
                rows.add(header("NGHỆ SĨ"));
                for (Library.Group g : artists) rows.add(groupRow(g));
            }
            if (!albums.isEmpty()) {
                rows.add(header("ALBUM"));
                for (Library.Group g : albums) rows.add(groupRow(g));
            }
            if (!tracks.isEmpty()) {
                rows.add(header("BÀI HÁT"));
                for (int i = 0; i < tracks.size(); i++) {
                    Track t = tracks.get(i);
                    rows.add(trackRow(t, tracks, i, t.artistOrUnknown() + " · " + t.albumOrFolder()));
                }
            }
        }
        adapter.setRows(rows);
        list.setSelection(0);
        updateEmpty();
    }

    private void playFirstResult() {
        for (int i = 0; i < adapter.getCount(); i++) {
            Row r = adapter.getItem(i);
            if (r.type == Row.TRACK) {
                onRowClick(r);
                return;
            }
        }
    }

    // ---- player ----

    @Override
    public void onPlayerChanged() {
        if (svc == null) return;
        String err = svc.takeError();
        if (err != null) toast(err);
        Track t = lib.resolve(svc.current());
        boolean has = t != null;
        mini.setVisibility(has ? View.VISIBLE : View.GONE);
        miniProgress.setVisibility(has ? View.VISIBLE : View.GONE);
        if (!has) {
            currentPath = null;
            if (npOpen) closeNowPlaying();
            adapter.notifyDataSetChanged();
            return;
        }
        boolean playing = svc.isPlaying();
        miniTitle.setText(t.title);
        miniArtist.setText(t.artistOrUnknown());
        miniPlay.glyph(playing ? Glyphs.PAUSE : Glyphs.PLAY);
        npPlay.glyph(playing ? Glyphs.PAUSE : Glyphs.PLAY);
        npTitle.setText(t.title);
        npArtist.setText(t.artistOrUnknown());
        npAlbum.setText(t.albumOrFolder());
        npHeader.setText(npHeaderText(t));
        npShuffle.toggle(svc.isShuffle());
        int repeat = svc.repeatMode();
        npRepeat.glyph(repeat == PlayerService.REPEAT_ONE ? Glyphs.REPEAT_ONE : Glyphs.REPEAT)
                .toggle(repeat != PlayerService.REPEAT_OFF);
        Track next = lib.resolve(svc.upNext());
        boolean full = settings.npStyle == Settings.NP_FULL_ART;
        int nextVisibility = full ? View.GONE : next == null ? View.INVISIBLE : View.VISIBLE;
        npNextLabel.setVisibility(nextVisibility);
        npNext.setVisibility(full ? View.GONE : View.VISIBLE);
        npNext.setText(next == null ? "" : next.title + " — " + next.artistOrUnknown());

        int queuePos = svc.queuePosition();
        if (!t.path.equals(currentPath)) {
            if (currentPath != null) {
                // Slide in from the side the song came from: forward from the right, back from the left.
                boolean wrappedForward = lastQueuePos == svc.queueSize() - 1 && queuePos == 0;
                animateTrackChange(queuePos >= lastQueuePos || wrappedForward ? 1 : -1);
            }
            currentPath = t.path;
            if (tab == TAB_HOME && stack.isEmpty() && !searchMode) refreshRoot();
            art.loadTrack(miniArt, t, Ui.dp(40), Ui.dpf(6),
                    PlaceholderDrawable.of(t.albumOrFolder(), Glyphs.NOTE, PlaceholderDrawable.SHAPE_ROUNDED, Ui.dpf(6)));
            loadNowArt(t);
            loadLyrics(t);
            loadWaveform(t);
            adapter.notifyDataSetChanged();
        }
        // Rebuild the open queue page only when the queue or the current entry changed, not on play/pause.
        String queueShape = svc.queueVersion() + "/" + queuePos;
        if (!searchMode && !stack.isEmpty() && currentPage().isQueue && !queueShape.equals(shownQueue)) {
            shownQueue = queueShape;
            saveScroll();
            Page old = currentPage();
            Page q = queuePage();
            q.firstPos = old.firstPos;
            q.top = old.top;
            stack.set(stack.size() - 1, q);
            showPage(q);
        }
        lastQueuePos = queuePos;
        if (eqOpen) refreshEq();
        updateSpin();
        updateProgress();
    }

    private void animateTrackChange(int direction) {
        View[] slide = {npInfo, (View) miniTitle.getParent()};
        for (View v : slide) {
            v.animate().cancel();
            v.setTranslationX(direction * Ui.dpf(28));
            v.setAlpha(0f);
            v.animate().translationX(0).alpha(1f).setDuration(280)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
        fadeIn(miniArt);
    }

    /** Art arrives a moment after the title; let it settle in instead of popping. */
    private static void fadeIn(View v) {
        v.animate().cancel();
        v.setAlpha(0.3f);
        v.setScaleX(0.96f);
        v.setScaleY(0.96f);
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(300)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    private void loadWaveform(Track t) {
        npSeek.clearLevels();
        Waveform.get(this).load(t.path, (path, levels) -> {
            if (path.equals(currentPath)) npSeek.setLevels(levels, path);
        });
    }

    private void loadNowArt(final Track t) {
        nowArtPath = t.path;
        final boolean full = settings.npStyle == Settings.NP_FULL_ART;
        int size = full ? Math.max(Ui.dp(360), Math.max(rootView.getWidth(), rootView.getHeight())) : Ui.dp(200);
        art.loadNow(t, size, full ? 0 : Ui.dpf(10), (track, artBitmap, blurred, accent) -> {
            if (!track.path.equals(nowArtPath)) return;
            nowSharp = artBitmap;
            nowBlurred = blurred;
            if (artBitmap != null) {
                npArt.setImageBitmap(artBitmap);
            } else {
                npArt.setImageDrawable(PlaceholderDrawable.of(track.albumOrFolder(), Glyphs.NOTE,
                        PlaceholderDrawable.SHAPE_ROUNDED, Ui.dpf(10)));
            }
            npVinyl.setArt(artBitmap, track.albumOrFolder());
            applyNpBackground(true);
            fadeIn(settings.npStyle == Settings.NP_VINYL ? npVinyl : npArt);
            rawArtAccent = accent;
            animateAccent(targetAccent());
        });
    }

    /** With lyrics covering the title, the header names the song instead of the queue position. */
    private String npHeaderText(Track t) {
        String h = settings.lyrics ? t.title + "  ·  " + t.artistOrUnknown()
                : "ĐANG PHÁT  ·  " + (svc.queuePosition() + 1) + " / " + svc.queueSize();
        if (svc.sleepsAfterTrack()) return h + "  ·  dừng sau bài này";
        long left = svc.sleepRemaining();
        return left > 0 ? h + "  ·  tắt sau " + Ui.time(left) : h;
    }

    private void updateProgress() {
        if (svc == null) return;
        String sleep = sleepStatus();
        if (!sleep.equals(lastSleepStatus) && tab == TAB_HOME && stack.isEmpty() && !searchMode) refreshRoot();
        if (svc.current() == null) return;
        long pos = svc.position(), dur = svc.duration();
        miniProgress.setFraction(dur > 0 ? pos / (float) dur : 0f);        if (npOpen) {
            npSeek.setProgress(pos, dur);
            if (!npSeek.isDragging()) npPos.setText(Ui.time(pos));
            npDur.setText(dur > 0 ? Ui.time(dur) : "--:--");
            Track t = lib.resolve(svc.current());
            String header = npHeaderText(t);
            if (!header.contentEquals(npHeader.getText())) npHeader.setText(header);
            if (settings.lyrics) npLyrics.setPosition(pos);
        }
    }

    private void seekBy(long delta) {
        if (svc == null) return;
        long dur = svc.duration();
        long target = Math.max(0, svc.position() + delta);
        if (dur > 0) target = Math.min(target, dur - 1000);
        svc.seekTo(target);
        updateProgress();
    }

    // ---- lyrics ----

    private void loadLyrics(final Track t) {
        npLyrics.setLyrics(null);
        npLyrics.setEmpty("Đang tìm lời bài hát…", "");
        Lyrics.load(t, (track, lyrics) -> {
            if (!track.path.equals(currentPath)) return;
            if (lyrics != null) {
                npLyrics.setLyrics(lyrics);
                updateProgress();
                return;
            }
            String name = track.fileName();
            int dot = name.lastIndexOf('.');
            String lrc = (dot > 0 ? name.substring(0, dot) : name) + ".lrc";
            npLyrics.setEmpty("Chưa có lời bài hát",
                    "Đặt file “" + lrc + "” vào cùng thư mục với bài hát.");
        });
    }

    private void toggleLyrics() {
        settings.lyrics = !settings.lyrics;
        settings.save(this);
        applyLyricsVisibility();
    }

    private void applyLyricsVisibility() {
        boolean on = settings.lyrics;
        npMiddle.setVisibility(on ? View.INVISIBLE : View.VISIBLE);
        npLyrics.setVisibility(on ? View.VISIBLE : View.GONE);
        npLyricsBtn.toggle(on);
        applyNpBackground();
        if (svc != null) onPlayerChanged();
        updateSpin();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    // ---- now playing ----

    private void openNowPlaying() {
        if (svc == null || svc.current() == null || npOpen) return;
        npOpen = true;
        nowPlaying.setVisibility(View.VISIBLE);
        nowPlaying.setTranslationY(rootView.getHeight());
        nowPlaying.animate().translationY(0).setDuration(260).setInterpolator(new DecelerateInterpolator()).start();
        updateProgress();
        updateSpin();
    }

    private void closeNowPlaying() {
        if (!npOpen) return;
        npOpen = false;
        updateSpin();
        nowPlaying.animate().translationY(rootView.getHeight()).setDuration(220)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (!npOpen) nowPlaying.setVisibility(View.GONE);
                }).start();
        list.requestFocus();
    }

    /** While a panel covers the screen, keep the trackpad from wandering into the library underneath. */
    private void setLibraryFocusable(boolean on) {
        ((ViewGroup) libraryView).setDescendantFocusability(
                on ? ViewGroup.FOCUS_BEFORE_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    }

    private void slideIn(View panel) {
        panel.setVisibility(View.VISIBLE);
        panel.setTranslationY(rootView.getHeight());
        panel.animate().translationY(0).setDuration(240).setInterpolator(new DecelerateInterpolator()).start();
    }

    private void slideOut(final View panel, final Runnable stillClosed) {
        panel.animate().translationY(rootView.getHeight()).setDuration(200)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (stillClosed == null) panel.setVisibility(View.GONE);
                    else stillClosed.run();
                }).start();
    }

    // ---- chips (presets and settings) ----

    private TextView chip(LinearLayout row, String text, final boolean selected) {
        final TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        t.setFocusable(true);
        t.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(32));
        lp.rightMargin = Ui.dp(8);
        row.addView(t, lp);
        Ui.applyTextScale(t);
        styleChip(t, selected);
        return t;
    }

    private static void styleChip(TextView chip, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dpf(16));
        bg.setColor(selected ? Ui.accent : Ui.chipFill);
        bg.setStroke(Ui.dp(chip.isFocused() ? 2 : 1), chip.isFocused() ? Ui.ring : Ui.chipStroke);
        chip.setBackground(bg);
        chip.setTextColor(selected ? Ui.onAccent : Ui.text);
    }

    // ---- equalizer ----

    private void bindEqViews() {
        eqPanel = findViewById(R.id.eqPanel);
        eqPresetsScroll = findViewById(R.id.eqPresetsScroll);
        eqBassRow = findViewById(R.id.eqBassRow);
        eqSwitch = (SwitchView) findViewById(R.id.eqSwitch);
        eqMessage = (TextView) findViewById(R.id.eqMessage);
        eqBassValue = (TextView) findViewById(R.id.eqBassValue);
        eqPresets = (LinearLayout) findViewById(R.id.eqPresets);
        eqBands = (LinearLayout) findViewById(R.id.eqBands);
        eqBass = (SeekView) findViewById(R.id.eqBass);
        eqBass.setFocusable(true);
        icon(R.id.eqClose, Glyphs.CHEVRON_DOWN, "Đóng").setOnClickListener(v -> closeEq());
        eqSwitch.setContentDescription("Bật/tắt bộ chỉnh âm");
        eqSwitch.setOnClickListener(v -> {
            if (eqFx == null) return;
            eqFx.setEnabled(!eqFx.isEnabled());
            refreshEq();
        });
        eqBass.setListener(new SeekView.Listener() {
            @Override
            public void onSeekPreview(long value) {
                setBass(value);
            }

            @Override
            public void onSeek(long value) {
                setBass(value);
            }
        });
    }

    private void setBass(long value) {
        if (eqFx == null) return;
        eqFx.setBass((short) value);
        refreshEq();
    }

    private void openEq() {
        if (svc == null || eqOpen) return;
        AudioFx fx = svc.fx();
        if (fx != eqFx) buildEq(fx);
        eqOpen = true;
        refreshEq();
        setLibraryFocusable(false);
        slideIn(eqPanel);
        View first = eqBandViews.isEmpty() ? eqSwitch : eqBandViews.get(0);
        first.requestFocus();
    }

    private void closeEq() {
        if (!eqOpen) return;
        eqOpen = false;
        setLibraryFocusable(true);
        slideOut(eqPanel, () -> {
            if (!eqOpen) eqPanel.setVisibility(View.GONE);
        });
        list.requestFocus();
    }

    private void buildEq(AudioFx fx) {
        eqFx = fx;
        eqPresets.removeAllViews();
        eqBands.removeAllViews();
        eqChips.clear();
        eqBandViews.clear();

        TextView custom = chip(eqPresets, "Tùy chỉnh", false);
        custom.setFocusable(false);
        custom.setClickable(false);
        eqChips.add(custom);
        for (int i = 0; i < fx.presetNames.length; i++) {
            final int preset = i;
            TextView c = chip(eqPresets, AudioFx.presetLabel(fx.presetNames[i]), false);
            c.setOnFocusChangeListener((v, has) -> refreshEq());
            c.setOnClickListener(v -> {
                eqFx.usePreset(preset);
                refreshEq();
            });
            eqChips.add(c);
        }
        for (int b = 0; b < fx.bands; b++) {
            EqBandView v = new EqBandView(this, b, fx.minLevel, fx.maxLevel, fx.centerHz[b]);
            v.setListener((view, level) -> {
                eqFx.setBand(view.band(), level);
                refreshEq();
            });
            eqBands.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            eqBandViews.add(v);
        }
    }

    private void refreshEq() {
        AudioFx fx = eqFx;
        if (fx == null) return;
        eqSwitch.setOn(fx.isEnabled());
        for (int i = 0; i < eqChips.size(); i++) {
            boolean selected = fx.isEnabled() && (i == 0 ? fx.preset() == AudioFx.CUSTOM : fx.preset() == i - 1);
            styleChip(eqChips.get(i), selected);
        }
        for (int b = 0; b < eqBandViews.size(); b++) {
            EqBandView v = eqBandViews.get(b);
            v.setLevel(fx.level(b));
            v.setDimmed(!fx.isEnabled());
        }
        eqBass.setProgress(fx.bassStrength(), 1000);
        eqBassValue.setText(fx.bassStrength() / 10 + "%");
        // The equalizer only reaches tracks the app decodes itself; say so when one fell back.
        boolean fallback = svc != null && svc.current() != null && svc.isPrepared() && !svc.fxActive();
        eqMessage.setVisibility(fallback ? View.VISIBLE : View.GONE);
        eqMessage.setText("Bài đang phát dùng bộ phát của hệ thống (máy không tự giải mã được định dạng này), "
                + "nên chỉnh âm chưa có tác dụng với bài này.");
    }

    // ---- about ----

    private void showAbout() {
        String version = "?";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            // This app's own package is always there.
        }
        new CardDialog(this)
                .icon(Glyphs.INFO)
                .title(getString(R.string.app_name))
                .subtitle("Phiên bản " + version)
                .message("Trình phát nhạc cho BlackBerry 10.\nTác giả: DangDHH")
                .primary("Đóng", null)
                .show();
    }

    // ---- settings ----

    private void openSettings() {
        if (settingsOpen) return;
        settingsOpen = true;
        settingsFocusKey = null;
        buildSettings();
        setLibraryFocusable(false);
        slideIn(settingsPanel);
        View first = settingsViews.get("theme:" + settings.theme);
        if (first != null) first.requestFocus();
    }

    private void closeSettings() {
        if (!settingsOpen) return;
        settingsOpen = false;
        setLibraryFocusable(true);
        slideOut(settingsPanel, () -> {
            if (!settingsOpen) settingsPanel.setVisibility(View.GONE);
        });
        list.requestFocus();
    }

    private void onSettingsChanged(boolean appearance, boolean npStyle) {
        settings.save(this);
        if (appearance) applyAppearance();
        if (npStyle) applyNpStyle();
        buildSettings();
    }

    /** Rebuilt after every change so selections and colours are current; focus returns to the same choice. */
    private void buildSettings() {
        View focused = getCurrentFocus();
        if (focused != null) {
            for (java.util.Map.Entry<String, View> e : settingsViews.entrySet()) {
                if (e.getValue() == focused) settingsFocusKey = e.getKey();
            }
        }
        settingsBody.removeAllViews();
        settingsViews.clear();

        choiceSection("GIAO DIỆN", "theme", new String[] {"Tối", "Đen tuyệt đối", "Sáng"}, settings.theme, i -> {
            settings.theme = i;
            onSettingsChanged(true, false);
        });

        LinearLayout accentRow = section("MÀU NHẤN");
        TextView fromArt = chip(accentRow, "Theo ảnh bìa", settings.accent == Settings.ACCENT_FROM_ART);
        registerSetting("accent:-1", fromArt, settings.accent == Settings.ACCENT_FROM_ART);
        fromArt.setOnClickListener(v -> {
            settings.accent = Settings.ACCENT_FROM_ART;
            onSettingsChanged(true, false);
        });
        for (int i = 0; i < Ui.ACCENTS.length; i++) {
            final int index = i;
            SwatchView s = new SwatchView(this, Ui.ACCENTS[i], settings.accent == i);
            accentRow.addView(s, new LinearLayout.LayoutParams(Ui.dp(38), Ui.dp(38)));
            settingsViews.put("accent:" + i, s);
            s.setOnClickListener(v -> {
                settings.accent = index;
                onSettingsChanged(true, false);
            });
        }

        choiceSection("MÀN HÌNH ĐANG PHÁT", "np", new String[] {"Cổ điển", "Ảnh bìa tràn", "Đĩa than"},
                settings.npStyle, i -> {
                    settings.npStyle = i;
                    onSettingsChanged(false, true);
                });
        choiceSection("CHUYỂN BÀI MƯỢT", "crossfade", new String[] {"Tắt", "3 giây", "6 giây", "10 giây"},
                settings.crossfade, i -> {
                    settings.crossfade = i;
                    onSettingsChanged(false, false);
                });
        choiceSection("CÂN BẰNG ÂM LƯỢNG GIỮA CÁC BÀI", "evenVolume", new String[] {"Tắt", "Bật"},
                settings.evenVolume ? 1 : 0, i -> {
                    settings.evenVolume = i == 1;
                    onSettingsChanged(false, false);
                    if (svc != null) svc.evenVolumeChanged();
                });
        choiceSection("CỠ CHỮ", "text", new String[] {"Nhỏ", "Vừa", "Lớn"}, settings.textSize, i -> {
            settings.textSize = i;
            onSettingsChanged(true, false);
        });
        choiceSection("ĐỘ DÀY DANH SÁCH", "density", new String[] {"Gọn", "Vừa", "Thoáng"}, settings.density, i -> {
            settings.density = i;
            onSettingsChanged(true, false);
        });

        infoSection("LỜI BÀI HÁT", "Đặt file .lrc cùng tên với bài hát, trong cùng thư mục "
                + "(ví dụ Lạc Trôi.mp3 và Lạc Trôi.lrc). Ở màn hình Đang phát, bấm nút lời bài hát hoặc phím L. "
                + "Chạm vào một dòng để nghe từ đoạn đó.");
        infoSection("PHÍM TẮT", "Thư viện: gõ chữ để tìm · Space phát/dừng\n"
                + "Đang phát: Space · N bài sau · P bài trước · S trộn · R lặp · Q hàng chờ · E chỉnh âm · "
                + "L lời bài hát · T hẹn giờ tắt · trackpad trái/phải tua 10 giây");

        Ui.applyTheme(settingsBody);
        Ui.applyTextScale(settingsBody);
        View restore = settingsFocusKey == null ? null : settingsViews.get(settingsFocusKey);
        if (restore != null && settingsOpen) restore.requestFocus();
    }

    private LinearLayout section(String label) {
        TextView title = new TextView(this);
        title.setText(label);
        title.setTag("t3");
        title.setTextSize(11);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setPadding(Ui.dp(2), Ui.dp(14), 0, Ui.dp(6));
        settingsBody.addView(title);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(row, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(40)));
        settingsBody.addView(scroll);
        return row;
    }

    private void choiceSection(String label, String key, String[] options, int selected, final Choice choice) {
        LinearLayout row = section(label);
        for (int i = 0; i < options.length; i++) {
            final int index = i;
            TextView c = chip(row, options[i], i == selected);
            registerSetting(key + ":" + i, c, i == selected);
            c.setOnClickListener(v -> choice.pick(index));
        }
    }

    private void registerSetting(String key, final TextView chip, final boolean selected) {
        settingsViews.put(key, chip);
        chip.setOnFocusChangeListener((v, has) -> styleChip(chip, selected));
    }

    private void infoSection(String label, String body) {
        TextView title = new TextView(this);
        title.setText(label);
        title.setTag("t3");
        title.setTextSize(11);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setPadding(Ui.dp(2), Ui.dp(16), 0, Ui.dp(4));
        settingsBody.addView(title);
        TextView text = new TextView(this);
        text.setText(body);
        text.setTag("t2");
        text.setTextSize(13);
        text.setLineSpacing(0, 1.15f);
        text.setPadding(Ui.dp(2), 0, 0, 0);
        settingsBody.addView(text);
    }

    // ---- accent ----

    private void animateAccent(int to) {
        if (accentAnim != null) accentAnim.cancel();
        if (to == Ui.accent) return;
        accentAnim = ValueAnimator.ofObject(new ArgbEvaluator(), Ui.accent, to);
        accentAnim.setDuration(350);
        accentAnim.addUpdateListener(a -> {
            Ui.accent = (Integer) a.getAnimatedValue();
            invalidateAccent();
        });
        accentAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                applyAccentNow();
            }
        });
        accentAnim.start();
    }

    private void invalidateAccent() {
        for (TabView tv : tabViews) tv.invalidate();
        miniProgress.invalidate();
        npSeek.invalidate();
        npPlay.invalidate();
        npShuffle.invalidate();
        npRepeat.invalidate();
        npLyricsBtn.invalidate();
        npLyrics.invalidate();
        crumbPlay.invalidate();
        npArtist.setTextColor(Ui.accent);
        eqSwitch.invalidate();
        eqBass.invalidate();
        for (EqBandView v : eqBandViews) v.invalidate();
    }

    private void applyAccentNow() {
        invalidateAccent();
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(Ui.accent);
        pill.setCornerRadius(Ui.dpf(18));
        emptyAction.setBackground(pill);
        adapter.notifyDataSetChanged();
        if (eqFx != null) refreshEq();
    }

    // ---- keyboard & trackpad ----

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (settingsOpen || eqOpen) {
                // Panels use normal trackpad focus; only a few keys are global.
                if (eqOpen && e.getKeyCode() == KeyEvent.KEYCODE_E) {
                    closeEq();
                    return true;
                }
                if (e.getKeyCode() == KeyEvent.KEYCODE_SPACE) {
                    if (svc != null && e.getRepeatCount() == 0) svc.toggle();
                    return true;
                }
                return super.dispatchKeyEvent(e);
            }
            if (npOpen ? nowPlayingKey(e) : libraryKey(e)) return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private boolean nowPlayingKey(KeyEvent e) {
        if (svc == null) return false;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (e.getRepeatCount() == 0) svc.toggle();
                return true;
            case KeyEvent.KEYCODE_N:
                svc.next();
                return true;
            case KeyEvent.KEYCODE_P:
                svc.prev();
                return true;
            case KeyEvent.KEYCODE_S:
                svc.toggleShuffle();
                return true;
            case KeyEvent.KEYCODE_R:
                svc.cycleRepeat();
                return true;
            case KeyEvent.KEYCODE_Q:
                showQueue();
                return true;
            case KeyEvent.KEYCODE_E:
                openEq();
                return true;
            case KeyEvent.KEYCODE_L:
                if (e.getRepeatCount() == 0) toggleLyrics();
                return true;
            case KeyEvent.KEYCODE_T:
                if (e.getRepeatCount() == 0) showSleepDialog();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                seekBy(-SEEK_STEP_MS);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                seekBy(SEEK_STEP_MS);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
        }
        return false;
    }

    private boolean libraryKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean inInput = searchMode && searchInput.hasFocus();
        if (code == KeyEvent.KEYCODE_SPACE && !inInput) {
            if (svc != null && e.getRepeatCount() == 0) svc.toggle();
            return true;
        }
        if (inInput) return false;
        if (searchMode && code == KeyEvent.KEYCODE_DEL) {
            Editable s = searchInput.getText();
            if (s.length() > 0) s.delete(s.length() - 1, s.length());
            searchInput.requestFocus();
            searchInput.setSelection(searchInput.length());
            return true;
        }
        int c = e.getUnicodeChar();
        if (c > 0 && Character.isLetterOrDigit(c) && !e.isAltPressed()) {
            String ch = String.valueOf((char) c);
            if (searchMode) {
                searchInput.append(ch);
                searchInput.requestFocus();
                searchInput.setSelection(searchInput.length());
            } else {
                startSearch(ch);
            }
            return true;
        }
        return false;
    }

    @Override
    public void onBackPressed() {
        if (settingsOpen) closeSettings();
        else if (eqOpen) closeEq();
        else if (npOpen) closeNowPlaying();
        else if (searchMode) exitSearch();
        else if (!stack.isEmpty()) popPage();
        else moveTaskToBack(true); // keep state; music keeps playing
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
