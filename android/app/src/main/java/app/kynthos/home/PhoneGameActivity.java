package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * One of your games, as a page (round 57 SCREENS.game): the hero under the status bar with the game's logo and what
 * you played, Play here and Play on TV, the streaming switches, the pictures (a tap opens the art picker sheet), and
 * Advanced (its own page). Built from {@link KynthosBlocks}; every action keeps its old logic.
 */
public class PhoneGameActivity extends Activity {
    private static final String EXTRA_KEY = "game_key";
    private static final long[] BOOSTS = {100, 130, 150};
    /** .hero is 92cqw high and runs under the status bar. */
    private static final float HERO_CQW = 92f;
    private static final int HERO_WIDTH_PX = 1280;
    private static final int LOGO_WIDTH_PX = 700;

    private KynthosApi api;
    private KynthosApi.LibraryEntry game;
    private KynthosApi.GameOptions options;
    private KynthosApi.PlayedGame played;
    private PlaytimeModels.GameInfo playtimeGame;
    private TextView monthPlaytimeView;
    private long sizeBytes;
    private String hostUuid = "";
    private ScrollView scroll;
    private LinearLayout content;
    private View streamingGroup;
    /** True while the PC does not answer but can be woken from here: the page offers Wake and play. */
    private boolean asleep;
    private PhoneWake phoneWake;
    private boolean entered;
    private okhttp3.Call events;
    private boolean missingBusy;
    private String reinstallNote;

    static void open(Context c, String gameKey) {
        c.startActivity(intent(c, gameKey));
    }

    static Intent intent(Context c, String gameKey) {
        return new Intent(c, PhoneGameActivity.class).putExtra(EXTRA_KEY, gameKey);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        createdAt = android.os.SystemClock.uptimeMillis();
        PhoneTheme.ensure(this);
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            finish();
            return;
        }
        api = new KynthosApi(config);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        if (android.os.Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        KynthosBlocks.page(root);
        FrameLayout frame = new FrameLayout(this);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, KynthosBlocks.cqw(this, 6));
        scroll.addView(content);
        // Parallax: the hero art moves at half the scroll speed and dims as it leaves, so the page feels deep.
        // The status bar scrim follows the scroll even when animations are off.
        final boolean parallax = !KynthosMotion.reduced(this);
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            updateTopScrim(y);
            if (heroArt == null || !parallax) return;
            heroArt.setTranslationY(y * 0.5f);
            int h = Math.max(1, heroArt.getHeight());
            heroArt.setAlpha(1f - Math.min(1f, y / (float) h) * 0.6f);
        });
        frame.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Behind the status bar: the page colour fading down, shown once the hero has scrolled away, so the clock
        // never sits on top of the page's text.
        topScrim = new View(this);
        topScrim.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{KynthosUi.PAGE, KynthosUi.PAGE, Color.argb(0, Color.red(KynthosUi.PAGE), Color.green(KynthosUi.PAGE), Color.blue(KynthosUi.PAGE))}));
        topScrim.setAlpha(0f);
        frame.addView(topScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, KynthosUi.dp(this, 64), Gravity.TOP));
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame, (v, insets) -> {
            int top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top;
            ViewGroup.LayoutParams lp = topScrim.getLayoutParams();
            lp.height = top + KynthosUi.dp(this, 28);
            topScrim.setLayoutParams(lp);
            return insets;
        });
        NavBar tabs = KynthosScreens.navBar(this, 0);
        if (NavBar.isRail(this)) {
            // Held sideways or on a tablet the tabs stand down the side, as on the main screen.
            tabs.allowRail();
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.addView(tabs, new LinearLayout.LayoutParams(KynthosUi.dp(this, NavBar.RAIL_DP), ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(frame, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        } else {
            root.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            root.addView(tabs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        setContentView(root);
        load();
    }

    private KeepSettingsCard keepSettings;
    /** Ready check: the line under Play (round 128). */
    private ReadyLine ready;

    /** Save keeper for this game; null until the PC answered, and for a PC that does not offer it. */
    private KynthosApi.SavesView saves;
    /** True once the PC said it offers no Save keeper here: the two older backup rows show instead. */
    private boolean oldSaves;

    /** Asks the PC for this game's saves. An older PC (404) or a play-only phone (403) keeps the older rows. */
    private void loadSaves() {
        String key = getIntent().getStringExtra(EXTRA_KEY);
        KynthosTasks.runQuiet(this, () -> api.optional().saves(key), this::showSaves, () -> {
            if (isFinishing() || isDestroyed() || saves != null || oldSaves) return;
            oldSaves = true;
            renderKeepingPlace();
        });
    }

    private void showSaves(KynthosApi.SavesView view) {
        if (isFinishing() || isDestroyed() || view == null) return;
        saves = view;
        oldSaves = false;
        renderKeepingPlace();
    }

    private void renderKeepingPlace() {
        int y = scroll != null ? scroll.getScrollY() : 0;
        render();
        if (scroll != null) scroll.post(() -> scroll.scrollTo(0, y)); // keep the place if the person scrolled
    }

    /** "Saves: copied today 21:14" under the tiles; opens the saves sheet. */
    private View savesRow() {
        LinearLayout row = KynthosUi.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, this));
        int pad = KynthosBlocks.cqw(this, 3.6f);
        row.setPadding(pad, pad, pad, pad);
        row.addView(new KynthosBlocks.IconView(this, KynthosBlocks.Icon.SAVE, KynthosBlocks.cqw(this, 4.4f), KynthosUi.TEXT));
        LinearLayout.LayoutParams lp = KynthosUi.grow();
        lp.setMarginStart(KynthosBlocks.cqw(this, 2.6f));
        row.addView(KynthosBlocks.text(this, SavesLogic.rowLabel(saves, SavesSheet.pcName(this), System.currentTimeMillis(),
                java.util.TimeZone.getDefault()), 3.5f, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM), lp);
        row.addView(KynthosBlocks.text(this, "\u203a", 4.6f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        KynthosViews.focusable(row);
        KynthosMotion.press(row);
        row.setOnClickListener(v -> SavesSheet.open(this, api, game.game_key, KynthosText.cleanTitle(game.title), saves, this::showSaves));
        return row;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (keepSettings != null) keepSettings.refresh(); // back from a stream: the PC may be asking now
        if (saves != null) loadSaves(); // and it may have copied the saves
        if (api != null && events == null) {
            events = api.openEvents((event, data) -> {
                if ("library::changed".equals(event)) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) load();
                    });
                }
            });
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ready != null) ready.stop();
        if (lookSender != null) lookSender.stop();
        if (events != null) {
            events.cancel();
            events = null;
        }
    }

    /**
     * Asks the PC for the game, its options and the host, all at once, and shows the page as soon as those are in. The
     * game's details come from the saved library when the phone has it (the list is only fetched when it does not).
     * Play time and size follow in {@link #loadExtras}, so a slow answer never holds the page back.
     */
    private void load() {
        String key = getIntent().getStringExtra(EXTRA_KEY);
        KynthosApi.LibraryEntry saved = savedGame(key);
        if (saved != null && game == null) {
            // The page shows at once from what the phone knows; the PC's answers fill it in.
            game = saved;
            loadingOptions = true;
            render();
        }
        KynthosTasks.run(this, () -> {
            Object[] r = new Object[4];
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
            try {
                java.util.concurrent.Future<KynthosApi.CurrentSession> running = pool.submit(() -> timed("session", () -> api.session()));
                java.util.concurrent.Future<KynthosApi.GameOptions> options = pool.submit(() -> timed("options", () -> api.gameOptions(key)));
                java.util.concurrent.Future<String> host = pool.submit(() -> timed("status", () -> api.status().host_uuid));
                java.util.concurrent.Future<java.util.List<KynthosApi.LibraryEntry>> library =
                        pool.submit(() -> timed("library", () -> api.library()));
                try {
                    r[1] = unwrap(options);
                } catch (KynthosApi.ApiException e) {
                    throw e;
                } catch (java.io.IOException e) {
                    // Not answering: a sleeping PC that can be woken still gets its page, from the saved library.
                    if (saved == null || !KynthosPcState.asleep(false, KynthosWake.canWake(this), KynthosWake.canReachForWake(this))) throw e;
                    r[0] = saved;
                    return r;
                }
                if (saved != null) {
                    r[0] = saved;
                    try {
                        for (KynthosApi.LibraryEntry g : unwrap(library)) {
                            if (g.game_key != null && g.game_key.equals(key)) {
                                r[0] = g;
                                break;
                            }
                        }
                    } catch (Exception ignored) { }
                } else {
                    for (KynthosApi.LibraryEntry g : unwrap(library)) {
                        if (g.game_key != null && g.game_key.equals(key)) r[0] = g;
                    }
                    if (r[0] == null) throw new java.io.IOException("This game is no longer in the library");
                }
                try { r[3] = host.get(); } catch (Exception ignored) { }
                try { r[2] = running.get(); } catch (Exception ignored) { } // no answer: the page is as before
            } finally {
                pool.shutdownNow();
            }
            return r;
        }, r -> {
            game = (KynthosApi.LibraryEntry) r[0];
            options = (KynthosApi.GameOptions) r[1];
            hostUuid = r[3] == null ? "" : (String) r[3];
            asleep = options == null;
            loadingOptions = false;
            session = (KynthosApi.CurrentSession) r[2];
            runMode = asleep ? GameRunning.Mode.NONE
                    : GameRunning.mode(game.apollo_uuid, PlayOnTv.appUuid(), session == null ? null : session.app_uuid);
            runName = runningName();
            render();
            if (runMode == GameRunning.Mode.OTHER_RUNNING || runMode == GameRunning.Mode.OTHER_ON_TV) {
                if (!noticed) KynthosBlocks.toast(this, GameRunning.stillRunning(runName), NoticeLogic.Kind.WAITING, null, null);
                noticed = true;
            }
            if (!asleep) {
                loadExtras(key);
                if (!KynthosTv.isTv(this)) loadPlaytime(key);
                if (!GameFinds.isMissing(game)) loadSaves();
            }
            loadRound96();
            if (!asleep && keepSettings != null) keepSettings.refresh();
            if (pendingPlay) {
                // Play was tapped before the PC answered: start now.
                pendingPlay = false;
                if (GameFinds.isMissing(game)) {
                    KynthosBlocks.toast(this, GameFinds.missingPlayMessage(game.title), NoticeLogic.Kind.ERROR, null, null);
                } else if (asleep) {
                    wakeAndPlay();
                } else {
                    KynthosLaunch.launch(this, api, hostUuid, game, "landscape", false);
                }
            }
        }, this::finish);
    }

    /** Play time and install size, after the page is up; the page redraws when they arrive. */
    private void loadExtras(String key) {
        KynthosApi.LibraryEntry forGame = game;
        KynthosTasks.run(this, () -> {
            Object[] r = new Object[3];
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                java.util.concurrent.Future<KynthosApi.History> history = pool.submit(() -> timed("history", () -> api.history(50)));
                java.util.concurrent.Future<Long> size = pool.submit(() -> timed("size", () -> api.uninstallPlan(key).size_bytes));
                try { r[0] = Widgets.stats(history.get(), forGame); r[2] = Boolean.TRUE; } catch (Exception ignored) { }
                try { r[1] = size.get(); } catch (Exception ignored) { }
            } finally {
                pool.shutdownNow();
            }
            return r;
        }, r -> {
            if (isFinishing() || isDestroyed()) return;
            played = (KynthosApi.PlayedGame) r[0];
            sizeBytes = r[1] == null ? 0 : (Long) r[1];
            historyKnown = r[2] != null;
            {
                int y = scroll != null ? scroll.getScrollY() : 0;
                render();
                if (scroll != null) scroll.post(() -> scroll.scrollTo(0, y)); // keep the place if the person scrolled
            }
        }, () -> { });
    }

    /** Monthly playtime for this game; hidden when unavailable or zero. */
    private void loadPlaytime(String key) {
        if (KynthosTv.isTv(this) || key == null || key.isEmpty()) return;
        String pcId = KynthosPcs.inUseId(this);
        KynthosTasks.runQuiet(this,
                () -> PlaytimeClient.getGame(api, pcId, key),
                res -> {
                    if (isFinishing() || isDestroyed()) return;
                    playtimeGame = res != null && res.isOk() ? res.value : null;
                    updateMonthPlaytimeView();
                },
                () -> {
                    if (isFinishing() || isDestroyed()) return;
                    playtimeGame = null;
                    updateMonthPlaytimeView();
                });
    }

    /** Runs one request and logs how long it took (to find what makes the page wait). */
    private static <T> T timed(String what, java.util.concurrent.Callable<T> call) throws Exception {
        long t0 = android.os.SystemClock.uptimeMillis();
        try {
            return call.call();
        } finally {
            android.util.Log.i("GamePage", what + " " + (android.os.SystemClock.uptimeMillis() - t0) + " ms");
        }
    }

    /** The value of a finished request, with its own exception rather than the pool's wrapper. */
    private static <T> T unwrap(java.util.concurrent.Future<T> f) throws Exception {
        try {
            return f.get();
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    private KynthosApi.LibraryEntry savedGame(String key) {
        for (KynthosApi.LibraryEntry g : PcMemory.savedLibrary(this)) {
            if (g.game_key != null && g.game_key.equals(key)) return g;
        }
        return null;
    }

    /** Wake and play: the pill shows the wake; once the PC and host answer the game starts and the page reloads. */
    private void wakeAndPlay() {
        String refusal = KynthosPcState.wakeRefusal(
                KynthosPcState.wakeAction(false, KynthosWake.canWake(this), KynthosWake.canReachForWake(this), KynthosWake.cannotWake(this)));
        KynthosConfig config = KynthosConfig.load(this);
        android.util.Log.i("PhoneGame", "wake pressed: refusal=" + refusal + " config=" + (config != null)
                + " onHomeNetwork=" + KynthosWake.onHomeNetwork(this) + " relay=" + WakeRelay.configured(this));
        if (refusal != null || config == null) {
            PhoneWake.notice(this, refusal == null ? KynthosPcState.WAKE_NO_ADDRESS : refusal);
            return;
        }
        if (phoneWake == null) phoneWake = new PhoneWake(this, config);
        phoneWake.start(() -> {
            if (isFinishing() || isDestroyed()) return;
            KynthosTasks.run(this, () -> api.status(), s -> {
                if (isFinishing() || isDestroyed()) return;
                hostUuid = s.host_uuid == null ? "" : s.host_uuid;
                KynthosLaunch.launch(this, api, hostUuid, game, "landscape", false);
                load();
            });
        });
    }

    @Override
    public void onBackPressed() {
        if (phoneWake != null && phoneWake.onBack()) return;
        super.onBackPressed();
    }

    /** What runs now (round 63): the PC's session, and how it relates to this game's page. */
    private KynthosApi.CurrentSession session;
    private GameRunning.Mode runMode = GameRunning.Mode.NONE;
    private String runName = "";
    /** The "still running" notice shows once per visit. */
    private boolean noticed;

    /** True while this page's own game runs on the PC, so it can be quit from here. */
    private boolean thisRuns() {
        return !asleep && session != null && session.app_uuid != null && session.app_uuid.equals(game.apollo_uuid);
    }

    /** The name of the game that runs now: the TV's, else the PC session's. */
    private String runningName() {
        String name = PlayOnTv.gameName();
        if (runMode == GameRunning.Mode.OTHER_RUNNING || name == null) name = session == null ? null : session.app_name;
        return name == null ? "" : KynthosText.cleanTitle(name);
    }

    /** Switch games: after an "are you sure", the TV goes home, its game closes on the laptop, and this one starts here. */
    private void confirmSwitchFromTv() {
        String mine = KynthosText.cleanTitle(game.title);
        KynthosBlocks.confirm(this, GameRunning.switchTitle(), PcWord.word(this, GameRunning.switchBody(runName, mine)), "Keep it", "Switch",
                () -> PlayOnTvFlow.stop(this, () -> KynthosTasks.run(this, () -> { api.endSession(); return null; }, r -> {
                    PlayOnTv.clear();
                    KynthosLaunch.launch(this, api, hostUuid, game, "landscape", false);
                }))).show();
    }

    /** Quit the game on the laptop, after an "Are you sure?". */
    private void confirmQuitRunning() {
        KynthosBlocks.confirm(this, GameRunning.quitTitle(), PcWord.word(this, GameRunning.quitBody(runName)), "Keep it", "Quit it",
                () -> KynthosTasks.run(this, () -> { api.endSession(); return null; }, r -> endedElsewhere())).show();
    }

    /** The other game is gone: forget it and draw the page as it is without it. */
    private void endedElsewhere() {
        PlayOnTv.clear();
        noticed = false;
        load();
    }

    /** Joins the game that runs on the laptop, in the shape it runs in. */
    private void resumeRunning() {
        KynthosApi.CurrentSession s = session;
        if (s == null) return;
        ScreenLost.guardResume(this, s.app_uuid, s.app_name, KynthosLaunch.isDesktop(s.app_name),
                () -> startActivity(KynthosLaunch.intent(this, hostUuid, s.app_uuid, s.app_name, s.orientation)));
    }

    /** True while the page shows from saved details and waits for the PC's settings for this game. */
    private boolean loadingOptions;
    /** True once the play history has answered, so "not played yet" is a fact, not a guess. */
    private boolean historyKnown;
    /** Play was tapped while waiting; the game starts when the PC answers. */
    private boolean pendingPlay;

    /** When the page was created, for the "shown in" log (how long a tap waits for the game's page). */
    private long createdAt;

    private void render() {
        if (createdAt > 0) {
            android.util.Log.i("GamePage", "content shown " + (android.os.SystemClock.uptimeMillis() - createdAt) + " ms after opening");
            createdAt = 0;
        }
        content.removeAllViews();
        content.addView(hero(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroHeight()));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(KynthosBlocks.cqw(this, 5), 0, KynthosBlocks.cqw(this, 5), 0);

        boolean missing = GameFinds.isMissing(game);
        View status = missing
                ? MissingGameCard.build(this, game, asleep, missingBusy, reinstallNote, missingActions())
                : statusCard();
        LinearLayout.LayoutParams scp = KynthosUi.matchWidth();
        scp.topMargin = KynthosBlocks.cqw(this, 4);
        body.addView(status, scp);
        if (keepSettings == null) {
            keepSettings = new KeepSettingsCard(this, api, getIntent().getStringExtra(EXTRA_KEY));
        } else if (keepSettings.getParent() != null) {
            ((ViewGroup) keepSettings.getParent()).removeView(keepSettings);
        }
        body.addView(keepSettings, KynthosUi.matchWidth());

        boolean otherRunning = runMode == GameRunning.Mode.OTHER_RUNNING;
        boolean otherOnTv = runMode == GameRunning.Mode.OTHER_ON_TV;
        String mainLabel = missing ? "Play"
                : otherOnTv ? GameRunning.joinLabel(runName) : otherRunning ? GameRunning.resumeLabel(runName)
                : asleep ? KynthosPcState.WAKE_AND_PLAY : "Play";
        TextView play = KynthosBlocks.button(this, mainLabel, true);
        if (missing) play.setAlpha(0.45f);
        play.setOnClickListener(v -> {
            if (ready != null) ready.stop();
            if (missing) {
                KynthosBlocks.toast(this, GameFinds.missingPlayMessage(game.title), NoticeLogic.Kind.ERROR, null, null);
                return;
            }
            if (otherRunning || otherOnTv) { // joining the TV's game: both screens show it, both take input
                resumeRunning();
                return;
            }
            if (loadingOptions) {
                pendingPlay = true;
                KynthosBlocks.toast(this, "Starting as soon as your PC answers");
                return;
            }
            if (asleep) wakeAndPlay();
            else KynthosLaunch.launch(this, api, hostUuid, game, "landscape", false);
        });
        KynthosMotion.press(play);
        LinearLayout.LayoutParams playLp = KynthosUi.matchWidth();
        playLp.topMargin = KynthosUi.dp(this, 10);
        body.addView(play, playLp);
        if (!missing && !otherRunning && !otherOnTv && !loadingOptions) {
            if (ready == null) ready = new ReadyLine(this, api, this::wakeAndPlay); // one per page: a result survives a redraw
            ready.pageButton(play);
            body.addView(ready.line(game.apollo_uuid, asleep), KynthosUi.matchWidth());
        }

        if (!missing && (otherRunning || otherOnTv)) {
            TextView quit = KynthosBlocks.button(this, otherOnTv ? GameRunning.switchLabel(KynthosText.cleanTitle(game.title))
                    : PcWord.word(this, GameRunning.QUIT_LABEL), false);
            quit.setOnClickListener(v -> {
                if (otherOnTv) confirmSwitchFromTv();
                else confirmQuitRunning();
            });
            KynthosMotion.press(quit);
            LinearLayout.LayoutParams quitLp = KynthosUi.matchWidth();
            quitLp.topMargin = KynthosUi.dp(this, 8);
            body.addView(quit, quitLp);
        }

        if (thisRuns()) {
            String name = KynthosText.cleanTitle(game.title);
            TextView quit = KynthosBlocks.button(this, PcWord.word(this, GameRunning.QUIT_LABEL), false);
            quit.setOnClickListener(v -> {
                Runnable end = () -> KynthosTasks.run(this, () -> { api.endSession(); return null; }, r -> {
                    KynthosBlocks.toast(this, PcWord.word(this, LeftRunning.done(false, name)));
                    endedElsewhere();
                });
                KynthosBlocks.confirm(this, LeftRunning.confirmTitle(false, name), PcWord.word(this, GameRunning.quitBody(name)), "Keep it",
                        LeftRunning.confirmYes(false), PlayOnTv.appUuid() != null ? () -> PlayOnTvFlow.stop(this, end) : end).show();
            });
            KynthosMotion.press(quit);
            LinearLayout.LayoutParams quitLp = KynthosUi.matchWidth();
            quitLp.topMargin = KynthosUi.dp(this, 8);
            body.addView(quit, quitLp);
        }

        addPlayFrom(body);
        if (!missing) addGameLights(body);
        View tiles = tileRow(missing);
        LinearLayout.LayoutParams tilesLp = KynthosUi.matchWidth();
        tilesLp.topMargin = KynthosUi.dp(this, 10);
        body.addView(tiles, tilesLp);

        if (saves != null && !missing && !asleep) {
            LinearLayout.LayoutParams savesLp = KynthosUi.matchWidth();
            savesLp.topMargin = KynthosUi.dp(this, 10);
            body.addView(savesRow(), savesLp);
        }

        TextView hint = KynthosBlocks.text(this, "Picture and controls are remembered for this game.", 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = KynthosUi.matchWidth();
        hintLp.topMargin = KynthosUi.dp(this, 10);
        hintLp.bottomMargin = KynthosUi.dp(this, 4);
        body.addView(hint, hintLp);

        if (!entered) {
            entered = true;
            KynthosMotion.enter(status, 0);
            if (!missing) KynthosMotion.enter(play, 1);
            KynthosMotion.enter(tiles, 2);
        }

        if (asleep || loadingOptions) {
            if (loadingOptions) {
                TextView wait = KynthosBlocks.text(this, "Getting this game's settings from your PC...", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
                wait.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams wl = KynthosUi.matchWidth();
                wl.topMargin = KynthosUi.dp(this, 18);
                body.addView(wait, wl);
            }
            content.addView(body, KynthosUi.matchWidth());
            return;
        }

        if (missing) {
            body.addView(KynthosBlocks.section(this, "Pictures", "Change", v -> openPics()));
            body.addView(pictures(), KynthosUi.matchWidth());
            content.addView(body, KynthosUi.matchWidth());
            return;
        }

        View streaming = KynthosBlocks.section(this, "Streaming this game", null, null);
        streamingGroup = streaming;
        body.addView(streaming);
        LinearLayout rows = KynthosBlocks.rows(this);
        int boost = 0;
        for (int i = 0; i < BOOSTS.length; i++) {
            if (BOOSTS[i] == options.resolution_boost) boost = i;
        }
        KynthosBlocks.row(this, rows, "Sharper picture", null, KynthosBlocks.seg(this, new String[]{"100%", "130%", "150%"}, boost,
                i -> update(() -> api.setGameOptions(game.game_key, null, BOOSTS[i], null))));
        if (oldSaves) {
            KynthosBlocks.row(this, rows, "Back up saves first", null, KynthosBlocks.toggle(this, options.save_backup_folder != null, on -> {
                if (on) editBackup();
                else update(() -> api.setSaveBackup(game.game_key, "", ""));
            }));
        }
        KynthosBlocks.row(this, rows, "Quit when I disconnect", null, KynthosBlocks.toggle(this, options.quit_on_disconnect,
                on -> update(() -> api.setGameOptions(game.game_key, null, null, on))));
        body.addView(rows, KynthosUi.matchWidth());

        body.addView(KynthosBlocks.section(this, "Pictures", "Change", v -> openPics()));
        body.addView(pictures(), KynthosUi.matchWidth());

        LinearLayout more = KynthosBlocks.rows(this);
        LinearLayout.LayoutParams mp = KynthosUi.matchWidth();
        mp.topMargin = KynthosBlocks.cqw(this, 3);
        if (oldSaves) {
            KynthosBlocks.row(this, more, "Back up saves now", null, KynthosBlocks.value(this,
                    GameBackup.line(options.last_backup, System.currentTimeMillis(), java.util.TimeZone.getDefault()))).setOnClickListener(v -> backupNow());
        }
        KynthosBlocks.row(this, more, "Hide from my games", null, KynthosBlocks.value(this, "show again in Settings")).setOnClickListener(v -> confirmHide());
        KynthosBlocks.row(this, more, "Advanced", null, KynthosBlocks.value(this, "exe, shortcut, host app, uninstall ›")).setOnClickListener(v -> openAdvanced());
        body.addView(more, mp);
        content.addView(body, KynthosUi.matchWidth());
    }

    // ---------------------------------------------------------------- Round 96: Play from, lights for this game

    /** One other PC that has this game: its id, name and the game key it uses. */
    private static final class Alt {
        final String pcId;
        final String name;
        final String key;

        Alt(String pcId, String name, String key) {
            this.pcId = pcId;
            this.name = name;
            this.key = key;
        }
    }

    private final java.util.List<Alt> alts = new java.util.ArrayList<>();
    private KynthosHardware.Hardware hardware;
    private LightsModels.LightsState lightsState;
    private LightsLookSender lookSender;
    private String lookSenderPc;

    /** Asks the other paired PCs whether they have this game, and the PC for its lights; redraws when they answer. */
    private void loadRound96() {
        final String inUse = KynthosPcs.inUseId(this);
        final KynthosApi.LibraryEntry forGame = game;
        final boolean laptop = PcWord.isLaptopInUse(this);
        new Thread(() -> {
            java.util.List<Alt> found = new java.util.ArrayList<>();
            String want = MergedLibrary.keyOf(forGame);
            for (KynthosPcs.Pc pc : KynthosPcs.list(this)) {
                if (pc.id.equals(inUse)) continue;
                KynthosConfig cfg = KynthosConfig.loadForPc(this, pc.id);
                if (cfg == null) continue;
                try {
                    for (KynthosApi.LibraryEntry g : new KynthosApi(cfg).optional().library()) {
                        if (MergedLibrary.keyOf(g).equals(want)) {
                            found.add(new Alt(pc.id, pc.name, g.game_key));
                            break;
                        }
                    }
                } catch (Exception ignored) {
                    // A PC that does not answer is not offered.
                }
            }
            KynthosHardware.Hardware hw = null;
            try {
                hw = HardwareClient.get(api, inUse, laptop);
            } catch (Exception ignored) {
                // No lights row without an answer.
            }
            LightsModels.LightsState ls = null;
            try {
                LightsClient.StateResult res = LightsClient.getState(api, inUse);
                if (res != null && res.kind == LightsClient.StateResult.Kind.OK) ls = res.state;
            } catch (Exception ignored) {
                // Older PC or unreachable: legacy hardware path handles it.
            }
            KynthosHardware.Hardware hwNow = hw;
            LightsModels.LightsState lsNow = ls;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                alts.clear();
                alts.addAll(found);
                hardware = hwNow;
                lightsState = lsNow;
                render();
            });
        }, "kynthos-game-round96").start();
    }

    /** "Play from": every PC that has this game, when more than one does. Picking another PC reopens the page there. */
    private void addPlayFrom(LinearLayout body) {
        if (alts.isEmpty() || asleep) return;
        String inUse = KynthosPcs.inUseId(this);
        body.addView(SetBlocks.groupLabel(this, "Play from"), KynthosUi.matchWidth());
        KynthosPcs.Pc mine = KynthosPcs.find(this, inUse);
        addFromRow(body, mine == null ? "This PC" : mine.name, "ready", true, null);
        for (Alt alt : alts) addFromRow(body, alt.name, "other PC", false, alt);
    }

    private void addFromRow(LinearLayout body, String name, String small, boolean selected, Alt alt) {
        LinearLayout row = KynthosUi.row(this);
        int p = KynthosBlocks.cqw(this, 3f);
        row.setPadding(p, p, p, p);
        row.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, selected ? KynthosUi.ACCENT : KynthosBlocks.LINE, 4f, this));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(this, name, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(this, selected ? "playing from here" : small, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        row.addView(words, KynthosUi.grow());
        KynthosViews.focusable(row);
        KynthosMotion.press(row);
        if (alt != null) {
            row.setOnClickListener(v -> {
                KynthosPcs.use(this, alt.pcId);
                KynthosTasks.toast(this, "Will play on " + alt.name);
                open(this, alt.key);
                finish();
            });
        }
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosBlocks.cqw(this, 2f);
        body.addView(row, lp);
    }

    /** "Lights for this game": 4-way selector on Lights Plus PCs, or single switch on older PCs. */
    private void addGameLights(LinearLayout body) {
        if (asleep || loadingOptions || game == null) return;
        String pc = KynthosPcs.inUseId(this);
        if (lightsState != null) {
            addGameLightsPlus(body, pc);
            return;
        }
        if (!KynthosHardware.lightsVisible(hardware)) return;
        // A game with no colour of its own yet (the PC sends null) still gets the row: its dot shows the PC's colour.
        String color = HardwareClient.gameColor(pc, game);
        if (color == null) color = hardware.lights.color != null ? hardware.lights.color : "#9aa0b4";
        LinearLayout rows = KynthosBlocks.rows(this);
        KynthosPcs.Pc mine = KynthosPcs.find(this, pc);
        View dot = new View(this);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(KynthosHardware.colorOf(color));
        dot.setBackground(g);
        LinearLayout right = KynthosUi.row(this);
        int d = KynthosBlocks.cqw(this, 4.4f);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(d, d);
        dp.setMarginEnd(KynthosBlocks.cqw(this, 2.4f));
        right.addView(dot, dp);
        right.addView(KynthosBlocks.toggle(this, HardwareClient.gameLightsOn(pc, game), on -> KynthosTasks.run(this,
                () -> {
                    HardwareClient.setGameLights(api, pc, game.game_key, on);
                    return Boolean.TRUE;
                }, ok -> { })));
        if (KynthosHardware.lightsNeedSetup(hardware)) {
            KynthosBlocks.row(this, rows, "Lights for this game", "set up the PC's lights first",
                    KynthosBlocks.value(this, SetBlocks.chevron("set up")))
                    .setOnClickListener(v -> HardwareActivity.open(this, HardwareActivity.LIGHTS, pc));
        } else {
            KynthosBlocks.row(this, rows, "Lights for this game", KynthosText.cleanTitle(game.title) + " colour on "
                    + (mine == null ? "this PC" : mine.name), right);
        }
        LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
        rp.topMargin = KynthosBlocks.cqw(this, 2f);
        body.addView(rows, rp);
    }

    private void addGameLightsPlus(LinearLayout body, String pc) {
        if (!lightsState.available) return;
        if (!lightsState.openrgb_installed || !"kynthos".equals(lightsState.owner)) {
            LinearLayout rows = KynthosBlocks.rows(this);
            KynthosBlocks.row(this, rows, "Lights for this game", "set up the PC's lights first",
                    KynthosBlocks.value(this, SetBlocks.chevron("set up")))
                    .setOnClickListener(v -> HardwareActivity.open(this, HardwareActivity.LIGHTS, pc));
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            rp.topMargin = KynthosBlocks.cqw(this, 2f);
            body.addView(rows, rp);
            return;
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, this));
        int p = KynthosBlocks.cqw(this, 3.2f);
        card.setPadding(p, p, p, p);

        String mode = LightsPlusLogic.effectiveGameMode(game);
        String dotHex = "off".equals(mode) ? "#3A3644"
                : ("custom".equals(mode) && game.light_color != null ? game.light_color
                : (game.light_color != null ? game.light_color : "#3B82F6"));
        LinearLayout top = KynthosUi.row(this);
        View dot = LightsColorSheet.dotSwatch(this, KynthosHardware.colorOf(dotHex), false, 24);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(this, 24), KynthosUi.dp(this, 24));
        dp.setMarginEnd(KynthosBlocks.cqw(this, 2.5f));
        top.addView(dot, dp);

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(this, "Lights for this game", 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(this, LightsPlusLogic.gameModeSubtitle(game, lightsState.profiles),
                3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        top.addView(words, KynthosUi.grow());
        card.addView(top, KynthosUi.matchWidth());

        String[] modes = {"auto", "custom", "profile", "off"};
        String[] labels = {"From art", "My colour", "Profile", "Off"};
        LinearLayout row = KynthosUi.row(this);
        for (int i = 0; i < modes.length; i++) {
            String targetMode = modes[i];
            boolean selected = targetMode.equals(mode);
            TextView chip = KynthosBlocks.text(this, labels[i], 2.9f, selected ? KynthosUi.ON_ACCENT : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setMinHeight(KynthosUi.dp(this, 48));
            chip.setBackground(KynthosBlocks.shape(selected ? KynthosUi.ACCENT : KynthosUi.SURFACE_2,
                    selected ? KynthosUi.ACCENT : KynthosUi.BORDER, 2.8f, this));
            KynthosViews.focusable(chip);
            chip.setOnClickListener(v -> {
                if ("custom".equals(targetMode)) {
                    String initial = LightsPlusLogic.normalizeHex(game.light_color, "#3B82F6");
                    final LightsModels.LightsState beforePreview = lightsState;
                    final boolean[] previewed = {false};
                    LightsLookSender sender = ensureLookSender(pc);
                    LightsColorSheet.open(this, KynthosText.cleanTitle(game.title) + " colour", initial,
                            picked -> saveGameCustomColor(pc, picked, previewed[0] ? beforePreview : null),
                            previewHex -> {
                                previewed[0] = true;
                                sender.sendLook(LightsPlusLogic.solidLookForPreview(beforePreview, previewHex), true, false);
                            },
                            () -> {
                                if (previewed[0]) sender.restore(beforePreview, null);
                            });
                } else if ("profile".equals(targetMode)) {
                    LightsGamesTab.openProfilePicker(this, lightsState, game,
                            profileId -> saveGameLightsMode(pc, "profile", null, profileId));
                } else {
                    saveGameLightsMode(pc, targetMode, null, null);
                }
            });
            LinearLayout.LayoutParams lp = KynthosUi.grow();
            if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(this, 1.4f));
            row.addView(chip, lp);
        }
        card.addView(row, SubPage.top(this, 2.2f));
        LinearLayout.LayoutParams cp = KynthosUi.matchWidth();
        cp.topMargin = KynthosBlocks.cqw(this, 2f);
        body.addView(card, cp);
    }

    private LightsLookSender ensureLookSender(String pc) {
        if (lookSender == null || !java.util.Objects.equals(lookSenderPc, pc)) {
            if (lookSender != null) lookSender.stop();
            lookSenderPc = pc;
            lookSender = new LightsLookSender(this, api, pc,
                    next -> {
                        if (!isFinishing() && !isDestroyed() && next != null) lightsState = next;
                    },
                    null);
        }
        return lookSender;
    }

    private void saveGameCustomColor(String pc, String color, LightsModels.LightsState restoreFrom) {
        if (lookSender != null) lookSender.cancelAndBumpGeneration();
        KynthosTasks.run(this, () -> {
            LightsModels.LightsState next = LightsClient.setGameLights(
                    api, pc, game.game_key, "custom", color, null);
            if (restoreFrom != null) {
                next = LightsLookSender.restoreSync(api, pc, restoreFrom, null);
            }
            return next;
        }, next -> {
            if (next != null) lightsState = next;
            game.light_mode = "custom";
            game.lights_enabled = true;
            game.light_color = color;
            render();
        });
    }

    private void saveGameLightsMode(String pc, String mode, String color, String profileId) {
        KynthosTasks.run(this, () -> LightsClient.setGameLights(api, pc, game.game_key, mode, color, profileId),
                next -> {
                    if (next != null) lightsState = next;
                    game.light_mode = mode;
                    game.lights_enabled = !"off".equals(mode);
                    if (color != null) game.light_color = color;
                    if (profileId != null) game.light_profile_id = profileId;
                    render();
                });
    }

    private View heroArt;
    private View topScrim;

    /** Fades the status bar scrim in over the last 40 dp before the page's own content reaches the top. */
    private void updateTopScrim(int y) {
        if (topScrim == null || heroArt == null) return;
        float start = heroArt.getHeight() - topScrim.getHeight() - KynthosUi.dp(this, 40);
        float a = Math.max(0f, Math.min(1f, (y - start) / KynthosUi.dp(this, 40)));
        topScrim.setAlpha(a);
    }

    private int heroHeight() {
        int old = KynthosBlocks.cqw(this, HERO_CQW);
        if (!PhoneTheme.look()) return old;
        int h = HeroArt.boxHeight(heroWidth(), KynthosUi.dp(this, 124), old);
        // A phone held sideways is low: the picture leaves room for Play on the first screen.
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return m.widthPixels > m.heightPixels ? Math.min(h, Math.round(m.heightPixels * SIDEWAYS_HERO)) : h;
    }

    private static final float SIDEWAYS_HERO = 0.56f;

    /** Below the clock; higher when held sideways, where the logo starts right under the buttons. */
    private int heroButtonTop() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return KynthosBlocks.cqw(this, m.widthPixels > m.heightPixels ? 6.5f : 12f);
    }

    private int heroWidth() {
        int w = getResources().getDisplayMetrics().widthPixels;
        return NavBar.isRail(this) ? w - KynthosUi.dp(this, NavBar.RAIL_DP) : w;
    }

    private void oldHeroArt(FrameLayout box) {
        ImageView art = new ImageView(this);
        heroArt = art;
        FocalCrop.apply(art, game.focus);
        art.setBackgroundColor(KynthosUi.SURFACE_2);
        box.addView(art, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        KynthosImages.load(this, api, KynthosApi.artPath(game.game_key, "hero", HERO_WIDTH_PX), art, HERO_WIDTH_PX);
        View fade = new View(this);
        fade.setBackground(PlayCards.fade(new int[]{Color.argb(140, 7, 6, 10), Color.TRANSPARENT, Color.argb(179, 7, 6, 10), KynthosUi.PAGE},
                new float[]{0f, 0.25f, 0.72f, 1f}));
        box.addView(fade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private View hero() {
        FrameLayout box = new FrameLayout(this);
        boolean look = PhoneTheme.look();
        if (look) {
            int w = heroWidth();
            heroArt = HeroArt.build(this, api, game, w, heroHeight(), HERO_WIDTH_PX);
            box.addView(heroArt, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            box.addView(HeroArt.shade(this, w, heroHeight()), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            oldHeroArt(box);
        }
        if (look) {
            View ridge = new View(this);
            ridge.setBackground(new KynthosScene.Ridge(PhoneTheme.current()));
            box.addView(ridge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, KynthosUi.dp(this, 40), Gravity.BOTTOM));
        }
        int btnSize = KynthosUi.dp(this, 40);
        View backIcon = new KynthosBlocks.IconView(this, KynthosBlocks.Icon.BACK, KynthosUi.dp(this, 18), KynthosUi.TEXT);
        View back = heroCornerButton(backIcon, "Back", v -> finish());
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP | Gravity.START);
        bp.setMargins(KynthosBlocks.cqw(this, 5), heroButtonTop(), 0, 0);
        box.addView(back, bp);

        TextView dotsIcon = KynthosUi.text(this, "\u22EE", 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1);
        dotsIcon.setGravity(Gravity.CENTER);
        View dots = heroCornerButton(dotsIcon, "Advanced", v -> openAdvanced());
        FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP | Gravity.END);
        dp.setMargins(0, heroButtonTop(), KynthosBlocks.cqw(this, 5), 0);
        box.addView(dots, dp);

        LinearLayout in = new LinearLayout(this);
        in.setOrientation(LinearLayout.VERTICAL);
        in.setPadding(KynthosBlocks.cqw(this, 5), 0, KynthosBlocks.cqw(this, 5), look ? KynthosUi.dp(this, 46) : KynthosBlocks.cqw(this, 3));
        in.addView(logo(), KynthosUi.wrap());
        LinearLayout.LayoutParams metaLp = KynthosUi.wrap();
        metaLp.topMargin = KynthosBlocks.cqw(this, 2);
        in.addView(metaLine(), metaLp);
        if (!KynthosTv.isTv(this)) {
            monthPlaytimeView = monthPlaytimeLine();
            LinearLayout.LayoutParams mpLp = KynthosUi.wrap();
            mpLp.topMargin = KynthosBlocks.cqw(this, 1.4f);
            in.addView(monthPlaytimeView, mpLp);
        }
        box.addView(in, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        return box;
    }

    private View heroCornerButton(View child, String description, View.OnClickListener onClick) {
        FrameLayout btn = new FrameLayout(this);
        btn.setBackground(KynthosUi.rounded(KynthosBlocks.GLASS, KynthosUi.BORDER, 20, this));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        btn.addView(child, cp);
        btn.setContentDescription(description);
        KynthosViews.focusable(btn);
        KynthosMotion.press(btn);
        btn.setOnClickListener(onClick);
        return btn;
    }

    private Drawable tileBackground(float radiusDp) {
        if (PhoneTheme.isV79(this)) {
            return KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, radiusDp, this);
        }
        return KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, radiusDp, this);
    }

    private View statusCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(tileBackground(KynthosUi.RADIUS_OUTER));
        int py = KynthosUi.dp(this, 14);
        int px = KynthosUi.dp(this, 16);
        card.setPadding(px, py, px, py);

        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        boolean other = runMode == GameRunning.Mode.OTHER_RUNNING || runMode == GameRunning.Mode.OTHER_ON_TV;
        dotBg.setColor(loadingOptions ? KynthosUi.MUTED : asleep || other ? KynthosUi.WARN : KynthosUi.OK);
        dot.setBackground(dotBg);
        int dotPx = KynthosUi.dp(this, 10);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotPx, dotPx);
        dotLp.setMarginEnd(KynthosUi.dp(this, 12));
        card.addView(dot, dotLp);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        // Nothing is claimed before the PC answers.
        boolean running = !loadingOptions && runMode != GameRunning.Mode.NONE;
        String titleText = loadingOptions ? "Checking your PC..."
                : !running ? KynthosPcState.statusTitle(asleep)
                : GameRunning.stillRunning(runName);
        String subText = loadingOptions ? "Tap Play now and it starts as soon as it answers"
                : !running ? KynthosPcState.statusBody(asleep) : GameRunning.statusBody(runMode);
        TextView title = KynthosUi.text(this, titleText, 14, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1);
        TextView sub = KynthosUi.text(this, subText, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        LinearLayout.LayoutParams subLp = KynthosUi.wrap();
        subLp.topMargin = KynthosUi.dp(this, 2);
        textCol.addView(title);
        textCol.addView(sub, subLp);
        card.addView(textCol, KynthosUi.grow());
        // Which way the stream will travel; nothing to say while the laptop is out of reach or not yet heard from.
        String route = asleep || loadingOptions ? "" : RouteChip.current(this);
        if (!route.isEmpty()) {
            TextView chip = KynthosUi.text(this, route, 11.5f, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
            chip.setBackground(KynthosUi.rounded(KynthosUi.SURFACE_2, KynthosUi.BORDER, 99, this));
            chip.setPadding(KynthosUi.dp(this, 9), KynthosUi.dp(this, 4), KynthosUi.dp(this, 9), KynthosUi.dp(this, 4));
            LinearLayout.LayoutParams chipLp = KynthosUi.wrap();
            chipLp.setMarginStart(KynthosUi.dp(this, 8));
            card.addView(chip, chipLp);
        }
        return card;
    }

    private MissingGameCard.Actions missingActions() {
        return new MissingGameCard.Actions() {
            @Override
            public void onReinstall() {
                if (game == null || missingBusy) return;
                missingBusy = true;
                render();
                KynthosTasks.run(PhoneGameActivity.this,
                        () -> GameFindsClient.reinstallMissing(api, game.game_key),
                        outcome -> {
                            missingBusy = false;
                            if (outcome.kind == GameFindsClient.ReinstallOutcome.Kind.OK) {
                                reinstallNote = outcome.message;
                                KynthosTasks.toast(PhoneGameActivity.this, outcome.message);
                            } else if (outcome.kind == GameFindsClient.ReinstallOutcome.Kind.UNSUPPORTED) {
                                KynthosTasks.toast(PhoneGameActivity.this, "Update Kynthos on the PC to reinstall from here.");
                            } else {
                                KynthosBlocks.toast(PhoneGameActivity.this, outcome.message, NoticeLogic.Kind.ERROR, null, null);
                            }
                            render();
                        },
                        () -> {
                            missingBusy = false;
                            render();
                        });
            }

            @Override
            public void onKeep() {
                if (game == null || missingBusy) return;
                missingBusy = true;
                render();
                KynthosTasks.run(PhoneGameActivity.this,
                        () -> GameFindsClient.keepMissing(api, game.game_key),
                        ok -> {
                            missingBusy = false;
                            if (ok) {
                                game.kept = true;
                                KynthosTasks.toast(PhoneGameActivity.this, "Kept in your library");
                            } else {
                                KynthosTasks.toast(PhoneGameActivity.this, "Update Kynthos on the PC to use this.");
                            }
                            render();
                        },
                        () -> {
                            missingBusy = false;
                            render();
                        });
            }

            @Override
            public void onRemove() {
                if (game == null || missingBusy) return;
                KynthosBlocks.confirm(PhoneGameActivity.this,
                        GameFinds.missingRemoveConfirmTitle(game.title),
                        GameFinds.missingRemoveConfirmBody(),
                        "Cancel", "Remove",
                        () -> {
                            missingBusy = true;
                            render();
                            KynthosTasks.run(PhoneGameActivity.this,
                                    () -> GameFindsClient.removeMissing(api, game.game_key),
                                    ok -> {
                                        missingBusy = false;
                                        if (ok) {
                                            KynthosTasks.toast(PhoneGameActivity.this,
                                                    KynthosText.cleanTitle(game.title) + " removed from Kynthos");
                                            finish();
                                        } else {
                                            KynthosTasks.toast(PhoneGameActivity.this, "Update Kynthos on the PC to use this.");
                                            render();
                                        }
                                    },
                                    () -> {
                                        missingBusy = false;
                                        render();
                                    });
                        }).show();
            }
        };
    }

    private View tileRow(boolean missing) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        int gap = KynthosUi.dp(this, 8);

        View tvIcon = new KynthosBlocks.IconView(this, KynthosBlocks.Icon.TV, KynthosUi.dp(this, 20), KynthosUi.TEXT);
        View tvTile = makeTile(tvIcon, "Play on TV", v -> {
            if (game != null) {
                PlayOnTvFlow.playOnTv(this, game.apollo_uuid, game.title, this::finish);
            }
        });

        View optionsIcon = new KynthosBlocks.IconView(this, KynthosBlocks.Icon.GEAR, KynthosUi.dp(this, 20), KynthosUi.TEXT);
        View optionsTile = makeTile(optionsIcon, "Game options", v -> {
            if (scroll != null && streamingGroup != null) {
                int top = 0;
                View curr = streamingGroup;
                while (curr != null && curr != scroll) {
                    top += curr.getTop();
                    if (curr.getParent() instanceof View) {
                        curr = (View) curr.getParent();
                    } else {
                        break;
                    }
                }
                scroll.smoothScrollTo(0, top);
            }
        });

        View picsIcon = picturesIcon();
        View picsTile = makeTile(picsIcon, "Pictures", v -> openPics());

        // Play on TV hides while asleep or when missing; Game options hides when missing.
        boolean hideTv = asleep || missing;
        if (hideTv) {
            tvTile.setVisibility(View.GONE);
        }
        if (missing) {
            optionsTile.setVisibility(View.GONE);
        }

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(tvTile, p1);

        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (!hideTv) {
            p2.setMarginStart(gap);
        }
        row.addView(optionsTile, p2);

        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (!hideTv || !missing) {
            p3.setMarginStart(gap);
        }
        row.addView(picsTile, p3);

        return row;
    }

    private View makeTile(View icon, String label, View.OnClickListener onClick) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(tileBackground(KynthosUi.RADIUS_INNER));
        int py = KynthosUi.dp(this, 14);
        int px = KynthosUi.dp(this, 6);
        tile.setPadding(px, py, px, py);
        tile.addView(icon, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView lbl = KynthosUi.text(this, label, 12, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        lbl.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = KynthosUi.dp(this, 6);
        tile.addView(lbl, lp);
        tile.setOnClickListener(onClick);
        KynthosViews.focusable(tile);
        KynthosMotion.press(tile);
        return tile;
    }

    private View picturesIcon() {
        int size = KynthosUi.dp(this, 20);
        return new View(this) {
            private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            {
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeCap(Paint.Cap.ROUND);
                stroke.setStrokeJoin(Paint.Join.ROUND);
                stroke.setColor(KynthosUi.TEXT);
                stroke.setStrokeWidth(size * 0.07f);
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(KynthosUi.TEXT);
            }

            @Override
            protected void onMeasure(int w, int h) {
                setMeasuredDimension(size, size);
            }

            @Override
            protected void onDraw(Canvas canvas) {
                float s = size;
                canvas.drawRoundRect(s * .1f, s * .15f, s * .9f, s * .85f, s * .08f, s * .08f, stroke);
                canvas.drawCircle(s * .34f, s * .38f, s * .09f, fill);
                path.reset();
                path.moveTo(s * .2f, s * .73f);
                path.lineTo(s * .45f, s * .48f);
                path.lineTo(s * .6f, s * .62f);
                path.lineTo(s * .72f, s * .52f);
                path.lineTo(s * .83f, s * .73f);
                canvas.drawPath(path, stroke);
            }
        };
    }

    /** The game's logo (16cqw high, left aligned), or its name in bold when the PC has no logo for it. */
    private View logo() {
        FrameLayout box = new FrameLayout(this);
        TextView name = KynthosBlocks.text(this, KynthosLaunch.cleanName(game), 7f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        name.setMaxLines(2);
        name.setVisibility(View.GONE);
        ImageView logo = new ImageView(this);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        logo.setMaxWidth(KynthosBlocks.cqw(this, 70));
        FocalCrop.applyLogoStyle(logo, game.logo_style);
        box.addView(logo, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, KynthosBlocks.cqw(this, 16)));
        box.addView(name);
        KynthosImages.load(this, api, KynthosApi.artPath(game.game_key, "logo", LOGO_WIDTH_PX), logo, LOGO_WIDTH_PX, () -> {
            logo.setVisibility(View.GONE);
            name.setVisibility(View.VISIBLE);
        });
        return box;
    }

    /** .meta: "64 h played", "last now", "28 GB": mono bold numbers in the text colour, the words muted. */
    private View metaLine() {
        LinearLayout row = KynthosUi.row(this);
        if (played == null) {
            // Only say so once the play history has answered; before that the line just waits.
            if (historyKnown) row.addView(metaItem("", "not played yet", ""));
        } else {
            long hours = PlaytimeFormat.wholeHours(played.total_seconds);
            row.addView(metaItem("", hours > 0 ? hours + " h" : (played.total_seconds / 60) + " min", " played"));
            if (played.last_played != null) row.addView(metaItem("last ", Widgets.when(played.last_played), ""), metaGap());
        }
        if (sizeBytes > 0) row.addView(metaItem("", gb(sizeBytes), ""), metaGap());
        return row;
    }

    private TextView monthPlaytimeLine() {
        TextView t = KynthosBlocks.text(this, "", 3.2f, KynthosUi.SHINE, KynthosUi.Weight.SEMIBOLD);
        t.setPadding(0, KynthosUi.dp(this, 2), KynthosUi.dp(this, 8), KynthosUi.dp(this, 2));
        KynthosViews.focusable(t);
        KynthosMotion.press(t);
        t.setOnClickListener(v -> PlaytimeActivity.open(this));
        applyMonthPlaytimeText(t);
        return t;
    }

    private void updateMonthPlaytimeView() {
        if (monthPlaytimeView != null) {
            applyMonthPlaytimeText(monthPlaytimeView);
        }
    }

    private void applyMonthPlaytimeText(TextView t) {
        String text = KynthosTv.isTv(this) ? null : PlaytimeFormat.gameMonthLine(playtimeGame);
        if (text == null) {
            t.setVisibility(View.GONE);
        } else {
            t.setText(text);
            t.setVisibility(View.VISIBLE);
        }
    }

    private LinearLayout.LayoutParams metaGap() {
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.setMarginStart(KynthosBlocks.cqw(this, 3));
        return lp;
    }

    private View metaItem(String lead, String bold, String tail) {
        LinearLayout item = new LinearLayout(this);
        if (!lead.isEmpty()) item.addView(KynthosBlocks.text(this, lead, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        boolean number = !bold.isEmpty() && Character.isDigit(bold.charAt(0));
        item.addView(KynthosBlocks.text(this, bold, 3.2f, KynthosUi.TEXT, number ? KynthosUi.Weight.MONO : KynthosUi.Weight.MEDIUM));
        if (!tail.isEmpty()) item.addView(KynthosBlocks.text(this, tail, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        return item;
    }

    /** 28 GB, 4.5 GB, 900 MB: whole numbers from 10 GB. */
    static String gb(long bytes) {
        double g = bytes / 1073741824.0;
        if (g >= 10) return String.format(java.util.Locale.US, "%.0f GB", g);
        if (g >= 1) return String.format(java.util.Locale.US, "%.1f GB", g);
        return String.format(java.util.Locale.US, "%.0f MB", bytes / 1048576.0);
    }

    /** .pics: the cover (15 x 22cqw) and the wide picture beside it; both open the art picker. */
    private View pictures() {
        LinearLayout row = KynthosUi.row(this);
        row.addView(thumb("portrait", KynthosBlocks.cqw(this, 15)), new LinearLayout.LayoutParams(KynthosBlocks.cqw(this, 15), KynthosBlocks.cqw(this, 22)));
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(0, KynthosBlocks.cqw(this, 22), 1f);
        wide.setMarginStart(KynthosBlocks.cqw(this, 2.4f));
        row.addView(thumb("landscape", KynthosBlocks.cqw(this, 60)), wide);
        return row;
    }

    private View thumb(String shape, int widthPx) {
        ImageView img = new ImageView(this);
        if ("portrait".equals(shape)) {
            img.setScaleType(ImageView.ScaleType.FIT_XY); // covers stay whole, never cropped
        } else {
            FocalCrop.apply(img, game.focus);
        }
        img.setBackgroundColor(Color.parseColor("#15111B"));
        PlayTiles.round(img, this);
        KynthosImages.load(this, api, KynthosApi.artPath(game.game_key, shape, widthPx), img, widthPx);
        KynthosViews.focusable(img);
        img.setContentDescription("Change pictures");
        img.setOnClickListener(v -> openPics());
        return img;
    }

    private void update(KynthosTasks.Work<KynthosApi.GameOptions> work) {
        KynthosTasks.run(this, work, o -> {
            options = o;
            render();
        });
    }

    /** Back up saves now: copies the saves to the chosen folder; the line beside it shows the new time. */
    private void backupNow() {
        if (options.save_backup_folder == null) {
            KynthosTasks.toast(this, "Pick the save folder first");
            editBackup();
            return;
        }
        KynthosTasks.run(this, () -> api.backupSavesNow(game.game_key), o -> {
            if (o != null) options = o;
            KynthosTasks.toast(this, "Saves backed up");
            render();
        });
    }

    /** The folders of "Back up saves first"; cancelling puts the switch back off. */
    private void editBackup() {
        GameAdvanced.editBackup(this, options, this::render,
                (from, to) -> update(() -> api.setSaveBackup(game.game_key, from, to)));
    }

    private void confirmHide() {
        KynthosBlocks.confirm(this, "Hide " + KynthosText.cleanTitle(game.title) + "?",
                "It leaves your games on the phone, the TV and widgets. Settings, Hidden games brings it back. Nothing is uninstalled.",
                "Keep it", "Hide",
                () -> KynthosTasks.run(this, () -> { api.hideGame(game.game_key); return null; }, r -> finish())).show();
    }

    private void openPics() {
        GamePicsSheet.open(this, api, game, this::load);
    }

    /** Exe, shortcut, host app and Uninstall: their own page. */
    private void openAdvanced() {
        startActivity(GameAdvancedActivity.intent(this, game.game_key, game.title, hostUuid));
    }
}
