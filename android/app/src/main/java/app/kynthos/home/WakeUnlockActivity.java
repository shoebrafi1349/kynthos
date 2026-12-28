package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Wake and unlock (round 98): wake the PC, unlock Windows after a fingerprint, and open a game. The same activity
 * shows its smaller pages (unlock log, When I get home, connection help), chosen with {@link #PAGE}. Phone only.
 */
public class WakeUnlockActivity extends Activity {
    static final String PAGE = "page";
    static final String MAIN = "main";
    /** The main page, and it starts at once (from "When I get home"). */
    static final String UNLOCK = "unlock";
    static final String LOG = "log";
    static final String ARRIVE = "arrive";
    static final String PROBLEMS = "problems";

    private static final String PREFS = "kynthos_wake_games";
    private static final long LOOK_EVERY_MS = 5_000;
    private static final int GAMES_SHOWN = 12;
    private static final String[] STEPS = {"Waking your PC", "PC is awake", "Signing in", "Ready"};
    private static final Gson GSON = new Gson();

    enum Now { CHECKING, ASLEEP, AWAY, LOCKED, UNLOCKED }

    private final Handler main = new Handler(Looper.getMainLooper());
    private String page;
    private String pcId;
    private String pcName;
    /** Nobody signed in since the PC was switched on. */
    private boolean poweredOn;
    private KynthosConfig config;
    private KynthosApi api;
    private LinearLayout body;

    private Now now = Now.CHECKING;
    private boolean allowed;
    private boolean looking;
    private boolean visible;
    private boolean startAtOnce;

    private Thread runner;
    private WakePc runPc;
    private WakeRun.Step step;
    private String hint = "";
    private boolean unlocking;
    private boolean finishedReady;
    private WakeProblem problem;

    private List<KynthosApi.LibraryEntry> games = new ArrayList<>();
    private boolean gamesAsked;
    private KynthosApi.LibraryEntry picked;

    static Intent intent(Context c, String page) {
        // The page is also the action, so two notifications never share one saved intent.
        return new Intent(c, WakeUnlockActivity.class).setAction(page).putExtra(PAGE, page);
    }

    static void open(Context c, String page) {
        if (c == null || KynthosTv.isTv(c) || OnlyTv.isOn(c)) return;
        c.startActivity(intent(c, page));
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        config = KynthosConfig.load(this);
        if (KynthosTv.isTv(this) || OnlyTv.isOn(this) || config == null) {
            finish();
            return;
        }
        PhoneTheme.ensure(this);
        pcId = KynthosPcs.inUseId(this);
        pcName = ArriveJob.pcName(this);
        api = new KynthosApi(config);
        page = getIntent().getStringExtra(PAGE);
        if (page == null) page = MAIN;
        startAtOnce = UNLOCK.equals(page) && saved == null;
        body = SubPage.body(this);
        setContentView(SubPage.wrap(this, title(), body, -1));
        if (isMain()) games = savedGames();
        render();
    }

    private boolean isMain() {
        return MAIN.equals(page) || UNLOCK.equals(page);
    }

    private String title() {
        switch (page) {
            case LOG: return "Unlock log and Lock now";
            case ARRIVE: return "When I get home";
            case PROBLEMS: return "Connection and wake help";
            default: return "Wake and unlock";
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        visible = true;
        if (isMain()) look.run();
        if (ARRIVE.equals(page)) render();
        if (startAtOnce) {
            startAtOnce = false;
            start(true);
        }
    }

    @Override
    protected void onPause() {
        visible = false;
        main.removeCallbacks(look);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopRun();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (isRunning()) {
            stopRun();
            KynthosBlocks.toast(this, "Stopped");
            render();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (ARRIVE.equals(page)) {
            ArrivePage.permissionAnswered(this);
            render();
        }
    }

    void render() {
        if (isFinishing() || isDestroyed()) return;
        body.removeAllViews();
        switch (page) {
            case LOG: renderLog(); break;
            case ARRIVE: ArrivePage.fill(this, body, this::render); break;
            case PROBLEMS: renderProblems(); break;
            default: renderMain();
        }
        KynthosMotion.pressAll(body);
    }

    // ------------------------------------------------------------ How the PC is

    private final Runnable look = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            if (!visible) return;
            if (!isRunning() && !looking) lookOnce();
            main.postDelayed(this, LOOK_EVERY_MS);
        }
    };

    private void lookOnce() {
        looking = true;
        KynthosTasks.runQuiet(this, () -> {
            KynthosApi quick = KynthosApi.quick(config);
            quick.status();
            UnlockClient.View v = null;
            try {
                v = new UnlockClient(quick).view();
            } catch (UnlockClient.RefusedException e) {
                android.util.Log.i("WakeUnlock", "the PC does not know Wake and unlock yet");
            }
            return new UnlockClient.View[]{v};
        }, r -> {
            looking = false;
            UnlockClient.View v = r[0];
            boolean unlocked = v == null || Boolean.FALSE.equals(v.locked);
            boolean mayUnlock = v != null && v.setUp && v.allowed;
            WakePc.rememberAllowed(this, pcId, mayUnlock);
            boolean fresh = v != null && v.poweredOn;
            boolean changed = fresh != poweredOn;
            poweredOn = fresh;
            if (changed && now == Now.LOCKED && !isRunning()) render();
            show(unlocked ? Now.UNLOCKED : Now.LOCKED, v != null && v.allowed);
            loadGames();
        }, () -> {
            looking = false;
            show(KynthosWake.canReachForWake(this) ? Now.ASLEEP : Now.AWAY, false);
        });
    }

    private void show(Now next, boolean nowAllowed) {
        if (isRunning() || (next == now && nowAllowed == allowed)) return;
        if (next != Now.UNLOCKED) finishedReady = false;
        now = next;
        allowed = nowAllowed;
        render();
    }

    // ------------------------------------------------------------ The run

    private boolean isRunning() {
        return runner != null;
    }

    private void stopRun() {
        if (runner == null) return;
        runPc.stop();
        runner.interrupt();
        runner = null;
        step = null;
    }

    /** @param unlock false for Wake only */
    private void start(boolean unlock) {
        if (isRunning()) return;
        problem = null;
        finishedReady = false;
        if (now == Now.ASLEEP && KynthosWake.cannotWake(this)) {
            problem = WakeProblem.cannotWake(pcName);
            render();
            return;
        }
        if (now == Now.ASLEEP && !KynthosWake.canWake(this)) {
            problem = WakeProblem.noAddress(pcName);
            render();
            return;
        }
        if (now == Now.AWAY) {
            problem = WakeProblem.away(pcName);
            render();
            return;
        }
        unlocking = unlock;
        step = now == Now.LOCKED ? WakeRun.Step.AWAKE : WakeRun.Step.WAKING;
        hint = "";
        final WakePc pc = new WakePc(this, config, pcId, pcName);
        final Thread[] me = new Thread[1];
        me[0] = new Thread(() -> {
            WakeRun run = new WakeRun(pc, (s, h) -> main.post(() -> {
                if (runner != me[0] || (step == s && hint.equals(h))) return;
                step = s;
                hint = h;
                render();
            }));
            WakeRun.Result result;
            try {
                result = run.run(unlock);
            } catch (InterruptedException e) {
                return; // stopped by the person
            }
            String number = UnlockKey.checkNumber(pcId);
            main.post(() -> {
                if (runner == me[0]) ended(result, number);
            });
        }, "kynthos-wake-unlock");
        runner = me[0];
        runPc = pc;
        runner.start();
        render();
    }

    private void ended(WakeRun.Result r, String number) {
        runner = null;
        step = null;
        if (isFinishing() || isDestroyed()) return;
        problem = WakeProblem.of(r, pcName, number);
        if (r.end == WakeRun.End.READY) {
            finishedReady = true;
            now = Now.UNLOCKED;
        } else if (r.end == WakeRun.End.LOCKED) {
            now = Now.LOCKED;
            KynthosBlocks.toast(this, pcName + " is awake (locked)");
        } else if (r.end == WakeRun.End.CANCELLED) {
            KynthosBlocks.toast(this, "Nothing was unlocked");
        }
        render();
        if (visible) look.run();
    }

    // ------------------------------------------------------------ Main page

    private void renderMain() {
        body.addView(pcCard(), KynthosUi.matchWidth());
        if (problem != null) body.addView(problemCard(problem), SubPage.top(this, 3));
        if (isRunning()) body.addView(progressCard(), SubPage.top(this, 3));
        else if (picked != null) body.addView(gameCard(picked), SubPage.top(this, 3));

        if (!games.isEmpty()) {
            body.addView(KynthosBlocks.section(this, "Pick game to ready", null, null));
            body.addView(gameRow(), KynthosUi.matchWidth());
        }
        body.addView(KynthosBlocks.section(this, "Wake and security", null, null));
        LinearLayout rows = KynthosBlocks.rows(this);
        row(rows, "Unlock log and Lock now", "See recent unlocks and expired passes", LOG);
        row(rows, "When I get home", KynthosArrive.summary(KynthosArrive.rules(this), KynthosArrive.wifiName(this)), ARRIVE);
        row(rows, "Connection and wake help", "Troubleshoot wake, setup, or away access", PROBLEMS);
        body.addView(rows, KynthosUi.matchWidth());
    }

    private void row(LinearLayout rows, String label, String small, String target) {
        KynthosBlocks.row(this, rows, label, small, KynthosBlocks.value(this, "›")).setOnClickListener(v -> open(this, target));
    }

    LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, this));
        int p = KynthosBlocks.cqw(this, 4);
        card.setPadding(p, p, p, p);
        return card;
    }

    private View pcCard() {
        LinearLayout card = card();
        LinearLayout top = KynthosUi.row(this);
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.addView(KynthosBlocks.text(this, pcName, 5.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        names.addView(KynthosBlocks.text(this, stateWords(), 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        top.addView(names, KynthosUi.grow());
        View more = KynthosBlocks.iconButton(this, KynthosBlocks.glyph(this, "…"), "More actions", v -> openActions());
        top.addView(more, new LinearLayout.LayoutParams(KynthosBlocks.cqw(this, 9.6f), KynthosBlocks.cqw(this, 9.6f)));
        card.addView(top, KynthosUi.matchWidth());

        TextView go = KynthosBlocks.button(this, primaryLabel(), true);
        boolean idle = !isRunning() && now != Now.CHECKING;
        go.setEnabled(idle);
        go.setAlpha(idle ? 1f : 0.55f);
        go.setOnClickListener(v -> {
            if (now == Now.UNLOCKED) play(picked);
            else start(true);
        });
        if (now != Now.UNLOCKED || picked != null) card.addView(go, SubPage.top(this, 3.6f));
        return card;
    }

    private String stateWords() {
        String lockedWords = poweredOn ? "just switched on (not signed in)" : "awake (locked)";
        if (isRunning()) return step == WakeRun.Step.WAKING ? "waking up" : lockedWords;
        switch (now) {
            case ASLEEP: return "asleep";
            case AWAY: return "not reachable from here";
            case LOCKED: return lockedWords;
            case UNLOCKED: return "unlocked";
            default: return "asking the PC...";
        }
    }

    private String primaryLabel() {
        if (now == Now.LOCKED) return "Unlock with pass";
        if (now == Now.UNLOCKED && picked != null) return "Play " + KynthosLaunch.shownName(picked);
        return "Wake and unlock";
    }

    private void openActions() {
        LinearLayout sheet = new LinearLayout(this);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(this, sheet);
        SetBlocks.sheetTitle(this, sheet, pcName + " actions");
        sheet.addView(SubPage.para(this, "Choose how to wake or manage " + pcName));
        LinearLayout rows = KynthosBlocks.rows(this);
        action(d, rows, "Wake only", "Wakes PC and stays at the Windows lock screen", () -> start(false));
        action(d, rows, "Unlock log", "See recent unlocks and expired passes", () -> open(this, LOG));
        action(d, rows, "When I get home", "Wakes the PC on home Wi-Fi", () -> open(this, ARRIVE));
        action(d, rows, "Lock now", "Lock " + pcName + " screen immediately", this::lockNow);
        sheet.addView(rows, SubPage.top(this, 3));
        TextView close = KynthosBlocks.button(this, "Close", false);
        close.setOnClickListener(v -> d.dismiss());
        sheet.addView(close, SubPage.top(this, 4));
        d.show();
    }

    private void action(android.app.Dialog d, LinearLayout rows, String label, String small, Runnable go) {
        KynthosBlocks.row(this, rows, label, small, null).setOnClickListener(v -> {
            d.dismiss();
            go.run();
        });
    }

    private void lockNow() {
        KynthosTasks.runQuietWith(this, () -> new UnlockClient(api).lock(), v -> {
            finishedReady = false;
            now = Now.LOCKED;
            KynthosBlocks.toast(this, pcName + " locked");
            render();
        }, e -> KynthosBlocks.toast(this, e instanceof UnlockClient.RefusedException ? e.getMessage()
                : KynthosTasks.failureText(e), NoticeLogic.Kind.ERROR, null, null));
    }

    private View progressCard() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int at = step == null ? 0 : step.ordinal();
        int last = unlocking ? STEPS.length : 2;
        int size = KynthosBlocks.cqw(this, 20);
        android.widget.FrameLayout ringBox = new android.widget.FrameLayout(this);
        ringBox.addView(new Ring(this, at / (float) last));
        TextView middle = KynthosBlocks.text(this, unlocking ? "2 min\npass" : "Wake", 2.9f, KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD);
        middle.setGravity(Gravity.CENTER);
        ringBox.addView(middle, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.addView(ringBox, new LinearLayout.LayoutParams(size, size));

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < last; i++) {
            boolean done = i < at || (i == at && i == 1 && !unlocking);
            String mark = done ? "✓  " : i == at ? "●  " : "○  ";
            int color = done ? KynthosUi.OK : i == at ? KynthosUi.TEXT : KynthosUi.MUTED;
            TextView t = KynthosBlocks.text(this, mark + STEPS[i], 3.7f, color, i == at ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR);
            t.setPadding(0, KynthosBlocks.cqw(this, 0.8f), 0, KynthosBlocks.cqw(this, 0.8f));
            list.addView(t);
        }
        if (!hint.isEmpty()) list.addView(SubPage.para(this, hint));
        LinearLayout.LayoutParams lp = KynthosUi.grow();
        lp.setMarginStart(KynthosBlocks.cqw(this, 5));
        card.addView(list, lp);
        return card;
    }

    /** The share of the steps that are done. */
    private static final class Ring extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float part;

        Ring(Context c, float part) {
            super(c);
            this.part = part;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth() * 0.08f;
            paint.setStrokeWidth(w);
            paint.setColor(KynthosBlocks.LINE);
            canvas.drawArc(w, w, getWidth() - w, getHeight() - w, 0, 360, false, paint);
            paint.setColor(KynthosUi.ACCENT);
            if (part > 0) canvas.drawArc(w, w, getWidth() - w, getHeight() - w, -90, 360 * part, false, paint);
        }
    }

    private View problemCard(WakeProblem p) {
        LinearLayout card = card();
        card.addView(KynthosBlocks.text(this, p.title, 4.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        card.addView(SubPage.para(this, p.text), SubPage.top(this, 1));
        for (int i = 0; i < p.steps.length; i++) {
            card.addView(SubPage.para(this, (i + 1) + ". " + p.steps[i]), SubPage.top(this, 1.4f));
        }
        if (p.fix == WakeProblem.Fix.TAILSCALE) {
            TextView site = KynthosBlocks.button(this, "Official Tailscale site ↗", false);
            site.setOnClickListener(v -> openLink(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://tailscale.com/download"))));
            card.addView(site, SubPage.top(this, 3));
        }
        if (p.button != null) {
            TextView b = KynthosBlocks.button(this, p.button, false);
            b.setOnClickListener(v -> fix(p.fix));
            card.addView(b, SubPage.top(this, 3));
        }
        return card;
    }

    private void fix(WakeProblem.Fix fix) {
        switch (fix) {
            case SETUP_PAGE:
                wakeHelp();
                break;
            case FINGERPRINT_SETTINGS:
                Intent add = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
                        ? new Intent(android.provider.Settings.ACTION_BIOMETRIC_ENROLL)
                        : new Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS);
                openLink(add);
                break;
            case TAILSCALE:
            case CHECK:
                checkConnection();
                break;
            default:
                if (isMain()) start(true);
                else open(this, MAIN);
        }
    }

    private void openLink(Intent i) {
        try {
            startActivity(i);
        } catch (android.content.ActivityNotFoundException e) {
            KynthosBlocks.toast(this, "This phone has no app to open that", NoticeLogic.Kind.ERROR, null, null);
        }
    }

    private void wakeHelp() {
        LinearLayout sheet = new LinearLayout(this);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(this, sheet);
        SetBlocks.sheetTitle(this, sheet, "Wake from sleep");
        String[] steps = {
                "Plug " + pcName + " into your router with a network cable.",
                "Switch it on by hand once, and open Kynthos on it.",
                "Choose Setup and health, then Wake from sleep, and follow the steps there.",
        };
        for (int i = 0; i < steps.length; i++) {
            sheet.addView(SubPage.para(this, (i + 1) + ". " + steps[i]), SubPage.top(this, 2));
        }
        TextView close = KynthosBlocks.button(this, "Close", false);
        close.setOnClickListener(v -> d.dismiss());
        sheet.addView(close, SubPage.top(this, 4));
        d.show();
    }

    private void checkConnection() {
        KynthosTasks.runQuiet(this, () -> KynthosApi.quick(config).status(),
                s -> {
                    problem = null;
                    KynthosBlocks.toast(this, pcName + " answers from here");
                    if (isMain()) lookOnce();
                    render();
                },
                () -> KynthosBlocks.toast(this, pcName + " still does not answer. It may be asleep, or Tailscale is off.",
                        NoticeLogic.Kind.ERROR, null, null));
    }

    // ------------------------------------------------------------ Games

    private SharedPreferences gamePrefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    /** The last list, so a game can be picked while the PC still sleeps. */
    private List<KynthosApi.LibraryEntry> savedGames() {
        String json = gamePrefs().getString(pcId, "");
        if (json.isEmpty()) return new ArrayList<>();
        try {
            List<KynthosApi.LibraryEntry> list = new ArrayList<>(Arrays.asList(GSON.fromJson(json, KynthosApi.LibraryEntry[].class)));
            if (!list.isEmpty()) picked = list.get(0);
            return list;
        } catch (com.google.gson.JsonParseException e) {
            android.util.Log.w("WakeUnlock", "the saved games could not be read", e);
            return new ArrayList<>();
        }
    }

    private void loadGames() {
        if (gamesAsked) return;
        gamesAsked = true;
        KynthosTasks.runQuiet(this, () -> {
            KynthosApi.History h = null;
            try {
                h = api.history(50);
            } catch (java.io.IOException e) {
                android.util.Log.i("WakeUnlock", "no history, so the games keep the library's order");
            }
            return lastPlayedFirst(api.library(), h);
        }, list -> {
            games = list;
            gamePrefs().edit().putString(pcId, GSON.toJson(list.toArray(new KynthosApi.LibraryEntry[0]))).apply();
            KynthosApi.LibraryEntry keep = null;
            for (KynthosApi.LibraryEntry g : list) {
                if (picked != null && picked.game_key != null && picked.game_key.equals(g.game_key)) keep = g;
            }
            picked = keep != null ? keep : list.isEmpty() ? null : list.get(0);
            render();
        }, () -> gamesAsked = false);
    }

    /** Games that can start, the last played first. */
    static List<KynthosApi.LibraryEntry> lastPlayedFirst(List<KynthosApi.LibraryEntry> library, KynthosApi.History history) {
        List<KynthosApi.LibraryEntry> left = new ArrayList<>();
        for (KynthosApi.LibraryEntry g : library) {
            if (g.apollo_uuid != null && !g.apollo_uuid.isEmpty() && !KynthosLaunch.isDesktopEntry(g) && !GameFinds.isMissing(g)) left.add(g);
        }
        List<KynthosApi.PlayedGame> played = history == null || history.games == null ? new ArrayList<>() : new ArrayList<>(history.games);
        played.sort((x, y) -> (y.last_played == null ? "" : y.last_played).compareTo(x.last_played == null ? "" : x.last_played));
        List<KynthosApi.LibraryEntry> out = new ArrayList<>();
        for (KynthosApi.PlayedGame p : played) {
            for (KynthosApi.LibraryEntry g : left) {
                if (g.apollo_uuid.equals(p.app_uuid) && !out.contains(g)) out.add(g);
            }
        }
        for (KynthosApi.LibraryEntry g : left) if (!out.contains(g)) out.add(g);
        return new ArrayList<>(out.subList(0, Math.min(GAMES_SHOWN, out.size())));
    }

    private View gameCard(KynthosApi.LibraryEntry g) {
        LinearLayout card = card();
        String name = KynthosLaunch.shownName(g);
        boolean open = now == Now.UNLOCKED;
        if (finishedReady) {
            card.addView(KynthosBlocks.text(this, "Ready. Play " + name + "?", 4.6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        } else {
            card.addView(KynthosBlocks.text(this, open ? "Ready to launch" : "Picked for " + pcName, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD));
        }
        ImageView banner = new ImageView(this);
        banner.setScaleType(ImageView.ScaleType.CENTER_CROP);
        PlayTiles.round(banner, this);
        int width = getResources().getDisplayMetrics().widthPixels - 2 * KynthosBlocks.cqw(this, 9);
        CoverArtLoader.loadLandscape(this, api, g, banner, null, width);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(width * 9f / 16f));
        bp.topMargin = KynthosBlocks.cqw(this, 2.4f);
        card.addView(banner, bp);
        card.addView(KynthosBlocks.text(this, name, 4.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), SubPage.top(this, 2.4f));
        card.addView(SubPage.para(this, open ? pcName + " unlocked" : "Tap " + primaryLabel() + " above"));
        if (open) {
            TextView play = KynthosBlocks.button(this, "Play", true);
            play.setOnClickListener(v -> play(g));
            TextView lock = KynthosBlocks.button(this, "Lock now", false);
            lock.setOnClickListener(v -> lockNow());
            card.addView(allowed || finishedReady ? SubPage.split(this, lock, play) : play, SubPage.top(this, 3));
        }
        return card;
    }

    private View gameRow() {
        LinearLayout row = new LinearLayout(this);
        int w = KynthosBlocks.cqw(this, 24);
        for (KynthosApi.LibraryEntry g : games) {
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            ImageView cover = new ImageView(this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            PlayTiles.round(cover, this);
            KynthosImages.load(this, api, KynthosApi.artPath(g.game_key, "square", w), cover, w);
            tile.addView(cover, new LinearLayout.LayoutParams(w, w));
            boolean on = g == picked;
            TextView t = KynthosBlocks.text(this, KynthosLaunch.shownName(g), 3f, on ? KynthosUi.TEXT : KynthosUi.MUTED,
                    on ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tile.addView(t, new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT));
            tile.setContentDescription(KynthosLaunch.shownName(g) + (on ? ", picked" : ""));
            tile.setOnClickListener(v -> {
                picked = g;
                render();
            });
            KynthosViews.focusable(tile);
            LinearLayout.LayoutParams lp = KynthosUi.wrap();
            lp.setMarginEnd(KynthosBlocks.cqw(this, 3));
            row.addView(tile, lp);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        return scroll;
    }

    /** The ordinary way to start a game, so its settings and launch steps apply as always. */
    private void play(KynthosApi.LibraryEntry g) {
        if (g == null) return;
        if (now != Now.UNLOCKED) {
            KynthosBlocks.toast(this, "Unlock " + pcName + " first");
            return;
        }
        KynthosTasks.run(this, () -> api.status(), s -> {
            if (isFinishing() || isDestroyed()) return;
            KynthosLaunch.launch(this, api, s.host_uuid == null ? "" : s.host_uuid, g,
                    g.orientation == null ? "landscape" : g.orientation, false);
        });
    }

    // ------------------------------------------------------------ Unlock log

    private void renderLog() {
        LinearLayout lock = card();
        lock.addView(KynthosBlocks.text(this, "Lock " + pcName, 4.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        lock.addView(SubPage.para(this, "Locks the PC screen right away"));
        TextView b = KynthosBlocks.button(this, "Lock now", false);
        b.setOnClickListener(v -> lockNow());
        lock.addView(b, SubPage.top(this, 3));
        body.addView(lock, KynthosUi.matchWidth());
        body.addView(KynthosBlocks.section(this, "Recent activity", null, null));
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.addView(SubPage.para(this, "Asking the PC..."));
        body.addView(list, KynthosUi.matchWidth());
        KynthosTasks.runQuietWith(this, () -> new UnlockClient(api).log(), entries -> {
            list.removeAllViews();
            if (entries.length == 0) list.addView(SubPage.para(this, "Nothing yet."));
            LinearLayout rows = KynthosBlocks.rows(this);
            for (UnlockClient.LogEntry e : entries) {
                LinearLayout row = KynthosBlocks.row(this, rows, time(e.at) + " " + e.text, day(e.at) + " : " + e.detail, null);
                TextView dot = KynthosBlocks.text(this, "●", 3f, "ok".equals(e.kind) ? KynthosUi.OK : "bad".equals(e.kind) ? KynthosUi.DANGER : KynthosUi.WARN,
                        KynthosUi.Weight.REGULAR);
                dot.setPadding(0, 0, KynthosBlocks.cqw(this, 3), 0);
                row.addView(dot, 0, KynthosUi.wrap());
            }
            if (entries.length > 0) list.addView(rows, KynthosUi.matchWidth());
        }, e -> {
            list.removeAllViews();
            list.addView(SubPage.para(this, e instanceof UnlockClient.RefusedException ? e.getMessage()
                    : "The log is on the PC, and " + pcName + " does not answer right now."));
        });
    }

    /** "18:42" out of "2026-12-22T18:42:00+05:30": the PC's own local time. */
    static String time(String at) {
        return at != null && at.length() >= 16 ? at.substring(11, 16) : "";
    }

    static String day(String at) {
        return at != null && at.length() >= 10 ? at.substring(0, 10) : "";
    }

    // ------------------------------------------------------------ Help

    private void renderProblems() {
        body.addView(SubPage.para(this, "Friendly fixes when " + pcName + " will not wake, unlock, or connect from away."));
        String number = UnlockKey.checkNumber(pcId);
        WakeProblem[] all = {
                WakeProblem.didNotWake(pcName),
                WakeProblem.notSetUp(pcName),
                WakeProblem.notAllowed(pcName, number),
                WakeProblem.away(pcName),
        };
        for (WakeProblem p : all) body.addView(problemCard(p), SubPage.top(this, 3));
    }
}
