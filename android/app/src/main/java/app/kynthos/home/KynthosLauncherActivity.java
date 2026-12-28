package app.kynthos.home;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Kynthos as the TV's home screen (plan-tv-launcher.html, phase 1; the
 * round-3-launcher.html mock-up). A status bar with the big clock, the Mix 3
 * games block, then rows of the TV's apps that you arrange: move, move to
 * another row, rename, hide, app info, uninstall. The selected game's art is
 * the wallpaper. The layout is kept on the TV and backed up to the PC.
 */
public class KynthosLauncherActivity extends Activity {
    private static final long CLOCK_TICK_MS = 15_000;

    private KynthosApi api;
    /** The PC this launcher was built for; a change of the in-use PC rebuilds the screen (api, cache, home). */
    private String activePcId;
    private final Runnable pcChanged = () -> runOnUiThread(this::followInUsePc);

    private void followInUsePc() {
        if (isFinishing() || isDestroyed()) return;
        if (!java.util.Objects.equals(activePcId, KynthosPcs.inUseId(this))) recreate();
    }
    private TvUi ui;
    private LauncherStore store;
    private String hostUuid = "";

    private FrameLayout root;
    private HomeViews.FocalImageView wallpaper;
    private HomeViews home;
    // Now Playing block: the music row, player sheet and Spotify tiles (NowPlayingView).
    private NowPlayingView nowPlayingView;

    private NowPlayingView nowPlaying() {
        if (nowPlayingView == null) nowPlayingView = new NowPlayingView(this, ui);
        return nowPlayingView;
    }
    private View dim;
    private KynthosLook look;
    private ComfortController comfort;
    private int slide;
    private final Runnable slideshow = new Runnable() {
        @Override
        public void run() {
            if (!"slideshow".equals(look.wallpaper) || games.isEmpty()) return;
            slide = (slide + 1) % games.size();
            loadGameWallpaper(games.get(slide));
            handler.postDelayed(this, SLIDE_MS);
        }
    };
    private static final long SLIDE_MS = 20_000;
    private TextView clock;
    private TextView date;
    private StatusBar status;
    private FrameLayout panelHost;
    private TvUpdateCard updateCard;
    private HomeWake homeWake;
    private TextView asleepChip;
    private FrameLayout heroHost;

    private List<KynthosApi.LibraryEntry> games = new ArrayList<>();
    /** The Windows Desktop tile's entry (round 64), or null while the host has none. */
    private KynthosApi.LibraryEntry desktop;
    private KynthosApi.History history;

    /** While moving an app: its package; Left/Right move it, OK or Back finish. */
    private String moving;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateClock();
            // The Family home draws its own clock (round 30) and had no tick of its own, so it only changed
            // when the home was redrawn and could sit minutes behind (seen 2026-11-08: 1:49 at 1:52).
            if (familyHome != null) familyHome.updateClock();
            status.refresh();
            keepSaverSet();
            refreshAlarmUi();
            handler.postDelayed(this, CLOCK_TICK_MS);
        }
    };
    private static volatile KynthosLauncherActivity activeInstance;
    public static KynthosLauncherActivity getActiveInstance() { return activeInstance; }
    private View alarmChipView;
    private TextView alarmChipText;
    private View missedAlarmDialogView;
    private final Runnable backup = this::backupToPc;
    /** The kind of the last device pressed (PadHints), for the button hints. */
    private String padKind = PadHints.REMOTE;
    /** What the bottom key legend says now (follows focus; see legendForFocus). */
    private KeyLegend.Mode legendMode = KeyLegend.Mode.TILE;
    /** Hold OK on a tile opens its options (no Menu button needed). */
    private final HoldOk holdOk = new HoldOk();
    private FrameLayout hintsBox;
    private boolean backHeld;
    /** Round 19: the glass focus slab and the shared kit (toast, drawer). */
    private GlassSlab slab;
    private TvKit kit;
    /** The hero pictures held now, oldest first: at most the current and the one before (MemoryTrim). */
    private List<String> heroHeld = new ArrayList<>();
    /** The tile to put the focus on after a cold start (LastTile), used once by render(). */
    private String lastTileOnStart;
    /** The tag of the tile focused now, saved when the home stops. */
    private String focusedTileTag;
    private boolean guideHeld;
    private boolean imagesReleased;
    /** True while Kynthos launcher is in the foreground (resumed). */
    static volatile boolean inFront;
    /**
     * Extension point for the two homes: when set, holding Home or Guide runs it (switch between the Family
     * and Games home). While null, holding Guide opens the quick menu and its legend leaves out "switch homes".
     */
    private Runnable switchHome;
    /** Round 26: which home is open and the pieces of the two homes (made in onCreate). */
    private String homeChoice = HomeChoice.FAMILY;
    private TvPcCalls pcCalls;
    private FamilyHome familyHome;
    private AppDrawer appDrawer;
    private GamesHome gamesHome;
    /** The shared status bar and its top shade: the Family home shows them, the Games home draws its own top bar. */
    private View sharedStatusView;
    private View topScrim;
    private View bottomScrim;
    private TonightRow tonightFamily;
    private TonightRow tonightGames;
    private FamilyTitle familyTitle;
    private boolean switching;
    /** Set by Home: the next render of the Games home starts at its shelf, not where the focus was. */
    private boolean homeToTop;
    private final HomeHost homeHost = new HomeHost() {
        @Override public Activity activity() { return KynthosLauncherActivity.this; }
        @Override public KynthosApi api() { return api; }
        @Override public TvUi ui() { return ui; }
        @Override public HomeViews views() { return home; }
        @Override public LauncherStore store() { return store; }
        @Override public KynthosLook look() { return look; }
        @Override public TvKit kit() { return kit; }
        @Override public NowPlayingView nowPlaying() { return KynthosLauncherActivity.this.nowPlaying(); }
        @Override public FrameLayout root() { return root; }
        @Override public List<KynthosApi.LibraryEntry> games() { return games; }
        @Override public KynthosApi.History history() { return history; }
        @Override public String pcName() { return pcName; }
        @Override public boolean pcOnline() { return pcAnswered; }
        @Override public boolean panelOpen() { return panelHost.getVisibility() == View.VISIBLE; }
        @Override public boolean movingApp() { return moving != null; }
        @Override public void play(KynthosApi.LibraryEntry g) { KynthosLauncherActivity.this.play(g); }
        @Override public void openGamePage(KynthosApi.LibraryEntry g) { KynthosLauncherActivity.this.openGamePage(g); }
        @Override public void openGameOptions(KynthosApi.LibraryEntry g) { KynthosLauncherActivity.this.openGameOptions(g); }
        @Override public View appTile(String pkg) { return appCard(pkg, rowById(LauncherStore.FAVORITES_ID), false); }
        @Override public View appTile(String pkg, boolean icons) { return appCard(pkg, rowById(LauncherStore.FAVORITES_ID), icons); }
        @Override public void styleFocus(View card, float grow) { focusable(card, grow > 1f ? home.tileRing() : home.appRing(), grow); }
        @Override public void redraw() { render(); }
        @Override public KynthosApi.LibraryEntry desktopTile() { return desktop; }
        @Override public void openDesktopOptions() { KynthosLauncherActivity.this.openDesktopOptions(); }
    };
    private final android.content.BroadcastReceiver wake = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context c, Intent i) {
            VolumeGuard.apply(c);
        }
    };

    @Override
    protected void onDestroy() {
        super.onDestroy();
        KynthosPcs.removeListener(pcChanged);
        TvSettings.removeListener(onTvSettingsChanged);
        activeInstance = null;
        inFront = false;
        if (api != null) unregisterReceiver(wake);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        KynthosLook.syncIcon(this);
        TvMigrations.runOnce(this);
        KynthosConfig config = KynthosConfig.load(this);
        if (FirstRun.needsSetup(config)) {
            FirstRun.start(this);
            return;
        }
        activePcId = KynthosPcs.inUseId(this);
        AlarmReceiver.scheduleNext(this); // an update or a forced stop drops the planned alarm
        api = new KynthosApi(config);
        KynthosPcs.addListener(pcChanged);
        ui = new TvUi(this);
        setHomeEnabled(true);
        HomeKeyEnable.checkUpdateAndRejoin(this);
        HomeKeyEnable.ensureEnabled(this);
        HomeKeyEnable.checkLaterAndRebind(this);
        // Once per app start, after the home is up: the Home button permission guide (round-13 screen 8).
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> HomeKeyGuide.maybeShow(this), 1500);

        root = new FrameLayout(this);
        root.setBackgroundColor(TvUi.PAGE);
        look = KynthosLook.load(this);
        Fonts.enableForTv(this);
        home = new HomeViews(this, ui);
        // The selected game's art, cropped from 20% down, under the mock-up's shade (dim).
        wallpaper = new HomeViews.FocalImageView(this);
        root.addView(wallpaper, match());
        dim = new View(this);
        root.addView(dim, match());
        applyLookToWallpaper();

        // The games block stays put at the top; the rows move beneath it.
        heroHost = new FrameLayout(this);
        heroHost.setClipChildren(false);
        heroHost.setClipToPadding(false);
        // Room above and below for the centre poster's 1.1 scale and ring; the root clips
        // to this box (it must, or the paged rows would draw over the status bar).
        int bleed = ui.cq(HERO_BLEED);
        heroHost.setPadding(0, bleed, 0, bleed);
        root.addView(heroHost, TvUi.at(ui.cq(4), ui.cq(HERO_TOP) - bleed, ui.screenW - ui.cq(8), ui.cq(HERO_TALL) + 2 * bleed));
        // Round 19, screen 1: one glass slab for the focused tile, above the rows and under the status bar.
        slab = new GlassSlab(this, ui);
        root.addView(slab, match());
        kit = new TvKit(this, ui);
        // A soft shade behind the status line, so it stays readable if the focused poster grows up to it.
        topScrim = edgeScrim(true);
        root.addView(topScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.cq(STATUS_SCRIM), Gravity.TOP));
        View statusView = statusBar();
        sharedStatusView = statusView;
        // Above every poster and row: a focused tile lifts itself (elevation) and must never cover the line.
        statusView.setElevation(ui.cq(STATUS_ELEVATION));
        root.addView(statusView, TvUi.at(ui.cq(4), ui.cq(1.8f), ui.screenW - ui.cq(8), ViewGroup.LayoutParams.WRAP_CONTENT));
        // The key legend gets its own shade along the bottom (the wallpaper under it can be bright).
        bottomScrim = edgeScrim(false);
        root.addView(bottomScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.cq(LEGEND_SCRIM), Gravity.BOTTOM));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        hp.rightMargin = ui.cq(TvTokens.SAFE_MARGIN_CQ);
        hp.bottomMargin = ui.cq(1);
        hintsBox = new FrameLayout(this);
        hintsBox.setElevation(ui.cq(STATUS_ELEVATION));
        root.addView(hintsBox, hp);
        refreshHints();
        // Look, Comfort: protect the screen, reduce motion, safe margins, navigation sounds.
        comfort = new ComfortController(this, look, ui);
        comfort.attach(statusView, hintsBox);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) -> legendForFocus(newFocus));

        panelHost = new FrameLayout(this);
        panelHost.setVisibility(View.GONE);
        panelHost.setBackgroundColor(TvUi.page(140));
        // The status line and the key legend are elevated so a focused tile never covers them; a panel
        // must sit above those too, or the clock and legend draw over its lines.
        panelHost.setElevation(ui.cq(STATUS_ELEVATION) + ui.cq(1f));
        root.addView(panelHost, match());
        // round-6-tv.html D: Kynthos's own update, bottom right while it downloads.
        updateCard = new TvUpdateCard(this, ui, root);
        homeWake = new HomeWake(this, ui, root);

        // Full screen: a TV shows no system bars or notch; on anything else they would shift the layout.
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.view.WindowManager.LayoutParams wa = getWindow().getAttributes();
            wa.layoutInDisplayCutoutMode = android.os.Build.VERSION.SDK_INT >= 30
                    ? android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(wa);
        }
        setContentView(root);
        // Calm backdrop and overdraw: root, wallpaper and shade already cover every pixel, so the
        // window's own background (painted first, under all of it) is dropped.
        getWindow().setBackgroundDrawable(null);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> {
            moveSlab(now);
            if (familyTitle != null) familyTitle.onFocus(now);
            if (now != null && LastTile.worthSaving(now.getTag()) && !inside(now, panelHost)) {
                focusedTileTag = (String) now.getTag();
            }
            comfort.onFocusMoved(was, now);
        });
        if (android.os.Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        if (android.os.Build.VERSION.SDK_INT >= 30 && getWindow().getInsetsController() != null) {
            getWindow().getInsetsController().hide(android.view.WindowInsets.Type.systemBars());
            getWindow().getInsetsController().setSystemBarsBehavior(
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
        // The volume guard: when the TV wakes, a loud volume comes down to the guard's level.
        registerReceiver(wake, new android.content.IntentFilter(Intent.ACTION_SCREEN_ON));
        store = LauncherStore.load(this, false); // the saved app list: no system query on a cold start
        loadSavedHome();
        lastTileOnStart = LastTile.restore(this);
        // Round 26: the two homes. The TV opens on the one used last; the very first start opens the Family home.
        pcCalls = TvPcCalls.over(api, config);
        familyHome = new FamilyHome(homeHost);
        familyHome.setActions(this::openQuickPanel, this::openSettingsPanel);
        appDrawer = new AppDrawer(this, ui, () -> store, fresh -> {
            store = fresh;
            render();
        }, root, () -> {
            if (gamesHomeShowing()) gamesHome.focusShelf(); // redrawn under the drawer, it had no selection yet
        });
        familyTitle = new FamilyTitle(homeHost);
        familyTitle.attach(root, root.indexOfChild(heroHost));
        tonightFamily = new TonightRow(homeHost, HomeChoice.FAMILY, pcCalls);
        tonightGames = new TonightRow(homeHost, HomeChoice.GAMES, pcCalls);
        familyHome.setTonight(tonightFamily);
        gamesHome = new GamesHome(homeHost, pcCalls, tonightGames);
        switchHome = this::toggleHome;
        homeChoice = HomeChoice.FAMILY; // the Family home opens first, every time
        HomeChoice.save(this, homeChoice);
        render();
        if (HomeChoice.shouldShowLegend(HomeChoice.legendSeen(this))) {
            HomeChoice.markLegendSeen(this);
            handler.postDelayed(() -> TvMotion.showToast(root, HomeChoice.LEGEND, ui), 1500);
        }
        // Started by the Home-key helper with a long press: open on the other home.
        if (getIntent().getBooleanExtra(EXTRA_SWITCH_HOME, false)) {
            getIntent().removeExtra(EXTRA_SWITCH_HOME);
            toggleHome();
        }
        if (getIntent().getBooleanExtra(EXTRA_OPEN_DRAWER, false)) {
            getIntent().removeExtra(EXTRA_OPEN_DRAWER);
            toggleAppDrawer();
        }
        if (getIntent().getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            getIntent().removeExtra(EXTRA_OPEN_SETTINGS);
            openSettingsPanel();
        }
        if (getIntent().getBooleanExtra(EXTRA_UPDATE_NOW, false)) {
            getIntent().removeExtra(EXTRA_UPDATE_NOW);
            updateNow();
        }
        // Back from a theme change that rebuilt the screen: reopen Settings where it was.
        String settingsRow = getIntent().getStringExtra("settings_row");
        if (settingsRow != null) {
            int sec = getIntent().getIntExtra("settings_section", 0);
            getIntent().removeExtra("settings_row");
            openSettingsPanel(sec, settingsRow);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = this;
        inFront = true;
        refreshAlarmUi();
        // First run of a public build: ask for the weather city once (never when one is saved).
        if (CityPrompt.due(this)) CityPrompt.show(this, () -> {
            if (status != null) status.refresh();
        });
        if (api == null) return;
        followInUsePc();
        // Home-key helper rejoin: an update or a settings write by another app can drop it, so every return re-adds it.
        HomeKeyEnable.checkUpdateAndRejoin(this);
        HomeKeyEnable.ensureEnabled(this);
        HomeKeyEnable.checkLaterAndRebind(this);
        if (imagesReleased) {
            // onStop let go of every picture; the rows are drawn again and reload theirs from disk.
            imagesReleased = false;
            render();
        }
        // Apps may have been installed or removed; redraw only if the layout really changed.
        // Apps may have been installed, removed or renamed: checked off the main thread,
        // redrawn only if something really changed.
        KynthosTasks.run(this, () -> LauncherStore.load(this, true), fresh -> {
            if (fresh.signature().equals(store.signature())) return;
            store = fresh;
            render();
        });
        handler.post(tick);
        homeWake.startWatch(ok -> { pcAnswered = ok; updateAsleepUi(); });
        nowPlaying().start(this::render);
        comfort.start();
        startWallpaper();
        wallpaper.startDrift();
        loadFromPc();
        // A stream just ended: Tonight asks the PC for fresh picks at once (its own ten minute and hour guards still apply).
        if (StreamEnd.take(this)) {
            if (tonightFamily != null) tonightFamily.refreshIfDue(true);
            if (tonightGames != null) tonightGames.refreshIfDue(true);
        }
        TvSyncJob.schedule(this);
        updateCard.refresh();
        KynthosUpdate.checkIfDue(this, api);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (activeInstance == this) activeInstance = null;
        inFront = false;
        if (focusedTileTag != null) LastTile.save(this, focusedTileTag);
        handler.removeCallbacks(tick);
        if (homeWake != null) homeWake.stopWatch();
        if (pcOffView != null) closePanel(); // the PC page only checks while it is on screen
        nowPlaying().stop();
        if (comfort != null) comfort.stop();
        handler.removeCallbacks(slideshow);
        wallpaper.stopDrift();
    }

    /** Home on the remote while Kynthos is already open: back to the top, panels closed. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // The Home-key helper can ask for a home switch (hold Home) with this extra once two homes exist.
        if (intent.getBooleanExtra(EXTRA_SWITCH_HOME, false) && switchHome != null) {
            intent.removeExtra(EXTRA_SWITCH_HOME);
            switchHome.run();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_DRAWER, false)) {
            intent.removeExtra(EXTRA_OPEN_DRAWER);
            toggleAppDrawer();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            intent.removeExtra(EXTRA_OPEN_SETTINGS);
            openSettingsPanel();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_UPDATE_NOW, false)) {
            intent.removeExtra(EXTRA_UPDATE_NOW);
            updateNow();
            return;
        }
        String resume = intent.getStringExtra(EXTRA_RESUME_APP);
        if (resume != null) {
            intent.removeExtra(EXTRA_RESUME_APP);
            String host = intent.getStringExtra(EXTRA_RESUME_HOST);
            KynthosLaunch.launchApp(this, host == null ? hostUuid : host, resume, intent.getStringExtra(EXTRA_RESUME_NAME),
                    intent.getStringExtra(EXTRA_RESUME_ORIENTATION) == null ? "landscape" : intent.getStringExtra(EXTRA_RESUME_ORIENTATION));
            return;
        }
        goHome();
    }

    /** Intent extra: open Home and switch between the Family and Games home (hold Home). */
    static final String EXTRA_SWITCH_HOME = "switch_home";
    static final String EXTRA_OPEN_DRAWER = "open_drawer";
    /** The quick panel's Kynthos settings tile and its Back to the game tile (with the three EXTRA_RESUME_* values). */
    static final String EXTRA_OPEN_SETTINGS = "open_settings";
    static final String EXTRA_UPDATE_NOW = "update_now";
    static final String EXTRA_RESUME_APP = "resume_app_uuid";
    static final String EXTRA_RESUME_NAME = "resume_app_name";
    static final String EXTRA_RESUME_ORIENTATION = "resume_orientation";
    static final String EXTRA_RESUME_HOST = "resume_host";

    // ---------------------------------------------------------------- The two homes (round 26)

    private boolean gamesHomeShowing() {
        return gamesHome != null && gamesHome.isShowing();
    }

    /**
     * Hold Home (or hold the pad's Guide): switches between the Family and the Games home, remembers the
     * choice, and fades the old home out and the new one in (220 ms in all; none with reduce motion).
     */
    private void toggleHome() {
        // A switch in progress blocks a second one only while its animation can still be running. The flag
        // used to clear only from the animation's end callback, which Android skips when the animation is
        // cancelled and delays while the launcher is not drawn (hold Home pressed over a stream or another
        // app), so every later hold Home was ignored and the TV stayed on the Games home.
        long now = SystemClock.uptimeMillis();
        if (switching && now - switchingSince < SWITCH_SETTLE_MS) return;
        handler.removeCallbacks(finishSwitch);
        switching = true;
        switchingSince = now;
        closePanel();
        moving = null;
        homeChoice = HomeChoice.other(homeChoice);
        HomeChoice.save(this, homeChoice);
        boolean toGames = HomeChoice.isGames(homeChoice);
        // Decided by the choice, never by which stage is attached: during a switch both are attached, and
        // asking "is the Games home showing" made Games to Family hide the Family home it had just shown.
        View leaving = toGames ? familyHome.view() : gamesHome.view();
        String name = toGames ? "Game page" : "Family home";
        String toastText = name + ". Hold Home to switch back";

        // No animation when it would not be seen or cannot be trusted to finish.
        if (TvMotion.reduced || leaving == null || !inFront) {
            render();
            finishSwitch.run();
            TvMotion.showToast(root, toastText, ui);
            return;
        }

        render();
        View arriving = toGames ? gamesHome.view() : familyHome.view();
        switchLeaving = leaving;
        switchArriving = arriving;
        TvMotion.animateHomeDrift(leaving, arriving, ui.cq(2.4f), finishSwitch);
        // The end callback is not guaranteed: finish anyway once the animation's time is over.
        handler.postDelayed(finishSwitch, SWITCH_SETTLE_MS);
        TvMotion.showToast(root, toastText, ui);
    }

    /** Longer than the home drift (800 ms), so a normal switch finishes from its own animation first. */
    private static final long SWITCH_SETTLE_MS = 1200;
    private long switchingSince;
    private View switchLeaving;
    private View switchArriving;

    /** Ends a home switch exactly once: the other home hidden, both stages back to rest, the flag cleared. */
    private final Runnable finishSwitch = () -> {
        handler.removeCallbacks(this.finishSwitch);
        if (!switching) return;
        switching = false;
        for (View v : new View[]{switchLeaving, switchArriving}) {
            if (v == null) continue;
            v.animate().cancel();
            v.setTranslationX(0f);
            v.setScaleX(1f);
            v.setScaleY(1f);
            v.setAlpha(1f);
        }
        switchLeaving = null;
        switchArriving = null;
        if (HomeChoice.isGames(HomeChoice.leavingAfterSwitchTo(homeChoice))) gamesHome.hide();
        else familyHome.hide();
    };


    /**
     * Shows the layer the chosen home needs. The Family home is the app rows in the scroll area, starting
     * under the status line; the Games home is its own stage (GamesHome) and the rows and wallpaper
     * rest.
     */
    private void applyHomeLayout(String keep) {
        boolean games = HomeChoice.GAMES.equals(homeChoice);
        // Both homes are their own stages now (round 30 and 37): the old scrolling rows, the shared status
        // line and the wallpaper rest; each stage draws its own clock, wash and rows.
        familyTitle.setVisible(false);
        if (sharedStatusView != null) sharedStatusView.setVisibility(View.GONE);
        // Both homes draw their own shades, under their words and buttons.
        if (topScrim != null) topScrim.setVisibility(View.GONE);
        if (bottomScrim != null) bottomScrim.setVisibility(View.GONE);
        wallpaper.setVisibility(View.GONE);
        dim.setVisibility(View.GONE);
        if (hintsBox != null) hintsBox.setVisibility(View.GONE); // nothing along the bottom (rounds 37 and 38)
        if (!games) {
            if (!switching) gamesHome.hide();
            heroHost.setVisibility(View.GONE);
            familyHome.show(root, keep);
            return;
        }
        if (!switching) familyHome.hide();
        heroHost.setVisibility(View.GONE);
        heroHost.removeAllViews();
        gamesHome.show(heroHost, keep);
    }


    private void toggleAppDrawer() {
        if (appDrawer == null) return;
        if (appDrawer.isShowing()) appDrawer.hide();
        else appDrawer.show();
    }


    /** Home (the Home key, or a pad's Guide): panels closed, back to the top of the home. */
    private void goHome() {
        closePanel();
        moving = null;
        homeToTop = gamesHomeShowing();
        render();
    }

    /**
     * Home stopped (a stream started, another app opened): every picture goes (design system section 7),
     * so a running stream gets the memory. onResume draws the rows again from the saved copies.
     */
    @Override
    protected void onStop() {
        super.onStop();
        if (localQuickPanel != null) localQuickPanel.hide();
        if (appDrawer != null && appDrawer.isShowing()) appDrawer.hide(); // N3: a drawer left open made the next TV press a no-op
        if (api == null || imagesReleased) return;
        imagesReleased = true;
        if (slab != null) slab.hide();
        wallpaper.setImageDrawable(null);
        heroHeld = new ArrayList<>();
        heroHost.removeAllViews();
        KynthosImages.trim(MemoryTrim.Level.ALL);
        if (gamesHome != null) gamesHome.release();
    }

    /** Android asks for memory back: low lets go of half the cache, hidden or worse of all of it. */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        MemoryTrim.Level l = MemoryTrim.forTrimLevel(level);
        KynthosImages.trim(l);
        if (l == MemoryTrim.Level.ALL && wallpaper != null) {
            wallpaper.setImageDrawable(null);
            heroHeld = new ArrayList<>();
        }
    }

    @Override
    public void onBackPressed() {
        if (appDrawer != null && appDrawer.isShowing()) {
            appDrawer.hide();
            return;
        }
        if (homeWake != null && homeWake.onBack()) return;
        if (pcOffView != null && pcOffView.onBack()) return; // the wake pill on the PC page closes first
        if (gamesHome != null && gamesHome.onBack()) return; // the pre-flight drawer: Back cancels the play
        if (moving != null) {
            moving = null;
            render();
        } else if (panelHost.getVisibility() == View.VISIBLE) {
            if (settingsScreen != null && settingsScreen.onBack()) return; // Back leaves a section before it leaves Settings
            closePanel();
        } else {
            backToTop();
        }
    }

    /**
     * Back on the home screen has nowhere to leave to, so on the Games home it brings the focus back to the shelf.
     */
    private void backToTop() {
        if (gamesHomeShowing()) gamesHome.focusShelf();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        // The quick panel opened here (the Home button helper is off) gets its keys first, like the helper gives them.
        if (localQuickPanel != null && localQuickPanel.isShowing() && localQuickPanel.onKey(e)) return true;
        // Hold the remote's Input button for HDMI 1 (the Home key service does it first when it is on).
        if (KynthosTv.isTv(this) && inputHold.onKey(e)) return true;
        // The quick settings key (key code 0 with scan code 240, scan 0x000c009f, or Settings): normally taken by the
        // Home key service; when its key filter never sees it, it arrives here and opens the same quick panel.
        if (KynthosTv.isTv(this) && QuickPanelLogic.isQuickKey(e.getKeyCode(), e.getScanCode())) {
            android.util.Log.i(HomeKeyService.QUICK_KEY_TAG, "quick key reached the launcher: action=" + e.getAction()
                    + " keyCode=" + e.getKeyCode() + " scanCode=" + e.getScanCode() + " source=0x"
                    + Integer.toHexString(e.getSource()) + " -> " + (e.getAction() == KeyEvent.ACTION_DOWN ? "open panel" : "ignored"));
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) openQuickMenu();
            return true;
        }
        // X4: the remote's drawer key (scan 439, ALL_APPS, 284) belongs to the Home key service alone, which consumes it
        // before this screen sees it. Only a pad's Y reaches the activity.
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_Y) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) toggleAppDrawer();
            return true;
        }
        // Controller passthrough: outside a stream a pad's B is Back (A already is OK); its other
        // keys reach the launcher as they are. The Home-key helper never filters a pad's keys.
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B && PadKeys.isPadSource(e.getSource())) {
            return dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(),
                    PadKeys.asRemoteKey(e.getKeyCode()), e.getRepeatCount(), e.getMetaState(),
                    e.getDeviceId(), e.getScanCode(), e.getFlags(), e.getSource()));
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            // Hints follow whichever controller or remote was pressed last.
            String kind = PadHints.kindOf(e.getDevice());
            if (!kind.equals(padKind)) {
                padKind = kind;
                refreshHints();
            }
        }
        // A pad's Guide button is Home (outside a stream the launcher is in front, so the stream engine never
        // sees it); holding it switches homes. Start opens the quick menu, like hold Back on the remote.
        if (PadKeys.isGuide(e.getKeyCode())) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && PadKeys.isHold(e.getDownTime(), e.getEventTime())) {
                if (!guideHeld) {
                    guideHeld = true;
                    if (switchHome != null) switchHome.run();
                    else openQuickMenu();
                }
            } else if (e.getAction() == KeyEvent.ACTION_UP) {
                if (!guideHeld) goHome();
                guideHeld = false;
            }
            return true;
        }
        if (PadKeys.onPress(e.getKeyCode()) == PadKeys.Action.QUICK_MENU) {
            if (e.getAction() == KeyEvent.ACTION_UP) openQuickMenu();
            return true;
        }
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() > 0 && e.isLongPress()) {
                backHeld = true;
                openQuickMenu();
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_UP && backHeld) {
                backHeld = false;
                return true; // the hold opened the menu; this release is not a Back
            }
        }
        if (moving != null && e.getAction() == KeyEvent.ACTION_DOWN) {
            int k = e.getKeyCode();
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                store.move(moving, k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                scheduleBackup();
                render();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_BUTTON_A) {
                moving = null;
                render();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) return true;
        }
        // The grouped Settings home takes every arrow itself, so none reaches the home behind it.
        if (settingsScreen != null && settingsScreen.onKey(e)) return true;
        // Up and Down in an open panel move between its own lines only; the window's
        // focus search could pick a card on the home screen behind it.
        if (panelHost.getVisibility() == View.VISIBLE
                && (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP || e.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN)) {
            View now = getCurrentFocus();
            if (now != null && inside(now, panelHost)) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    int dir = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
                    View next = android.view.FocusFinder.getInstance().findNextFocus(panelHost, now, dir);
                    if (next != null) next.requestFocus(dir);
                }
                return true;
            }
        }
        comfort.onKey(e);
        View focusBefore = getCurrentFocus();
        boolean handled = super.dispatchKeyEvent(e);
        if (comfort.onEdge(e, focusBefore, getCurrentFocus()) && !handled) TvEdgeSender.send(this, e.getKeyCode());
        // Arrows nothing used: the window would move the focus next, so an open panel keeps it (Back closes it).
        if (!handled && e.getAction() == KeyEvent.ACTION_DOWN && panelHost.getVisibility() == View.VISIBLE && leavesPanel(e.getKeyCode())) {
            return true;
        }
        return handled;
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent ev) {
        return super.dispatchGenericMotionEvent(ev);
    }

    /** True when this arrow would take the focus out of the open panel, onto the home screen behind it. */
    private boolean leavesPanel(int code) {
        int dir;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: dir = View.FOCUS_UP; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: dir = View.FOCUS_DOWN; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: dir = View.FOCUS_LEFT; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: dir = View.FOCUS_RIGHT; break;
            default: return false;
        }
        View now = getCurrentFocus();
        if (now == null || !inside(now, panelHost)) return false;
        return android.view.FocusFinder.getInstance().findNextFocus(panelHost, now, dir) == null;
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    /** The HOME entry is an alias that exists only on TVs, so the phone never offers Kynthos as its launcher. */
    private void setHomeEnabled(boolean on) {
        ComponentName home = new ComponentName(this, "app.kynthos.home.LauncherHome");
        int want = on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        if (getPackageManager().getComponentEnabledSetting(home) != want) {
            getPackageManager().setComponentEnabledSetting(home, want, PackageManager.DONT_KILL_APP);
        }
    }

    // ---------------------------------------------------------------- Data

    private void loadFromPc() {
        KynthosTasks.run(this, () -> {
            Object[] r = new Object[5];
            try {
                KynthosApi.Status s = api.status();
                r[3] = s.host_uuid;
                pcName = s.host_name;
                StreamProfile.remember(this, api.config(), s);
                HomeWake.remember(this, api, s);
                pcAnswered = true;
            } catch (Exception e) {
                pcAnswered = false;
            }
            try { r[0] = api.library(); } catch (Exception ignored) { }
            try { r[4] = api.apolloApps(); } catch (Exception ignored) { }
            try { r[1] = api.history(30); } catch (Exception ignored) { }
            return r;
        }, r -> {
            updateAsleepUi();
            // Whatever the PC did not answer keeps its saved value.
            SavedHome next = new SavedHome();
            @SuppressWarnings("unchecked") List<KynthosApi.LibraryEntry> lib = (List<KynthosApi.LibraryEntry>) r[0];
            next.library = lib != null ? lib.toArray(new KynthosApi.LibraryEntry[0]) : saved.library;
            next.history = r[1] != null ? (KynthosApi.History) r[1] : saved.history;
            next.hostUuid = r[3] != null ? (String) r[3] : saved.hostUuid;
            next.hostName = pcName != null ? pcName : saved.hostName;
            // Round 64: the Windows Desktop tile follows the host's apps; an answer without it hides the tile.
            @SuppressWarnings("unchecked") List<KynthosApi.ApolloApp> hostApps = (List<KynthosApi.ApolloApp>) r[4];
            if (hostApps != null) {
                KynthosApi.ApolloApp found = DesktopTile.appFrom(hostApps);
                next.desktopUuid = found == null ? null : found.uuid;
                next.desktopFlag = found == null ? null : found.is_desktop;
                next.desktopName = found == null ? null : found.display_name;
            } else {
                next.desktopUuid = saved.desktopUuid;
                next.desktopFlag = saved.desktopFlag;
                next.desktopName = saved.desktopName;
            }
            String json = GSON.toJson(next);
            if (json.equals(savedJson)) return; // nothing new: the screen stays exactly as it is
            savedJson = json;
            saved = next;
            if (next.library != null) GameList.remember(this, next.history, java.util.Arrays.asList(next.library));
            writeSavedHome(json);
            applySavedHome();
            if ("slideshow".equals(look.wallpaper)) startWallpaper();
            render();
        });
    }

    // ---------------------------------------------------------------- Saved home

    /**
     * What the home screen shows, kept on the TV: it draws from this at once
     * and the PC's answer only updates what changed, instead of an empty
     * screen while everything loads over the network.
     */
    private static final class SavedHome {
        // Arrays, not lists: the build drops generic types, and Gson needs the element type.
        KynthosApi.LibraryEntry[] library;
        KynthosApi.History history;
        String hostUuid;
        String hostName;
        /** The host's Windows Desktop entry, null when it has none (the TV homes then hide the tile). */
        String desktopUuid;
        /** That entry's is_desktop and display_name, null from an older PC app. */
        Boolean desktopFlag;
        String desktopName;
    }

    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();
    private SavedHome saved = new SavedHome();
    private String savedJson = "";

    private java.io.File savedHomeFile() {
        return LauncherCache.fileFor(getFilesDir(), activePcId);
    }

    private void loadSavedHome() {
        java.io.File f = savedHomeFile();
        if (!f.exists()) return;
        try {
            byte[] data = new byte[(int) f.length()];
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f))) {
                in.readFully(data);
            }
            String json = new String(data, java.nio.charset.StandardCharsets.UTF_8);
            SavedHome h = GSON.fromJson(json, SavedHome.class);
            if (h == null) return;
            saved = h;
            savedJson = json;
            applySavedHome();
        } catch (Exception e) {
            // A damaged copy: the PC's answer replaces it.
        }
    }

    /** The host's tools ("Close all games", "Restart PC"...) are not things to play (HostApps). */
    private static List<KynthosApi.LibraryEntry> playable(List<KynthosApi.LibraryEntry> all) {
        List<KynthosApi.LibraryEntry> out = new ArrayList<>();
        for (KynthosApi.LibraryEntry g : all) {
            if (!HostApps.isHidden(g.title)) out.add(g);
        }
        return out;
    }

    private void applySavedHome() {
        if (saved.hostUuid != null) hostUuid = saved.hostUuid;
        if (saved.hostName != null && pcName == null) pcName = saved.hostName;
        history = saved.history;
        if (saved.library != null) {
            GameNames.remember(this, saved.library);
            games = HiddenGames.without(
                    playable(Widgets.recentlyPlayed(history, new ArrayList<>(java.util.Arrays.asList(saved.library)))),
                    HiddenGames.all(this).keySet());
        }
        desktop = DesktopTile.entry(saved.desktopUuid, saved.desktopFlag, saved.desktopName);
    }

    /** Written beside, then swapped in, so a crash mid-write never leaves half a file. */
    private void writeSavedHome(String json) {
        java.io.File f = savedHomeFile();
        java.io.File tmp = new java.io.File(f.getPath() + ".new");
        try {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(f)) throw new java.io.IOException("rename failed");
        } catch (Exception e) {
            // Only the saved copy is lost; the screen has the fresh data.
        }
    }

    // ---------------------------------------------------------------- Edge shades

    /** Height (cq) of the shade behind the key legend, and of the zone the rows keep clear of it. */
    private static final float LEGEND_SCRIM = 7f;
    /** Height (cq) of the shade behind the status line; it stays above where the focused poster's top edge reaches. */
    /** Tall enough to also shade the date under a large clock (the clock at 1.4x reaches about 8 cq). */
    private static final float STATUS_SCRIM = 9f;
    private static final float STATUS_ELEVATION = 6f;

    /** A page-coloured gradient along the top or bottom edge, never focusable, darkest at the screen edge. */
    private View edgeScrim(boolean top) {
        View v = new View(this);
        int edge = TvUi.page(top ? 150 : 215);
        int clear = TvUi.page(0);
        v.setBackground(new GradientDrawable(top ? GradientDrawable.Orientation.TOP_BOTTOM : GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{edge, clear}));
        v.setFocusable(false);
        return v;
    }

    // ---------------------------------------------------------------- Status bar (.sbar)

    /** The clock, a bit bigger than the mock-up's 2.3 x 1.15. */
    private static final float CLOCK_CQ = 3.2f;

    private View statusBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        // Left: weather, network with today's data, controller battery (1.15, gaps of 1.6 x 1.15).
        TextView weather = ui.text("", 1.15f, TvUi.TEXT, KynthosUi.Weight.REGULAR, 1);
        TextView network = ui.text("", 1.15f, TvUi.SOFT_TEXT, KynthosUi.Weight.MEDIUM, 1);
        TextView pad = ui.text("", 1.15f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        // Round 16, 3a: the left line ends before the focused poster (capped near 22 percent), and the
        // network text sits on a soft dark pill so it reads over bright wallpaper.
        float posterLeft = StatusLayout.posterLeftCq(SLOT, CENTRE, SLOT_GAP, StatusLayout.EDGE_CQ, 1.1f);
        float lineCq = StatusLayout.lineWidthCq(posterLeft);
        LinearLayout left = new LinearLayout(this);
        left.setGravity(Gravity.CENTER_VERTICAL);
        weather.setMaxWidth(ui.cq(StatusLayout.weatherMaxCq(lineCq)));
        shadeText(weather);
        left.addView(weather);
        network.setBackground(statusPill());
        network.setPadding(ui.cq(0.9f), ui.cq(0.3f), ui.cq(0.9f), ui.cq(0.3f));
        for (TextView t : new TextView[]{network, pad}) {
            LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gp.setMarginStart(ui.cq(1.84f));
            left.addView(t, gp);
        }
        shadeText(pad);
        bar.addView(left, new LinearLayout.LayoutParams(ui.cq(lineCq), ViewGroup.LayoutParams.WRAP_CONTENT));
        status = new StatusBar(this, weather, network, pad);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        // Right: the bell and settings (.ibtn, 2.4 x 1.15), then the clock (gaps of 1.4 x 1.15).
        int ib = ui.cq(2.76f);
        LinearLayout.LayoutParams gearP = new LinearLayout.LayoutParams(ib, ib);
        gearP.setMarginStart(ui.cq(1.61f));
        bar.addView(roundButton("⚙", v -> openSettingsPanel()), gearP);
        LinearLayout time = new LinearLayout(this);
        time.setOrientation(LinearLayout.VERTICAL);
        time.setGravity(Gravity.END);
        clockColumn = time;
        clock = ui.text("", CLOCK_CQ, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        clock.setIncludeFontPadding(false);
        clock.setSingleLine(true);
        applyClockFont();
        clock.setEllipsize(null);
        clock.setGravity(Gravity.END);
        date = ui.text("", CLOCK_CQ * 0.36f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        date.setGravity(Gravity.END);
        shadeText(date);
        shadeText(clock);
        time.addView(clock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        time.addView(date, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        sizeClock();
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(ui.cq(1.61f));
        bar.addView(time, tp);
        return bar;
    }

    // ---------------------------------------------------------------- TV Alarm clock UI (Round 82)

    private void refreshAlarmUi() {
        if (TvAlarmManager.isRinging()) {
            if (alarmChipView != null) alarmChipView.setVisibility(View.GONE);
            if (missedAlarmDialogView != null) missedAlarmDialogView.setVisibility(View.GONE);
            return;
        }

        // 1. Next-alarm chip on TV launcher home
        List<Alarm> alarms = AlarmStore.load(this);
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int nowMinutes = Alarm.currentNowMinutes(cal);
        int todayIndex = Alarm.currentDayIndex(cal);

        Alarm nextAlarm = null;
        Integer minDiff = null;
        for (Alarm a : alarms) {
            if (!a.on) continue;
            Integer diff = a.untilMin(nowMinutes, todayIndex);
            if (diff != null && (minDiff == null || diff < minDiff)) {
                minDiff = diff;
                nextAlarm = a;
            }
        }

        if (nextAlarm != null && minDiff != null) {
            if (alarmChipView == null) {
                createAlarmChip();
            }
            String daySuffix = minDiff >= 1440 ? " " + Alarm.DAY_NAMES[(todayIndex + (nowMinutes + minDiff) / 1440) % 7] : "";
            alarmChipText.setText("🔔 " + nextAlarm.formatTime12() + daySuffix);
            alarmChipView.setVisibility(View.VISIBLE);
        } else if (alarmChipView != null) {
            alarmChipView.setVisibility(View.GONE);
        }

        // 2. Missed-alarm dialog on TV launcher home
        List<Alarm> missed = AlarmStore.loadMissed(this);
        if (!missed.isEmpty()) {
            showMissedAlarmDialog(missed.get(0));
        } else if (missedAlarmDialogView != null) {
            missedAlarmDialogView.setVisibility(View.GONE);
        }
    }

    private void createAlarmChip() {
        LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        int bg = TvUi.page(130);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(ui.cq(50));
        d.setStroke(ui.cq(0.1f), Color.argb(40, 255, 255, 255));
        chip.setBackground(d);
        chip.setPadding(ui.cq(1.6f), ui.cq(0.8f), ui.cq(1.6f), ui.cq(0.8f));

        alarmChipText = ui.text("", 1.6f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        chip.addView(alarmChipText);

        alarmChipView = chip;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        lp.topMargin = ui.cq(5.3f); // left of the clock: under it stands the date
        lp.rightMargin = ui.cq(22f);
        root.addView(chip, lp);
    }

    private void showMissedAlarmDialog(Alarm alarm) {
        if (missedAlarmDialogView == null) {
            LinearLayout dialog = new LinearLayout(this);
            dialog.setOrientation(LinearLayout.VERTICAL);
            dialog.setGravity(Gravity.CENTER);
            int bg = (TvUi.SHEET & 0x00FFFFFF) | (210 << 24);
            GradientDrawable d = new GradientDrawable();
            d.setColor(bg);
            d.setCornerRadius(ui.cq(3f));
            d.setStroke(ui.cq(0.1f), Color.argb(60, 255, 255, 255));
            dialog.setBackground(d);
            int p = ui.cq(2.6f);
            dialog.setPadding(p, p, p, p);

            TextView title = ui.text("", 2.4f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
            title.setGravity(Gravity.CENTER);
            title.setTag("missed_title");
            dialog.addView(title);

            TextView sub = ui.text("", 1.6f, TvUi.SOFT_TEXT, KynthosUi.Weight.REGULAR, 2);
            sub.setGravity(Gravity.CENTER);
            sub.setTag("missed_sub");
            LinearLayout.LayoutParams sp = KynthosUi.wrap();
            sp.topMargin = ui.cq(0.8f);
            dialog.addView(sub, sp);

            TextView okBtn = ui.text("OK", 1.8f, TvUi.DAY_INK, KynthosUi.Weight.SEMIBOLD, 1);
            okBtn.setGravity(Gravity.CENTER);
            GradientDrawable btnBg = new GradientDrawable();
            btnBg.setColor(TvUi.DAY);
            btnBg.setCornerRadius(ui.cq(50));
            okBtn.setBackground(btnBg);
            okBtn.setPadding(ui.cq(3), ui.cq(1), ui.cq(3), ui.cq(1));
            okBtn.setFocusable(true);
            okBtn.setOnClickListener(v -> {
                AlarmStore.dismissMissed(this, 0);
                refreshAlarmUi();
            });
            LinearLayout.LayoutParams bp = KynthosUi.wrap();
            bp.topMargin = ui.cq(1.6f);
            dialog.addView(okBtn, bp);

            missedAlarmDialogView = dialog;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ui.cq(52), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            root.addView(dialog, lp);
            okBtn.requestFocus();
        }

        TextView title = missedAlarmDialogView.findViewWithTag("missed_title");
        TextView sub = missedAlarmDialogView.findViewWithTag("missed_sub");
        if (title != null) title.setText("You missed the " + alarm.formatTime12() + " alarm");
        if (sub != null) {
            String label = alarm.label != null && !alarm.label.isEmpty() ? alarm.label : "Alarm";
            sub.setText(label + ": the TV was off, so it did not ring.");
        }
        missedAlarmDialogView.setVisibility(View.VISIBLE);
    }

    /** The mock-up's .wifi: a dark translucent pill with a thin light border. */
    private GradientDrawable statusPill() {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(3f));
        d.setColor(TvUi.page(158));
        d.setStroke(Math.max(1, ui.cq(0.08f)), Color.argb(20, 255, 255, 255));
        return d;
    }

    /** A soft dark shadow behind text, so it reads over bright wallpaper (the mock-up's text-shadow). */
    private void shadeText(TextView t) {
        t.setShadowLayer(ui.cq(0.4f), 0, Math.max(1, ui.cq(0.1f)), Color.argb(230, 0, 0, 0));
    }

    /** .ibtn: a round glass button; focused, white with dark text. */
    private TextView roundButton(String glyph, View.OnClickListener click) {
        TextView b = ui.text(glyph, 1.15f, TvUi.TEXT, KynthosUi.Weight.REGULAR, 1);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setClickable(true);
        b.setOnClickListener(click);
        GradientDrawable off = new GradientDrawable();
        off.setShape(GradientDrawable.OVAL);
        off.setColor(Color.argb(20, 255, 255, 255));
        b.setBackground(off);
        b.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable on = new GradientDrawable();
                on.setShape(GradientDrawable.OVAL);
                on.setColor(TvUi.TEXT);
                b.setBackground(on);
                b.setTextColor(TvUi.DARK_TEXT);
            } else {
                b.setBackground(off);
                b.setTextColor(TvUi.TEXT);
            }
            TvUi.grow(v, has, 1.1f);
        });
        return b;
    }

    /** The bar's first button: the one quick panel (round 54). */
    private void openQuickPanel() {
        openQuickMenu();
    }

    private long saverCheckedAt;

    /**
     * One idle experience (round 58): the Kynthos screensaver, run by Android's own saver (KynthosDreamService). When the
     * phone's Screensaver page has it on, this makes Kynthos the system saver (and the wait) where the OS allows it
     * (WRITE_SECURE_SETTINGS); where it cannot, Settings, Screensaver explains the one-time step. Looked at once a
     * minute, not every tick.
     */
    private void keepSaverSet() {
        long now = android.os.SystemClock.uptimeMillis();
        if (saverCheckedAt != 0 && now - saverCheckedAt < 60_000L) return;
        saverCheckedAt = now;
        ScreensaverSettings s = WallStore.load(this).settings;
        if (!s.on) return;
        ScreensaverSetup.clearStayAwake(this);
        if (ScreensaverSetup.trySet(this)) ScreensaverSetup.trySetTimeout(this, s.afterMin);
    }

    private void updateClock() {
        Date now = new Date();
        clock.setText(ClockFormat.time(now));
        date.setText(new SimpleDateFormat("EEE d MMM", Locale.US).format(now));
    }

    // ---------------------------------------------------------------- Rows (mock-up screen 1)
    //
    // Positions on the mock-up, in % of the screen's width from the top: the
    // games block at 7.6 (15.3 tall), row labels at 25.4 and 38.8 with their
    // cards 2.0 below, then a faded "more below" line at 51.4. The scroll area
    // starts at 6.2 (under the status bar), so each margin below is the
    // mock-up's distance from the thing above it.

    private static final float HERO_TOP = 7.6f;
    private static final float HERO_TALL = 22.95f;  // round 4: the carousel 1.5x bigger
    private static final float HERO_BLEED = 1.6f;

    /**
     * The home screen: the games block stays fixed at the
     * top. At first nothing is under it; Down brings Continue Watching up
     * beneath it, then the app rows. Sizes follow mock-up screen 1, with more
     * room between rows.
     */
    private void render() {
        View focused = getCurrentFocus();
        String keep = focused == null || !(focused.getTag() instanceof String) ? null : (String) focused.getTag();
        // Round 19: after a cold start the focus goes back to the tile that was left (once).
        if (keep == null && lastTileOnStart != null) keep = lastTileOnStart;
        lastTileOnStart = null;
        if (moving != null) keep = "app:" + moving; // the app being moved stays the selected one
        if (homeToTop) {
            keep = null;
            homeToTop = false;
        }
        if (slab != null) slab.hide();
        applyHomeLayout(keep); // each home draws its own stage
    }


    private static boolean inside(View v, View parent) {
        for (View x = v; x != null; x = x.getParent() instanceof View ? (View) x.getParent() : null) {
            if (x == parent) return true;
        }
        return false;
    }





    /** Focus for cards: the ring as a foreground, a lift, and (for posters) the mock-up's grow. */
    private void focusable(View card, Drawable ring, float grow) {
        card.setFocusable(true);
        card.setClickable(true);
        card.setOnFocusChangeListener((v, has) -> {
            // The glass slab (moveSlab) is the focus mark; the old ring only shows with "Grow only" off the slab.
            v.setForeground(has && !slabOn() ? ring : null);
            v.setElevation(has ? ui.cq(1.2f) : 0);
            TvUi.grow(v, has, grow);
        });
    }

    /** The glass slab marks focus unless the Look's focus ring is "Grow only". */
    private boolean slabOn() {
        // The Games home marks focus with its own ring, so the slab rests there.
        return slab != null && !"grow".equals(look.ring) && !gamesHomeShowing() && (familyHome == null || !familyHome.isShowing());
    }

    /** Moves the glass slab onto a focused home tile, glowing in its art's colour; anywhere else it hides. */
    private void moveSlab(View now) {
        if (slab == null) return;
        Object tag = now == null ? null : now.getTag();
        boolean tile = tag instanceof String && !inside(now, panelHost)
                && (((String) tag).startsWith("app:") || ((String) tag).startsWith("cw:")
                        || ((String) tag).startsWith(TonightRow.TAG_PREFIX) || ((String) tag).startsWith(FamilyHome.TAG_GAME));
        if (!tile || !slabOn() || moving != null) {
            slab.hide();
            return;
        }
        slab.setSnap(TvMotion.reduced);
        slab.moveTo(now);
    }

    // ---------------------------------------------------------------- Mix 3 games block

    private KynthosApi.LibraryEntry heroGame;
    /** Per slot: width, height, top margin (cq) and opacity, from mock-up screen 1. */
    private static final float[][] SLOT = {
            {8.7f, 8.7f, 3.9f, 0.6f},
            {10.2f, 10.2f, 3.15f, 1f},
            {17.25f, 22.95f, 0f, 1f},
            {10.2f, 10.2f, 3.15f, 1f},
            {8.7f, 8.7f, 3.9f, 0.6f},
    };
    private static final float SLOT_GAP = 1.65f;
    private static final int CENTRE = 2;







    /** F1: the game the user pressed Play on, so "Try again" after a failed wake retries that one. */
    private KynthosApi.LibraryEntry lastPlayed;

    private void play(KynthosApi.LibraryEntry g) {
        lastPlayed = g;
        comfort.onConfirm();
        Runnable launch = () -> {
            if (hostUuid == null || hostUuid.isEmpty()) { // the PC has not told us who it is yet
                KynthosTasks.toast(this, "Getting ready. Try Play again in a moment.");
                return;
            }
            KynthosLaunch.launch(this, api, hostUuid, g, "landscape", false);
        };
        // The PC asleep: wake it with the status pill (round-14 4a to 4c), then stream.
        if (homeWake.runBeforePlay(pcAnswered, KynthosConfig.load(this), launch, this::showWakeHelp)) return;
        requirePc(KynthosLaunch.shownName(g), launch);
    }

    /** "PC help" on the failure pill: a short plain checklist. */
    private void showWakeHelp() {
        LinearLayout p = panel("If your PC does not wake", 36f);
        String[] checks = {"Your PC is plugged in and its network cable or Wi-Fi is connected.",
                "Wake on Wi-Fi is switched on in the Kynthos PC app.",
                "Your PC went to sleep, not hibernate. Hibernate cannot be woken from here."};
        for (int i = 0; i < checks.length; i++) {
            TextView t = ui.text((i + 1) + ".  " + checks[i], 1.05f, TvUi.SOFT_TEXT, KynthosUi.Weight.REGULAR, 3);
            t.setPadding(0, ui.cq(0.8f), 0, 0);
            p.addView(t);
        }
        item(p, "↻  Try again", null, () -> {
            closePanel();
            if (lastPlayed != null) play(lastPlayed);
        }).requestFocus();
        item(p, "✕  Close", null, this::closePanel);
    }

    /** Hold OK's "Wake now" can call this; it sends the wake packets without starting a game. */
    void wakeNow() {
        homeWake.wakeNow();
    }

    /** "PC asleep" on the focused game and the longer Play label, only while it is true. */
    private void updateAsleepUi() {
        boolean asleep = homeWake != null && homeWake.isAsleep(pcAnswered);
        if (asleepChip != null) asleepChip.setVisibility(asleep ? View.VISIBLE : View.GONE);
    }

    private void openGamePage(KynthosApi.LibraryEntry g) {
        // The Games home is the game page since round 44; the October game page is gone.
        if (!gamesHomeShowing() && switchHome != null) switchHome.run();
    }

    // ---------------------------------------------------------------- Hold OK on a game (round 14, screen 3a)



    /**
     * Hold OK on a game: Play, Game page, Stream quality for this game, Favorites, Hide from Games. While
     * the PC is asleep or does not answer, Wake now leads (round-14 screen 5). The lines come from
     * HoldOptions, which is unit tested.
     */
    private void openGameOptions(KynthosApi.LibraryEntry g) {
        openGameOptions(g, null);
    }

    /** {@code row} is the home row the game sits in (null for the carousel): it adds Edit this row. */
    private void openGameOptions(KynthosApi.LibraryEntry g, LauncherStore.Row row) {
        if (moving != null) return;
        LinearLayout p = panel(KynthosLaunch.cleanName(g));
        String qualityKey = GameQuality.keyForGame(g.apollo_uuid);
        boolean fav = store.isGameFavorite(g.game_key);
        boolean asleep = homeWake != null && homeWake.isAsleep(pcAnswered);
        for (HoldOptions.Option o : HoldOptions.forGame(asleep, fav, row != null,
                g.apollo_uuid != null && !g.apollo_uuid.isEmpty())) {
            switch (o) {
                case EDIT_ROW:
                    item(p, o.label, rowLabel(row), () -> openRowMenu(row));
                    break;
                case WAKE_NOW:
                    item(p, o.label, null, () -> { closePanel(); wakeNow(); });
                    break;
                case PLAY:
                case PLAY_WAKES:
                    boolean running = gamesHomeShowing() && gamesHome.isGameRunning(g);
                    item(p, running ? "▶︎  Resume" : o.label, null, () -> { closePanel(); play(g); });
                    if (running) addQuitRow(p, g);
                    else addReadyRow(p, g);
                    break;
                case GAME_PAGE:
                    if (gamesHomeShowing()) break; // the Games home is the game page
                    item(p, o.label, null, () -> { closePanel(); openGamePage(g); });
                    break;
                case STREAM_QUALITY:
                    item(p, o.label, GameQuality.choiceText(GameQuality.get(this, qualityKey)),
                            () -> chooseGameQuality(g, qualityKey));
                    break;
                case FAVORITE:
                case UNFAVORITE:
                    item(p, o.label, null, () -> {
                        closePanel();
                        store.setGameFavorite(g.game_key, !fav);
                        scheduleBackup();
                        render();
                    });
                    break;
                default: // HIDE_GAME
                    item(p, o.label, null, () -> TvDialog.confirm(this, "Games",
                            "Hide " + KynthosLaunch.cleanName(g) + "?",
                            "This hides it on this TV only. You can show it again in Settings, under Hidden apps and games.",
                            "Keep it", "Hide", () -> {
                        closePanel();
                        HiddenGames.hide(this, g.game_key, KynthosLaunch.cleanName(g));
                        applySavedHome();
                        heroGame = null;
                        render();
                        KynthosTasks.toast(this, KynthosLaunch.cleanName(g) + " is hidden from Games");
                    }));
                    break;
            }
        }
    }




    /** Hold OK on the Windows Desktop tile: a sharper picture, or quit the session (the PC's own screen comes back). */
    private void openDesktopOptions() {
        if (moving != null || desktop == null) return;
        String name = KynthosLaunch.shownName(desktop.display_name, KynthosLaunch.WINDOWS_DESKTOP);
        LinearLayout p = panel(name);
        String key = GameQuality.keyForGame(desktop.apollo_uuid);
        for (DesktopTile.Option o : DesktopTile.options()) {
            if (o == DesktopTile.Option.SHARPER) {
                boolean sharp = GameQuality.get(this, key) == GameQuality.SHARP_KBPS;
                item(p, o.label, sharp ? "on" : null, () -> {
                    GameQuality.set(this, key, sharp ? 0 : GameQuality.SHARP_KBPS);
                    closePanel();
                    KynthosTasks.toast(this, sharp ? "Back to the default picture" : "Sharper picture from the next start");
                });
            } else {
                item(p, o.label, null, () -> {
                    closePanel();
                    KynthosTasks.run(this, () -> {
                        KynthosApi.CurrentSession s = api.session();
                        if (s == null || !KynthosLaunch.isDesktop(s.app_name)) return false;
                        api.endSession();
                        return true;
                    }, ended -> KynthosTasks.toast(this, name + (ended ? " ended" : " is not running")));
                });
            }
        }
    }

    /** Quits a game that was left running on the PC, without going back into its stream first. */
    private void addQuitRow(LinearLayout p, KynthosApi.LibraryEntry g) {
        String name = KynthosLaunch.cleanName(g);
        LinearLayout quit = item(p, "✕  Quit game", null, () -> TvDialog.confirm(this, "Games", "Quit " + name + "?",
                "It closes on your PC. Anything not saved in the game is lost.", "Keep it", "Quit", () -> {
            closePanel();
            KynthosTasks.run(this, () -> {
                KynthosApi.CurrentSession s = api.session();
                if (s == null || !g.apollo_uuid.equals(s.app_uuid)) return false; // it ended, or another game runs now
                api.endSession();
                return true;
            }, ended -> {
                KynthosTasks.toast(this, ended ? "Quit " + name + " on the PC" : name + " is not running");
                if (gamesHomeShowing()) gamesHome.fetchSessionAndHistory();
            });
        }));
        ((TextView) quit.getChildAt(0)).setTextColor(TvUi.DANGER);
    }

    /** Ready check (round 128): one line under Play in a game's panel. */
    private void addReadyRow(LinearLayout p, KynthosApi.LibraryEntry g) {
        LinearLayout[] row = new LinearLayout[1];
        row[0] = item(p, "✓  Ready check", "Press OK", () -> ReadyTv.run(this, api, g.apollo_uuid, row[0], new ReadyTv.Home() {
            @Override
            public void play() {
                closePanel();
                KynthosLauncherActivity.this.play(g);
            }

            @Override
            public void wake() {
                closePanel();
                wakeNow();
            }
        }));
    }

    private void chooseGameQuality(KynthosApi.LibraryEntry g, String key) {
        LinearLayout p = panel("Stream quality for " + KynthosLaunch.cleanName(g));
        int now = GameQuality.get(this, key);
        for (int kbps : GameQuality.CHOICES) {
            item(p, GameQuality.choiceText(kbps), kbps == now ? "on" : null, () -> {
                GameQuality.set(this, key, kbps);
                closePanel();
                KynthosTasks.toast(this, GameQuality.choiceText(kbps));
            });
        }
    }

    // ---------------------------------------------------------------- The PC out of reach (round 4 screen E)

    /** Did the PC answer the last time the home screen asked? (Drawn from what is saved either way.) */
    private volatile boolean pcAnswered;
    private volatile String pcName;
    private static final String TAILSCALE = "com.tailscale.ipn";

    /**
     * Runs something that needs the PC. The home screen never warns; only
     * here, when Play or a game page is pressed and the PC does not answer a
     * quick check, a panel says why (Tailscale off, or the PC not answering).
     */
    private void requirePc(String what, Runnable go) {
        if (pcAnswered) {
            go.run();
            return;
        }
        KynthosApi quick = KynthosConfig.load(this) == null ? null : KynthosApi.quick(KynthosConfig.load(this));
        if (quick == null) return;
        KynthosTasks.run(this, () -> {
            try {
                KynthosApi.Status st = quick.status();
                pcName = st.host_name;
                return true;
            } catch (Exception e) {
                return false;
            }
        }, ok -> {
            pcAnswered = ok;
            if (ok) go.run();
            else showUnreachable(what, go);
        });
    }

    /** The calm "Your PC is not answering" page (round 16, 3b), in the panel layer; null while closed. */
    private PcOffView pcOffView;

    private void stopPcOffPage() {
        if (pcOffView != null) {
            pcOffView.stop();
            pcOffView = null;
        }
    }

    private void showPcOffPage(PcOffState st) {
        settleNewRow();
        stopPcOffPage();
        panelHost.removeAllViews();
        panelHost.setBackgroundColor(TvUi.PAGE);
        pcOffView = new PcOffView(this, ui, KynthosConfig.load(this), st, true, new PcOffView.Host() {
            @Override
            public void onAnswered() {
                pcAnswered = true;
                closePanel();
                updateAsleepUi();
            }

            @Override
            public void onWakeHelp() {
                showWakeHelp();
            }
        });
        panelHost.addView(pcOffView.view(), match());
        panelHost.setVisibility(View.VISIBLE);
        pcOffView.start(true);
    }

    private void showUnreachable(String what, Runnable go) {
        // Tailscale clearly off keeps its own panel below; anything else is the calm page.
        PcOffState st = PcOffView.currentState(this, KynthosConfig.load(this));
        if (st.cause != PcOffState.Cause.TAILSCALE_OFF) {
            showPcOffPage(st);
            return;
        }
        boolean vpn = vpnOn();
        String pc = pcName != null ? pcName : "your PC";
        LinearLayout p = panel(pc + " isn't answering", 34f);
        TextView eyebrow = ui.text("Can't reach the PC", 1.05f, TvUi.WARN, KynthosUi.Weight.MEDIUM, 1);
        p.addView(eyebrow, 0);
        p.addView(ui.text(vpn ? "Tailscale is on, but " + pc + " did not answer. It may be asleep, or Kynthos is closed."
                : what + " needs " + pc + ". At home, it is off or Kynthos is closed on it. Away from home, turn Tailscale on.", 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 3), 2);
        List<View> lines = new ArrayList<>();
        Intent tailscale = getPackageManager().getLeanbackLaunchIntentForPackage(TAILSCALE);
        if (tailscale == null) tailscale = getPackageManager().getLaunchIntentForPackage(TAILSCALE);
        Intent open = tailscale;
        if (open != null && !vpn) {
            lines.add(item(p, "◉  Open Tailscale", "only when away from home", () -> {
                closePanel();
                startActivity(open);
            }));
        }
        lines.add(item(p, "↻  Try again", null, () -> {
            closePanel();
            requirePc(what, go);
        }));
        lines.add(item(p, "✕  Not now", null, this::closePanel));
        lines.get(0).requestFocus();
    }

    /** Is Tailscale's VPN up on this TV (a VPN and the Tailscale app)? */
    private boolean vpnOn() {
        return Tailscale.up(this);
    }

    // ---------------------------------------------------------------- Continue Watching




    // ---------------------------------------------------------------- App rows


    /** .app: the app's banner, or its icon on its own colour; .focusapp ring when focused. */
    private View appCard(String pkg, LauncherStore.Row row, boolean icons) {
        if (LauncherStore.KYNTHOS_TILE.equals(pkg)) return kynthosTile(row);
        // The banner (or icon) comes from AppArt's saved copy, off the main thread; a
        // renamed app shows its icon with the new name. Until the art arrives the card
        // shows the name on the plain surface.
        boolean iconCard = icons || store.labels.get(pkg) != null;
        String name = store.label(pkg);
        FrameLayout v = new FrameLayout(this);
        AppArt.Art art = AppArt.cached(pkg);
        v.addView(home.appCard(name, art, iconCard).view, HomeViews.match());
        if (art == null) {
            AppArt.load(this, store, pkg, a -> {
                v.removeViewAt(0);
                v.addView(home.appCard(name, a, iconCard).view, 0, HomeViews.match());
            });
        }
        v.setTag("app:" + pkg);
        focusable(v, home.appRing(), 1f);
        if (pkg.equals(moving)) {
            GradientDrawable ring = new GradientDrawable();
            ring.setStroke(ui.cq(0.35f), TvUi.DAY);
            ring.setCornerRadius(ui.cq(TvUi.CORNER));
            v.setForeground(ring);
            v.setScaleX(1.08f);
            v.setScaleY(1.08f);
        }
        v.setOnClickListener(x -> {
            if (moving != null) return;
            Intent i = store.launchIntent(pkg);
            if (i != null) {
                comfort.onConfirm();
                try {
                    startActivity(i);
                } catch (Exception e) {
                    KynthosTasks.toast(this, store.label(pkg) + " could not be opened");
                }
            }
        });
        v.setOnLongClickListener(x -> {
            openAppPanel(pkg);
            return true;
        });
        // Edit this row is a line of the app panel (hold OK).
        v.setOnKeyListener((x, code, e) -> holdOk.handle(x, code, e, () -> { if (moving == null) openAppPanel(pkg); }));
        return v;
    }

    /** The Kynthos tile that leads the Favorites row: OK opens Kynthos on Home, hold OK picks a tab. */
    private View kynthosTile(LauncherStore.Row row) {
        Drawable icon = androidx.core.content.ContextCompat.getDrawable(this, KynthosLook.tvIcon(this)); // the icon chosen in Settings
        FrameLayout v = new FrameLayout(this);
        View card = home.appCard("Kynthos", (Drawable) null, icon).view;
        if (card.getBackground() instanceof GradientDrawable) ((GradientDrawable) card.getBackground().mutate()).setColor(TvUi.SHEET);
        v.addView(card, HomeViews.match());
        v.setTag("app:" + LauncherStore.KYNTHOS_TILE);
        focusable(v, home.appRing(), 1f);
        if (LauncherStore.KYNTHOS_TILE.equals(moving)) {
            GradientDrawable ring = new GradientDrawable();
            ring.setStroke(ui.cq(0.35f), TvUi.DAY);
            ring.setCornerRadius(ui.cq(TvUi.CORNER));
            v.setForeground(ring);
            v.setScaleX(1.08f);
            v.setScaleY(1.08f);
        }
        v.setOnClickListener(x -> {
            if (moving == null) openKynthosChooser(row);
        });
        v.setOnLongClickListener(x -> {
            openKynthosChooser(row);
            return true;
        });
        v.setOnKeyListener((x, code, e) -> holdOk.handle(x, code, e, () -> { if (moving == null) openKynthosChooser(row); }));
        return v;
    }

    /** Hold OK on the Kynthos tile: move or remove it. */
    private void openKynthosChooser(LauncherStore.Row row) {
        LinearLayout p = panel("Kynthos");
        item(p, "⇄  Move", "◀︎ ▶︎ then OK", () -> { closePanel(); moving = LauncherStore.KYNTHOS_TILE; render(); });
        item(p, "✕  Remove from " + favoritesLabel(), null, () -> { store.removeKynthos(); scheduleBackup(); closePanel(); render(); });
        if (row != null) item(p, "▤  Edit this row…", rowLabel(row), () -> openRowMenu(row));
    }


    // ---------------------------------------------------------------- Side panels

    private LinearLayout panel(String title) {
        return panel(title, 32f);
    }

    /** A row just made from "New row…": kept only if the picker left it with apps. */
    private LauncherStore.Row pendingNewRow;

    private void settleNewRow() {
        LauncherStore.Row r = pendingNewRow;
        pendingNewRow = null;
        if (r == null || store.countIn(r.id) > 0) return;
        store.deleteRow(r);
        scheduleBackup();
        render();
    }

    /** What was selected when the open panel came up; closing it selects that again. */
    private View panelReturn;

    private void rememberSelection() {
        if (panelHost.getVisibility() != View.VISIBLE) panelReturn = getCurrentFocus();
    }

    /** Android would pick the first tile on screen instead. The tile is looked up by name if the home was redrawn. */
    private void restoreSelection() {
        View back = panelReturn;
        panelReturn = null;
        if (back == null) return;
        if (back.isAttachedToWindow() && back.requestFocus()) return;
        View again = back.getTag() instanceof String ? root.findViewWithTag(back.getTag()) : null;
        if (again != null && again.requestFocus()) return;
        if (gamesHomeShowing()) gamesHome.focusShelf(); // redrawn under the panel
    }

    private LinearLayout panel(String title, float widthCq) {
        rememberSelection();
        settleNewRow();
        stopPcOffPage();
        panelHost.removeAllViews();
        panelHost.setBackgroundColor(TvUi.page(140));
        LinearLayout p = ui.panel();
        p.setPadding(ui.cq(1.8f), ui.cq(1.8f), ui.cq(1.8f), ui.cq(1.8f));
        p.addView(ui.text(title, 1.6f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1));
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(p);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ui.cq(widthCq), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        lp.rightMargin = ui.cq(3);
        panelHost.addView(sv, lp);
        panelHost.setVisibility(View.VISIBLE);
        return p;
    }

    private LinearLayout item(LinearLayout panel, String label, String value, Runnable action) {
        LinearLayout row = ui.menuItem(label, value);
        row.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.cq(0.55f);
        panel.addView(row, lp);
        if (panel.getChildCount() == 2) row.requestFocus();
        return row;
    }

    private void closePanel() {
        KynthosLayers.of(root).release(panelHost);
        settleNewRow();
        stopPcOffPage();
        panelHost.removeAllViews();
        panelHost.setVisibility(View.GONE);
        restoreSelection();
        if (editingRow != null) {
            editingRow = null;
            render();
        }
    }

    /** Everything about one app (mock-up screen 4). */
    private void openAppPanel(String pkg) {
        LinearLayout p = panel(store.label(pkg));
        item(p, "▶︎  Open", null, () -> {
            closePanel();
            // The card lives on whichever home is showing (the Family home's rows are its own stage, not content).
            View card = root.findViewWithTag("app:" + pkg);
            if (card != null) card.performClick();
        });
        if (!LauncherStore.FAVORITES_ID.equals(store.rowOf(pkg))) {
            item(p, "★  Add to " + favoritesLabel(), null, () -> { closePanel(); store.moveToRow(pkg, LauncherStore.FAVORITES_ID); scheduleBackup(); render(); });
        }
        item(p, "⇄  Move", "◀︎ ▶︎ then OK", () -> { closePanel(); moving = pkg; render(); });
        item(p, "＋  Move to row…", rowTitle(store.rowOf(pkg)), () -> chooseRow(pkg));
        LauncherStore.Row here = rowById(store.rowOf(pkg));
        if (here != null) item(p, "▤  Edit this row…", rowLabel(here), () -> openRowMenu(here));
        item(p, "✎  Rename", null, () -> rename(pkg));
        item(p, "◌  Hide", null, () -> { closePanel(); store.hide(pkg); scheduleBackup(); render(); });
        item(p, "ⓘ  App info", null, () -> {
            closePanel();
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
        });
        item(p, "✕  Uninstall", null, () -> {
            closePanel();
            startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)));
        });
    }

    /** A row's name as the home shows it: the Games home calls the Favorites row "Apps" and the Family home "Your apps". */
    private String rowLabel(LauncherStore.Row r) {
        return LauncherStore.FAVORITES_ID.equals(r.id) ? favoritesLabel() : r.title;
    }

    private String favoritesLabel() {
        return gamesHomeShowing() ? GamesHome.APPS_LABEL : FamilyRows.APPS_LABEL;
    }

    private LauncherStore.Row rowById(String id) {
        if (id == null) return null;
        for (LauncherStore.Row r : store.rows) if (r.id.equals(id)) return r;
        return null;
    }

    private String rowTitle(String id) {
        for (LauncherStore.Row r : store.rows) if (r.id.equals(id)) return rowLabel(r);
        return "";
    }

    private void chooseRow(String pkg) {
        LinearLayout p = panel("Move to row");
        for (LauncherStore.Row r : store.rows) {
            if (!"apps".equals(r.kind)) continue;
            item(p, rowLabel(r), r.id.equals(store.rowOf(pkg)) ? "here" : null, () -> {
                closePanel();
                store.moveToRow(pkg, r.id);
                scheduleBackup();
                render();
            });
        }
        item(p, "＋  New row…", null, () -> askNewRow(name -> {
            LauncherStore.Row r = store.addAppRow(name);
            store.moveToRow(pkg, r.id);
            closePanel();
            scheduleBackup();
            render();
        }));
    }

    private void rename(String pkg) {
        TvDialog.ask(this, "App", "Rename " + store.label(pkg), "The new name shows on its card. Leave it empty for the app's own name.",
                store.label(pkg), "Rename", true, name -> {
            store.rename(pkg, name);
            closePanel();
            scheduleBackup();
            render();
        });
    }

    /** round-6-tv.html screen B: the glass card that names a new row. */
    private void askNewRow(TvDialog.OnText done) {
        TvDialog.ask(this, "Layout", "Name the new row", "Apps you move here show as their own row on the home screen.",
                "", "Create row", done);
    }

    // ---------------------------------------------------------------- Editing a row in place (round 4 screens C, D)

    /** The row whose menu is open: outlined on the home screen, so every change shows live. */
    private String editingRow;


    private GradientDrawable roundRect(int fill, float radiusCq) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(radiusCq));
        d.setColor(fill);
        return d;
    }

    private void openRowMenu(LauncherStore.Row row) {
        openRowMenu(row, 0);
    }

    /**
     * Everything about one row (hold OK on any of its cards, then Edit this row): rename, pick its
     * apps, its cards and their size, its name, move, hide, delete. Left and
     * Right change the value on the focused line.
     */
    private void openRowMenu(LauncherStore.Row row, int focus) {
        if (!row.id.equals(editingRow)) {
            editingRow = row.id;
            render();
        }
        LinearLayout p = panel(rowLabel(row), 34f);
        // The row shows the change live on the left, so the shade stays light.
        panelHost.setBackgroundColor(TvUi.page(60));
        TextView eyebrow = ui.text("Row", 1.05f, TvUi.ACCENT, KynthosUi.Weight.MEDIUM, 1);
        p.addView(eyebrow, 0);
        boolean apps = "apps".equals(row.kind);
        String about = apps ? store.countIn(row.id) + (store.countIn(row.id) == 1 ? " app" : " apps") : "built in";
        if (row.userMade()) about += " · made by you";
        p.addView(ui.text(about, 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1), 2);

        List<View> lines = new ArrayList<>();
        if (row.userMade()) {
            lines.add(item(p, "✎  Rename", null, () -> TvDialog.ask(this, "Row", "Rename the row",
                    "The name shows above the row on the home screen.", row.title, "Rename", name -> {
                store.renameRow(row, name);
                scheduleBackup();
                render();
                openRowMenu(row, 0);
            })));
        }
        if (LauncherStore.FAVORITES_ID.equals(row.id) && store.kynthosRemoved) {
            lines.add(item(p, "＋  Add Kynthos back", null, () -> { store.addKynthosBack(); scheduleBackup(); closePanel(); render(); }));
        }
        if (apps) {
            lines.add(item(p, "☰  Pick apps…", store.countIn(row.id) + " of " + store.apps.size(), () -> openAppPicker(row)));
            lines.add(stepLine(p, row, lines.size(), "▭  Cards",
                    segment(LauncherStore.Row.CARD_NAMES, KynthosLook.indexOf(LauncherStore.Row.CARDS, row.cards)),
                    d -> row.cards = KynthosLook.step(LauncherStore.Row.CARDS, row.cards, d)));
        }
        lines.add(stepLine(p, row, lines.size(), "⤢  Card size",
                segment(LauncherStore.Row.SIZES, KynthosLook.indexOf(LauncherStore.Row.SIZES, row.size)),
                d -> row.size = KynthosLook.step(LauncherStore.Row.SIZES, row.size, d)));
        int nameAt = lines.size();
        View name = stepLine(p, row, nameAt, "Aa  Show the row's name", toggle(row.showTitle), d -> row.showTitle = !row.showTitle);
        name.setOnClickListener(v -> {
            row.showTitle = !row.showTitle;
            rowChanged(row, nameAt);
        });
        lines.add(name);
        // Show, hide and order live in Settings, Apps and rows only (round 65); this menu keeps the quick actions.
        if (row.userMade()) {
            LinearLayout del = item(p, "✕  Delete row", null, () -> TvDialog.confirm(this, "Delete the row",
                    "Delete “" + row.title + "”?", "Its apps go back to Other apps. The apps themselves stay on the TV.",
                    "Keep row", "Delete row", () -> {
                        store.deleteRow(row);
                        scheduleBackup();
                        closePanel();
                        render();
                    }));
            ((TextView) del.getChildAt(0)).setTextColor(TvUi.DANGER);
            lines.add(del);
        }
        TextView keys = ui.text("OK choose · ◀︎ ▶︎ change · Back done", 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        keys.setPadding(0, ui.cq(1f), 0, 0);
        p.addView(keys);
        lines.get(Math.max(0, Math.min(lines.size() - 1, focus))).requestFocus();
    }

    /** A row-menu line whose value Left/Right step; the home screen redraws behind it. */
    private View stepLine(LinearLayout p, LauncherStore.Row row, int index, String label, View control, Step step) {
        LinearLayout line = item(p, label, null, () -> { });
        line.removeViewAt(1);
        line.addView(control);
        line.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            step.by(code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
            rowChanged(row, index);
            return true;
        });
        return line;
    }

    private void rowChanged(LauncherStore.Row row, int focus) {
        store.save();
        scheduleBackup();
        render();
        openRowMenu(row, focus);
    }

    /** .toggle: a pill with a knob, green when on. */
    private View toggle(boolean on) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(roundRect(on ? TvUi.OK_FILL : Color.argb(40, 255, 255, 255), 0.88f));
        View knob = new View(this);
        GradientDrawable k = new GradientDrawable();
        k.setShape(GradientDrawable.OVAL);
        k.setColor(on ? TvUi.OK : TvUi.MUTED);
        knob.setBackground(k);
        int size = ui.cq(1.28f), pad = ui.cq(0.24f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, (on ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL);
        lp.setMargins(pad, pad, pad, pad);
        f.addView(knob, lp);
        f.setLayoutParams(new LinearLayout.LayoutParams(ui.cq(3.04f), size + 2 * pad));
        return f;
    }

    /**
     * Every launchable app in two columns, ticked when it is in this row
     * (round 4 screen D). OK ticks or unticks; ticking moves the app here from
     * its old row, which shows under its name.
     */
    private void openAppPicker(LauncherStore.Row row) {
        LinearLayout p = panel("Apps in “" + rowLabel(row) + "”", 52f);
        TextView picked = ui.text("", 1.05f, TvUi.ACCENT, KynthosUi.Weight.MEDIUM, 1);
        p.addView(picked);
        Runnable count = () -> picked.setText(store.countIn(row.id) + " picked · OK ticks · Back done");
        count.run();
        // This row's apps first, in their order; then the rest by name.
        List<String> order = new ArrayList<>(store.placed.containsKey(row.id) ? store.placed.get(row.id) : new ArrayList<>());
        List<String> rest = new ArrayList<>();
        order.remove(LauncherStore.KYNTHOS_TILE);
        order.removeIf(LauncherStore::isGameTile);
        for (String pkg : store.apps.keySet()) if (!order.contains(pkg)) rest.add(pkg);
        java.util.Collections.sort(rest, (a, b) -> store.label(a).compareToIgnoreCase(store.label(b)));
        order.addAll(rest);
        View first = null;
        for (int i = 0; i < order.size(); i += 2) {
            LinearLayout pair = new LinearLayout(this);
            for (int j = i; j < Math.min(i + 2, order.size()); j++) {
                View cell = pickCell(order.get(j), row, count);
                if (first == null) first = cell;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (j > i) lp.setMarginStart(ui.cq(0.45f));
                pair.addView(cell, lp);
            }
            if (order.size() % 2 == 1 && i == order.size() - 1) pair.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.topMargin = ui.cq(0.45f);
            p.addView(pair, rp);
        }
        if (first != null) first.requestFocus();
    }

    private View pickCell(String pkg, LauncherStore.Row row, Runnable count) {
        LinearLayout cell = new LinearLayout(this);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.setPadding(ui.cq(0.8f), ui.cq(0.6f), ui.cq(0.8f), ui.cq(0.6f));
        cell.setFocusable(true);
        cell.setClickable(true);
        TextView check = ui.text("", 0.9f, TvUi.ACCENT, KynthosUi.Weight.BOLD, 1);
        check.setGravity(Gravity.CENTER);
        cell.addView(check, new LinearLayout.LayoutParams(ui.cq(1.4f), ui.cq(1.4f)));
        ImageView mini = new ImageView(this);
        Drawable banner = store.banner(pkg);
        mini.setImageDrawable(banner != null ? banner : store.icon(pkg));
        mini.setScaleType(banner != null ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        mini.setBackground(roundRect(Color.argb(30, 255, 255, 255), 0.4f));
        mini.setClipToOutline(true);
        int pad = banner != null ? 0 : ui.cq(0.4f);
        mini.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ui.cq(5.4f), ui.cq(3f));
        mp.setMarginStart(ui.cq(0.8f));
        cell.addView(mini, mp);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView name = ui.text(store.label(pkg), 1.05f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        TextView where = ui.text("", 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        words.addView(name);
        words.addView(where);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.setMarginStart(ui.cq(0.8f));
        cell.addView(words, wp);

        Runnable paint = () -> {
            boolean has = cell.hasFocus() || cell.isFocused();
            boolean in = row.id.equals(store.rowOf(pkg));
            String at = store.rowOf(pkg);
            where.setText(in ? "" : at == null ? "hidden" : "in " + rowTitle(at));
            where.setVisibility(in ? View.GONE : View.VISIBLE);
            check.setText(in ? "✓" : "");
            GradientDrawable box = roundRect(in ? TvUi.CHOSEN : Color.TRANSPARENT, 0.35f);
            if (!in) box.setStroke(ui.cq(0.15f), has ? 0xFF5D5363 : TvUi.MUTED);
            check.setBackground(box);
            cell.setBackground(roundRect(has ? TvUi.TEXT : Color.argb(13, 255, 255, 255), 0.7f));
            name.setTextColor(has ? TvUi.DARK_TEXT : TvUi.TEXT);
        };
        paint.run();
        cell.setOnFocusChangeListener((v, has) -> paint.run());
        cell.setOnClickListener(v -> {
            store.toggleInRow(pkg, row.id);
            paint.run();
            count.run();
            scheduleBackup();
            render();
        });
        return cell;
    }

    /**
     * The gear and the quick panel's Kynthos settings tile: the one flat Settings screen (round 65). Sections on the
     * left, every row on the right, values changed in place; see TvSettingsScreen and TvSettings.
     */
    private void openSettingsPanel() {
        openSettingsPanel(0, null);
    }

    /** Opens Settings on section {@code section}, with the focus on the row {@code rowKey} (or the section list). */
    private void openSettingsPanel(int section, String rowKey) {
        rememberSelection();
        settleNewRow();
        stopPcOffPage();
        if (settingsScreen == null) {
            settingsScreen = new TvSettingsScreen(this, ui, panelHost, settingsActions);
            TvSettings.addListener(onTvSettingsChanged);
        }
        settingsScreen.show(section, rowKey);
        fetchPcHiddenGames();
    }

    private TvSettingsScreen settingsScreen;

    /** A setting changed (on the TV or from the phone): the screens that show it are brought up to date. */
    private final Runnable onTvSettingsChanged = () -> runOnUiThread(this::applyTvSettings);

    private String lookSignature() {
        return TvUi.ACCENT + "|" + TvUi.ACCENT_DEEP + "|" + TvUi.PAGE + "|" + TvUi.CORNER + "|" + TvUi.FOCUS;
    }

    private void applyTvSettings() {
        if (isDestroyed() || look == null) return;
        String before = lookSignature();
        look.copyFrom(KynthosLook.load(this));
        store = LauncherStore.load(this, false); // a job from the phone may have changed the rows or the hidden apps
        TvUi.applyLook(look);
        KynthosClock.follow(this);
        if (!before.equals(lookSignature())) {
            // A new theme, corners or focus ring changes every card: rebuild the screen and reopen Settings.
            // The row stays the one just changed: on another row the next Left or Right would change the wrong setting.
            if (settingsScreen != null && settingsScreen.isOpen()) {
                getIntent().putExtra("settings_section", settingsScreen.section());
                getIntent().putExtra("settings_row", settingsScreen.rowKey());
            }
            recreate();
            return;
        }
        String want = HomeChoice.initial(HomeChoice.load(this));
        if (!want.equals(homeChoice)) {
            homeChoice = HomeChoice.other(want);
            toggleHome();
        }
        comfort.refresh();
        if (familyHome != null) {
            familyHome.refreshComfort();
            familyHome.applyHints();
            familyHome.updateClock();
        }
        if (gamesHome != null) gamesHome.refreshComfort();
        updateClock();
        sizeClock();
        applyClockFont();
        applyLookToWallpaper();
        applySavedHome();
        render();
        if (settingsScreen != null) settingsScreen.refresh();
    }

    private final TvSettingsScreen.Actions settingsActions = new TvSettingsScreen.Actions() {
        @Override
        public String value(TvSettings.Row row) {
            switch (row.key) {
                case "rows": {
                    int shown = 0, all = 0;
                    for (LauncherStore.Row r : store.rows) {
                        if (!"apps".equals(r.kind)) continue;
                        all++;
                        if (r.visible) shown++;
                    }
                    return shown + " of " + all + " shown";
                }
                case "hidden": return hiddenThings().isEmpty() ? "none" : hiddenThings().size() + " hidden";
                case "pergame": return GameQuality.all(KynthosLauncherActivity.this).isEmpty() ? "none" : GameQuality.all(KynthosLauncherActivity.this).size() + " games";
                case "city": {
                    StatusBar.Place p = StatusBar.saved(KynthosLauncherActivity.this);
                    return p == null ? "not set" : p.name;
                }
                case "paired": return TvSettings.pairedAs(KynthosLauncherActivity.this);
                case "update": return KynthosUpdate.installedVersionName(KynthosLauncherActivity.this);
                case "about": return "Kynthos TV " + KynthosUpdate.installedVersionName(KynthosLauncherActivity.this)
                        + " · " + android.os.Build.MODEL;
                default: return row.act == null ? "" : row.act;
            }
        }

        @Override
        public void run(TvSettings.Row row) {
            runSettingsRow(row);
        }

        @Override
        public List<TvSettingsScreen.Line> lines(String key) {
            List<TvSettingsScreen.Line> out = new ArrayList<>();
            switch (key) {
                case "rows":
                    for (LauncherStore.Row r : store.rows) {
                        if ("apps".equals(r.kind)) out.add(new TvSettingsScreen.Line(rowLabel(r), r.visible ? "Shown" : "Hidden", true, r.visible, false));
                    }
                    break;
                case "hidden":
                    for (HiddenThing h : hiddenThings()) out.add(new TvSettingsScreen.Line(h.name, "Show", true, true, false));
                    break;
                case "pergame":
                    for (java.util.Map.Entry<String, Integer> g : GameQuality.all(KynthosLauncherActivity.this).entrySet()) {
                        out.add(new TvSettingsScreen.Line(GameNames.name(KynthosLauncherActivity.this, g.getKey()),
                                GameQuality.choiceText(g.getValue()), false, false, true));
                    }
                    break;
                default:
                    break;
            }
            return out;
        }

        @Override
        public void lineOk(String key, int index) {
            switch (key) {
                case "rows": {
                    LauncherStore.Row r = appRowAt(index);
                    if (r == null) return;
                    r.visible = !r.visible;
                    store.save();
                    scheduleBackup();
                    render();
                    WallSync.push(KynthosLauncherActivity.this);
                    break;
                }
                case "hidden": {
                    List<HiddenThing> all = hiddenThings();
                    if (index < 0 || index >= all.size()) return;
                    showHidden(all.get(index));
                    WallSync.push(KynthosLauncherActivity.this);
                    break;
                }
                case "pergame": {
                    List<String> keys = new ArrayList<>(GameQuality.all(KynthosLauncherActivity.this).keySet());
                    if (index >= 0 && index < keys.size()) GameQuality.set(KynthosLauncherActivity.this, keys.get(index), 0); // use the default
                    WallSync.push(KynthosLauncherActivity.this);
                    break;
                }
                default:
                    break;
            }
        }

        @Override
        public void lineMove(String key, int index, int dir) {
            if ("rows".equals(key)) {
                LauncherStore.Row r = appRowAt(index);
                LauncherStore.Row other = appRowAt(index + dir);
                if (r == null || other == null) return;
                store.moveRow(r, store.rows.indexOf(other) - store.rows.indexOf(r));
                scheduleBackup();
                render();
                WallSync.push(KynthosLauncherActivity.this);
            } else if ("pergame".equals(key)) {
                List<java.util.Map.Entry<String, Integer>> all = new ArrayList<>(GameQuality.all(KynthosLauncherActivity.this).entrySet());
                if (index < 0 || index >= all.size()) return;
                GameQuality.set(KynthosLauncherActivity.this, all.get(index).getKey(), GameQuality.step(all.get(index).getValue(), dir));
                WallSync.push(KynthosLauncherActivity.this);
            }
        }
    };

    /** An app or a game hidden on this TV (or on the PC), as the Settings list shows it. */
    private static final class HiddenThing {
        final String ref;
        final String name;
        /** Null for an app. */
        final HiddenGames.Row game;

        HiddenThing(String ref, String name, HiddenGames.Row game) {
            this.ref = ref;
            this.name = name;
            this.game = game;
        }
    }

    /** The hidden apps, then the hidden games (hidden here or on the PC), each by name. */
    private List<HiddenThing> hiddenThings() {
        List<HiddenThing> out = new ArrayList<>();
        for (String pkg : new java.util.TreeSet<>(store.hidden)) {
            if (store.apps.containsKey(pkg)) out.add(new HiddenThing(pkg, store.label(pkg), null));
        }
        for (HiddenGames.Row g : HiddenGames.merge(HiddenGames.all(this), pcHiddenGames)) {
            out.add(new HiddenThing(g.key, g.title + " (game)", g));
        }
        return out;
    }

    private void showHidden(HiddenThing h) {
        if (h.game != null) {
            showGameAgain(h.game);
            return;
        }
        store.showAgain(h.ref);
        scheduleBackup();
        render();
    }

    /** The {@code index}th row of the home that holds apps (the only ones Settings lists). */
    private LauncherStore.Row appRowAt(int index) {
        int n = 0;
        for (LauncherStore.Row r : store.rows) {
            if (!"apps".equals(r.kind)) continue;
            if (n++ == index) return r;
        }
        return null;
    }

    private void runSettingsRow(TvSettings.Row row) {
        switch (row.key) {
            case "on":
                // Android has not accepted Kynthos as the saver: say the one step (the switch itself stays as it is).
                openSaverStepPanel();
                break;
            case "backup":
                closePanel();
                backupToPc();
                break;
            case "restore":
                closePanel();
                restoreFromPc();
                break;
            case "paired":
                break; // information only: it no longer opens the Classic PC list
            case "city":
                closePanel();
                CityPrompt.show(this, () -> {
                    if (status != null) status.refresh();
                    TvSettings.notifyChanged();
                });
                break;
            case "android":
                closePanel();
                startActivity(new Intent(Settings.ACTION_SETTINGS));
                break;
            case "support":
                SupportActivity.open(this); // Settings stays open underneath, for the way back
                break;
            case "update":
                closePanel();
                updateNow();
                break;
            default:
                break;
        }
    }

    /** Downloads and installs the Kynthos build waiting on the PC, or says there is none. */
    private void updateNow() {
        KynthosUpdate.latest(this, api, l -> {
            if (KynthosUpdate.isNewer(this, l)) KynthosUpdate.updateNow(this, api, l);
            else KynthosTasks.toast(this, "Kynthos is up to date");
        });
    }

    /** The TV refused to make Kynthos its saver itself: say the one-time step in plain words (round 58). */
    private void openSaverStepPanel() {
        LinearLayout p = panel("Screensaver");
        item(p, "One step on this TV", "Open Screensaver, pick Kynthos, then come back", () -> {
            closePanel();
            try {
                startActivity(new Intent(Settings.ACTION_DREAM_SETTINGS));
            } catch (RuntimeException e) {
                KynthosTasks.toast(this, "This TV has no Screensaver page. Look in Android settings, Device preferences.");
            }
        });
        item(p, "Back", null, () -> openSettingsPanel(0, "on"));
    }

    // ---------------------------------------------------------------- Quick menu and hints

    private void refreshHints() {
        hintsBox.removeAllViews();
        hintsBox.addView(KeyLegend.row(this, ui, KeyLegend.entries(legendMode, padKind)));
    }

    /** The legend follows focus: an app tile, the Now Playing card (tag "np"), or any other tile. */
    private void legendForFocus(View focused) {
        Object tag = focused == null ? null : focused.getTag();
        String t = tag instanceof String ? (String) tag : "";
        KeyLegend.Mode mode = t.startsWith(KeyLegend.NOW_PLAYING_TAG) ? KeyLegend.Mode.NOW_PLAYING
                : t.startsWith("app:") ? KeyLegend.Mode.APP
                : gamesHomeShowing() ? KeyLegend.Mode.GAMES : KeyLegend.Mode.TILE;
        if (mode == legendMode) return;
        legendMode = mode;
        refreshHints();
    }

    /** Hold Back, a pad's Start and the bar's first button: the one quick panel (round 54). */
    private void openQuickMenu() {
        closePanel();
        if (HomeKeyService.openQuickPanel()) return;
        // The Home button helper is off but a Kynthos screen is in front: open the panel here instead of a toast.
        if (localQuickPanel == null) localQuickPanel = new QuickPanel(this);
        localQuickPanel.show();
    }

    /** Round 66: holding the Input button switches to HDMI 1. */
    private final InputHold inputHold = new InputHold("launcher", () -> TvInput.toggle(this));

    /** The quick panel shown by this screen itself when the Home button helper is not running. */
    private QuickPanel localQuickPanel;


    // ---------------------------------------------------------------- Look (mock-up screen 5)

    /** The backdrop is the hero art shrunk to this fraction of the screen's width and stretched by the GPU: a soft blur for free. */
    private static final int BACKDROP_DIVISOR = 8;

    private void loadGameWallpaper(KynthosApi.LibraryEntry g) {
        int w = ui.screenW / BACKDROP_DIVISOR;
        String url = KynthosApi.artPath(g.game_key, "hero", w);
        // Only the current and the one before stay decoded (design system section 7).
        for (String old : MemoryTrim.evictions(heroHeld, url, TvTokens.HERO_KEEP)) KynthosImages.drop(old, w);
        heroHeld = MemoryTrim.after(heroHeld, url, TvTokens.HERO_KEEP);
        KynthosImages.load(this, api, url, wallpaper, w);
    }

    private java.io.File pictureFile() {
        return new java.io.File(getFilesDir(), "launcher-wallpaper.jpg");
    }

    /** Puts up the wallpaper the Look asks for; the selected game's art follows the carousel. */
    private void startWallpaper() {
        handler.removeCallbacks(slideshow);
        switch (look.wallpaper) {
            case "picture":
                java.io.File f = pictureFile();
                if (!f.exists()) return;
                int w = ui.screenW;
                KynthosTasks.run(this, () -> {
                    android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                    o.inSampleSize = 1;
                    while (o.outWidth / (o.inSampleSize * 2) >= w) o.inSampleSize *= 2;
                    o.inJustDecodeBounds = false;
                    return android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                }, bmp -> { if (bmp != null) wallpaper.setImageBitmap(bmp); });
                break;
            case "slideshow":
                if (!games.isEmpty()) {
                    loadGameWallpaper(games.get(slide % games.size()));
                    handler.postDelayed(slideshow, SLIDE_MS);
                }
                break;
            default:
                if (heroGame != null) loadGameWallpaper(heroGame);
                break;
        }
    }

    /** Blur and brightness on the picture; the dim gradient behind the rows. */
    private void applyLookToWallpaper() {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            float r = look.blur / 100f * ui.cq(2f);
            wallpaper.setRenderEffect(r < 1 ? null
                    : android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP));
        }
        // 70 is the picture as it is; below darkens, above brightens.
        float s = 0.25f + 0.75f * look.brightness / 70f;
        android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
        m.setScale(s, s, s, 1f);
        wallpaper.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
        // The mock-up's shade; "Dim behind rows" scales it, 55 being the mock-up itself.
        dim.setBackground(home.shade(look.dim / 55f));
    }

    private LinearLayout clockColumn;

    /** The clock at the size Look asks for (Normal is the mock-up's, made a bit bigger already). */
    private void sizeClock() {
        float cq = CLOCK_CQ * look.clockScale();
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.cq(cq));
        date.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.cq(cq * 0.36f));
        // A fixed column, wide enough for "12:59 AM", so the time never wraps, clips or reflows.
        int timeW = ui.cq(cq * 5.6f);
        clock.getLayoutParams().width = timeW;
        LinearLayout.LayoutParams dp = (LinearLayout.LayoutParams) date.getLayoutParams();
        dp.width = timeW;
        dp.topMargin = ui.cq(cq * 0.2f * 0.36f);
        clockColumn.requestLayout();
    }

    /** The clock follows the TV's font choice (the clock element: its own override, else the pair). */
    private void applyClockFont() {
        clock.setTypeface(Fonts.roleFace(this, "clock", KynthosUi.Weight.SEMIBOLD));
    }

    private interface Step {
        void by(int delta);
    }

    /** .seg2: the options in a row, the current one filled with the accent. */
    private View segment(String[] names, int on) {
        LinearLayout seg = new LinearLayout(this);
        seg.setPadding(ui.cq(0.25f), ui.cq(0.25f), ui.cq(0.25f), ui.cq(0.25f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(ui.cq(0.6f));
        bg.setColor(Color.argb(15, 255, 255, 255));
        seg.setBackground(bg);
        for (int i = 0; i < names.length; i++) {
            TextView t = ui.text(names[i], 1.05f, i == on ? TvUi.ACCENT : TvUi.MUTED, i == on ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR, 1);
            t.setPadding(ui.cq(0.7f), ui.cq(0.35f), ui.cq(0.7f), ui.cq(0.35f));
            if (i == on) {
                GradientDrawable pill = new GradientDrawable();
                pill.setCornerRadius(ui.cq(0.45f));
                pill.setColor(TvUi.CHOSEN);
                t.setBackground(pill);
            }
            seg.addView(t);
        }
        return seg;
    }

    /** Games hidden on the PC, as last answered; empty when the PC has none or is older than the route. */
    private java.util.Map<String, String> pcHiddenGames = new java.util.LinkedHashMap<>();

    /** Asks the PC which games are hidden there; redraws Settings when that differs from what it shows. */
    private void fetchPcHiddenGames() {
        KynthosTasks.<java.util.Map<String, String>>run(this, () -> {
            try {
                return HiddenGames.fromPc(api.hiddenGames());
            } catch (Exception e) {
                // An older PC (404) has no PC section; an unreachable one keeps what was last shown. No message either way.
                return HiddenGames.isUnsupported(e) ? new java.util.LinkedHashMap<String, String>() : null;
            }
        }, found -> {
            if (found == null || found.equals(pcHiddenGames)) return;
            pcHiddenGames = found;
            TvOps.setPcHidden(found); // phones list the same hidden games as this screen does
            WallSync.push(this);
            if (settingsScreen != null) settingsScreen.refresh();
        });
    }

    /** "show" on a game line: clears the TV's own hiding and the PC's, then refreshes the Home list. */
    private void showGameAgain(HiddenGames.Row g) {
        if (!g.onPc) {
            if (g.onTv) HiddenGames.unhide(this, g.key);
            applySavedHome();
            render();
            if (settingsScreen != null) settingsScreen.refresh();
            return;
        }
        // Hidden on the PC too: the TV's own hiding goes only after the PC agrees, so a failure keeps the row.
        KynthosTasks.<Boolean>run(this, () -> api.unhideGame(g.key), done -> {
            if (!done) {
                KynthosTasks.toast(this, g.title + " could not be shown again on the PC");
                return;
            }
            if (g.onTv) HiddenGames.unhide(this, g.key);
            pcHiddenGames.remove(g.key);
            loadFromPc(); // the PC's library now lists it: the Home list follows
            applySavedHome();
            render();
            if (settingsScreen != null) settingsScreen.refresh();
        }, () -> { }); // the call failed (KynthosTasks said why): the row stays
    }

    // ---------------------------------------------------------------- Backup on the PC

    private void scheduleBackup() {
        handler.removeCallbacks(backup);
        handler.postDelayed(backup, 3000);
    }

    private void backupToPc() {
        String json = LauncherBackup.build(this, store).toString();
        KynthosTasks.run(this, () -> {
            api.saveLauncherLayout(json);
            return true;
        }, ok -> { });
    }

    private void restoreFromPc() {
        KynthosTasks.run(this, () -> {
            com.google.gson.JsonObject o = api.launcherLayout();
            return o == null ? null : o.toString();
        }, json -> {
            if (json == null) {
                KynthosTasks.toast(this, "No layout saved on the PC yet");
                return;
            }
            try {
                JSONObject backup = new JSONObject(json);
                store.restore(backup);
                JSONObject hiddenGames = backup.optJSONObject("hiddenGames");
                if (hiddenGames != null) {
                    for (java.util.Iterator<String> it = hiddenGames.keys(); it.hasNext(); ) {
                        String key = it.next();
                        HiddenGames.hide(this, key, hiddenGames.optString(key, key));
                    }
                    applySavedHome();
                }
                render();
                KynthosTasks.toast(this, "Layout restored from the PC");
            } catch (Exception e) {
                KynthosTasks.toast(this, "That backup could not be read");
            }
        });
    }
}
