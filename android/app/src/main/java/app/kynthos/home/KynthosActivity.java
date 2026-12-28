package app.kynthos.home;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;


import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;

/**
 * The Kynthos tab: Play (games library, Desktop tile), TV, and Home (PC health,
 * storage, stream status).
 * Tabs sit at the bottom, in thumb reach; the PC's controls and
 * Settings are in the top header.
 */
public class KynthosActivity extends Activity {
    private static final int TAB_PLAY = 0;
    private static final int TAB_LIBRARY = 0;
    private static final int TAB_TV = 1;
    private static final int TAB_HOME = 2;
    private static final int TAB_PC_PANEL = 2;
    private static final int TAB_PC = 2;
    /** Opens a tab directly (launcher shortcuts). */
    static final String EXTRA_TAB = "app.kynthos.home.TAB";
    /** Opens a library game's sheet once the library has loaded (widgets). */
    static final String EXTRA_OPEN_GAME = "app.kynthos.home.OPEN_GAME";
    private String pendingSheet;
    private String activePcId;
    private static String pendingToast;

    private KynthosApi api;
    /** The pairing count this screen's {@code api} was built under (see PairGeneration). */
    private int pairGeneration = PairGeneration.current();
    private String hostUuid = "";
    private RecyclerView list;
    private int tab;
    private Call events;

    /** Holds {@link #list} and, over it, the empty, offline and error pages (round 16). */
    private android.widget.FrameLayout listFrame;
    private android.widget.FrameLayout stateHost;
    /** Did the PC answer the last time Kynthos asked? Starts true so nothing looks asleep before the first try. */
    private boolean pcAnswered = true;
    private boolean libraryLoaded;
    /** The PC answered but the last Library request failed (an HTTP error or an unreadable reply). */
    private boolean libraryLoadFailed;
    private PhoneWake phoneWake;
    private long lastWakeRemember;
    /** Saves the PC's wake addresses at most this often (each save asks the PC once). */
    private static final long REMEMBER_EVERY_MS = 30_000;

    /** The top row: the tab's title and buttons. */
    private LinearLayout header;
    private NavBar navBar;
    private View tvPanel;
    private PcTab pcTab;
    private final List<KynthosApi.LibraryEntry> library = new ArrayList<>();
    private final List<KynthosApi.LibraryCollection> collections = new ArrayList<>();
    /** Selected collection id for filtering "Your games", or null for All. Kept while the activity lives. */
    private String selectedCollectionId;
    /** The Play tab's sort chip (round 57) and the play history it sorts by. */
    private static final int HISTORY_FOR_SORT = 200;
    private PlaySort.Mode playSort;
    private KynthosApi.History playHistory;
    /** Apollo apps that are not library games: Desktop, Steam Big Picture... */
    private final List<KynthosApi.ApolloApp> apps = new ArrayList<>();
    private GameFinds.FoundState foundState;
    private boolean discoveryUnsupported;
    private final java.util.Set<String> dismissedAddIds = new java.util.HashSet<>();
    private static final long DISCOVERY_POLL_MS = 4_000L;
    private final Runnable discoveryPollTick = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed() || api == null || tab != TAB_PLAY
                    || !GameFinds.hasActiveAdds(foundState)) {
                return;
            }
            refreshDiscovery();
            watch.postDelayed(this, DISCOVERY_POLL_MS);
        }
    };

    /** What the PC is streaming now (null: nothing), watched while Kynthos is open. */
    private KynthosApi.CurrentSession session;
    private static final long SESSION_EVERY_MS = 8000;
    private final android.os.Handler watch = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable sessionTick = new Runnable() {
        @Override
        public void run() {
            checkSession();
            pingStatus();
            watch.postDelayed(this, SESSION_EVERY_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        playSort = PlaySort.saved(this) == PlaySort.Mode.A_TO_Z ? PlaySort.Mode.A_TO_Z : PlaySort.Mode.RECENT;
        if (OnlyTv.isOn(this)) {
            // Only TV: this launcher entry hands over to her home; none of the PC screens are built.
            startActivity(OnlyTv.homeIntent(this).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
            finish();
            return;
        }
        KynthosConfig config = KynthosConfig.load(this);
        if (FirstRun.needsSetup(config)) {
            FirstRun.start(this);
            return;
        }
        if (KynthosTv.isTv(this)) {
            // The TV gets its own, simpler screens.
            startActivity(new Intent(this, KynthosLauncherActivity.class));
            finish();
            return;
        }
        PhoneTheme.ensure(this);
        activePcId = KynthosPcs.inUseId(this);
        foundState = GameFindsClient.lastFound(activePcId);
        api = new KynthosApi(config);
        KynthosAlerts.createChannels(this);
        AlertsJob.schedule(this);
        padWatch = new PadWatch(this, this::onPadChanged);
        buildUi();
        playEnterUntil = android.os.SystemClock.uptimeMillis() + 900;
        pendingSheet = getIntent().getStringExtra(EXTRA_OPEN_GAME);
        selectTab(pendingSheet != null ? TAB_PLAY : getIntent().getIntExtra(EXTRA_TAB, TAB_PLAY));
        if (pendingToast != null) {
            String msg = pendingToast;
            pendingToast = null;
            KynthosTasks.toast(this, msg);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    /** A tab tapped on a screen the ⋮ menu opened brings this one back on that tab. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (api == null || !intent.hasExtra(EXTRA_TAB)) return;
        int want = intent.getIntExtra(EXTRA_TAB, TAB_PLAY);
        selectTab(want);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (api == null) {
            return;
        }
        if (PairGeneration.changedSince(pairGeneration)) {
            // Paired again while this screen was open: drop the client pinned to the old key and the
            // "new security key" page, then load as usual below.
            pairGeneration = PairGeneration.current();
            KynthosConfig repaired = KynthosConfig.load(this);
            if (repaired != null) api = new KynthosApi(repaired);
            newKeyPcName = null;
        }
        String addedMsg = AddPcHelper.consumePendingAddedToast();
        if (KynthosPcs.inUse(this) == null) {
            FirstRun.start(this);
            return;
        }
        String currentId = KynthosPcs.inUseId(this);
        if (!java.util.Objects.equals(activePcId, currentId)) {
            if (addedMsg != null) pendingToast = addedMsg;
            recreate();
            return;
        }
        if (addedMsg != null) {
            KynthosTasks.toast(this, addedMsg);
        }
        // A PC that does not answer is shown by the page itself, never by a toast on every return.
        pingStatus();
        syncTvTab(); // a TV may have been paired or forgotten in Settings
        if (tab == TAB_PLAY) showHeader(tab); // the status style may have been changed in Settings
        refresh();
        if (PlayOnTv.appUuid() != null) notifyList(); // Play on TV was just pressed on the game's page
        padWatch.start();
        if (pcTab != null) pcTab.setActive(tab == TAB_HOME);
        watch.post(sessionTick);
        events = api.openEvents(this::onServerEvent);
        KynthosUpdate.checkIfDue(this, api);
    }

    @Override
    protected void onPause() {
        super.onPause();
        watch.removeCallbacks(sessionTick);
        stopDiscoveryPolling();
        if (pcTab != null) pcTab.setActive(false);
        if (padWatch != null) padWatch.stop();
        if (padCard != null) padCard.dismiss();
        cancelPadStart();
        // Leaving the screen ends any wake wait: a game is never started from a stopped screen.
        if (phoneWake != null) phoneWake.cancel();
        if (events != null) {
            events.cancel();
            events = null;
        }
        // Whatever changed here (shapes, posters, a session ended) shows on the widgets.
        Widgets.refreshAll(this);
    }

    @Override
    protected void onDestroy() {
        if (phoneWake != null) phoneWake.cancel();
        if (findsSheet != null) findsSheet.dismiss();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- UI

    private void buildUi() {
        getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
        // Edge to edge at the bottom: the nav bar sits under the home gesture handle.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            getWindow().setNavigationBarContrastEnforced(false);
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        KynthosBlocks.page(root);
        // Keep clear of the status bar only.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            statusTop = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top;
            placeTop();
            return insets;
        });
        page = root;

        navBar = new NavBar(this, i -> {
            if (i == NavBar.slotOfTab(tab)) {
                refresh();
            } else {
                showTab(NavBar.SLOT_TAB[i]);
            }
        });

        navBar.allowRail();
        navBar.setTvVisible(TvPaired.isPaired(this));
        header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        root.addView(header, KynthosUi.matchWidth());
        KynthosBlocks.scene(root, header, KynthosScene.Time.DUSK);

        list = new RecyclerView(this);
        list.setLayoutParams(new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        list.setPadding(dp(9), dp(4), dp(9), dp(16));
        list.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        list.setClipToPadding(false);
        listFrame = new android.widget.FrameLayout(this);
        listFrame.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listFrame.addView(list);
        stateHost = new android.widget.FrameLayout(this);
        listFrame.addView(stateHost, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(listFrame);
        tvPanel = TabPanels.tv(this, api);
        tvPanel.setVisibility(View.GONE);
        root.addView(tvPanel);
        pcTab = new PcTab(this, api, () -> wake(() -> pcTab.refreshNow()), this::onTvPaired, () -> selectTab(TAB_TV));
        pcTab.view().setVisibility(View.GONE);
        root.addView(pcTab.view());
        padLauncher = buildPadLauncher();
        root.addView(padLauncher, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout wrapper = new FrameLayout(this);
        shell = new LinearLayout(this);
        shell.setBackgroundColor(KynthosUi.PAGE);
        arrangeShell();
        wrapper.addView(shell, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // The clock stays readable once the big picture has scrolled away under it.
        statusShade = new View(this);
        statusShade.setBackgroundColor(KynthosUi.PAGE);
        statusShade.setAlpha(0f);
        wrapper.addView(statusShade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0));
        FrameLayout overlay = new FrameLayout(this);
        wrapper.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        island = new LaptopIsland(this, overlay);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                PlayHero.parallax(heroParts, heroScroll());
                shadeStatus();
            }
        });
        setContentView(wrapper);
        showTab(TAB_PLAY);
    }

    /** The page beside or above the tabs; {@link #shell} holds both. */
    private LinearLayout page;
    private LinearLayout shell;
    private View statusShade;
    private int statusTop;

    /** Tabs along the foot, or down the side on a wide screen. */
    private void arrangeShell() {
        boolean rail = NavBar.isRail(this);
        navBar.arrange();
        shell.removeAllViews();
        shell.setOrientation(rail ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (rail) {
            shell.addView(navBar, new LinearLayout.LayoutParams(dp(NavBar.RAIL_DP), ViewGroup.LayoutParams.MATCH_PARENT));
            shell.addView(page, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        } else {
            shell.addView(page, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            shell.addView(navBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    /** True while the Play tab carries its own top: the picture runs up under the clock. */
    private boolean playCarriesTop() {
        return PhoneTheme.look() && tab == TAB_PLAY && !isControllerMode();
    }

    private void placeTop() {
        if (page == null) return;
        int top = playCarriesTop() ? 0 : statusTop;
        if (page.getPaddingTop() != top) page.setPadding(0, top, 0, 0);
        if (statusShade != null && statusShade.getLayoutParams().height != statusTop) {
            statusShade.getLayoutParams().height = statusTop;
            statusShade.requestLayout();
            if (playCarriesTop()) notifyList(); // the buttons on the picture move below the clock
        }
        shadeStatus();
    }

    private static final int GONE_FAR = 100_000;

    /** How far the picture at the top of the Play tab has been scrolled; {@link #GONE_FAR} once it is off the screen. */
    private int heroScroll() {
        View first = list.getChildCount() == 0 ? null : list.getChildAt(0);
        if (first == null) return 0;
        return list.getChildAdapterPosition(first) == 0 ? Math.max(0, -first.getTop()) : GONE_FAR;
    }

    private void shadeStatus() {
        if (statusShade == null || list == null) return;
        int y = heroScroll();
        View first = list.getChildCount() == 0 ? null : list.getChildAt(0);
        float far = y == GONE_FAR || first == null ? 0f : Math.max(0f, first.getHeight() - statusTop - dp(80));
        statusShade.setAlpha(playCarriesTop() ? Math.max(0f, Math.min(0.92f, (y - far) / dp(80))) : 0f);
    }

    /** Round 90: the TV tab exists only while a TV is paired; the Home card follows the same state. */
    private void syncTvTab() {
        boolean paired = TvPaired.isPaired(this);
        navBar.setTvVisible(paired);
        if (pcTab != null) pcTab.updateTvCard();
        if (!paired && tab == TAB_TV) showTab(TAB_HOME);
    }

    /** Called when the Home card's sheet has just paired a TV. */
    private void onTvPaired() {
        syncTvTab();
    }

    private void showTab(int requested) {
        int index = TvPaired.landingTab(requested, TvPaired.isPaired(this));
        int previous = tab;
        tab = index;
        if (isControllerMode()) {
            updateControllerMode();
            return;
        }
        navBar.setSelected(NavBar.slotOfTab(index));
        showHeader(index);
        applyPadWide();
        if (index == TAB_PLAY && listFrame.getVisibility() != View.VISIBLE) {
            playEnterUntil = android.os.SystemClock.uptimeMillis() + 500;
            notifyList();
        }
        listFrame.setVisibility(index == TAB_PLAY ? View.VISIBLE : View.GONE);
        stateHost.removeAllViews();
        list.setAlpha(1f);
        tvPanel.setVisibility(index == TAB_TV ? View.VISIBLE : View.GONE);
        pcTab.view().setVisibility(index == TAB_HOME ? View.VISIBLE : View.GONE);
        pcTab.setActive(index == TAB_HOME);
        // Not a controller screen: hide the launcher here. (Calling updateControllerMode() from here looped forever.)
        if (padLauncher != null) padLauncher.setVisibility(View.GONE);
        navBar.setVisibility(View.VISIBLE);
        if (previous != index) {
            View incoming = index == TAB_PLAY ? listFrame : index == TAB_TV ? tvPanel : pcTab.view();
            KynthosMotion.slideIn(incoming, index > previous);
        }
        if (index == TAB_PLAY) {
            GridLayoutManager grid = new GridLayoutManager(this, libraryColumns());
            LibraryAdapter adapter = new LibraryAdapter();
            grid.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
                @Override
                public int getSpanSize(int position) {
                    return adapter.isFullWidth(position) ? libraryColumns() : 1;
                }
            });
            list.setPadding(KynthosBlocks.cqw(this, 3.7f), 0, KynthosBlocks.cqw(this, 3.7f), dp(16));
            list.setLayoutManager(grid);
            // Item fades stuck half-way after turning the phone and left covers missing from the first row.
            list.setItemAnimator(null);
            list.setAdapter(adapter);
            renderLibraryState();
        }
        refresh();
    }

    /** Round 57 .head: the tab's name big on the left, round glass buttons on the right (power on TV, gear everywhere). */
    private void showHeader(int index) {
        header.removeAllViews();
        if (isControllerMode()) {
            header.setVisibility(View.GONE); // the controller launcher has the whole screen
            return;
        }
        header.setVisibility(playCarriesTop() ? View.GONE : View.VISIBLE);
        placeTop();
        if (playCarriesTop()) {
            notifyList(); // its buttons sit on the picture, in the list
            return;
        }
        header.setPadding(0, 0, 0, 0);
        String title = NavBar.LABELS[NavBar.slotOfTab(index)];
        java.util.List<View> buttons = new java.util.ArrayList<>();
        if (index == TAB_TV) {
            buttons.add(feelChip());
            buttons.add(tvPowerButton());
        }
        ring = null;
        if (index == TAB_PLAY && !LaptopIsland.useIsland(this)) {
            ring = new LaptopRing(this, laptopInfo(), v -> openReadySheet());
            buttons.add(ring);
        }
        buttons.add(settingsButton());
        LinearLayout h = KynthosBlocks.header(this, title, false, buttons.toArray(new View[0]));
        header.addView(h, KynthosUi.matchWidth());
        pcChipDot = null;
        List<KynthosPcs.Pc> pcs = KynthosPcs.list(this);
        if ((index == TAB_PLAY || index == TAB_HOME) && PcsLogic.shouldShowPlayChip(pcs.size())) {
            LinearLayout chip = buildPcChip(KynthosPcs.inUse(this));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            cp.gravity = android.view.Gravity.START;
            cp.setMarginStart(KynthosBlocks.cqw(this, 5));
            cp.setMarginEnd(KynthosBlocks.cqw(this, 5));
            cp.bottomMargin = dp(10);
            header.addView(chip, cp);
        }
        paintStatus();
    }

    /** Round 131: the PC's state, the PC switch and Settings, on the picture. */
    private View playTop() {
        LinearLayout row = KynthosUi.row(this);
        row.setPadding(dp(16), 0, dp(16), 0);
        LaptopStatus.Info info = laptopInfo();
        ring = null;
        pcChipDot = null;
        statusWords = null;
        if (LaptopIsland.useIsland(this)) {
            LinearLayout chip = KynthosUi.row(this);
            chip.setBackground(KynthosUi.rounded(KynthosUi.ON_ART, 0, 99, this));
            chip.setPadding(dp(12), 0, dp(14), 0);
            chip.setMinimumHeight(dp(42));
            chip.addView(KynthosBlocks.icon(this, PcWord.kindIcon(this), 4.4f, KynthosUi.TEXT));
            statusDot = new android.graphics.drawable.GradientDrawable();
            statusDot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            View dot = new View(this);
            dot.setBackground(statusDot);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(8), dp(8));
            dl.setMargins(dp(8), 0, dp(7), 0);
            chip.addView(dot, dl);
            statusWords = KynthosUi.text(this, "", 13, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
            chip.addView(statusWords);
            chip.setOnClickListener(v -> openReadySheet());
            KynthosViews.focusable(chip);
            KynthosMotion.press(chip);
            row.addView(chip);
        } else {
            ring = new LaptopRing(this, info, v -> openReadySheet());
            row.addView(ring);
        }
        LinearLayout middle = KynthosUi.row(this);
        if (PcsLogic.shouldShowPlayChip(KynthosPcs.list(this).size())) {
            LinearLayout pcs = buildPcChip(KynthosPcs.inUse(this));
            pcs.setBackground(KynthosUi.rounded(KynthosUi.ON_ART, 0, 99, this));
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
            pp.setMarginStart(dp(8));
            pp.setMarginEnd(dp(8));
            middle.addView(pcs, pp);
        }
        row.addView(middle, KynthosUi.grow());
        row.addView(settingsButton());
        paintStatus();
        return row;
    }

    private TextView statusWords;
    private android.graphics.drawable.GradientDrawable statusDot;

    /** Round 93 option A: 40 dp glass pill under "Play" when 2+ PCs are paired. */
    private LinearLayout buildPcChip(KynthosPcs.Pc inUse) {
        LinearLayout chip = KynthosUi.row(this);
        chip.setPadding(dp(12), 0, dp(12), 0);
        chip.setBackground(PhoneTheme.isV79(this)
                ? KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, 20, this)
                : KynthosUi.rounded(KynthosBlocks.GLASS, KynthosBlocks.LINE, 20, this));

        View dot = new View(this);
        android.graphics.drawable.GradientDrawable dotBg = new android.graphics.drawable.GradientDrawable();
        dotBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dotBg.setColor(LaptopIsland.toneColor(laptopInfo().tone));
        dot.setBackground(dotBg);
        pcChipDot = dotBg;
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(8));
        chip.addView(dot, dotLp);

        String label = index0AllPcs() ? "All PCs" : inUse != null ? inUse.name : pcName();
        TextView name = KynthosUi.text(this, label, 14, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        name.setMaxWidth(KynthosBlocks.cqw(this, playCarriesTop() ? 20 : 60));
        chip.addView(name, KynthosUi.wrap());

        View arrow = new KynthosBlocks.IconView(this, KynthosBlocks.Icon.CHEVRON_DOWN, dp(16), KynthosUi.MUTED);
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        arrowLp.setMarginStart(dp(6));
        chip.addView(arrow, arrowLp);

        chip.setContentDescription("Switch PC: " + label);
        KynthosViews.focusable(chip);
        KynthosMotion.press(chip);
        chip.setOnClickListener(v -> openPcsSheet());
        return chip;
    }

    /** True while Play shows every PC's games (the "All PCs" choice, 2 or more PCs, on the Play tab). */
    private boolean index0AllPcs() {
        return tab == TAB_PLAY && KynthosPcs.allPcs(this);
    }

    private final java.util.Map<String, KynthosApi> otherPcApis = new java.util.HashMap<>();

    /** The api of the PC a game lives on: this one's, or another PC's for a game that only that PC has. */
    private KynthosApi apiFor(KynthosApi.LibraryEntry game) {
        if (game.pc_ids == null) return api;
        String pc = MergedLibrary.pcToOpen(game, activePcId);
        if (pc == null || pc.equals(activePcId)) return api;
        KynthosApi other = otherPcApis.get(pc);
        if (other == null) {
            KynthosConfig cfg = KynthosConfig.loadForPc(this, pc);
            if (cfg == null) return api;
            other = new KynthosApi(cfg);
            otherPcApis.put(pc, other);
        }
        return other;
    }

    /** This PC's games plus every other paired PC's, merged (a PC that does not answer is left out). */
    private List<KynthosApi.LibraryEntry> mergeAllPcs(List<KynthosApi.LibraryEntry> mine) {
        List<MergedLibrary.PcGames> lists = new ArrayList<>();
        lists.add(new MergedLibrary.PcGames(activePcId, mine));
        for (KynthosPcs.Pc pc : KynthosPcs.list(this)) {
            if (pc.id.equals(activePcId)) continue;
            KynthosConfig cfg = KynthosConfig.loadForPc(this, pc.id);
            if (cfg == null) continue;
            try {
                lists.add(new MergedLibrary.PcGames(pc.id, new KynthosApi(cfg).optional().library()));
            } catch (Exception ignored) {
                // That PC is asleep or away: its games simply are not in the list.
            }
        }
        return MergedLibrary.merge(lists);
    }

    private java.util.Map<String, String> pcNames() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        for (KynthosPcs.Pc pc : KynthosPcs.list(this)) m.put(pc.id, pc.name);
        return m;
    }

    private void openPcsSheet() {
        boolean known = libraryLoaded && pcAnswered && !libraryLoadFailed;
        int count = 0;
        if (known) {
            for (KynthosApi.LibraryEntry g : library) {
                if (!KynthosLaunch.isDesktopEntry(g)) count++;
            }
        }
        PcsSheet.open(this, laptopInfo(), known, count,
                pc -> {
                    pendingToast = PcsLogic.nowUsingMessage(pc.name);
                    recreate();
                },
                () -> AddPcSheet.open(this),
                tab == TAB_PLAY ? () -> {
                    KynthosPcs.setAllPcs(this, true);
                    pendingToast = "Showing every PC's games";
                    recreate();
                } : null);
    }

    /** Round 62: "Feel: Light" in the TV header, left of the power key; it opens Remote feel. */
    private View feelChip() {
        RemoteFeel feel = new RemoteFeel(this);
        TextView chip = KynthosBlocks.text(this, "", 3.1f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        chip.setTag(KynthosBlocks.CHIP_TAG);
        chip.setGravity(android.view.Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setPadding(KynthosBlocks.cqw(this, 2.8f), KynthosBlocks.cqw(this, 1.8f), KynthosBlocks.cqw(this, 2.8f), KynthosBlocks.cqw(this, 1.8f));
        chip.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 5, this));
        chip.setContentDescription("Remote feel");
        paintFeelChip(chip, RemoteFeelSheet.levelLabel(feel.level()));
        KynthosViews.focusable(chip);
        chip.setOnClickListener(v -> RemoteFeelSheet.open(this, feel, v, label -> paintFeelChip(chip, label)));
        return chip;
    }

    private static void paintFeelChip(TextView chip, String level) {
        android.text.SpannableString s = new android.text.SpannableString("Feel: " + level);
        s.setSpan(new android.text.style.ForegroundColorSpan(KynthosUi.TEXT), 6, s.length(), 0);
        s.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 6, s.length(), 0);
        chip.setText(s);
    }

    /** The TV tab's header power: the same Power key as the remote (it flips the TV between on and standby). */
    private View tvPowerButton() {
        View box = KynthosBlocks.iconButton(this, KynthosBlocks.icon(this, KynthosBlocks.Icon.POWER, 4.6f, KynthosUi.TEXT), "TV power", v -> {
            new RemoteFeel(this).play(v, RemoteFeel.Kind.THUD);
            TvRemotes.get(this).sendKey(TvRemote.Key.POWER, (ok, problem) ->
                    KynthosTasks.toast(this, problem != null ? problem : "TV power"));
        });
        return box;
    }

    /** The gear: Settings (round 56 retired the ⋮ menu). Only TV keeps its own small menu. */
    private View settingsButton() {
        if (OnlyTv.isOn(this)) return OnlyTvMenu.button(this);
        return KynthosBlocks.iconButton(this, KynthosBlocks.icon(this, KynthosBlocks.Icon.GEAR, 4.8f, KynthosUi.TEXT), "Settings",
                v -> startActivity(new Intent(this, SettingsActivity.class)));
    }

    /**
     * Asks the PC what is streaming. When that changes, the tab on screen and
     * every widget redraw, so the LIVE badges and Resume buttons follow at once.
     */
    private void checkSession() {
        KynthosTasks.run(this, () -> {
            try {
                return new Object[]{api.session()};
            } catch (Exception e) {
                return null; // out of reach: keep what is shown
            }
        }, r -> {
            if (r == null) return;
            KynthosApi.CurrentSession now = (KynthosApi.CurrentSession) r[0];
            if (sameApp(now, session)) {
                session = now; // same stream; its minutes moved on
                return;
            }
            if (now == null) PlayOnTv.clear(); // the game ended wherever it was playing
            session = now;
            Widgets.refreshAll(this);
            if (tab == TAB_PLAY) notifyList();
            else if (tab == TAB_HOME && pcTab != null) pcTab.refreshNow();
        });
    }

    private static boolean sameApp(KynthosApi.CurrentSession a, KynthosApi.CurrentSession b) {
        if (a == null || b == null) return a == b;
        return a.app_uuid != null && a.app_uuid.equals(b.app_uuid) && java.util.Objects.equals(a.device, b.device)
                && Widgets.connected(a) == Widgets.connected(b);
    }

    /** True while something runs on the PC, or the TV plays a game handed over from the phone. */
    private boolean isRunning() {
        return session != null || PlayOnTv.appUuid() != null;
    }

    /** The app that runs now (on the TV when handed over, else what streams), or null. */
    private String runningUuid() {
        String tvApp = PlayOnTv.appUuid();
        if (tvApp != null && session != null && !tvApp.equals(session.app_uuid)) {
            PlayOnTv.clear(); // another game runs now: the old hand-off is over
            tvApp = null;
        }
        return tvApp != null ? tvApp : session != null ? session.app_uuid : null;
    }

    /** The name of what runs now: its library title, else the host's name for it. */
    private String runningTitle() {
        String uuid = runningUuid();
        for (KynthosApi.LibraryEntry g : library) {
            if (uuid != null && uuid.equals(g.apollo_uuid)) return KynthosLaunch.shownName(g);
        }
        for (KynthosApi.ApolloApp app : apps) {
            if (uuid != null && uuid.equals(app.uuid)) return KynthosLaunch.shownName(app.display_name, app.name);
        }
        return session != null && session.app_name != null ? session.app_name : "the game";
    }

    /** True while this Apollo app is the one streaming. */
    private boolean isLive(String appUuid) {
        return session != null && appUuid != null && appUuid.equals(session.app_uuid);
    }

    /** Takes the running stream over on this phone, in the shape it runs in. */
    private void resumeHere() {
        KynthosApi.CurrentSession s = session;
        ScreenLost.guardResume(this, s.app_uuid, s.app_name, KynthosLaunch.isDesktop(s.app_name),
                () -> startActivity(KynthosLaunch.intent(this, hostUuid, s.app_uuid, s.app_name, s.orientation)));
    }

    /** A wider grid when the phone is held sideways. */
    private int libraryColumns() {
        android.content.res.Configuration config = getResources().getConfiguration();
        boolean padSideways = padWatch != null && padWatch.isConnected()
                && config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        return PadMode.libraryColumns(config.screenWidthDp - (NavBar.isRail(this) ? NavBar.RAIL_DP : 0));
    }

    /** Set when the PC is there but shows a new security key (the PC's name, "" when unnamed); null otherwise. */
    private String newKeyPcName;

    /**
     * The certificate was refused: ask the PC who it is (unauthenticated hello, which carries nothing
     * secret and is never trusted). Returns the PC's name when it is the PC we paired with but its
     * certificate changed, else null. Runs off the main thread.
     */
    private String newKeyPcName() {
        KynthosConfig c = KynthosConfig.load(this);
        if (c == null) return null;
        try {
            KynthosApi.Hello h = KynthosApi.helloTyped(c.host, c.port);
            if (!KeyChange.isNewKey(c.hostId, c.fp, c.lanFp, h.hostId, h.fp)) return null;
            return c.name;
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The library, asked for once more when nothing answered: a phone that just woke has no Wi-Fi for a moment, and one
     * lost try would say "Your PC is asleep" about a PC that is on.
     */
    private static List<KynthosApi.LibraryEntry> libraryTwice(KynthosApi api) throws Exception {
        try {
            return api.library();
        } catch (KynthosApi.ApiException e) {
            throw e;
        } catch (Exception e) {
            if (LanRoute.isPinFailure(e) || KynthosPcState.reach(e) == KynthosPcState.Reach.ANSWERED_BUT_FAILED) throw e;
            Thread.sleep(1200);
            return api.library();
        }
    }

    private void refresh() {
        // The controller launcher is made of the library.
        int what = isControllerMode() ? TAB_PLAY : tab;
        switch (what) {
            case TAB_HOME:
                if (pcTab != null) pcTab.refreshNow();
                break;
            case TAB_PLAY:
                refreshDiscovery();
                KynthosTasks.run(this, () -> {
                    List<KynthosApi.LibraryEntry> games = null;
                    boolean answeredButFailed = false;
                    String newKeyPc = null;
                    try {
                        games = libraryTwice(api);
                    } catch (KynthosApi.ApiException e) {
                        if (e.status == 401) throw e;
                        answeredButFailed = KynthosPcState.reach(e) == KynthosPcState.Reach.ANSWERED_BUT_FAILED;
                        if (LanRoute.REASON_PIN.equals(e.reason)) newKeyPc = newKeyPcName();
                    } catch (Exception e) {
                        // Not answering: the saved games below, dimmed, with the page that says why.
                        // An unreadable reply is an answer from an awake PC: "Could not load", never Wake.
                        answeredButFailed = KynthosPcState.reach(e) == KynthosPcState.Reach.ANSWERED_BUT_FAILED;
                        if (LanRoute.isPinFailure(e)) newKeyPc = newKeyPcName();
                    }
                    if (games == null) {
                        return new Object[]{PcMemory.savedLibrary(this), new ArrayList<KynthosApi.ApolloApp>(), null,
                                Boolean.valueOf(answeredButFailed), Boolean.valueOf(answeredButFailed), null, null,
                                newKeyPc, null};
                    }
                    PcMemory.saveLibrary(this, games);
                    StreamChoice.syncServerProfiles(this, games);
                    List<KynthosApi.LibraryEntry> mineOnly = games;
                    if (KynthosPcs.allPcs(this)) games = mergeAllPcs(games);
                    // The game list came back, so the PC app is up. These three also ask the streaming host: short
                    // reads, so a wedged host cannot hold the screen on "Loading your games..." for minutes.
                    KynthosApi optional = api.optional();
                    List<KynthosApi.ApolloApp> others = new ArrayList<>();
                    try {
                        for (KynthosApi.ApolloApp app : optional.apolloApps()) {
                            if (!app.linked && !HostApps.isHidden(app.name)) others.add(app);
                        }
                    } catch (Exception ignored) {
                        // An older Kynthos: games only.
                    }
                    KynthosApi.CurrentSession now = null;
                    try {
                        now = optional.session();
                    } catch (Exception ignored) {
                        // Nothing marked LIVE until the PC answers.
                    }
                    KynthosApi.History played = null;
                    try {
                        played = optional.history(HISTORY_FOR_SORT);
                    } catch (Exception ignored) {
                        // No play history: Recent and Most played fall back to A to Z.
                    }
                    List<KynthosApi.LibraryCollection> colls = new ArrayList<>();
                    try {
                        List<KynthosApi.LibraryCollection> fetched = optional.collections();
                        if (fetched != null) colls = fetched;
                    } catch (Exception ignored) {
                        // Older PC or transient failure: no collection chips.
                    }
                    return new Object[]{games, others, now, Boolean.TRUE, Boolean.FALSE, played, mineOnly, null, colls};
                }, r -> {
                    newKeyPcName = (String) r[7];
                    session = (KynthosApi.CurrentSession) r[2];
                    pcAnswered = (Boolean) r[3];
                    libraryLoadFailed = (Boolean) r[4];
                    libraryLoaded = true;
                    if (pcAnswered) PcMemory.markSeen(this);
                    library.clear();
                    @SuppressWarnings("unchecked") List<KynthosApi.LibraryEntry> games = (List<KynthosApi.LibraryEntry>) r[0];
                    if (r[5] != null) {
                        playHistory = (KynthosApi.History) r[5];
                        PcMemory.saveHistory(this, playHistory);
                    }
                    library.addAll(PlaySort.sorted(games, playHistory, playSort));
                    if (r[8] != null) {
                        collections.clear();
                        @SuppressWarnings("unchecked") List<KynthosApi.LibraryCollection> fetchedColls = (List<KynthosApi.LibraryCollection>) r[8];
                        collections.addAll(fetchedColls);
                    }
                    apps.clear();
                    @SuppressWarnings("unchecked") List<KynthosApi.ApolloApp> others = (List<KynthosApi.ApolloApp>) r[1];
                    apps.addAll(others);
                    showHeader(tab);
                    notifyList();
                    renderLibraryState();
                    openPendingSheet();
                    // The controller launcher was fed before the library arrived: give it the games now.
                    if (padLauncher != null && padLauncher.getVisibility() == View.VISIBLE) {
                        padLauncher.setGames(library, pcAnswered && !isAsleep());
                    }
                });
                break;
            default:
                break;
        }
    }

    private void notifyList() {
        if (list.getAdapter() instanceof LibraryAdapter) {
            ((LibraryAdapter) list.getAdapter()).reload();
        } else if (list.getAdapter() != null) {
            list.getAdapter().notifyDataSetChanged();
        }
        paintStatus();
    }

    private void refreshDiscovery() {
        if (api == null || discoveryUnsupported) return;
        final String pc = activePcId;
        KynthosTasks.runQuiet(this, () -> GameFindsClient.getFound(api, pc), state -> {
            if (!java.util.Objects.equals(pc, activePcId)) return;
            if (state == null) {
                discoveryUnsupported = true;
                foundState = null;
                stopDiscoveryPolling();
            } else {
                discoveryUnsupported = false;
                foundState = state;
                updateDiscoveryPolling();
            }
            if (tab == TAB_PLAY) {
                notifyList();
                renderLibraryState();
            }
        }, null);
    }

    private void updateDiscoveryPolling() {
        watch.removeCallbacks(discoveryPollTick);
        if (tab == TAB_PLAY && !discoveryUnsupported && GameFinds.hasActiveAdds(foundState)) {
            watch.postDelayed(discoveryPollTick, DISCOVERY_POLL_MS);
        }
    }

    private void stopDiscoveryPolling() {
        watch.removeCallbacks(discoveryPollTick);
    }

    private GameFindsCard.Actions discoveryActions() {
        return new GameFindsCard.Actions() {
            @Override
            public void onAdd(GameFinds.Find find) {
                if (find != null) startAdding(find.id, find.title);
            }

            @Override
            public void onNotNow(GameFinds.Find find) {
                if (find == null || api == null) return;
                final String pc = activePcId;
                KynthosTasks.run(KynthosActivity.this, () -> GameFindsClient.notNow(api, pc, find.id), state -> {
                    if (state == null) discoveryUnsupported = true;
                    else foundState = state;
                    updateDiscoveryPolling();
                    notifyList();
                    renderLibraryState();
                });
            }

            @Override
            public void onNeverAsk(GameFinds.Find find) {
                if (find == null || api == null) return;
                final String pc = activePcId;
                KynthosTasks.run(KynthosActivity.this, () -> GameFindsClient.neverAsk(api, pc, find.id), state -> {
                    if (state == null) discoveryUnsupported = true;
                    else foundState = state;
                    updateDiscoveryPolling();
                    notifyList();
                    renderLibraryState();
                    KynthosTasks.toast(KynthosActivity.this, "Hidden. You can restore it in Settings, Games.");
                });
            }

            @Override
            public void onSetupHost() {
                HardwareActivity.open(KynthosActivity.this, HardwareActivity.HEALTH, activePcId);
            }

            @Override
            public void onPlayReady(GameFinds.AddProgress progress) {
                playReadyGame(progress);
            }

            @Override
            public void onRetryFailed(GameFinds.AddProgress progress) {
                if (progress != null) startAdding(progress.id, progress.title);
            }

            @Override
            public void onDismissAdd(String id) {
                if (id != null) {
                    dismissedAddIds.add(id);
                    notifyList();
                    renderLibraryState();
                }
            }
        };
    }

    private void startAdding(String id, String title) {
        if (api == null || GameFinds.isBlank(id)) return;
        KynthosTasks.run(this, () -> GameFindsClient.addFound(api, id), outcome -> {
            switch (outcome.kind) {
                case ADDING:
                    GameFinds.AddProgress p = new GameFinds.AddProgress();
                    p.id = id;
                    p.title = title;
                    p.step = GameFinds.STEP_HOST;
                    p.message = "Adding to streaming host...";
                    foundState = GameFinds.applyProgress(foundState, p);
                    dismissedAddIds.remove(id);
                    GameFindsClient.rememberFound(activePcId, foundState);
                    updateDiscoveryPolling();
                    notifyList();
                    break;
                case NO_HOST:
                    if (foundState != null) foundState.host_ready = false;
                    KynthosBlocks.toast(this, outcome.message, NoticeLogic.Kind.ERROR, null, null);
                    notifyList();
                    break;
                case NOT_FOUND:
                    KynthosBlocks.toast(this, outcome.message, NoticeLogic.Kind.ERROR, null, null);
                    refreshDiscovery();
                    break;
                case UNSUPPORTED:
                    discoveryUnsupported = true;
                    foundState = null;
                    stopDiscoveryPolling();
                    notifyList();
                    break;
                default:
                    KynthosBlocks.toast(this, outcome.message, NoticeLogic.Kind.ERROR, null, null);
                    break;
            }
        });
    }

    private void playReadyGame(GameFinds.AddProgress progress) {
        if (progress == null || GameFinds.isBlank(progress.game_key)) return;
        for (KynthosApi.LibraryEntry g : library) {
            if (progress.game_key.equals(g.game_key)) {
                KynthosLaunch.launch(this, api, hostUuid, g, g.orientation == null ? "landscape" : g.orientation, false);
                return;
            }
        }
        KynthosTasks.run(this, () -> api.library(), games -> {
            if (games != null) {
                for (KynthosApi.LibraryEntry g : games) {
                    if (progress.game_key.equals(g.game_key)) {
                        KynthosLaunch.launch(this, api, hostUuid, g, g.orientation == null ? "landscape" : g.orientation, false);
                        refresh();
                        return;
                    }
                }
            }
            PhoneGameActivity.open(this, progress.game_key);
        });
    }

    private int dp(int v) {
        return KynthosViews.dp(this, v);
    }

    // ---------------------------------------------------------------- Library

    /**
     * Library: "Apps" (Desktop and the other Apollo apps, as the stream engine's app grid
     * had them) above "Games" (Kynthos's library). Tap plays; long-press opens
     * the game sheet, or for an app the shape choice.
     */
    /**
     * Mouse (Your PC): the Windows desktop with the touchpad mouse mode, so the phone works as the laptop's
     * trackpad. The mode is the natural trackpad (mode 2) and is remembered, like the panel's Mouse tile.
     */
    private void openDesktopAsMouse(boolean live) {
        app.kynthos.stream.profiles.ProfilesManager.getInstance()
                .getOverlayingSharedPreferences(this)
                .edit()
                .putString("mouse_mode_list", String.valueOf(MouseModeLogic.MODE_TRACKPAD_NATURAL))
                .putBoolean("checkbox_remember_mouse_mode", true)
                .apply();
        if (live) resumeHere();
        else KynthosLaunch.openDesktop(this, api, hostUuid);
    }

    /** Round 88: whether the laptop's own speakers stay silent in a stream (null until the laptop has said). */
    private Boolean muteWhileStreaming;
    private boolean muteLoading;
    private static final long MUTE_RETRY_MS = 10_000;

    /** Asks the laptop once for the mute switch; the chips redraw when it answers. */
    private void loadMuteState() {
        if (muteLoading || muteWhileStreaming != null || !pcAnswered) return;
        muteLoading = true;
        KynthosTasks.run(this, () -> {
            try {
                return new KynthosApi.PcAudio[]{api.optional().audio()};
            } catch (Exception e) {
                return new KynthosApi.PcAudio[]{null};
            }
        }, r -> {
            if (r[0] != null) {
                muteWhileStreaming = r[0].mute_while_streaming;
                notifyList();
            }
        });
        watch.postDelayed(() -> muteLoading = false, MUTE_RETRY_MS);
    }

    /** Start the evening: wake the laptop, and switch the TV on when it is in standby. */
    private void startTheEvening() {
        if (!pcAnswered) wake(() -> { pcTab.refreshNow(); notifyList(); });
        TvRemotes.get(this).status((st, problem) -> runOnUiThread(() -> {
            if (st != null && st.state == TvRemote.State.ON) {
                KynthosTasks.toast(this, PcWord.word(this, pcAnswered ? "Laptop and TV are already on" : "TV is already on, waking the laptop"));
                return;
            }
            TvRemotes.get(this).sendKey(TvRemote.Key.POWER, (ok, err) -> runOnUiThread(() ->
                    KynthosTasks.toast(this, err != null ? err : PcWord.word(this, pcAnswered ? "TV is waking up" : "Laptop and TV are waking up"))));
        }));
    }

    /** Sleep the laptop only (the same call as the power sheet's Sleep). */
    private void sleepLaptop() {
        KynthosTasks.run(this, () -> api.power("sleep", null), r -> KynthosTasks.toast(this, PcWord.word(this, "The laptop is going to sleep")));
    }

    /** Sleep both: asks first, then puts the laptop to sleep and the TV in standby. */
    private void sleepBoth() {
        KynthosBlocks.confirm(this, PcWord.word(this, "Sleep the laptop and the TV?"), "A running game is closed first. You can wake them again from here.",
                "Cancel", "Sleep both", () -> {
                    if (session != null) KynthosTasks.run(this, () -> { api.endSession(); return null; }, r -> { });
                    sleepLaptop();
                    TvRemotes.get(this).status((st, problem) -> runOnUiThread(() -> {
                        if (st != null && st.state == TvRemote.State.ON) {
                            TvRemotes.get(this).sendKey(TvRemote.Key.POWER, (ok, err) -> { });
                        }
                    }));
                }).show();
    }

    /** The switch: keeps the laptop's own speakers silent while a stream plays (the host's virtual sink). */
    private void toggleMute() {
        if (muteWhileStreaming == null) {
            KynthosTasks.toast(this, PcWord.word(this, "The laptop has not answered yet"));
            return;
        }
        boolean want = !muteWhileStreaming;
        KynthosTasks.run(this, () -> api.setAudio(want), r -> {
            muteWhileStreaming = r.mute_while_streaming;
            notifyList();
            KynthosTasks.toast(this, PcWord.word(this, r.mute_while_streaming ? "Laptop speakers stay silent while you play" : "The laptop plays the sound too"));
        });
    }

    // ---------------------------------------------------------------- Laptop status (round 88)

    /** How long the laptop took to answer the last status ask, or null when not measured. */
    private volatile Integer pingMs;
    /** What the streaming host last said about itself; null until the laptop has said. */
    private volatile Boolean hostAnswering;
    private LaptopIsland island;
    private LaptopRing ring;
    private android.graphics.drawable.GradientDrawable pcChipDot;
    private PlayHero.Parts heroParts;

    /** Asks the laptop's status, timing the answer; a laptop that does not answer is left to the page's own checks. */
    private void pingStatus() {
        KynthosTasks.run(this, () -> {
            long start = System.nanoTime();
            try {
                KynthosApi.Status s = api.status();
                pingMs = (int) Math.max(1, (System.nanoTime() - start) / 1_000_000L);
                hostAnswering = s.apollo_reachable;
                hostUuid = s.host_uuid == null ? "" : s.host_uuid;
                StreamProfile.remember(this, api.config(), s);
                return s;
            } catch (KynthosApi.ApiException e) {
                if (e.status == 401) throw e;
                return null;
            } catch (Exception e) {
                return null;
            }
        }, s -> {
            if (s != null) noteAnswered(s);
            paintStatus();
        });
    }

    private boolean onEthernet() {
        return RouteChip.onEthernet(this);
    }

    private LaptopStatus.Holder holder() {
        return LaptopStatus.holder(session != null, session != null && Widgets.connected(session),
                session == null ? null : session.device, PlayOnTvFlow.phoneName(this), PlayOnTv.appUuid() != null);
    }

    /** What the laptop is doing now, in words, for the island, the ring, the hero and the sheet. */
    private LaptopStatus.Info laptopInfo() {
        boolean waking = phoneWake != null && phoneWake.isWaiting();
        LaptopStatus.Holder held = holder();
        LaptopStatus.State state = LaptopStatus.state(waking, pcAnswered, isAsleep(), hostAnswering, held);
        boolean known = pcAnswered && state != LaptopStatus.State.WAKING;
        String route = LaptopStatus.route(KynthosWake.onHomeNetwork(this), onEthernet());
        // The picture the next stream would get ("Wi-Fi · 1080p 60"). The status call's time is not shown: it measures
        // the app's own request, not the network, and a big number there only worries people.
        try {
            StreamResolver.Result r = StreamResolver.resolve(this, null);
            if (r != null && r.step != null) route = route + " · " + r.step.label().replace("Native ", "").replace(" · ", " ");
        } catch (RuntimeException ignored) {
            // the route alone is still right
        }
        return LaptopStatus.describe(state, known ? route : "", null, session == null ? null : session.device);
    }

    /** Redraws the island and the ring from the current state. */
    private void paintStatus() {
        if (api == null || island == null) return;
        LaptopStatus.Info info = laptopInfo();
        boolean onPlay = tab == TAB_PLAY && !isControllerMode();
        island.update(info, onPlay && !PhoneTheme.look() && LaptopIsland.useIsland(this));
        if (statusWords != null) {
            statusWords.setText(info.island.replace(" · ", ", "));
            ((View) statusWords.getParent()).setContentDescription("PC status: " + info.title);
            statusDot.setColor(LaptopIsland.toneColor(info.tone));
        }
        if (ring != null) ring.set(info);
        if (pcChipDot != null) pcChipDot.setColor(LaptopIsland.toneColor(info.tone));
    }

    private void openReadySheet() {
        ReadySheet.open(this, api, laptopInfo(), new ReadySheet.Actions() {
            @Override
            public void onFix(LaptopStatus.Fix fix) {
                fixLaptop(fix, null);
            }

            @Override
            public void onSleep() {
                sleepLaptop();
            }
        });
    }

    /**
     * The fix button of a state. {@code thenPlay} (may be null) is the game to start once a woken laptop answers
     * ("Wake and play").
     */
    private void fixLaptop(LaptopStatus.Fix fix, KynthosApi.LibraryEntry thenPlay) {
        switch (fix) {
            case WAKE:
                wake(() -> {
                    pcTab.refreshNow();
                    notifyList();
                    if (thenPlay != null) playAfterWake(thenPlay);
                });
                break;
            case CHECK_AGAIN:
                tryAgain();
                pingStatus();
                break;
            case STOP_ON_TV:
                stopOnTv();
                break;
            default:
                if (session != null) resumeHere(); // Resume and Take over both join the running stream here
                break;
        }
        paintStatus();
    }

    /** Stop on the TV: the TV goes home and the game is closed on the PC. */
    private void stopOnTv() {
        PlayOnTvFlow.stop(this, () -> {
            notifyList();
            KynthosTasks.run(this, () -> { api.endSession(); return null; }, r -> checkSession());
        });
    }

    /** Closes what runs on the PC without going into the stream, after an "are you sure". */
    private void confirmQuit(boolean desktop, String name) {
        LeftRunning.Kind kind = LeftRunning.kind(isRunning(), pcAnswered, holder());
        boolean onTv = kind == LeftRunning.Kind.ON_TV;
        Runnable end = () -> KynthosTasks.run(this, () -> { api.endSession(); return null; }, r -> {
            KynthosBlocks.toast(this, PcWord.word(this, LeftRunning.done(desktop, name)));
            checkSession();
        });
        KynthosBlocks.confirm(this, LeftRunning.confirmTitle(desktop, name), PcWord.word(this, LeftRunning.confirmBody(desktop, name, kind)),
                "Keep it", LeftRunning.confirmYes(desktop), onTv ? () -> PlayOnTvFlow.stop(this, end) : end).show();
    }

    private String leftLine() {
        return LeftRunning.leftLine(LeftStream.leftAt(this, runningUuid()), System.currentTimeMillis());
    }

    /** The hero's TV button: a running game moves over, any other starts there. */
    private void heroToTv(KynthosApi.LibraryEntry hero) {
        KynthosApi.CurrentSession s = session;
        if (s != null && s.app_uuid != null && s.app_uuid.equals(hero.apollo_uuid) && holder() == LaptopStatus.Holder.THIS_PHONE) {
            PlayOnTvFlow.moveToTv(this, s.app_uuid, s.app_name, this::notifyList);
        } else {
            PlayOnTvFlow.playOnTv(this, hero.apollo_uuid, hero.title, this::notifyList);
        }
    }

    /** The chips under the hero: Desktop, Mouse, Start the evening, Sleep, Laptop muted. */
    private PlayChips.Actions chipActions() {
        return new PlayChips.Actions() {
            @Override
            public void desktop() {
                if (isDesktopLive()) resumeHere();
                else KynthosLaunch.openDesktop(KynthosActivity.this, api, hostUuid);
            }

            @Override
            public void mouse() {
                openDesktopAsMouse(isDesktopLive());
            }

            @Override
            public void evening() {
                startTheEvening();
            }

            @Override
            public void sleepLaptop() {
                KynthosActivity.this.sleepLaptop();
            }

            @Override
            public void sleepBoth() {
                KynthosActivity.this.sleepBoth();
            }

            @Override
            public void mute() {
                toggleMute();
            }

            @Override
            public void pickForMe() {
                PickSheet.open(KynthosActivity.this, pickHost());
            }
        };
    }

    /** "Pick for me": the sheet reads the Play tab as it is and plays through the same ways. */
    private PickSheet.Host pickHost() {
        return new PickSheet.Host() {
            @Override
            public List<KynthosApi.LibraryEntry> games() {
                return new ArrayList<>(library);
            }

            @Override
            public KynthosApi.History history() {
                return playHistory != null ? playHistory : PcMemory.savedHistory(KynthosActivity.this);
            }

            @Override
            public List<KynthosApi.LibraryCollection> collections() {
                return collections;
            }

            @Override
            public String runningUuid() {
                return pcAnswered ? KynthosActivity.this.runningUuid() : null;
            }

            @Override
            public boolean pcAnswered() {
                return pcAnswered;
            }

            @Override
            public boolean canWake() {
                return isAsleep();
            }

            @Override
            public KynthosApi apiFor(KynthosApi.LibraryEntry game) {
                return KynthosActivity.this.apiFor(game);
            }

            @Override
            public void play(KynthosApi.LibraryEntry game) {
                String running = runningUuid();
                if (game.pc_ids != null) {
                    openGame(game); // All PCs: the game's page knows which PC to play from
                } else if (!pcAnswered) {
                    if (isAsleep()) wake(() -> playAfterWake(game));
                    else PhoneWake.notice(KynthosActivity.this, KynthosPcState.NOT_ANSWERING_TOAST);
                } else if (running != null && running.equals(game.apollo_uuid)) {
                    resumeHere();
                } else if (running != null) {
                    PhoneGameActivity.open(KynthosActivity.this, game.game_key); // it offers to resume or quit the other
                } else {
                    KynthosLaunch.launch(KynthosActivity.this, api, hostUuid, game,
                            game.orientation == null ? "landscape" : game.orientation, false);
                }
            }

            @Override
            public void playOnTv(KynthosApi.LibraryEntry game) {
                if (game.pc_ids != null) openGame(game);
                else heroToTv(game);
            }

            @Override
            public void showList() {
                selectTab(TAB_PLAY);
                if (list != null) list.smoothScrollToPosition(2); // past the hero, to "Your games"
            }
        };
    }

    private boolean isDesktopLive() {
        return session != null && KynthosLaunch.isDesktop(session.app_name);
    }

    /** The Play tab's rows: the hero, action chips, optional discovery card, "Your games" title, optional collection chips, then one cell per game. */
    private class LibraryAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        static final int HERO = 0;
        static final int CHIPS = 1;
        static final int DISCOVERY = 2;
        static final int TITLE = 3;
        static final int COLLECTION_CHIPS = 4;
        static final int GAME = 5;
        static final int SPACER = 6;
        static final int RUNNING = 7;
        static final int NOTICE = 8;
        private static final int GAME_GAP_DP = 6;
        private static final int BOTTOM_SPACE_DP = 28;

        /** The game on the hero: the running one, else the most recently played installed game. */
        private KynthosApi.LibraryEntry hero;
        /** The grid's games, in the chosen order (Recent leaves the hero's game out when showing All). */
        private List<KynthosApi.LibraryEntry> shown = new ArrayList<>();
        private List<CollectionChips.Chip> visibleCollections = new ArrayList<>();
        private int totalGamesCount;
        private boolean showDiscovery;
        /** The desktop, or a program outside the library, runs on the PC: it gets a card of its own. */
        private boolean showRunning;
        private boolean showCollectionChips;

        LibraryAdapter() {
            rebuild();
        }

        private int leadingRows() {
            return 3 + (notice != null ? 1 : 0) + (showRunning ? 1 : 0) + (showDiscovery ? 1 : 0) + (showCollectionChips ? 1 : 0);
        }

        /** Works out the hero, collection chips and the grid from the library, history, collection filter and sort switch. */
        private void rebuild() {
            showDiscovery = !PhoneTheme.look() && !discoveryUnsupported && GameFindsCard.hasContent(foundState, dismissedAddIds);
            List<KynthosApi.LibraryEntry> games = new ArrayList<>();
            for (KynthosApi.LibraryEntry g : library) {
                if (!KynthosLaunch.isDesktopEntry(g)) games.add(g);
            }
            totalGamesCount = games.size();
            visibleCollections = KynthosTv.isTv(KynthosActivity.this)
                    ? new ArrayList<>()
                    : CollectionChips.visibleCollections(collections, games);
            selectedCollectionId = CollectionChips.resolveSelection(selectedCollectionId, visibleCollections);
            showCollectionChips = !KynthosTv.isTv(KynthosActivity.this) && !visibleCollections.isEmpty();

            List<KynthosApi.LibraryEntry> recent = PlaySort.sorted(games, playHistory, PlaySort.Mode.RECENT);
            hero = GameFinds.pickHero(recent, runningUuid());
            showRunning = pcAnswered && runningUuid() != null && (hero == null || !runningUuid().equals(hero.apollo_uuid));
            List<KynthosApi.LibraryEntry> sorted = PlaySort.sorted(games, playHistory, playSort);
            List<KynthosApi.LibraryEntry> filtered = CollectionChips.filterGames(sorted, selectedCollectionId);
            List<KynthosApi.LibraryEntry> out = new ArrayList<>();
            for (KynthosApi.LibraryEntry g : filtered) {
                if (selectedCollectionId == null && playSort == PlaySort.Mode.RECENT && g == hero) continue;
                out.add(g);
            }
            shown = out;
        }

        void reload() {
            rebuild();
            notifyDataSetChanged();
        }

        boolean isFullWidth(int position) {
            return getItemViewType(position) != GAME;
        }

        @Override
        public int getItemViewType(int position) {
            int idx = 0;
            if (position == idx++) return HERO;
            if (notice != null && position == idx++) return NOTICE;
            if (showRunning && position == idx++) return RUNNING;
            if (position == idx++) return CHIPS;
            if (showDiscovery && position == idx++) return DISCOVERY;
            if (position == idx++) return TITLE;
            if (showCollectionChips && position == idx++) return COLLECTION_CHIPS;
            return position < leadingRows() + shown.size() ? GAME : SPACER;
        }

        @Override
        public int getItemCount() {
            return leadingRows() + shown.size() + 1;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            FrameLayout box = new FrameLayout(KynthosActivity.this);
            box.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new RecyclerView.ViewHolder(box) {};
        }

        private void layout(View v, int height, int hMargin, int vMargin) {
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
            lp.setMargins(hMargin, vMargin, hMargin, vMargin);
            v.setLayoutParams(lp);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            int type = getItemViewType(position);
            FrameLayout box = (FrameLayout) holder.itemView;
            box.removeAllViews();
            box.setOnClickListener(null);
            box.setOnLongClickListener(null);
            box.setClickable(false);
            box.setTag(null);
            if (android.os.SystemClock.uptimeMillis() < playEnterUntil) {
                KynthosMotion.enter(box, position);
            } else {
                box.setAlpha(1f);
                box.setTranslationY(0f);
            }
            int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
            switch (type) {
                case HERO:
                    bindHero(box);
                    return;
                case NOTICE:
                    layout(box, wrap, dp(4), dp(8));
                    box.addView(NoticeCard.build(KynthosActivity.this, noticeTone, notice, KynthosActivity.this::onPageAct), KynthosUi.matchWidth());
                    return;
                case RUNNING:
                    layout(box, wrap, dp(4), dp(8));
                    boolean desktop = isDesktopLive();
                    String name = KynthosText.cleanTitle(runningTitle());
                    String line = holder() == LaptopStatus.Holder.NONE ? leftLine() : laptopInfo().title;
                    box.addView(RunningCard.build(KynthosActivity.this, desktop, name, line, () -> {
                        if (session != null) resumeHere();
                    }, () -> confirmQuit(desktop, name)), KynthosUi.matchWidth());
                    return;
                case CHIPS:
                    layout(box, wrap, -KynthosBlocks.cqw(KynthosActivity.this, 3.7f), dp(6));
                    loadMuteState();
                    box.addView(PlayChips.row(KynthosActivity.this, muteWhileStreaming, isDesktopLive(), chipActions()));
                    return;
                case DISCOVERY:
                    layout(box, wrap, dp(4), dp(8));
                    box.addView(GameFindsCard.build(KynthosActivity.this, api, foundState, dismissedAddIds, discoveryActions()), KynthosUi.matchWidth());
                    return;
                case TITLE:
                    layout(box, wrap, dp(4), dp(8));
                    box.addView(PlayPage.gamesTitle(KynthosActivity.this, playSort, i -> {
                        playSort = PlayPage.sortMode(i);
                        PlaySort.save(KynthosActivity.this, playSort);
                        reload();
                    }), KynthosUi.matchWidth());
                    return;
                case COLLECTION_CHIPS:
                    layout(box, wrap, -KynthosBlocks.cqw(KynthosActivity.this, 3.7f), dp(4));
                    box.addView(PlayPage.collectionChips(KynthosActivity.this, totalGamesCount, visibleCollections,
                            selectedCollectionId, id -> {
                                selectedCollectionId = id;
                                reload();
                            }));
                    return;
                case SPACER:
                    layout(box, dp(BOTTOM_SPACE_DP), 0, 0);
                    return;
                default:
                    bindGame(box, shown.get(position - leadingRows()));
            }
        }

        private void bindHero(FrameLayout box) {
            int bleed = -KynthosBlocks.cqw(KynthosActivity.this, 3.7f);
            if (hero == null) {
                layout(box, ViewGroup.LayoutParams.WRAP_CONTENT, dp(4), 0);
                if (PhoneTheme.look()) {
                    layout(box, ViewGroup.LayoutParams.WRAP_CONTENT, bleed, 0);
                    box.addView(plainTop(), KynthosUi.matchWidth());
                } else {
                    box.addView(PlayCards.idle(KynthosActivity.this));
                }
                heroParts = null;
                return;
            }
            layout(box, ViewGroup.LayoutParams.WRAP_CONTENT, bleed, 0);
            LaptopStatus.Info info = laptopInfo();
            boolean running = hero.apollo_uuid != null && hero.apollo_uuid.equals(runningUuid());
            final KynthosApi.LibraryEntry game = hero;
            heroParts = PlayHero.build(KynthosActivity.this, apiFor(game), game, Widgets.stats(playHistory, game), info,
                    LeftRunning.kind(running, pcAnswered, holder()), leftLine(),
                    true, PhoneTheme.look() ? playTop() : null, statusTop, new PlayHero.Actions() { // both modes: the Play button carries the laptop's fix
                        @Override
                        public void onOpen() {
                            openGame(game);
                        }

                        @Override
                        public void onPlay() {
                            if (GameFinds.isMissing(game)) {
                                KynthosBlocks.toast(KynthosActivity.this, GameFinds.missingPlayMessage(game.title), NoticeLogic.Kind.ERROR, null, null);
                                return;
                            }
                            openGame(game);
                        }

                        @Override
                        public void onFix(LaptopStatus.Fix fix) {
                            fixLaptop(fix, game);
                        }

                        @Override
                        public void onTv() {
                            if (GameFinds.isMissing(game)) {
                                KynthosBlocks.toast(KynthosActivity.this, GameFinds.missingPlayMessage(game.title), NoticeLogic.Kind.ERROR, null, null);
                                return;
                            }
                            heroToTv(game);
                        }

                        @Override
                        public void onQuit() {
                            confirmQuit(false, KynthosText.cleanTitle(KynthosLaunch.shownName(game)));
                        }
                    });
            box.addView(heroParts.root);
            PlayHero.parallax(heroParts, heroScroll());
        }

        /** No game to show yet: the landscape with the tab's name, and the same buttons. */
        private View plainTop() {
            LinearLayout col = new LinearLayout(KynthosActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setBackground(new KynthosScene.Strip(PhoneTheme.current(), KynthosScene.Time.DUSK, statusTop));
            col.setPadding(0, statusTop + dp(6), 0, dp(12));
            col.addView(playTop(), KynthosUi.matchWidth());
            TextView t = KynthosBlocks.text(KynthosActivity.this, "Play", 7f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
            LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
            tp.setMargins(dp(20), dp(18), dp(20), 0);
            col.addView(t, tp);
            return col;
        }

        private void bindGame(FrameLayout box, KynthosApi.LibraryEntry game) {
            int cols = libraryColumns();
            int gap = dp(GAME_GAP_DP);
            int listPad = KynthosBlocks.cqw(KynthosActivity.this, 3.7f);
            int screen = PlayHero.pageWidth(KynthosActivity.this);
            int cell = (screen - 2 * listPad - cols * 2 * gap) / cols;
            layout(box, ViewGroup.LayoutParams.WRAP_CONTENT, gap, dp(8));
            String chip = null;
            if (game.apollo_uuid != null && game.apollo_uuid.equals(runningUuid())) {
                LaptopStatus.Holder held = holder();
                chip = held == LaptopStatus.Holder.TV ? "On TV" : held == LaptopStatus.Holder.THIS_PHONE ? "Playing" : null;
            }
            if (chip == null && game.pc_ids != null) chip = MergedLibrary.badge(game, pcNames());
            box.addView(PlayPage.cell(KynthosActivity.this, apiFor(game), game, Widgets.stats(playHistory, game), cell, chip));
            box.setTag(game); // the controller's A, Y and X find the focused game by this
            KynthosViews.focusable(box);
            box.setContentDescription(KynthosLaunch.shownName(game));
            box.setOnClickListener(v -> openGame(game));
            box.setOnLongClickListener(v -> {
                openSheet(game);
                return true;
            });
        }
    }

    /** A game was tapped: the saved copy for a sleeping PC, the live one resumes, the rest open the game's page. */
    private void openGame(KynthosApi.LibraryEntry game) {
        if (game.pc_ids != null) {
            // All PCs: the game opens on the PC that has it (this one when it can); its page offers "Play from".
            String pc = MergedLibrary.pcToOpen(game, activePcId);
            String key = MergedLibrary.keyFor(game, pc);
            if (pc != null && key != null && !pc.equals(activePcId)) {
                KynthosPcs.use(this, pc);
                PhoneGameActivity.open(this, key);
                return;
            }
        }
        if (!pcAnswered) {
            if (isAsleep()) PhoneGameActivity.open(this, game.game_key);
            else openSheet(game);
        } else if (isLive(game.apollo_uuid)) {
            if (GameFinds.isMissing(game)) {
                KynthosBlocks.toast(this, GameFinds.missingPlayMessage(game.title), NoticeLogic.Kind.ERROR, null, null);
                PhoneGameActivity.open(this, game.game_key);
            } else {
                resumeHere();
            }
        } else {
            PhoneGameActivity.open(this, game.game_key); // round 57: the game's page
        }
    }

    /** The Play rows bound before this time come in with a soft entrance (round 79 motion). */
    private long playEnterUntil;

    private void openPendingSheet() {
        if (pendingSheet == null) {
            return;
        }
        for (KynthosApi.LibraryEntry g : library) {
            if (pendingSheet.equals(g.game_key)) {
                openSheet(g);
                break;
            }
        }
        pendingSheet = null;
    }

    private void openSheet(KynthosApi.LibraryEntry game) {
        if (!pcAnswered && !isAsleep()) {
            // Silent and not wakeable from here: say so, instead of a sheet that cannot load.
            PhoneWake.notice(this, KynthosPcState.NOT_ANSWERING_TOAST);
            return;
        }
        GameSheet.open(this, api, game, new GameSheet.Host() {
            @Override
            public void launch(KynthosApi.LibraryEntry g, String orientation, boolean oneOff) {
                KynthosLaunch.launch(KynthosActivity.this, api, hostUuid, g, orientation, oneOff);
            }

            @Override
            public void changed() {
                refresh();
            }

            @Override
            public boolean pcAsleep() {
                return isAsleep();
            }

            @Override
            public void wakeAndPlay(KynthosApi.LibraryEntry g) {
                wake(() -> playAfterWake(g));
            }
        });
    }

    // ---------------------------------------------------------------- Waking the PC

    /** The PC did not answer and Wake can work: this phone knows an address and is on Wi-Fi or Ethernet. */
    private boolean isAsleep() {
        return KynthosPcState.asleep(pcAnswered, KynthosWake.canWake(this), KynthosWake.canReachForWake(this));
    }

    /** The PC answered: keep the time, and its wake addresses for when it sleeps (asked of the PC at most every 30 s). */
    private void noteAnswered(KynthosApi.Status status) {
        pcAnswered = true;
        PcMemory.markSeen(this);
        long now = System.currentTimeMillis();
        if (now - lastWakeRemember < REMEMBER_EVERY_MS) return;
        lastWakeRemember = now;
        new Thread(() -> HomeWake.remember(this, api, status), "kynthos-wake-remember").start();
    }

    /**
     * Wake my PC. Wakes only on Wi-Fi or Ethernet, where a broadcast can reach it; anywhere else says where
     * Wake works. {@code afterReady} (may be null) runs once the PC and the host answer.
     */
    private void wake(Runnable afterReady) {
        String refusal = KynthosPcState.wakeRefusal(
                KynthosPcState.wakeAction(false, KynthosWake.canWake(this), KynthosWake.canReachForWake(this), KynthosWake.cannotWake(this)));
        KynthosConfig config = KynthosConfig.load(this);
        if (refusal != null || config == null) {
            PhoneWake.notice(this, refusal == null ? KynthosPcState.WAKE_NO_ADDRESS : refusal);
            return;
        }
        if (phoneWake == null) phoneWake = new PhoneWake(this, config);
        phoneWake.start(() -> {
            if (isFinishing() || isDestroyed()) return;
            pcAnswered = true;
            refresh();
            if (afterReady != null) afterReady.run();
        });
        paintStatus(); // the island and the ring show "Waking" at once
    }

    /** After a wake the host id may not be known yet: ask once, then start the game. */
    private void playAfterWake(KynthosApi.LibraryEntry game) {
        KynthosTasks.run(this, () -> api.status(), s -> {
            if (isFinishing() || isDestroyed()) return;
            hostUuid = s.host_uuid == null ? "" : s.host_uuid;
            noteAnswered(s);
            KynthosLaunch.launch(this, api, hostUuid, game, game.orientation == null ? "landscape" : game.orientation, false);
        });
    }

    /** Ask the PC again on the tab that is showing, with the quiet progress line while it answers. */
    private void tryAgain() {
        if (tab == TAB_LIBRARY) {
            libraryLoaded = false;
            renderLibraryState();
        }
        refresh();
    }

    @Override
    public void onBackPressed() {
        if (phoneWake != null && phoneWake.onBack()) return;
        super.onBackPressed();
    }

    // ---------------------------------------------------------------- Empty, offline and error pages

    private void showState(View v, int gravity, boolean cover) {
        stateHost.removeAllViews();
        if (v == null) return;
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, cover ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT, gravity);
        if (cover) {
            v.setBackgroundColor(KynthosUi.PAGE);
        } else {
            v.setBackground(sheetBackground());
        }
        stateHost.addView(v, lp);
        // The page sits over the (dimmed) list: keep it on top so it is not see-through and gets the taps.
        stateHost.bringToFront();
    }

    /** The page over dimmed saved games: the surface, rounded at the top. */
    private android.graphics.drawable.Drawable sheetBackground() {
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(androidx.core.graphics.ColorUtils.compositeColors(KynthosUi.SURFACE, 0xFF000000 | KynthosUi.PAGE)); // solid: the theme surface is translucent
        bg.setStroke(dp(1), KynthosUi.BORDER);
        float r = dp(26);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        return bg;
    }

    private void onPageAct(KynthosPcState.Act act) {
        switch (act) {
            case WAKE:
                wake(null);
                break;
            case PAIR_AGAIN:
                startActivity(PairActivity.repairIntent(this));
                break;
            default:
                tryAgain();
                break;
        }
    }

    /** Library: loading line, the empty page, or saved games dimmed under the PC page. */
    /** What the small card on the Play tab says, or null for no card. */
    private KynthosPcState.Page notice;
    private int noticeTone;

    /** Round 131: the games stay as they are; one small card says what is wrong. */
    private void showNotice(KynthosPcState.Library state) {
        KynthosPcState.Page next = null;
        switch (state) {
            case KEY_CHANGED:
                next = KynthosPcState.keyChanged(newKeyPcName);
                noticeTone = KynthosUi.DANGER;
                break;
            case LOADING:
                next = new KynthosPcState.Page("", KynthosPcState.LOADING_LINE, "");
                noticeTone = KynthosUi.MUTED;
                break;
            case EMPTY:
                next = KynthosPcState.libraryEmpty();
                noticeTone = KynthosUi.OK;
                break;
            case LOAD_FAILED:
                next = KynthosPcState.libraryLoadFailed();
                noticeTone = KynthosUi.WARN;
                break;
            case UNREACHABLE:
                boolean asleep = isAsleep();
                boolean away = KynthosPcState.awayHint(pcAnswered, KynthosWake.canWake(this), KynthosWake.canReachForWake(this));
                next = KynthosPcState.libraryUnreachable(asleep, away, !pcAnswered && KynthosWake.cannotWake(this));
                noticeTone = asleep ? KynthosUi.WARN : KynthosUi.DANGER;
                break;
            default:
                break;
        }
        boolean same = next == null ? notice == null
                : notice != null && next.title.equals(notice.title) && next.body.equals(notice.body) && next.acts.equals(notice.acts);
        notice = next;
        list.setAlpha(1f);
        if (!same) notifyList();
    }

    private com.google.android.material.bottomsheet.BottomSheetDialog findsSheet;
    private LinearLayout findsBody;
    private String findsClosed = "";

    /** Round 131: a new game comes up from the bottom instead of standing in the list. */
    private void syncFinds() {
        if (!PhoneTheme.look()) return;
        boolean news = tab == TAB_PLAY && !isControllerMode() && !discoveryUnsupported && !isFinishing()
                && GameFindsCard.hasContent(foundState, dismissedAddIds);
        String key = news ? GameFindsCard.newsKey(foundState, dismissedAddIds) : "";
        if (!news) {
            if (findsSheet != null) findsSheet.dismiss();
            return;
        }
        if (findsSheet == null) {
            // Never over another sheet, and not again for news the person has closed.
            if (key.equals(findsClosed) || !hasWindowFocus()) return;
            LinearLayout body = new LinearLayout(this);
            com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(this, body);
            findsBody = new LinearLayout(this);
            findsBody.setOrientation(LinearLayout.VERTICAL);
            body.addView(findsBody, KynthosUi.matchWidth());
            d.setOnCancelListener(x -> { // swiped down, or a tap outside
                findsClosed = GameFindsCard.newsKey(foundState, dismissedAddIds);
                GameFindsCard.putAway(foundState, dismissedAddIds, discoveryActions());
            });
            d.setOnDismissListener(x -> findsSheet = null);
            findsSheet = d;
            d.show();
        }
        findsBody.removeAllViews();
        findsBody.addView(GameFindsCard.build(this, api, foundState, dismissedAddIds, discoveryActions()), KynthosUi.matchWidth());
    }

    private void renderLibraryState() {
        if (tab != TAB_LIBRARY) return;
        syncFinds();
        int extra = (!discoveryUnsupported && GameFindsCard.hasContent(foundState, dismissedAddIds)) ? 1 : 0;
        KynthosPcState.Library state = KynthosPcState.library(libraryLoaded, pcAnswered, libraryLoadFailed,
                newKeyPcName != null, library.size(), apps.size() + extra);
        if (PhoneTheme.look()) {
            showNotice(state);
            return;
        }
        list.setAlpha(state == KynthosPcState.Library.UNREACHABLE || state == KynthosPcState.Library.LOAD_FAILED
                || state == KynthosPcState.Library.KEY_CHANGED ? 0.5f : 1f);
        switch (state) {
            case KEY_CHANGED:
                showState(StatePage.build(this, KynthosPcState.keyChanged(newKeyPcName), this::onPageAct),
                        android.view.Gravity.BOTTOM, false);
                break;
            case LOADING:
                showState(StatePage.loading(this, KynthosPcState.LOADING_LINE), android.view.Gravity.TOP, false);
                stateHost.getChildAt(0).setBackground(null);
                break;
            case EMPTY:
                showState(StatePage.build(this, KynthosPcState.libraryEmpty(), this::onPageAct), android.view.Gravity.CENTER, true);
                break;
            case LOAD_FAILED:
                showState(StatePage.build(this, KynthosPcState.libraryLoadFailed(), this::onPageAct),
                        android.view.Gravity.BOTTOM, false);
                break;
            case UNREACHABLE:
                boolean asleep = isAsleep();
                boolean away = KynthosPcState.awayHint(pcAnswered, KynthosWake.canWake(this), KynthosWake.canReachForWake(this));
                showState(StatePage.build(this, KynthosPcState.libraryUnreachable(asleep, away, !pcAnswered && KynthosWake.cannotWake(this)), this::onPageAct),
                        android.view.Gravity.BOTTOM, false);
                break;
            default:
                showState(null, 0, false);
                break;
        }
    }

    private void selectTab(int index) {
        showTab(Math.max(TAB_PLAY, Math.min(TAB_HOME, index)));
    }

    // ---------------------------------------------------------------- Controller (round 24)

    /** A pad's A and Start show the card for this long before the stream starts, so B can still cancel. */
    private static final long PAD_START_MS = 3000;
    private static final long PAD_RELAYOUT_MS = 300;
    private PadWatch padWatch;
    private PadLauncher padLauncher;
    private long lastStickMove;

    private PadLauncher buildPadLauncher() {
        return new PadLauncher(this, api, new PadLauncher.Listener() {
            @Override
            public void onPlay(KynthosApi.LibraryEntry game) {
                padStart(game);
            }

            @Override
            public void onWake() {
                wake(() -> {
                    if (padLauncher != null && !library.isEmpty()) {
                        padLauncher.setGames(library, true);
                    }
                });
            }

            @Override
            public void onLeave() {
                leaveControllerMode();
            }
        });
    }

    private boolean isControllerMode() {
        boolean landscape = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean controller = padWatch != null && padWatch.isConnected();
        return PadMode.isControllerMode(controller, landscape, OnlyTv.isOn(this), KynthosTv.isTv(this));
    }

    private void updateControllerMode() {
        boolean ctrl = isControllerMode();
        if (ctrl) {
            header.setVisibility(View.GONE);
            placeTop();
            listFrame.setVisibility(View.GONE);
            paintStatus();
            navBar.setVisibility(View.GONE);
            if (padLauncher != null) {
                boolean firstShow = padLauncher.getVisibility() != View.VISIBLE;
                padLauncher.setVisibility(View.VISIBLE);
                padLauncher.setGames(library, pcAnswered && !isAsleep());
                if (firstShow && library.isEmpty() && api != null) refresh();
            }
        } else {
            if (padLauncher != null) padLauncher.setVisibility(View.GONE);
            if (navBar != null) navBar.setVisibility(View.VISIBLE);
            showTab(tab);
        }
    }

    private void leaveControllerMode() {
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        padForced = false;
        updateControllerMode();
    }

    private String firstControllerName() {
        for (int id : android.view.InputDevice.getDeviceIds()) {
            android.view.InputDevice d = android.view.InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && app.kynthos.stream.binding.input.ControllerHandler.isRealGamepad(d)) {
                return d.getName();
            }
        }
        return null;
    }
    /** True while a connected controller is what holds the phone sideways (PadMode.decide). */
    private boolean padForced;
    private int padPrevOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private boolean padPlayStation;
    private android.app.Dialog padCard;
    private Runnable padStartTask;
    /** Whether wide layout is applied right now. */
    private boolean padWideApplied;
    private final Runnable padRelayout = () -> {
        if (tab == TAB_PLAY || padWide() != padWideApplied) showTab(tab); // new column count or layout
    };

    private boolean padWide() {
        boolean landscape = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        return false;
    }

    private void applyPadWide() {
        padWideApplied = padWide();
    }

    /** The first controller connected or the last one is gone: landscape on, or the earlier setting back. */
    private void onPadChanged(boolean connected) {
        PadMode.Orientation o = PadMode.decide(OnlyTv.isOn(this), KynthosTv.isTv(this), connected, padForced);
        if (o == PadMode.Orientation.FORCE_LANDSCAPE) {
            padPrevOrientation = getRequestedOrientation();
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            padForced = true;
            KynthosTasks.toast(this, PadMode.connectedMessage(firstControllerName()));
        } else if (o == PadMode.Orientation.RESTORE) {
            setRequestedOrientation(padPrevOrientation); // the normal auto-rotate setting, not a fixed portrait
            padForced = false;
            KynthosTasks.toast(this, PadMode.DISCONNECTED_MESSAGE);
        }
        updateControllerMode();
        watch.removeCallbacks(padRelayout);
        watch.postDelayed(padRelayout, PAD_RELAYOUT_MS);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (shell != null && PhoneTheme.look()) arrangeShell();
        updateControllerMode();
        watch.removeCallbacks(padRelayout);
        watch.postDelayed(padRelayout, PAD_RELAYOUT_MS);
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        boolean sideKey = e.getKeyCode() == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                || e.getKeyCode() == android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
        if (isControllerMode() && e.getAction() == android.view.KeyEvent.ACTION_DOWN
                && (e.getRepeatCount() == 0 || sideKey) && handleControllerLauncherKey(e)) {
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    /** The controller launcher's keys: Left and Right move, A plays or wakes, B leaves. False leaves the key to Android. */
    private boolean handleControllerLauncherKey(android.view.KeyEvent e) {
        if (padLauncher == null || padLauncher.getVisibility() != View.VISIBLE) return false;
        switch (PadMode.actionFor(e.getKeyCode(), pcAnswered && !isAsleep())) {
            case PREV_GAME:
                padLauncher.moveLeft(e.getRepeatCount() > 0);
                return true;
            case NEXT_GAME:
                padLauncher.moveRight(e.getRepeatCount() > 0);
                return true;
            case PLAY_NOW:
            case WAKE_PC:
                padLauncher.onKeyA();
                return true;
            case LEAVE:
                padLauncher.onKeyB();
                return true;
            default:
                return false;
        }
    }

    /** The game under the controller's focus (a poster tagged with its entry), or null. */
    private KynthosApi.LibraryEntry focusedGame() {
        View v = getCurrentFocus();
        while (v != null) {
            if (v.getTag() instanceof KynthosApi.LibraryEntry) return (KynthosApi.LibraryEntry) v.getTag();
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        return null;
    }

    private String pcName() {
        KynthosConfig config = KynthosConfig.load(this);
        return config == null || config.name == null || config.name.isEmpty() ? "the PC" : config.name;
    }

    /** Plays now, with no game page in between: a card with a bar and B to cancel; a sleeping PC is woken first. */
    private void padStart(KynthosApi.LibraryEntry game) {
        cancelPadStart();
        if (!KynthosLaunch.isDesktopEntry(game) && GameFinds.isMissing(game)) {
            KynthosBlocks.toast(this, GameFinds.missingPlayMessage(game.title), NoticeLogic.Kind.ERROR, null, null);
            return;
        }
        if (isLive(game.apollo_uuid)) {
            resumeHere();
            return;
        }
        String title = KynthosLaunch.cleanName(game);
        if (!pcAnswered) {
            if (!isAsleep()) {
                openSheet(game); // says the PC is not answering
                return;
            }
            padCard = PadStartCard.asleep(this, pcName(), title, () -> wake(() -> playAfterWake(game)), () -> padCard = null);
            padCard.show();
            return;
        }
        padStartTask = () -> {
            if (padCard != null) padCard.dismiss();
            padCard = null;
            padStartTask = null;
            if (KynthosLaunch.isDesktopEntry(game)) KynthosLaunch.openDesktop(this, api, hostUuid);
            else KynthosLaunch.launch(this, api, hostUuid, game, "landscape", false);
        };
        padCard = PadStartCard.starting(this, pcName(), title, PAD_START_MS, this::cancelPadStart);
        padCard.show();
        watch.postDelayed(padStartTask, PAD_START_MS);
    }

    private void cancelPadStart() {
        if (padStartTask != null) watch.removeCallbacks(padStartTask);
        padStartTask = null;
        padCard = null;
    }

    /** Start: the running stream, or the last game played, from any tab. */
    private void padResumeLast() {
        if (session != null) {
            resumeHere();
            return;
        }
        KynthosTasks.runQuiet(this, () -> PcMemory.savedContinue(this), saved -> {
            if (saved == null || saved.isEmpty()) KynthosTasks.toast(this, "No game to resume yet");
            else padStart(saved.get(0));
        }, null);
    }

    // ---------------------------------------------------------------- Events and notifications

    private void onServerEvent(String event, String data) {
        // Notifications go through KynthosAlerts, so the hourly check and Stay connected never repeat them.
        KynthosAlerts.handle(this, event, data);
        runOnUiThread(() -> {
            switch (event) {
                case "apollo::added":
                case "library::uninstalled":
                case "library::changed":
                    if (tab == TAB_PLAY) refresh();
                    break;
                case "discovery::updated":
                    GameFinds.FoundState updated = GameFinds.parseFoundState(data);
                    if (updated != null) {
                        discoveryUnsupported = false;
                        foundState = updated;
                        GameFindsClient.rememberFound(activePcId, updated);
                        updateDiscoveryPolling();
                        if (tab == TAB_PLAY) {
                            notifyList();
                            renderLibraryState();
                        }
                    } else if (tab == TAB_PLAY) {
                        refreshDiscovery();
                    }
                    break;
                case "discovery::progress":
                    GameFinds.AddProgress prog = GameFinds.parseAddProgress(data);
                    if (prog != null) {
                        discoveryUnsupported = false;
                        foundState = GameFinds.applyProgress(foundState, prog);
                        if (prog.id != null) dismissedAddIds.remove(prog.id);
                        GameFindsClient.rememberFound(activePcId, foundState);
                        updateDiscoveryPolling();
                        if (GameFinds.isReady(prog)) {
                            if (tab == TAB_PLAY) refresh();
                        } else if (tab == TAB_PLAY) {
                            notifyList();
                            renderLibraryState();
                        }
                    }
                    break;
                case "inbox::added":
                    if (tab == TAB_HOME && pcTab != null) pcTab.refreshNow();
                    break;
                case "session::changed":
                    checkSession(); // at once; the 8 s poll stays as the fallback
                    break;
                case "stream::live":
                    if (tab == TAB_HOME && pcTab != null) pcTab.refreshLive();
                    break;
                case "pc::message":
                    String msg = LiveFormat.messageToastForDevice(data, pcName(), DeviceName.get(this));
                    if (msg != null) KynthosTasks.toast(this, msg);
                    break;
                default:
                    break;
            }
        });
    }
}
