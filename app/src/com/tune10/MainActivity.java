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

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

public final class MainActivity extends Activity implements Library.Listener, PlayerService.Listener {
    static final String EXTRA_NOW_PLAYING = "com.tune10.NOW_PLAYING";
    /** Set when a language change restarts the activity, so it comes back to Settings. */
    private static boolean reopenSettings;

    private static final int TAB_HOME = 0, TAB_SONGS = 1, TAB_ALBUMS = 2, TAB_ARTISTS = 3, TAB_FOLDERS = 4;
    private static String[] tabNames() {
        return new String[] {L.t("Trang chủ", "Home"), L.t("Bài hát", "Songs"), L.t("Album", "Albums"), L.t("Nghệ sĩ", "Artists"), L.t("Thư mục", "Folders")};
    }
    private static final int ACT_SHUFFLE_ALL = 1, ACT_RESCAN = 2, ACT_SYNC = 3, ACT_SLEEP = 4, ACT_NEW_PLAYLIST = 5,
            ACT_SAVE_QUEUE = 6, ACT_YOUTUBE = 7;
    private static final long SEEK_STEP_MS = 10_000;
    private static final int HOME_SECTION_SIZE = 8;

    static final class Row {
        static final int HEADER = 0, TRACK = 1, GROUP = 2, ACTION = 3, PLAYLIST = 4, YOUTUBE = 5;
        int type;
        String title, sub, right;
        Track track;
        YouTube.Item yt;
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
        /** The search a page of YouTube results is for; null on other pages. */
        String ytQuery;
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
    private LinearLayout eqEffects, eqUserRow;
    private SwitchView eqNight;
    private final ArrayList<TextView> eqStyleChips = new ArrayList<>();
    private final ArrayList<TextView> eqUserChips = new ArrayList<>();
    private final ArrayList<FxRow> eqRows = new ArrayList<>();

    private interface FxGet {
        int get(AudioFx fx);
    }

    private interface FxSet {
        void set(AudioFx fx, int value);
    }

    private interface FxShow {
        String show(int value);
    }

    /** One effect slider: the value runs from min to min + span. */
    private static final class FxRow {
        SeekView seek;
        TextView value;
        int min, span;
        FxGet get;
        FxShow show;
    }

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
        Settings.applyLanguage(this);
        settings = Settings.load(this);
        Ui.setTheme(settings.theme);
        Ui.textScale = settings.textScale();
        Ui.density = settings.density;
        Ui.accent = targetAccent();
        setContentView(R.layout.activity_main);
        lib = Library.get(this);
        art = ArtCache.get();
        art.init(getApplicationContext().getResources());
        LaptopSync.init(this);
        bindViews();
        translateLayout();
        applyAppearance();
        applyNpStyle();
        applyLyricsVisibility();
        lib.addListener(this);
        lib.start();
        selectTab(TAB_HOME);
        bound = bindService(new Intent(this, PlayerService.class), connection, BIND_AUTO_CREATE);
        pendingOpenNp = getIntent().getBooleanExtra(EXTRA_NOW_PLAYING, false);
        list.requestFocus();
        // Only on a real launch: not after a theme or language change, nor when opened from the Hub to the player.
        if (state == null && !reopenSettings && !pendingOpenNp) showSplash();
        if (reopenSettings) {
            reopenSettings = false;
            openSettings();
        }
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
        lib.refresh();
    }

    @Override
    protected void onPause() {
        // Leaving the app ends the chance to undo: a song swiped away is deleted now.
        commitPendingDelete();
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
        String[] names = tabNames();
        tabViews = new TabView[names.length];
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            boolean home = i == TAB_HOME;
            TabView tv = new TabView(this, names[i], home ? Glyphs.HOME : -1);
            tv.setTag(R.id.no_text_scale, Boolean.TRUE); // the tabs must fit the square screen at any text size
            tv.setOnClickListener(v -> selectTab(index));
            // Home is an icon, so the four text tabs keep their width.
            tabs.addView(tv, home ? new LinearLayout.LayoutParams(Ui.dp(40), ViewGroup.LayoutParams.MATCH_PARENT)
                    : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            tabViews[i] = tv;
        }

        icon(R.id.btnSearch, Glyphs.SEARCH, L.t("Tìm kiếm", "Search")).scale(0.55f).setOnClickListener(v -> startSearch(""));
        icon(R.id.btnSettings, Glyphs.SETTINGS, L.t("Cài đặt", "Settings")).scale(0.55f).setOnClickListener(v -> openSettings());
        icon(R.id.searchBack, Glyphs.BACK, L.t("Đóng tìm kiếm", "Close search")).setOnClickListener(v -> exitSearch());
        icon(R.id.crumbBack, Glyphs.BACK, L.t("Quay lại", "Back")).setOnClickListener(v -> popPage());
        icon(R.id.crumbShuffle, Glyphs.SHUFFLE, L.t("Phát ngẫu nhiên", "Shuffle")).setOnClickListener(v -> playPage(true));
        crumbPlay = icon(R.id.crumbPlay, Glyphs.PLAY, L.t("Phát tất cả", "Play all")).filled(true).scale(0.42f);
        crumbPlay.setOnClickListener(v -> playPage(false));
        icon(R.id.settingsClose, Glyphs.BACK, L.t("Đóng cài đặt", "Close settings")).setOnClickListener(v -> closeSettings());
        icon(R.id.settingsInfo, Glyphs.INFO, L.t("Thông tin ứng dụng", "About")).scale(0.6f).setOnClickListener(v -> showAbout());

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
                if (r != null && r.track != null) deleteWithUndo(lib.resolve(r.track));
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
        miniPlay = icon(R.id.miniPlay, Glyphs.PLAY, L.t("Phát/Tạm dừng", "Play/Pause"));
        miniPlay.setOnClickListener(v -> { if (svc != null) svc.toggle(); });
        icon(R.id.miniNext, Glyphs.NEXT, L.t("Bài tiếp", "Next")).scale(0.42f).setOnClickListener(v -> { if (svc != null) svc.next(); });

        // Now-playing keys are handled in dispatchKeyEvent, so its buttons stay out of trackpad focus.
        noFocus(icon(R.id.npClose, Glyphs.CHEVRON_DOWN, L.t("Thu nhỏ", "Minimise"))).setOnClickListener(v -> closeNowPlaying());
        npLyricsBtn = noFocus(icon(R.id.npLyricsBtn, Glyphs.LYRICS, L.t("Lời bài hát", "Lyrics")).scale(0.5f));
        npLyricsBtn.setOnClickListener(v -> toggleLyrics());
        noFocus(icon(R.id.npQueue, Glyphs.QUEUE, L.t("Hàng chờ", "Queue"))).setOnClickListener(v -> showQueue());
        noFocus(icon(R.id.npEq, Glyphs.EQ, L.t("Bộ chỉnh âm", "Equalizer")).scale(0.48f)).setOnClickListener(v -> openEq());
        bindEqViews();
        npShuffle = noFocus(icon(R.id.npShuffle, Glyphs.SHUFFLE, L.t("Trộn bài", "Shuffle")).scale(0.46f));
        npShuffle.setOnClickListener(v -> { if (svc != null) svc.toggleShuffle(); });
        noFocus(icon(R.id.npPrev, Glyphs.PREV, L.t("Bài trước", "Previous")).scale(0.52f))
                .setOnClickListener(v -> { if (svc != null) svc.prev(); });
        npPlay = noFocus(icon(R.id.npPlay, Glyphs.PLAY, L.t("Phát/Tạm dừng", "Play/Pause")).filled(true).scale(0.46f));
        npPlay.setOnClickListener(v -> { if (svc != null) svc.toggle(); });
        noFocus(icon(R.id.npNextBtn, Glyphs.NEXT, L.t("Bài tiếp", "Next")).scale(0.52f))
                .setOnClickListener(v -> { if (svc != null) svc.next(); });
        npRepeat = noFocus(icon(R.id.npRepeat, Glyphs.REPEAT, L.t("Lặp lại", "Repeat")).scale(0.46f));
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

    /** How long the launch screen stays at least, and how long it takes to fade into the app. */
    private static final long SPLASH_MS = 900, SPLASH_FADE_MS = 350;

    /**
     * The launch screen. The window background (drawable/splash) already shows the logo while the app starts;
     * this lays the same picture over the first frame, so the logo does not move, adds the name underneath,
     * then fades into the app.
     */
    private void showSplash() {
        final android.widget.FrameLayout root = (android.widget.FrameLayout) rootView;
        final android.widget.FrameLayout splash = new android.widget.FrameLayout(this);
        splash.setBackground(getResources().getDrawable(R.drawable.splash));
        splash.setClickable(true);

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView name = new TextView(this);
        name.setText(getString(R.string.app_name));
        name.setTextSize(24);
        name.setTextColor(0xFFF2F3F5);
        name.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        words.addView(name);
        TextView tagline = new TextView(this);
        tagline.setText(L.t("Trình phát nhạc cho BlackBerry 10", "Music player for BlackBerry 10"));
        tagline.setTextSize(13);
        tagline.setTextColor(0xFF98A0AC);
        tagline.setPadding(0, Ui.dp(4), 0, 0);
        words.addView(tagline);
        // Centred on the screen like the logo, then pushed below it (the logo is 120 dp tall).
        splash.addView(words, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        words.setTranslationY(Ui.dp(112));
        words.setAlpha(0f);
        words.animate().alpha(1f).translationY(Ui.dp(104)).setStartDelay(120).setDuration(420)
                .setInterpolator(new DecelerateInterpolator());

        root.addView(splash, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        ui.postDelayed(() -> splash.animate().alpha(0f).setDuration(SPLASH_FADE_MS)
                .withEndAction(() -> root.removeView(splash)), SPLASH_MS);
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
                    p.rows.add(action(ACT_SHUFFLE_ALL, Glyphs.SHUFFLE, L.t("Phát ngẫu nhiên", "Shuffle"),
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
                    p.rows.add(action(ACT_RESCAN, Glyphs.REFRESH, L.t("Quét lại thư viện", "Rescan library"),
                            L.t("Tìm nhạc mới trong thẻ nhớ và bộ nhớ máy", "Find new music on the SD card and phone")));
                }
                for (Library.Group g : lib.folders()) p.rows.add(groupRow(g));
                break;
        }
        return p;
    }

    private void buildHome(Page p) {
        List<Track> all = lib.tracks();
        if (!all.isEmpty()) {
            p.rows.add(action(ACT_SHUFFLE_ALL, Glyphs.SHUFFLE, L.t("Phát ngẫu nhiên", "Shuffle"), Ui.count(all.size(), "bài hát")));
        }
        p.rows.add(action(ACT_YOUTUBE, Glyphs.SEARCH, L.t("Nghe nhạc YouTube", "Music from YouTube"), L.t("Tìm và nghe bài hát trên YouTube", "Search and play songs from YouTube")));
        p.rows.add(action(ACT_SYNC, Glyphs.DOWNLOAD, L.t("Nhận nhạc từ laptop", "Receive music from the laptop"), L.t("Qua cáp USB hoặc Wi-Fi nhà", "Over the USB cable or home Wi-Fi")));
        lastSleepStatus = sleepStatus();
        p.rows.add(action(ACT_SLEEP, Glyphs.TIMER, L.t("Hẹn giờ tắt nhạc", "Sleep timer"), lastSleepStatus));

        UserData data = UserData.get(this);
        p.rows.add(header(L.t("PLAYLIST", "PLAYLISTS")));
        for (UserData.Playlist pl : data.playlists()) p.rows.add(playlistRow(pl));
        p.rows.add(action(ACT_NEW_PLAYLIST, Glyphs.PLUS, L.t("Tạo playlist mới", "New playlist"), L.t("Bấm giữ một bài hát để thêm vào playlist", "Press and hold a song to add it to a playlist")));

        List<Track> recent = resolvePaths(data.recent(HOME_SECTION_SIZE));
        if (!recent.isEmpty()) {
            p.rows.add(header(L.t("NGHE GẦN ĐÂY", "RECENTLY PLAYED")));
            for (int i = 0; i < recent.size(); i++) p.rows.add(trackRow(recent.get(i), recent, i, recent.get(i).subtitle()));
        }
        java.util.Map<String, Integer> counts = data.mostPlayed(HOME_SECTION_SIZE);
        List<Track> most = resolvePaths(new ArrayList<>(counts.keySet()));
        if (!most.isEmpty()) {
            p.rows.add(header(L.t("NGHE NHIỀU NHẤT", "MOST PLAYED")));
            for (int i = 0; i < most.size(); i++) {
                Track t = most.get(i);
                p.rows.add(trackRow(t, most, i, counts.get(t.path) + L.t(" lần nghe · ", " plays ·") + t.artistOrUnknown()));
            }
        }
        List<Track> added = lib.recentlyAdded(HOME_SECTION_SIZE);
        if (!added.isEmpty()) {
            p.rows.add(header(L.t("MỚI THÊM", "RECENTLY ADDED")));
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
        if (svc == null) return L.t("Tắt", "Off");
        if (svc.sleepsAfterTrack()) return L.t("Dừng khi hết bài đang phát", "Stop after the current song");
        long left = svc.sleepRemaining();
        if (left <= 0) return L.t("Tắt", "Off");
        return L.t("Tắt nhạc sau ", "Stop music in") + ((left + 59_999) / 60_000) + L.t(" phút", " min");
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
        p.emptyText = L.t("Playlist trống.\nBấm giữ một bài hát rồi chọn “Thêm vào playlist”.", "Empty playlist.\nPress and hold a song, then choose “Add to playlist”.");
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
        p.title = L.t("Hàng chờ", "Queue");
        if (svc == null) return p;
        List<Track> order = svc.playOrder();
        p.sub = Ui.count(order.size(), "bài") + (svc.isShuffle() ? L.t(" · đang trộn", " · shuffled") : "");
        int cur = svc.queuePosition();
        p.rows.add(action(ACT_SAVE_QUEUE, Glyphs.PLAYLIST, L.t("Lưu hàng chờ thành playlist", "Save queue as a playlist"), null));
        for (int i = 0; i < order.size(); i++) {
            if (i == cur) p.rows.add(header(L.t("ĐANG PHÁT", "NOW PLAYING")));
            if (i == cur + 1) p.rows.add(header(L.t("TIẾP THEO", "UP NEXT")));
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
            case Row.YOUTUBE:
                youtubePlay(r);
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
            case ACT_YOUTUBE: {
                Page p = currentPage();
                youtubeAsk(p != null && p.ytQuery != null ? p.ytQuery : "");
                break;
            }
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
                sheet.add(Glyphs.CLOSE, L.t("Xóa khỏi hàng chờ", "Remove from queue"), () -> svc.removeAt(r.index));
            }
        } else {
            sheet.add(Glyphs.NEXT, L.t("Phát tiếp theo", "Play next"), () -> { svc.playNext(t); toast(L.t("Sẽ phát tiếp: ", "Playing next:") + t.title); });
            sheet.add(Glyphs.QUEUE, L.t("Thêm vào hàng chờ", "Add to queue"), () -> { svc.addToQueue(t); toast(L.t("Đã thêm vào hàng chờ", "Added to queue")); });
        }
        if (inPlaylist) {
            final long id = page.playlistId;
            sheet.add(Glyphs.CLOSE, L.t("Xóa khỏi playlist", "Remove from playlist"),
                    () -> { UserData.get(this).removeFromPlaylist(id, r.listIndex); refreshCurrentPage(); });
            if (r.index > 0) {
                final int above = rowForIndex(page, r.index - 1).listIndex;
                sheet.add(Glyphs.CHEVRON_DOWN, 180f, L.t("Chuyển lên", "Move up"),
                        () -> { UserData.get(this).movePlaylistItem(id, r.listIndex, above); refreshCurrentPage(); });
            }
            if (r.index < page.tracks.size() - 1) {
                final int below = rowForIndex(page, r.index + 1).listIndex;
                sheet.add(Glyphs.CHEVRON_DOWN, L.t("Chuyển xuống", "Move down"),
                        () -> { UserData.get(this).movePlaylistItem(id, r.listIndex, below); refreshCurrentPage(); });
            }
        }
        sheet.add(Glyphs.PLAYLIST, L.t("Thêm vào playlist…", "Add to playlist…"), () -> addToPlaylist(Collections.singletonList(t.path)));
        sheet.add(Glyphs.ALBUM, L.t("Đến album", "Go to album"), () -> openGroup(lib.albumOf(t)));
        sheet.add(Glyphs.PERSON, L.t("Đến nghệ sĩ", "Go to artist"), () -> openGroup(lib.artistOf(t)));
        sheet.add(Glyphs.EDIT, L.t("Sửa thông tin bài hát", "Edit song info"), () -> editInfo(t));
        sheet.addDanger(Glyphs.TRASH, L.t("Xóa khỏi máy…", "Delete from phone…"), () -> confirmDelete(t));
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
                .add(Glyphs.PLAY, L.t("Phát", "Play"), () -> {
                    if (svc != null && !tracks.isEmpty()) svc.playList(tracks, 0, false);
                })
                .add(Glyphs.SHUFFLE, L.t("Phát ngẫu nhiên", "Shuffle"), () -> {
                    if (svc != null && !tracks.isEmpty()) svc.playList(tracks, -1, true);
                })
                .add(Glyphs.EDIT, L.t("Đổi tên", "Rename"), () -> prompt(Glyphs.EDIT, L.t("Đổi tên playlist", "Rename playlist"), r.title, L.t("Tên playlist", "Playlist name"),
                        L.t("Lưu", "Save"), name -> {
                            UserData.get(this).renamePlaylist(id, name);
                            refreshRoot();
                        }))
                .addDanger(Glyphs.TRASH, L.t("Xóa playlist", "Delete playlist"), () -> new CardDialog(this)
                        .dangerIcon(Glyphs.TRASH)
                        .title(L.t("Xóa playlist “", "Delete playlist “") + r.title + "”?")
                        .message(L.t("Chỉ xóa danh sách, các bài hát vẫn còn trong máy.", "Only the list is deleted; the songs stay on the phone."))
                        .cancel(L.t("Hủy", "Cancel"))
                        .danger(L.t("Xóa", "Delete"), () -> {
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
        d.cancel(L.t("Hủy", "Cancel"))
                .primary(confirm, () -> {
                    String text = input.getText().toString().trim();
                    if (!text.isEmpty()) done.picked(text);
                })
                .show();
    }

    private void newPlaylist(final List<String> paths) {
        prompt(Glyphs.PLAYLIST, L.t("Playlist mới", "New playlist"), "", L.t("Tên playlist", "Playlist name"), L.t("Tạo", "Create"), name -> {
            UserData data = UserData.get(this);
            long id = data.createPlaylist(name);
            if (!paths.isEmpty()) data.addToPlaylist(id, paths);
            toast(paths.isEmpty() ? L.t("Đã tạo “", "Created “") + name + "”" : L.t("Đã lưu ", "Songs saved:") + paths.size() + L.t(" bài vào “", " · in “") + name + "”");
            refreshRoot();
        });
    }

    /** Picks a playlist for these songs from a card, the new-playlist choice first so it never scrolls away. */
    private void addToPlaylist(final List<String> paths) {
        final List<UserData.Playlist> lists = UserData.get(this).playlists();
        Track one = paths.size() == 1 ? lib.resolve(new Track(paths.get(0))) : null;
        if (one != null && one.title == null) one = null; // not in the library: no title to show
        ActionSheet sheet = new ActionSheet(this).header(L.t("Thêm vào playlist", "Add to playlist"),
                one != null ? one.title : Ui.count(paths.size(), "bài hát"), one,
                PlaceholderDrawable.of("playlist", Glyphs.PLAYLIST, PlaceholderDrawable.SHAPE_ROUNDED, Ui.dpf(10)));
        sheet.add(Glyphs.PLUS, L.t("Tạo playlist mới…", "New playlist…"), () -> newPlaylist(paths));
        for (final UserData.Playlist p : lists) {
            sheet.add(Glyphs.PLAYLIST, p.name, () -> {
                UserData.get(this).addToPlaylist(p.id, paths);
                toast(L.t("Đã thêm vào “", "Added to “") + p.name + "”");
                refreshCurrentPage();
            });
        }
        sheet.show();
    }

    private void editInfo(final Track t) {
        CardDialog d = new CardDialog(this).icon(Glyphs.EDIT).title(L.t("Sửa thông tin bài hát", "Edit song info"))
                .subtitle(t.fileName());
        final EditText title = d.field(L.t("TÊN BÀI HÁT", "SONG TITLE"), t.title, L.t("Tên bài hát", "Song title"));
        final EditText artist = d.field(L.t("NGHỆ SĨ", "ARTIST"), t.artist, L.t("Nghệ sĩ", "Artist"));
        final EditText album = d.field("ALBUM", t.album, "Album");
        d.cancel(L.t("Hủy", "Cancel"))
                .primary(L.t("Lưu", "Save"), () -> {
                    UserData.get(this).setOverride(t.path, title.getText().toString(),
                            artist.getText().toString(), album.getText().toString());
                    lib.reloadOverrides();
                    toast(L.t("Đã lưu. File nhạc gốc không bị thay đổi.", "Saved. The music file itself is not changed."));
                })
                .show();
    }

    /** From the song's menu: asks, then deletes the song's file and lyrics at once. */
    private void confirmDelete(final Track t) {
        new CardDialog(this)
                .dangerIcon(Glyphs.TRASH)
                .title(L.t("Xóa “", "Delete “") + t.title + L.t("” khỏi máy?", "” from the phone?"))
                .message(L.t("File nhạc (và file lời .lrc đi kèm, nếu có) sẽ bị xóa hẳn, không khôi phục được.", "The music file (and its .lrc lyrics, if any) will be deleted for good."))
                .cancel(L.t("Hủy", "Cancel"))
                .danger(L.t("Xóa", "Delete"), () -> {
                    if (deleteFiles(t)) {
                        toast(L.t("Đã xóa “", "Deleted “") + t.title + "”");
                        dropRows(t.path);
                        forgetDeleted(t);
                    }
                })
                .show();
    }

    // ---- swipe to delete, with a few seconds to undo ----

    /** The song swiped away whose file is not deleted yet, and the rows it was taken from (for undo). */
    private Track pendingDelete;
    private ArrayList<Row> rowsBeforeDelete;
    /** The page (or search) the song was swiped from: undo puts its rows back only if it is still shown. */
    private Object pageOfDelete;
    private View undoBar;
    private final Runnable commitDelete = this::commitPendingDelete;

    /**
     * A song swiped away: its row goes at once, and a bar offers to undo for five seconds. Only then (or when the
     * app is left, or another song is swiped) is the file really deleted; undo puts the row back, file untouched.
     */
    private void deleteWithUndo(final Track t) {
        commitPendingDelete();
        pendingDelete = t;
        rowsBeforeDelete = new ArrayList<>(adapter.rows);
        pageOfDelete = shownPage();
        dropRows(t.path);
        showUndo(L.t("Đã xóa “", "Deleted “") + t.title + "”", () -> {
            ui.removeCallbacks(commitDelete);
            pendingDelete = null;
            if (rowsBeforeDelete != null && pageOfDelete == shownPage()) adapter.setRows(rowsBeforeDelete);
            rowsBeforeDelete = null;
            pageOfDelete = null;
        });
        ui.postDelayed(commitDelete, UNDO_MS);
    }

    private static final int UNDO_MS = 5000;

    /** Deletes the file of the song swiped away, if any, and closes the undo bar. */
    private void commitPendingDelete() {
        ui.removeCallbacks(commitDelete);
        hideUndo();
        Track t = pendingDelete;
        pendingDelete = null;
        rowsBeforeDelete = null;
        pageOfDelete = null;
        if (t == null) return;
        if (deleteFiles(t)) forgetDeleted(t);
        else refreshCurrentPage();
    }

    /** What the list shows now: the search, the page on top of the stack, or the root. */
    private Object shownPage() {
        if (searchMode) return "search";
        return stack.isEmpty() ? "root" : currentPage();
    }

    /** Deletes the song's file and its .lrc lyrics; false (and says so) when the file cannot be deleted. */
    private boolean deleteFiles(Track t) {
        java.io.File audio = new java.io.File(t.path);
        if (!audio.delete() && audio.exists()) {
            toast(L.t("Không xóa được file. Kiểm tra quyền Shared Files của Encore Music.", "Could not delete the file. Check Encore Music's Shared Files permission."));
            return false;
        }
        String name = audio.getName();
        int dot = name.lastIndexOf('.');
        new java.io.File(audio.getParentFile(), (dot > 0 ? name.substring(0, dot) : name) + ".lrc").delete();
        return true;
    }

    /** A deleted song leaves the library, the user's data and the queue; no full rescan. */
    private void forgetDeleted(Track t) {
        UserData.get(this).forget(t.path);
        lib.remove(t.path);
        if (svc != null) {
            java.util.HashSet<String> queued = new java.util.HashSet<>();
            for (Track q : svc.playOrder()) queued.add(q.path);
            queued.remove(t.path);
            svc.retainOnly(queued);
        }
    }

    /** "Đã xóa “…” · Hoàn tác" at the foot of the screen, above the mini player. */
    private void showUndo(String message, final Runnable undo) {
        hideUndo();
        android.widget.LinearLayout bar = new android.widget.LinearLayout(this);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFF2C313B);
        bg.setCornerRadius(Ui.dp(14));
        bar.setBackground(bg);
        bar.setPadding(Ui.dp(16), Ui.dp(4), Ui.dp(6), Ui.dp(4));
        TextView text = new TextView(this);
        text.setText(message);
        text.setTextColor(0xFFF2F3F5);
        text.setTextSize(14);
        text.setSingleLine(true);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(text, new android.widget.LinearLayout.LayoutParams(0,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView action = new TextView(this);
        action.setText(L.t("Hoàn tác", "Undo"));
        action.setTextColor(Ui.accent);
        action.setTextSize(14);
        action.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        action.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
        action.setOnClickListener(v -> {
            hideUndo();
            undo.run();
        });
        bar.addView(action);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM);
        int above = mini != null && mini.getVisibility() == View.VISIBLE ? mini.getHeight() : 0;
        lp.setMargins(Ui.dp(12), 0, Ui.dp(12), above + Ui.dp(12));
        ((android.widget.FrameLayout) findViewById(R.id.root)).addView(bar, lp);
        undoBar = bar;
    }

    private void hideUndo() {
        if (undoBar != null && undoBar.getParent() != null) ((android.view.ViewGroup) undoBar.getParent()).removeView(undoBar);
        undoBar = null;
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
                .title(L.t("Nhận nhạc từ laptop", "Receive music from the laptop"))
                .subtitle(L.t("Đang tìm laptop…", "Looking for the laptop…"))
                .cancelable(false);
        final CardDialog.Progress bar = progress.progress();
        progress.button(L.t("Hủy", "Cancel"), () -> {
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
                progress.setSubtitle(L.t("Đã kết nối ", "Connected to") + found);
            }

            @Override
            public void onProgress(int index, int total, String name, int percent) {
                progress.setSubtitle(L.t("Đang tải ", "Downloading") + (index + 1) + "/" + total + " · " + percent + "%");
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
                            .title(L.t("Không tìm thấy laptop", "Laptop not found"))
                            .message(error + L.t("\n\nNếu máy chủ đang chạy, nhập địa chỉ nó in ra (dạng 169.254.x.x hoặc 192.168.x.x).", "\n\nIf the server is running, enter the address it shows (169.254.x.x or 192.168.x.x)."))
                            .cancel(L.t("Đóng", "Close"))
                            .primary(L.t("Nhập địa chỉ", "Enter address"), () -> prompt(Glyphs.DOWNLOAD, L.t("Địa chỉ laptop", "Laptop address"),
                                    prefs.getString("host", "169.254."), "169.254.x.x", L.t("Kết nối", "Connect"),
                                    MainActivity.this::startSync))
                            .show();
                    return;
                }
                String summary = downloaded > 0 ? L.t("Đã nhận ", "Received") + downloaded + L.t(" file", " files") : L.t("Không có file mới", "No new files");
                if (skipped > 0) summary += L.t(" · bỏ qua ", " · skipped") + skipped + L.t(" file đã có", " files already here");
                toast(error == null ? summary : error + (downloaded > 0 ? "\n" + summary : ""));
                if (downloaded > 0) rescan();
            }
        });
    }

    // ---- YouTube, through the laptop ----

    private YouTube yt;
    /** The laptop that answered the last search, where its results' thumbnails come from. */
    private String ytHost;

    private void youtubeAsk(String initial) {
        prompt(Glyphs.SEARCH, L.t("Tìm trên YouTube", "Search YouTube"), initial, L.t("Tên bài hát, ca sĩ", "Song or singer"),
                L.t("Tìm", "Search"), this::youtubeSearch);
    }

    private android.content.SharedPreferences syncPrefs() {
        return getSharedPreferences("sync", MODE_PRIVATE);
    }

    private void youtubeSearch(final String query) {
        if (yt != null) return;
        final CardDialog wait = new CardDialog(this).icon(Glyphs.SEARCH).title(L.t("Tìm trên YouTube", "Search YouTube"))
                .subtitle("“" + query + "”").message(L.t("Đang kết nối YouTube…", "Connecting to YouTube…")).cancelable(false);
        final YouTube job = yt = new YouTube();
        wait.button(L.t("Hủy", "Cancel"), () -> job.cancel()).show();
        job.search(syncPrefs().getString("host", null), query, (items, host, error) -> {
            if (yt == job) yt = null;
            if (host != null) {
                syncPrefs().edit().putString("host", host).apply();
                ytHost = host;
            }
            if (isFinishing() || isDestroyed()) return;
            wait.dismiss();
            if (job.cancelled()) return;
            if (error != null) youtubeFailed(error, host == null, () -> youtubeSearch(query));
            else showYoutubeResults(query, items);
        });
    }

    private void youtubeFailed(String error, boolean notFound, final Runnable retry) {
        if (!notFound) {
            new CardDialog(this).dangerIcon(Glyphs.CLOSE).title(L.t("Không lấy được từ YouTube", "Could not get it from YouTube"))
                    .message(error).cancel(L.t("Đóng", "Close")).primary(L.t("Thử lại", "Retry"), retry).show();
            return;
        }
        // Nothing here names the laptop: to the user this is YouTube. The address can still be typed, under a
        // neutral name, for when the laptop cannot be found on its own.
        new CardDialog(this).dangerIcon(Glyphs.CLOSE).title(L.t("Không kết nối được YouTube", "Cannot connect to YouTube"))
                .message(error)
                .cancel(L.t("Đóng", "Close"))
                .button(L.t("Cài đặt kết nối", "Connection settings"), () -> prompt(Glyphs.SETTINGS,
                        L.t("Địa chỉ kết nối", "Connection address"), syncPrefs().getString("host", ""), "192.168.x.x",
                        L.t("Kết nối", "Connect"), host -> {
                            syncPrefs().edit().putString("host", host).apply();
                            retry.run();
                        }))
                .primary(L.t("Thử lại", "Retry"), retry)
                .show();
    }

    private void showYoutubeResults(String query, List<YouTube.Item> items) {
        Page p = new Page();
        p.title = "YouTube";
        p.sub = "“" + query + "” · " + items.size() + L.t(" kết quả", " results");
        p.ytQuery = query;
        p.rows.add(action(ACT_YOUTUBE, Glyphs.SEARCH, L.t("Tìm bài khác", "Search again"), L.t("Bài đã tải nằm trong thư mục Music/YouTube", "Saved songs are in Music/YouTube")));
        if (items.isEmpty()) p.rows.add(header(L.t("KHÔNG CÓ KẾT QUẢ", "NO RESULTS")));
        java.util.Set<String> saved = YouTube.savedIds();
        for (YouTube.Item it : items) {
            Row r = new Row();
            r.type = Row.YOUTUBE;
            r.yt = it;
            r.title = it.title;
            r.sub = youtubeSub(it, saved.contains(it.id));
            r.right = it.seconds > 0 ? Ui.time(it.seconds * 1000L) : "";
            p.rows.add(r);
        }
        if (searchMode) closeSearchBar();
        // A new search replaces the last results instead of piling up pages to go back through.
        if (!stack.isEmpty() && currentPage().ytQuery != null) stack.remove(stack.size() - 1);
        pushPage(p);
    }

    private static String youtubeSub(YouTube.Item it, boolean saved) {
        return (saved ? L.t("Đã tải · ", "Saved · ") : "") + (it.channel.isEmpty() ? "YouTube" : it.channel);
    }

    /** Plays a result: at once when it was saved before, else after the laptop fetches it. */
    private void youtubePlay(final Row r) {
        final YouTube.Item it = r.yt;
        File have = YouTube.saved(it.id);
        if (have != null) {
            playYoutubeFile(have);
            return;
        }
        if (yt != null) return;
        final String fetching = L.t("Đang tải từ YouTube…", "Downloading from YouTube…");
        final CardDialog wait = new CardDialog(this).icon(Glyphs.DOWNLOAD).title(it.title).subtitle(fetching)
                .cancelable(false);
        final CardDialog.Progress bar = wait.progress();
        final YouTube job = yt = new YouTube();
        wait.button(L.t("Hủy", "Cancel"), () -> job.cancel()).show();
        job.fetch(syncPrefs().getString("host", null), it, pct -> {
            if (pct < 0) {
                wait.setSubtitle(fetching);
            } else {
                wait.setSubtitle(L.t("Đang tải từ YouTube · ", "Downloading from YouTube · ") + pct + "%");
                bar.setFraction(pct / 100f);
            }
        }, (file, host, error) -> {
            if (yt == job) yt = null;
            if (host != null) syncPrefs().edit().putString("host", host).apply();
            if (isFinishing() || isDestroyed()) return;
            wait.dismiss();
            if (job.cancelled()) return;
            if (error != null) {
                youtubeFailed(error, host == null, () -> youtubePlay(r));
                return;
            }
            r.sub = youtubeSub(it, true);
            adapter.notifyDataSetChanged();
            playYoutubeFile(file);
        });
    }

    /**
     * Plays a saved song through the library: one not in it yet is added alone (Library.add), with its tags and
     * art, instead of rescanning the whole storage. Played only once it is in, so a scan ending meanwhile cannot
     * drop it from the queue as a file the library does not know.
     */
    private void playYoutubeFile(File f) {
        final String path = YouTube.libraryPath(f);
        if (lib.byPath(path) != null) {
            playLibraryPath(path);
            return;
        }
        lib.add(path, () -> playLibraryPath(path));
    }

    private void playLibraryPath(String path) {
        Track t = lib.byPath(path);
        if (svc == null || t == null || isFinishing() || isDestroyed()) return;
        svc.playList(Collections.singletonList(t), 0, false);
        Waveform.get(this).prepare(Collections.singletonList(path));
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
                trash.glyph(Glyphs.TRASH).color(0xFFFFFFFF).scale(0.55f).describe(L.t("Xóa khỏi máy", "Delete from phone"));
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
                case Row.YOUTUBE: {
                    Drawable placeholder = PlaceholderDrawable.of(r.yt.channel, Glyphs.PLAY,
                            PlaceholderDrawable.SHAPE_ROUNDED, radius);
                    final String host = ytHost, id = r.yt.id;
                    if (host == null) {
                        artView.setTag(null);
                        artView.setImageDrawable(placeholder);
                    } else {
                        art.loadFrom(artView, id, () -> YouTube.thumb(host, id), thumb, radius, placeholder);
                    }
                    break;
                }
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
            emptyText.setText(q.isEmpty() ? L.t("Gõ tên bài hát, nghệ sĩ hoặc album.\nKhông cần gõ dấu.", "Type a song, artist or album.\nAccents are not needed.")
                    : L.t("Không có kết quả cho “", "No results for “") + q + "”");
            return;
        }
        emptyIcon.glyph(Glyphs.NOTE);
        if (currentPage() != null && currentPage().emptyText != null) {
            emptyIcon.glyph(Glyphs.PLAYLIST);
            emptyText.setText(currentPage().emptyText);
        } else if (!lib.tracks().isEmpty()) {
            emptyText.setText(L.t("Trống", "Empty"));
        } else if (!lib.isLoaded() || lib.isScanning()) {
            emptyText.setText(lib.status().isEmpty() ? L.t("Đang tìm nhạc…", "Looking for music…") : lib.status());
        } else {
            List<String> roots = lib.roots();
            emptyText.setText(roots.isEmpty()
                    ? L.t("Không đọc được thẻ nhớ hay bộ nhớ máy.", "Cannot read the SD card or phone storage.")
                    : L.t("Không tìm thấy bài hát nào trong:\n", "No songs found in:\n") + TextUtils.join("\n", roots)
                    + L.t("\n\nChép nhạc (MP3, M4A, FLAC, OGG, WAV) vào thẻ nhớ rồi bấm Quét lại.", "\n\nCopy music (MP3, M4A, FLAC, OGG, WAV) to the SD card, then press Rescan."));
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
            toast(L.t("Đã quét xong: ", "Scan complete:") + Ui.count(lib.tracks().size(), "bài hát"));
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
                rows.add(header(L.t("NGHỆ SĨ", "ARTIST")));
                for (Library.Group g : artists) rows.add(groupRow(g));
            }
            if (!albums.isEmpty()) {
                rows.add(header(L.t("ALBUM", "ALBUMS")));
                for (Library.Group g : albums) rows.add(groupRow(g));
            }
            if (!tracks.isEmpty()) {
                rows.add(header(L.t("BÀI HÁT", "SONGS")));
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
                : L.t("ĐANG PHÁT  ·  ", "NOW PLAYING  ·") + (svc.queuePosition() + 1) + " / " + svc.queueSize();
        if (svc.sleepsAfterTrack()) return h + L.t("  ·  dừng sau bài này", "  ·  stops after this song");
        long left = svc.sleepRemaining();
        return left > 0 ? h + L.t("  ·  tắt sau ", "  ·  off in") + Ui.time(left) : h;
    }

    private void updateProgress() {
        if (svc == null) return;
        String sleep = sleepStatus();
        if (!sleep.equals(lastSleepStatus) && tab == TAB_HOME && stack.isEmpty() && !searchMode) refreshRoot();
        if (svc.current() == null) return;
        long pos = svc.position(), dur = svc.duration();
        miniProgress.setFraction(dur > 0 ? pos / (float) dur : 0f);
        if (npOpen) {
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
        npLyrics.setEmpty(L.t("Đang tìm lời bài hát…", "Looking for lyrics…"), "");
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
            npLyrics.setEmpty(L.t("Chưa có lời bài hát", "No lyrics yet"),
                    L.t("Đặt file “", "Put “") + lrc + L.t("” vào cùng thư mục với bài hát.", "” in the same folder as the song."));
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
        eqEffects = (LinearLayout) findViewById(R.id.eqEffects);
        findViewById(R.id.eqBassLabel).getLayoutParams().width = Ui.dp(96);
        icon(R.id.eqClose, Glyphs.CHEVRON_DOWN, L.t("Đóng", "Close")).setOnClickListener(v -> closeEq());
        eqSwitch.setContentDescription(L.t("Bật/tắt bộ chỉnh âm", "Equalizer on/off"));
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
        refreshEqValues();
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

        TextView custom = chip(eqPresets, L.t("Tùy chỉnh", "Custom"), false);
        custom.setFocusable(false);
        custom.setClickable(false);
        eqChips.add(custom);
        for (int i = 0; i < fx.presetNames().length; i++) {
            final int preset = i;
            TextView c = chip(eqPresets, AudioFx.presetLabel(fx.presetNames()[i]), false);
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
                refreshEqValues();
            });
            eqBands.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            eqBandViews.add(v);
        }
        eqUserRow = new LinearLayout(this);
        eqUserRow.setOrientation(LinearLayout.HORIZONTAL);
        eqUserRow.setGravity(Gravity.CENTER_VERTICAL);
        eqPresets.addView(eqUserRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        buildUserPresets();
        buildEffects();
    }

    /** The user's saved equalizers after the built-in ones, then a chip to save the current one. */
    private void buildUserPresets() {
        eqUserRow.removeAllViews();
        eqUserChips.clear();
        for (final AudioFx.UserPreset p : eqFx.userPresets()) {
            TextView c = chip(eqUserRow, p.name, false);
            c.setTag(R.id.eqPresets, p.name);
            c.setOnFocusChangeListener((v, has) -> refreshEq());
            c.setOnClickListener(v -> {
                eqFx.useUserPreset(p);
                refreshEq();
            });
            c.setOnLongClickListener(v -> {
                new CardDialog(this).icon(Glyphs.TRASH)
                        .title(L.t("Xóa kiểu chỉnh này?", "Delete this preset?"))
                        .subtitle(p.name)
                        .cancel(L.t("Hủy", "Cancel"))
                        .danger(L.t("Xóa", "Delete"), () -> {
                            eqFx.deleteUserPreset(p.name);
                            buildUserPresets();
                            refreshEq();
                        })
                        .show();
                return true;
            });
            eqUserChips.add(c);
        }
        final TextView save = chip(eqUserRow, "+ " + L.t("Lưu kiểu chỉnh", "Save preset"), false);
        save.setOnFocusChangeListener((v, has) -> styleChip(save, false));
        save.setOnClickListener(v -> prompt(Glyphs.EQ, L.t("Lưu kiểu chỉnh", "Save preset"), "",
                L.t("Tên, ví dụ: Tai nghe của tôi", "Name, e.g. My headphones"), L.t("Lưu", "Save"), name -> {
                    eqFx.saveUserPreset(name);
                    buildUserPresets();
                    refreshEq();
                    toast(L.t("Đã lưu kiểu chỉnh. Bấm giữ để xóa.", "Preset saved. Press and hold to delete."));
                }));
    }

    /** Styles, effect sliders, night mode and reset, under the bass slider. */
    private void buildEffects() {
        eqEffects.removeAllViews();
        eqRows.clear();
        eqStyleChips.clear();

        eqEffects.addView(fxSection(L.t("PHONG CÁCH", "STYLES")));
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setHorizontalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(16));
        LinearLayout styles = new LinearLayout(this);
        styles.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(styles);
        for (int i = 0; i < AudioFx.STYLES.length; i++) {
            final int index = i;
            TextView c = chip(styles, AudioFx.STYLES[i].name(), false);
            c.setOnFocusChangeListener((v, has) -> refreshEq());
            c.setOnClickListener(v -> {
                eqFx.useStyle(index);
                refreshEq();
            });
            eqStyleChips.add(c);
        }
        eqEffects.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(40)));

        eqEffects.addView(fxSection(L.t("HIỆU ỨNG", "EFFECTS")));
        fxRow(L.t("Tăng treble", "Treble boost"), 0, 1000, AudioFx::trebleStrength,
                (fx, v) -> fx.setTreble((short) v), v -> v / 10 + "%");
        fxRow(L.t("Độ rộng âm", "Stereo width"), 0, 200, AudioFx::width, AudioFx::setWidth,
                v -> v == 0 ? "Mono" : v + "%");
        fxRow(L.t("Cân bằng", "Balance"), -100, 200, AudioFx::balance, AudioFx::setBalance,
                v -> v == 0 ? L.t("Giữa", "Centre") : (v < 0 ? L.t("T ", "L ") + (-v) : L.t("P ", "R ") + v));
        fxRow(L.t("Vang", "Reverb"), 0, 100, AudioFx::reverb, AudioFx::setReverb, v -> v + "%");
        fxRow(L.t("Tốc độ", "Speed"), 50, 100, AudioFx::speed, AudioFx::setSpeed,
                v -> String.format(java.util.Locale.US, "%.2f×", v / 100f));
        eqEffects.addView(fxNote(L.t("Tốc độ đổi cả cao độ, như tua băng nhanh hoặc chậm.",
                "Speed changes the pitch too, like a tape played fast or slow.")));

        LinearLayout night = new LinearLayout(this);
        night.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText(L.t("Chế độ đêm", "Night mode"));
        label.setTag("ts");
        label.setTextColor(Ui.textSoft);
        label.setTextSize(13);
        Ui.applyTextScale(label);
        night.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        eqNight = new SwitchView(this, null);
        eqNight.setFocusable(true);
        eqNight.setContentDescription(L.t("Chế độ đêm", "Night mode"));
        eqNight.setOnClickListener(v -> {
            eqFx.setNight(!eqFx.night());
            refreshEq();
        });
        night.addView(eqNight, new LinearLayout.LayoutParams(Ui.dp(60), Ui.dp(40)));
        eqEffects.addView(night, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(44)));
        eqEffects.addView(fxNote(L.t("Tiếng nhỏ to lên, tiếng lớn nhỏ lại, để nghe nhỏ mà vẫn rõ.",
                "Quiet parts come up and loud parts go down, to listen softly and still hear everything.")));

        LinearLayout resetRow = new LinearLayout(this);
        resetRow.setPadding(0, Ui.dp(12), 0, Ui.dp(4));
        final TextView reset = chip(resetRow, L.t("Đặt lại hiệu ứng", "Reset effects"), false);
        reset.setOnFocusChangeListener((v, has) -> styleChip(reset, false));
        reset.setOnClickListener(v -> {
            eqFx.resetEffects();
            refreshEq();
            toast(L.t("Đã đặt lại hiệu ứng. Bộ chỉnh âm giữ nguyên.", "Effects reset. The equalizer is unchanged."));
        });
        eqEffects.addView(resetRow);
    }

    private TextView fxSection(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTag("t3");
        t.setTextColor(Ui.text3);
        t.setTextSize(11);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(Ui.dp(2), Ui.dp(16), 0, Ui.dp(6));
        Ui.applyTextScale(t);
        return t;
    }

    private TextView fxNote(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTag("t2");
        t.setTextColor(Ui.text2);
        t.setTextSize(12);
        t.setLineSpacing(0, 1.1f);
        t.setPadding(Ui.dp(2), 0, 0, Ui.dp(4));
        Ui.applyTextScale(t);
        return t;
    }

    /** A labelled slider for one effect, laid out like the bass row. */
    private void fxRow(String label, int min, int span, FxGet get, final FxSet set, FxShow show) {
        final FxRow r = new FxRow();
        r.min = min;
        r.span = span;
        r.get = get;
        r.show = show;
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = new TextView(this);
        l.setText(label);
        l.setTag("ts");
        l.setTextColor(Ui.textSoft);
        l.setTextSize(13);
        l.setSingleLine(true);
        Ui.applyTextScale(l);
        row.addView(l, new LinearLayout.LayoutParams(Ui.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.seek = new SeekView(this, null);
        r.seek.setFocusable(true);
        r.seek.setContentDescription(label);
        r.seek.setListener(new SeekView.Listener() {
            @Override
            public void onSeekPreview(long value) {
                set.set(eqFx, (int) value + r.min);
                refreshEqValues();
            }

            @Override
            public void onSeek(long value) {
                set.set(eqFx, (int) value + r.min);
                refreshEqValues();
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, Ui.dp(32), 1f);
        sp.leftMargin = Ui.dp(6);
        row.addView(r.seek, sp);
        r.value = new TextView(this);
        r.value.setTag("t2");
        r.value.setTextColor(Ui.text2);
        r.value.setTextSize(12);
        r.value.setGravity(Gravity.RIGHT);
        r.value.setSingleLine(true);
        Ui.applyTextScale(r.value);
        row.addView(r.value, new LinearLayout.LayoutParams(Ui.dp(46), ViewGroup.LayoutParams.WRAP_CONTENT));
        eqEffects.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(44)));
        eqRows.add(r);
    }

    /** The chip selection last drawn by refreshEq: enabled, preset, saved preset and style. */
    private String eqChipState;

    private static String eqChipState(AudioFx fx) {
        return fx.isEnabled() + "|" + fx.preset() + "|" + fx.userPreset() + "|" + fx.style();
    }

    /**
     * After a band or slider moves, many times a second: the values only. The chips are restyled (a new drawable
     * each) only when the move changed which one is selected, such as the first drag that turns a preset custom.
     */
    private void refreshEqValues() {
        AudioFx fx = eqFx;
        if (fx == null) return;
        if (!eqChipState(fx).equals(eqChipState)) {
            refreshEq();
            return;
        }
        showEqValues(fx);
    }

    private void refreshEq() {
        AudioFx fx = eqFx;
        if (fx == null) return;
        eqChipState = eqChipState(fx);
        for (int i = 0; i < eqChips.size(); i++) {
            boolean selected = fx.isEnabled() && (i == 0 ? fx.preset() == AudioFx.CUSTOM && fx.userPreset() == null
                    : fx.preset() == i - 1);
            styleChip(eqChips.get(i), selected);
        }
        String user = fx.userPreset();
        for (TextView c : eqUserChips) {
            styleChip(c, fx.isEnabled() && user != null && user.equals(c.getTag(R.id.eqPresets)));
        }
        int style = fx.style();
        for (int i = 0; i < eqStyleChips.size(); i++) styleChip(eqStyleChips.get(i), fx.isEnabled() && i == style);
        showEqValues(fx);
        // The equalizer only reaches tracks the app decodes itself; say so when one fell back.
        boolean fallback = svc != null && svc.current() != null && svc.isPrepared() && !svc.fxActive();
        eqMessage.setVisibility(fallback ? View.VISIBLE : View.GONE);
        eqMessage.setText(L.t("Bài đang phát dùng bộ phát của hệ thống (máy không tự giải mã được định dạng này), ", "This song uses the system player (the app cannot decode this format),")
                + L.t("nên chỉnh âm chưa có tác dụng với bài này.", "so the equalizer does not affect it."));
    }

    /** Switches, bands and sliders: everything in the panel that is not a chip. */
    private void showEqValues(AudioFx fx) {
        eqSwitch.setOn(fx.isEnabled());
        for (FxRow r : eqRows) {
            int v = r.get.get(fx);
            r.seek.setProgress(v - r.min, r.span);
            r.value.setText(r.show.show(v));
        }
        if (eqNight != null) eqNight.setOn(fx.night());
        for (int b = 0; b < eqBandViews.size(); b++) {
            EqBandView v = eqBandViews.get(b);
            v.setLevel(fx.level(b));
            v.setDimmed(!fx.isEnabled());
        }
        eqBass.setProgress(fx.bassStrength(), 1000);
        eqBassValue.setText(fx.bassStrength() / 10 + "%");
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
                .subtitle(L.t("Phiên bản ", "Version") + version)
                .message(L.t("Trình phát nhạc cho BlackBerry 10.\nTác giả: DangDHH", "A music player for BlackBerry 10.\nAuthor: DangDHH"))
                .primary(L.t("Đóng", "Close"), null)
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

    /** Texts are set when views are made, so the activity starts again; the player keeps playing. */
    private void changeLanguage(int language) {
        if (language == settings.language) return;
        settings.language = language;
        settings.save(this);
        Settings.applyLanguage(this);
        lib.rescan(); // album, artist and folder lines are made while scanning
        if (svc != null) svc.languageChanged();
        reopenSettings = true;
        recreate();
    }

    private void translateLayout() {
        searchInput.setHint(L.t("Bài hát, nghệ sĩ, album", "Song, artist, album"));
        emptyAction.setText(L.t("Quét lại", "Rescan"));
        npNextLabel.setText(L.t("TIẾP THEO", "UP NEXT"));
        ((TextView) findViewById(R.id.eqTitle)).setText(L.t("Bộ chỉnh âm", "Equalizer"));
        ((TextView) findViewById(R.id.eqBassLabel)).setText(L.t("Tăng bass", "Bass boost"));
        ((TextView) findViewById(R.id.settingsTitle)).setText(L.t("Cài đặt", "Settings"));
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

        choiceSection("NGÔN NGỮ / 言語", "language", new String[] {"Tiếng Việt", "日本語"},
                settings.language, this::changeLanguage);

        choiceSection(L.t("GIAO DIỆN", "THEME"), "theme", new String[] {L.t("Tối", "Dark"), L.t("Đen tuyệt đối", "Pure black"), L.t("Sáng", "Light")}, settings.theme, i -> {
            settings.theme = i;
            onSettingsChanged(true, false);
        });

        LinearLayout accentRow = section(L.t("MÀU NHẤN", "ACCENT COLOUR"));
        TextView fromArt = chip(accentRow, L.t("Theo ảnh bìa", "From cover art"), settings.accent == Settings.ACCENT_FROM_ART);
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

        choiceSection(L.t("MÀN HÌNH ĐANG PHÁT", "NOW PLAYING SCREEN"), "np", new String[] {L.t("Cổ điển", "Classic"), L.t("Ảnh bìa tràn", "Full cover"), L.t("Đĩa than", "Vinyl")},
                settings.npStyle, i -> {
                    settings.npStyle = i;
                    onSettingsChanged(false, true);
                });
        choiceSection(L.t("CHUYỂN BÀI MƯỢT", "CROSSFADE"), "crossfade", new String[] {L.t("Tắt", "Off"), L.t("3 giây", "3 sec"), L.t("6 giây", "6 sec"), L.t("10 giây", "10 sec")},
                settings.crossfade, i -> {
                    settings.crossfade = i;
                    onSettingsChanged(false, false);
                });
        choiceSection(L.t("CÂN BẰNG ÂM LƯỢNG GIỮA CÁC BÀI", "EVEN VOLUME ACROSS SONGS"), "evenVolume", new String[] {L.t("Tắt", "Off"), L.t("Bật", "On")},
                settings.evenVolume ? 1 : 0, i -> {
                    settings.evenVolume = i == 1;
                    onSettingsChanged(false, false);
                    if (svc != null) svc.evenVolumeChanged();
                });
        choiceSection(L.t("CỠ CHỮ", "TEXT SIZE"), "text", new String[] {L.t("Nhỏ", "Small"), L.t("Vừa", "Medium"), L.t("Lớn", "Large")}, settings.textSize, i -> {
            settings.textSize = i;
            onSettingsChanged(true, false);
        });
        choiceSection(L.t("ĐỘ DÀY DANH SÁCH", "LIST DENSITY"), "density", new String[] {L.t("Gọn", "Compact"), L.t("Vừa", "Medium"), L.t("Thoáng", "Roomy")}, settings.density, i -> {
            settings.density = i;
            onSettingsChanged(true, false);
        });

        infoSection(L.t("LỜI BÀI HÁT", "LYRICS"), L.t("Đặt file .lrc cùng tên với bài hát, trong cùng thư mục ", "Put an .lrc file with the song's name in the same folder")
                + L.t("(ví dụ Lạc Trôi.mp3 và Lạc Trôi.lrc). Ở màn hình Đang phát, bấm nút lời bài hát hoặc phím L. ", "(for example Song.mp3 and Song.lrc). On Now Playing, press the lyrics button or the L key.")
                + L.t("Chạm vào một dòng để nghe từ đoạn đó.", "Tap a line to play from there."));
        infoSection(L.t("PHÍM TẮT", "SHORTCUTS"), L.t("Thư viện: gõ chữ để tìm · Space phát/dừng\n", "Library: type to search · Space play/pause\n")
                + L.t("Đang phát: Space · N bài sau · P bài trước · S trộn · R lặp · Q hàng chờ · E chỉnh âm · ", "Now Playing: Space · N next · P previous · S shuffle · R repeat · Q queue · E equalizer ·")
                + L.t("L lời bài hát · T hẹn giờ tắt · trackpad trái/phải tua 10 giây", "L lyrics · T sleep timer · trackpad left/right seeks 10 sec"));

        LinearLayout family = section(L.t("HỌ ENCORE", "ENCORE FAMILY"));
        TextView more = chip(family, L.t("Ứng dụng khác cùng họ Encore", "More Encore apps"), false);
        registerSetting("family", more, false);
        more.setOnClickListener(v -> openFamily());

        Ui.applyTheme(settingsBody);
        Ui.applyTextScale(settingsBody);
        View restore = settingsFocusKey == null ? null : settingsViews.get(settingsFocusKey);
        if (restore != null && settingsOpen) restore.requestFocus();
    }

    /** The Encore family page lists every app, so this copy of the app keeps seeing apps added later. */
    private static final String FAMILY_URL = "https://danghhdang.github.io/";

    /** Opens the family page in the browser; needs no INTERNET permission, the browser does the loading. */
    private void openFamily() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(FAMILY_URL)));
        } catch (RuntimeException e) {
            toast(L.t("Không mở được trình duyệt", "Could not open the browser"));
        }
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
