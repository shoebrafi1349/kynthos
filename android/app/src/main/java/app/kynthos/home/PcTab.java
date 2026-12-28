package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The PC tab of round 57 (SCREENS.pc): the PC's name with Power, its live screen with temperature, battery, LIVE and
 * scale pills, a volume slider, the Laptop rows (their safety rule stays in {@link LaptopRules}), Storage with the
 * Games drive first, and the Free up space and Stream health rows. The screen and sensors poll only while the tab is on
 * screen ({@link #setActive}), so nothing runs in the background.
 */
final class PcTab {
    private static final long SCREEN_EVERY_MS = 3000;
    private static final int SENSORS_EVERY_TICKS = 4;
    private static final int HOT_CELSIUS = 85;
    private static final int LOW_BATTERY = 20;
    private static final int MAX_SCREEN_WIDTH = 1280;
    private static final int MIN_SCREEN_WIDTH = 320;
    private static final int PILL_FILL = 0xA807060A;
    private static final int PILL_EDGE = 0x24FFFFFF;
    /** A drive is "low" (amber) under a fifth free, or under its floor. */
    private static final float LOW_FREE_FRACTION = 0.2f;

    private final Activity a;
    private final KynthosApi api;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ScrollView root;
    private LinearLayout body;

    private TextView hostName;
    private TextView hostState;
    private ImageView screen;
    private TextView cpuPill;
    private TextView batteryPill;
    private TextView scalePill;
    private LinearLayout volumeBox;
    private LinearLayout storageBox;
    /** Round 96: the temperature and Lights chips under the live picture, the bulb button and the "This PC" rows. */
    private LinearLayout vitalsBox;
    private View vitalsHost;
    private LinearLayout thisPcBox;
    private LinearLayout bulbHost;
    private KynthosHardware.Hardware hardware;
    private SetupHealth.Report setupHealth;
    private TextView playtimeValue;

    private boolean active;
    private boolean busy;
    private int ticks;
    private KynthosApi.Volume volume;

    /** Wakes the sleeping PC; the tab's Power button becomes Wake while the PC does not answer. */
    private final Runnable wake;
    /** Everything a phone that may only play does not see. */
    private final List<View> fullOnly = new ArrayList<>();
    private View powerButton;
    private boolean playOnly;
    private TextView powerLabel;
    private boolean pcAnswering = true;

    /** Round 90: the "Have an Android TV?" card lives here; the activity hears when a TV was paired from it. */
    private final Runnable onTvPaired;
    private final Runnable openRemote;
    private final FrameLayout tvCardHost;
    private final FrameLayout liveChipHost;
    private KynthosApi.CurrentSession liveSession;
    private KynthosApi.LiveView liveView;

    private final KeepSettingsCard keepSettings;

    PcTab(Activity a, KynthosApi api, Runnable wake, Runnable onTvPaired, Runnable openRemote) {
        this.a = a;
        this.api = api;
        this.wake = wake;
        this.onTvPaired = onTvPaired;
        this.openRemote = openRemote;
        tvCardHost = new FrameLayout(a);
        liveChipHost = new FrameLayout(a);
        liveChipHost.setVisibility(View.GONE);
        root = new ScrollView(a);
        root.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        root.setVerticalScrollBarEnabled(false);
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(KynthosBlocks.cqw(a, 5), 0, KynthosBlocks.cqw(a, 5), KynthosBlocks.cqw(a, 6));
        root.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        WideColumns columns = new WideColumns(a);
        body.addView(columns, KynthosUi.matchWidth());
        body = columns.first;
        LinearLayout.LayoutParams liveLp = KynthosUi.matchWidth();
        liveLp.bottomMargin = KynthosBlocks.cqw(a, 3);
        body.addView(liveChipHost, liveLp);
        keepSettings = new KeepSettingsCard(a, api, null);
        LinearLayout.LayoutParams keepLp = KynthosUi.matchWidth();
        keepLp.bottomMargin = KynthosBlocks.cqw(a, 3);
        body.addView(keepSettings, keepLp);
        body.addView(heroCard(), KynthosUi.matchWidth());
        if (!KynthosTv.isTv(a)) {
            LinearLayout wakeRows = KynthosBlocks.rows(a);
            KynthosBlocks.row(a, wakeRows, "Wake and unlock", "Wake the PC and sign in with your fingerprint", KynthosBlocks.value(a, "›"))
                    .setOnClickListener(v -> WakeUnlockActivity.open(a, WakeUnlockActivity.MAIN));
            body.addView(wakeRows, PcBlocks.top(a, 3f));
        }
        body.addView(tvCardHost, PcBlocks.top(a, 3f));
        updateTvCard();
        body = columns.second;
        playOnly = PcAccess.isPlayOnly(a, KynthosPcs.inUseId(a));
        LinearLayout tools = toolsBox();
        if (PcWord.isLaptopInUse(a)) { // battery and lid readings: a desktop has neither
            tools.addView(KynthosBlocks.section(a, "Laptop", "read from the PC", null));
            tools.addView(LaptopCard.build(a, api), KynthosUi.matchWidth());
        }
        thisPcBox = new LinearLayout(a);
        thisPcBox.setOrientation(LinearLayout.VERTICAL);
        thisPcBox.setVisibility(View.GONE);
        tools.addView(thisPcBox, KynthosUi.matchWidth());
        String initialPcId = KynthosPcs.inUseId(a);
        setupHealth = SetupHealthClient.last(initialPcId);
        showHardware(HardwareClient.last(initialPcId));
        tools.addView(KynthosBlocks.section(a, "Storage", "Files ›", v -> PcActivity.open(a, PcActivity.FILES)));
        storageBox = new LinearLayout(a);
        storageBox.setOrientation(LinearLayout.VERTICAL);
        tools.addView(storageBox, KynthosUi.matchWidth());
        body.addView(otherRows(), PcBlocks.top(a, 4));
        LinearLayout extra = SetBlocks.more(a, toolsBox(), "More details");
        LinearLayout moreRows = KynthosBlocks.rows(a);
        SetBlocks.nav(a, moreRows, "Live and sensors", "CPU, GPU, battery", () -> PcActivity.open(a, PcActivity.LIVE));
        extra.addView(moreRows, KynthosUi.matchWidth());
        showAccess();
    }

    /** A box at the end of the page for what a phone that may only play does not get. */
    private LinearLayout toolsBox() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        body.addView(box, KynthosUi.matchWidth());
        fullOnly.add(box);
        return box;
    }

    /** Leaves out what the PC would refuse this phone (round 109). Wake stays: a player may wake the PC. */
    private void showAccess() {
        for (View v : fullOnly) v.setVisibility(playOnly ? View.GONE : View.VISIBLE);
        powerButton.setVisibility(playOnly && pcAnswering ? View.GONE : View.VISIBLE);
    }

    View view() {
        return root;
    }

    /** Shows the Connect-a-TV card while no TV is paired and it was not closed; otherwise nothing at all. */
    void updateTvCard() {
        boolean show = TvPaired.cardShown(TvPaired.isPaired(a), TvPaired.cardHidden(a));
        tvCardHost.removeAllViews();
        tvCardHost.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        tvCardHost.addView(TvCard.build(a,
                () -> ConnectTvSheet.open(a, onTvPaired, openRemote),
                () -> {
                    TvPaired.hideCard(a);
                    updateTvCard();
                    KynthosTasks.toast(a, "You can connect a TV later in Settings");
                }));
    }

    // ---------------------------------------------------------------- Layout

    /** The name of the PC in use as paired on this phone, for before (or without) its own answer. */
    private String knownName() {
        KynthosPcs.Pc pc = KynthosPcs.find(a, KynthosPcs.inUseId(a));
        return pc == null || pc.name == null || pc.name.isEmpty() ? "PC" : pc.name;
    }

    /** .pchero: glass, 4cqw round, 4cqw padding. */
    private View heroCard() {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, a));
        int p = KynthosBlocks.cqw(a, 4);
        card.setPadding(p, p, p, p);
        LinearLayout top = KynthosUi.row(a);
        LinearLayout names = new LinearLayout(a);
        names.setOrientation(LinearLayout.VERTICAL);
        hostName = KynthosBlocks.text(a, knownName().toUpperCase(Locale.US), 5.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        hostName.setSingleLine(true);
        hostName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hostState = KynthosBlocks.text(a, "asking the PC...", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        names.addView(hostName);
        names.addView(hostState);
        top.addView(names, KynthosUi.grow());
        bulbHost = new LinearLayout(a);
        bulbHost.setVisibility(View.GONE);
        LinearLayout.LayoutParams bulbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, KynthosBlocks.cqw(a, 9));
        bulbLp.setMarginEnd(KynthosBlocks.cqw(a, 2));
        top.addView(bulbHost, bulbLp);
        powerButton = powerButton();
        top.addView(powerButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, KynthosBlocks.cqw(a, 9)));
        card.addView(top, KynthosUi.matchWidth());
        View live = screenBox();
        fullOnly.add(live);
        card.addView(live, PcBlocks.top(a, 3));
        vitalsBox = new LinearLayout(a);
        vitalsBox.setOrientation(LinearLayout.HORIZONTAL);
        android.widget.HorizontalScrollView vitalsScroll = new android.widget.HorizontalScrollView(a);
        vitalsScroll.setHorizontalScrollBarEnabled(false);
        vitalsScroll.addView(vitalsBox);
        vitalsScroll.setTag("vitals");
        vitalsHost = vitalsScroll;
        vitalsHost.setVisibility(View.GONE);
        card.addView(vitalsScroll, PcBlocks.top(a, 2.4f));
        volumeBox = new LinearLayout(a);
        volumeBox.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(volumeBox, PcBlocks.top(a, 3.4f));
        return card;
    }

    /** The small .btn: the power glyph and "Power" (or "Wake" while the PC sleeps). */
    private View powerButton() {
        LinearLayout b = new LinearLayout(a);
        b.setGravity(Gravity.CENTER);
        b.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 6, a));
        b.setPadding(KynthosBlocks.cqw(a, 4), 0, KynthosBlocks.cqw(a, 4), 0);
        b.addView(KynthosBlocks.icon(a, KynthosBlocks.Icon.POWER, 3.6f, KynthosUi.TEXT));
        powerLabel = KynthosBlocks.text(a, "Power", 3.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        powerLabel.setPadding(KynthosBlocks.cqw(a, 1.4f), 0, 0, 0);
        b.addView(powerLabel);
        KynthosViews.focusable(b);
        b.setContentDescription("Power");
        b.setOnClickListener(v -> {
            if (pcAnswering) openPowerSheet();
            else wake.run();
        });
        return b;
    }

    private void openPowerSheet() {
        PowerSheet.open(a, api, hostName.getText().toString());
    }

    /** The live picture (16:9) with the four pills of round 57 over its corners. */
    private View screenBox() {
        FrameLayout box = new FrameLayout(a);
        PlayTiles.round(box, a);
        box.setBackgroundColor(android.graphics.Color.parseColor("#15111B"));
        screen = new ImageView(a);
        screen.setScaleType(ImageView.ScaleType.CENTER_CROP);
        screen.setContentDescription("The PC's screen. Tap for a full screen view.");
        KynthosViews.focusable(screen);
        screen.setOnClickListener(v -> a.startActivity(new Intent(a, PcLiveActivity.class)));
        box.addView(screen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int want = Math.round((r - l) * 9f / 16f);
            if (want > 0 && v.getLayoutParams().height != want) {
                v.getLayoutParams().height = want;
                v.post(v::requestLayout);
            }
        });
        cpuPill = pill(box, "", Gravity.TOP | Gravity.START, null);
        batteryPill = pill(box, "", Gravity.TOP | Gravity.END, null);
        pill(box, "● LIVE", Gravity.BOTTOM | Gravity.START, null).setCompoundDrawablePadding(0);
        scalePill = pill(box, "⤢", Gravity.BOTTOM | Gravity.END, () -> PcActivity.open(a, PcActivity.DISPLAY));
        cpuPill.setVisibility(View.GONE);
        batteryPill.setVisibility(View.GONE);
        return box;
    }

    /** .shot .pill: mono 2.7cqw semibold on a dark glass, 3cqw round, 2cqw in from the corner. */
    private TextView pill(FrameLayout box, String text, int gravity, Runnable tap) {
        TextView t = KynthosBlocks.text(a, text, 2.7f, KynthosUi.TEXT, KynthosUi.Weight.MONO);
        t.setPadding(KynthosBlocks.cqw(a, 1.8f), KynthosBlocks.cqw(a, 0.7f), KynthosBlocks.cqw(a, 1.8f), KynthosBlocks.cqw(a, 0.7f));
        t.setBackground(KynthosBlocks.shape(PILL_FILL, PILL_EDGE, 3f, a));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, gravity);
        int m = KynthosBlocks.cqw(a, 2);
        lp.setMargins(m, m, m, m);
        if (tap != null) {
            KynthosViews.focusable(t);
            t.setOnClickListener(v -> tap.run());
        }
        box.addView(t, lp);
        return t;
    }

    /** Free up space and Stream health: the two pages that used to be eight rows of icon tiles. */
    private View otherRows() {
        LinearLayout rows = KynthosBlocks.rows(a);
        View space = KynthosBlocks.row(a, rows, "Free up space", null, KynthosBlocks.value(a, "planner, least played first ›"));
        space.setOnClickListener(v -> a.startActivity(new Intent(a, StorageActivity.class)));
        fullOnly.add(space);
        KynthosBlocks.row(a, rows, "Stream health", null, KynthosBlocks.value(a, "last stream fine ›"))
                .setOnClickListener(v -> a.startActivity(new Intent(a, StreamHealthActivity.class)));
        if (!KynthosTv.isTv(a)) {
            PlaytimeModels.Summary cached = PlaytimeClient.peekSummary(KynthosPcs.inUseId(a), PlaytimeClient.RANGE_MONTH);
            playtimeValue = KynthosBlocks.value(a, SetBlocks.chevron(PlaytimeFormat.homeRowValue(cached)));
            if (cached != null) playtimeValue.setTextColor(KynthosUi.TEXT);
            View playtime = KynthosBlocks.row(a, rows, "Playtime", null, playtimeValue);
            playtime.setOnClickListener(v -> PlaytimeActivity.open(a));
            fullOnly.add(playtime);
        }
        return rows;
    }

    // ---------------------------------------------------------------- Live data

    /** Polls while the tab is visible and Kynthos is in front; stops at once otherwise. */
    void setActive(boolean on) {
        if (on == active) return;
        active = on;
        main.removeCallbacks(tick);
        if (on) {
            ticks = 0;
            loadOnce();
            keepSettings.refresh();
            main.post(tick);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            if (!busy && !playOnly) fetch(ticks++ % SENSORS_EVERY_TICKS == 0);
            main.postDelayed(this, SCREEN_EVERY_MS);
        }
    };

    /** Asks again now (after a wake). */
    void refreshNow() {
        loadOnce();
        keepSettings.refresh();
    }

    /** Refreshes the Live chip from the PC's current session and /stream/live view. */
    void refreshLive() {
        if (KynthosTv.isTv(a)) return;
        KynthosTasks.runQuiet(a, () -> {
            KynthosApi optional = api.optional();
            KynthosApi.CurrentSession s = null;
            KynthosApi.LiveView lv = null;
            try { s = optional.session(); } catch (Exception ignored) { }
            try { lv = optional.liveView(); } catch (Exception ignored) { }
            return new Object[]{s, lv};
        }, r -> {
            liveSession = (KynthosApi.CurrentSession) r[0];
            liveView = (KynthosApi.LiveView) r[1];
            renderLiveChip();
        }, null);
    }

    private void renderLiveChip() {
        liveChipHost.removeAllViews();
        boolean show = !KynthosTv.isTv(a) && liveSession != null && Widgets.connected(liveSession);
        liveChipHost.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        LinearLayout chip = KynthosUi.row(a);
        chip.setPadding(KynthosBlocks.cqw(a, 3.6f), KynthosBlocks.cqw(a, 2.2f), KynthosBlocks.cqw(a, 3.6f), KynthosBlocks.cqw(a, 2.2f));
        int fill = (KynthosUi.OK & 0x00FFFFFF) | (41 << 24);
        int edge = (KynthosUi.OK & 0x00FFFFFF) | (122 << 24);
        chip.setBackground(KynthosUi.rounded(fill, edge, 999, a));

        View dot = new View(a);
        android.graphics.drawable.GradientDrawable dotBg = new android.graphics.drawable.GradientDrawable();
        dotBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dotBg.setColor(KynthosUi.OK);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 8), KynthosUi.dp(a, 8));
        dotLp.setMarginEnd(KynthosUi.dp(a, 8));
        chip.addView(dot, dotLp);

        String labelText = LiveFormat.chipText(liveView, liveSession);
        chip.addView(KynthosUi.text(a, labelText, 13, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1), KynthosUi.grow());

        TextView chevron = KynthosUi.text(a, "›", 16, KynthosUi.OK, KynthosUi.Weight.SEMIBOLD, 1);
        LinearLayout.LayoutParams chevLp = KynthosUi.wrap();
        chevLp.setMarginStart(KynthosUi.dp(a, 8));
        chip.addView(chevron, chevLp);

        chip.setContentDescription(labelText);
        KynthosViews.focusable(chip);
        KynthosMotion.press(chip);
        chip.setOnClickListener(v -> LiveSheet.open(a, api, liveView, liveSession, () -> {
            liveSession = null;
            liveView = null;
            renderLiveChip();
            refreshNow();
        }));
        liveChipHost.addView(chip, KynthosUi.matchWidth());
    }

    /** The name, volume, storage and scale: slow-changing, asked for each time the tab opens. */
    private void loadOnce() {
        String pcId = KynthosPcs.inUseId(a);
        loadPlaytime(pcId);
        KynthosTasks.runQuiet(a, () -> {
            Object[] r = new Object[8];
            r[0] = api.status();
            try { r[4] = HardwareClient.get(api, pcId, PcWord.isLaptopInUse(a)); } catch (Exception ignored) { }
            try { r[5] = SetupHealthClient.get(api, pcId); } catch (Exception ignored) { }
            try { r[1] = api.volume(); } catch (Exception ignored) { }
            try { r[2] = api.health(); } catch (Exception ignored) { }
            try {
                KynthosApi.DisplayState ds = api.display();
                if (ds.displays != null && !ds.displays.isEmpty()) r[3] = ds.displays.get(0).scale + "%";
            } catch (Exception ignored) { }
            if (!KynthosTv.isTv(a)) {
                KynthosApi optional = api.optional();
                try { r[6] = optional.session(); } catch (Exception ignored) { }
                try { r[7] = optional.liveView(); } catch (Exception ignored) { }
            }
            return r;
        }, r -> {
            KynthosApi.Status st = (KynthosApi.Status) r[0];
            hostName.setText((st.host_name == null || st.host_name.isEmpty() ? knownName() : st.host_name).toUpperCase(Locale.US));
            pcAnswering = true;
            powerLabel.setText("Power");
            PcAccess.remember(a, pcId, st.access);
            playOnly = PcAccess.saysPlayOnly(st.access);
            showAccess();
            hostState.setText(PcAccess.stateLine(st.apollo_reachable, playOnly));
            volume = (KynthosApi.Volume) r[1];
            showVolume();
            showStorage((KynthosApi.Health) r[2]);
            if (r[3] != null) scalePill.setText("⤢ " + r[3]);
            setupHealth = (SetupHealth.Report) r[5];
            showHardware((KynthosHardware.Hardware) r[4]);
            liveSession = (KynthosApi.CurrentSession) r[6];
            liveView = (KynthosApi.LiveView) r[7];
            renderLiveChip();
        }, () -> {
            pcAnswering = false;
            showAccess();
            setupHealth = null;
            liveSession = null;
            liveView = null;
            renderLiveChip();
            showHardware(null);
            showPlaytime(null);
            powerLabel.setText("Wake");
            hostState.setText("asleep. Wake sends the wake signal over your home Wi-Fi.");
        });
    }

    private void loadPlaytime(String pcId) {
        if (KynthosTv.isTv(a) || playtimeValue == null) return;
        KynthosTasks.runQuiet(a,
                () -> PlaytimeClient.getSummary(api, pcId, PlaytimeClient.RANGE_MONTH),
                res -> {
                    if (!java.util.Objects.equals(pcId, KynthosPcs.inUseId(a))) return;
                    showPlaytime(res != null && res.isOk() ? res.value : null);
                },
                () -> showPlaytime(null));
    }

    private void showPlaytime(PlaytimeModels.Summary summary) {
        if (playtimeValue == null) return;
        playtimeValue.setText(SetBlocks.chevron(PlaytimeFormat.homeRowValue(summary)));
        playtimeValue.setTextColor(summary == null ? KynthosUi.MUTED : KynthosUi.TEXT);
    }

    private void fetch(boolean withSensors) {
        busy = true;
        int width = Math.max(MIN_SCREEN_WIDTH, Math.min(MAX_SCREEN_WIDTH, screen.getWidth()));
        worker.execute(() -> {
            Bitmap picture = null;
            KynthosApi.Sensors sensors = null;
            KynthosHardware.Hardware fresh = null;
            try {
                byte[] jpeg = api.pcScreen(width);
                picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            } catch (Exception ignored) {
                // keep the last picture
            }
            if (withSensors) {
                try { sensors = api.sensors(); } catch (Exception ignored) { }
                try { fresh = HardwareClient.get(api, KynthosPcs.inUseId(a), PcWord.isLaptopInUse(a)); } catch (Exception ignored) { }
            }
            Bitmap p = picture;
            KynthosHardware.Hardware hwNow = fresh;
            KynthosApi.Sensors s = sensors;
            main.post(() -> {
                busy = false;
                if (!active || a.isFinishing()) return;
                if (p != null) screen.setImageBitmap(p);
                if (s != null) showSensors(s);
                if (hwNow != null) showHardware(hwNow);
            });
        });
    }

    // ---------------------------------------------------------------- Round 96: hardware

    /** Paints everything that depends on the PC's hardware answer; null (asleep or an older PC app) hides it all. */
    private void showHardware(KynthosHardware.Hardware h) {
        hardware = h;
        showBulb(h);
        showVitals(h);
        showThisPc(h);
    }

    /** The bulb next to Power: hidden without lights; the first tap before setup opens setup, then it toggles. */
    private void showBulb(KynthosHardware.Hardware h) {
        bulbHost.removeAllViews();
        KynthosHardware.BulbAction action = KynthosHardware.bulbAction(h);
        bulbHost.setVisibility(action == KynthosHardware.BulbAction.HIDDEN ? View.GONE : View.VISIBLE);
        if (action == KynthosHardware.BulbAction.HIDDEN) return;
        boolean lit = action == KynthosHardware.BulbAction.TOGGLE && h.lights.on;
        int color = KynthosHardware.colorOf(h.lights.color);
        LinearLayout b = new LinearLayout(a);
        b.setGravity(Gravity.CENTER);
        b.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, lit ? color : KynthosBlocks.LINE, 6, a));
        b.setPadding(KynthosBlocks.cqw(a, 3.4f), 0, KynthosBlocks.cqw(a, 3.4f), 0);
        b.addView(KynthosBlocks.icon(a, KynthosBlocks.Icon.BULB, 3.8f, lit ? color : KynthosUi.TEXT));
        b.setContentDescription("Lights on or off");
        KynthosViews.focusable(b);
        b.setOnClickListener(v -> onBulb(h));
        bulbHost.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void onBulb(KynthosHardware.Hardware h) {
        if (KynthosHardware.bulbAction(h) == KynthosHardware.BulbAction.SETUP) {
            HardwareActivity.open(a, HardwareActivity.LIGHTS);
            return;
        }
        boolean next = !h.lights.on;
        String pc = KynthosPcs.inUseId(a);
        java.util.Map<String, Object> change = new java.util.HashMap<>();
        change.put("on", next);
        KynthosTasks.run(a, () -> HardwareClient.post(api, pc, PcWord.isLaptopInUse(a), "/pc/lights", change), fresh -> {
            showHardware(fresh);
            KynthosTasks.toast(a, next ? "Lights on" : "Lights off");
        });
    }

    /** "CPU 44° · GPU 51°" and "Lights" chips under the live picture; each opens its page. */
    private void showVitals(KynthosHardware.Hardware h) {
        vitalsBox.removeAllViews();
        boolean temps = KynthosHardware.hasTemps(h);
        String chip = KynthosHardware.lightsChip(h);
        boolean any = temps || chip != null;
        vitalsHost.setVisibility(any ? View.VISIBLE : View.GONE);
        if (!any) return;
        if (temps) vitalsBox.addView(vitalChip(KynthosHardware.tempsLine(h), 0, HardwareActivity.TEMPS));
        if (chip != null) {
            boolean lit = h.lights.on && !KynthosHardware.lightsNeedSetup(h);
            vitalsBox.addView(vitalChip(chip, lit ? KynthosHardware.colorOf(h.lights.color) : 0, HardwareActivity.LIGHTS));
        }
    }

    private View vitalChip(String text, int dotColor, String page) {
        TextView t = KynthosBlocks.text(a, (dotColor != 0 ? "● " : "") + text, 3f, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM);
        if (dotColor != 0) {
            SpannableString sp = new SpannableString(t.getText());
            sp.setSpan(new ForegroundColorSpan(dotColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            t.setText(sp);
        }
        t.setSingleLine(true);
        t.setEllipsize(null);
        t.setPadding(KynthosBlocks.cqw(a, 2.6f), KynthosBlocks.cqw(a, 1.3f), KynthosBlocks.cqw(a, 2.6f), KynthosBlocks.cqw(a, 1.3f));
        t.setBackground(KynthosBlocks.shape(Color.argb(40, 255, 255, 255), KynthosBlocks.LINE, 5, a));
        KynthosViews.focusable(t);
        t.setOnClickListener(v -> HardwareActivity.open(a, page));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(KynthosBlocks.cqw(a, 1.6f));
        t.setLayoutParams(lp);
        return t;
    }

    /** The "This PC" section: Temperatures, Lights, and Setup and health. */
    private void showThisPc(KynthosHardware.Hardware h) {
        thisPcBox.removeAllViews();
        SetupHealth.Report hr = setupHealth != null ? setupHealth : SetupHealthClient.last(KynthosPcs.inUseId(a));
        if (h == null && hr == null) {
            thisPcBox.setVisibility(View.GONE);
            return;
        }
        thisPcBox.setVisibility(View.VISIBLE);
        thisPcBox.addView(KynthosBlocks.section(a, "This PC", null, null));
        LinearLayout rows = KynthosBlocks.rows(a);
        if (h != null) {
            KynthosBlocks.row(a, rows, "Temperatures", KynthosHardware.tempsRowSmall(h),
                    KynthosBlocks.value(a, "-".equals(KynthosHardware.cpuTempValue(h)) ? "›" : SetBlocks.chevron(KynthosHardware.cpuTempValue(h))))
                    .setOnClickListener(v -> HardwareActivity.open(a, HardwareActivity.TEMPS));
            if (KynthosHardware.lightsVisible(h)) {
                String dot = KynthosHardware.lightsNeedSetup(h) ? "" : "● ";
                TextView value = KynthosBlocks.value(a, dot + "›");
                if (!dot.isEmpty()) {
                    SpannableString sp = new SpannableString(value.getText());
                    sp.setSpan(new ForegroundColorSpan(KynthosHardware.colorOf(h.lights.color)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    value.setText(sp);
                }
                KynthosBlocks.row(a, rows, "Lights", KynthosHardware.lightsRowSmall(h), value)
                        .setOnClickListener(v -> HardwareActivity.open(a, HardwareActivity.LIGHTS));
            } else {
                KynthosBlocks.row(a, rows, "Lights", KynthosHardware.lightsRowSmall(h), null).setAlpha(0.45f);
            }
        }
        if (!KynthosTv.isTv(a)) {
            KynthosBlocks.row(a, rows, "Setup and health", null,
                    KynthosBlocks.value(a, SetBlocks.chevron(SetupHealth.rowValue(hr))))
                    .setOnClickListener(v -> HardwareActivity.open(a, HardwareActivity.HEALTH, KynthosPcs.inUseId(a)));
        }
        thisPcBox.addView(rows, KynthosUi.matchWidth());
        KynthosMotion.pressAll(thisPcBox);
    }

    /** "85° / 71°" with the slash muted; amber when either is hot. */
    private void showSensors(KynthosApi.Sensors s) {
        if (s.cpu_celsius != null) {
            String cpu = String.format(Locale.US, "%.0f°", s.cpu_celsius);
            String gpu = s.gpu_celsius == null ? "" : String.format(Locale.US, " / %.0f°", s.gpu_celsius);
            SpannableString text = new SpannableString(cpu + gpu);
            int slash = text.toString().indexOf('/');
            if (slash >= 0) text.setSpan(new ForegroundColorSpan(KynthosUi.MUTED), slash, slash + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            cpuPill.setText(text);
            boolean hot = s.cpu_celsius >= HOT_CELSIUS || (s.gpu_celsius != null && s.gpu_celsius >= HOT_CELSIUS);
            cpuPill.setTextColor(hot ? KynthosUi.WARN : KynthosUi.TEXT);
            cpuPill.setVisibility(View.VISIBLE);
        }
        if (s.battery_percent != null) {
            boolean plugged = Boolean.TRUE.equals(s.plugged_in);
            batteryPill.setText("▮ " + s.battery_percent + "%");
            batteryPill.setTextColor(!plugged && s.battery_percent <= LOW_BATTERY ? KynthosUi.WARN : KynthosUi.TEXT);
            batteryPill.setVisibility(View.VISIBLE);
        }
    }

    /** .vol: a round 9cqw speaker button, the slider, and the level in mono at the right. */
    private void showVolume() {
        volumeBox.removeAllViews();
        if (volume == null) return;
        android.widget.FrameLayout spk = new android.widget.FrameLayout(a);
        spk.addView(KynthosBlocks.icon(a, volume.muted ? KynthosBlocks.Icon.SPEAKER_MUTED : KynthosBlocks.Icon.SPEAKER, 4.6f, KynthosUi.TEXT),
                new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        spk.setBackground(KynthosBlocks.shape(volume.muted ? KynthosUi.ACCENT_DIM : android.graphics.Color.argb(18, 255, 255, 255), 0, 50, a));
        spk.setContentDescription(volume.muted ? "Unmute" : "Mute");
        KynthosViews.focusable(spk);
        spk.setOnClickListener(v -> KynthosTasks.run(a, () -> api.setVolume(null, !volume.muted), r -> { volume = r; showVolume(); }));
        volumeBox.addView(spk, new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 9), KynthosBlocks.cqw(a, 9)));

        TextView level = KynthosBlocks.text(a, volume.muted ? "muted" : String.valueOf(volume.level), 3.2f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        level.setGravity(Gravity.END);
        PcBlocks.Slider slider = new PcBlocks.Slider(a, volume.level, volume.muted);
        slider.setOnChange((value, done) -> {
            level.setText(String.valueOf(value));
            if (done) KynthosTasks.run(a, () -> api.setVolume(value, null), r -> { volume = r; showVolume(); });
        });
        LinearLayout.LayoutParams sp = KynthosUi.grow();
        sp.setMarginStart(KynthosBlocks.cqw(a, 3));
        volumeBox.addView(slider, sp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 10), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(KynthosBlocks.cqw(a, 3));
        volumeBox.addView(level, lp);
    }

    /** The Games drive (D:) first, then the others: "D: Games   289 GB free of 931", a thin bar, amber when low. */
    private void showStorage(KynthosApi.Health h) {
        storageBox.removeAllViews();
        if (h == null || h.drives == null) return;
        List<KynthosApi.Drive> drives = new ArrayList<>(h.drives);
        drives.sort((x, y) -> Integer.compare(rank(x), rank(y)));
        boolean first = true;
        for (KynthosApi.Drive d : drives) {
            if (d.total_bytes <= 0) continue;
            boolean low = d.below_floor || d.free_bytes < d.floor_bytes || d.free_bytes < d.total_bytes * LOW_FREE_FRACTION;
            LinearLayout line = KynthosUi.row(a);
            line.addView(KynthosBlocks.text(a, driveName(d), 3.4f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR), KynthosUi.grow());
            line.addView(KynthosBlocks.text(a, KynthosText.bytes(d.free_bytes) + " free of " + totalGb(d.total_bytes), 3.4f, KynthosUi.MUTED, KynthosUi.Weight.MONO));
            line.setPadding(0, KynthosBlocks.cqw(a, first ? 1 : 3), 0, KynthosBlocks.cqw(a, 1));
            first = false;
            storageBox.addView(line, KynthosUi.matchWidth());
            storageBox.addView(PcBlocks.bar(a, (float) (d.total_bytes - d.free_bytes) / d.total_bytes, low, 1.6f));
        }
    }

    private static int rank(KynthosApi.Drive d) {
        return d.root != null && d.root.toUpperCase(Locale.US).startsWith("D") ? 0 : 1;
    }

    /** "D: Games", "C: Windows"; any other drive keeps its letter. */
    private static String driveName(KynthosApi.Drive d) {
        String root = d.root == null ? "" : d.root.replace("\\", "");
        String up = root.toUpperCase(Locale.US);
        if (up.startsWith("D")) return root + " Games";
        if (up.startsWith("C")) return root + " Windows";
        return root;
    }

    private static String totalGb(long bytes) {
        return String.format(Locale.US, "%.0f", bytes / 1073741824.0);
    }
}
