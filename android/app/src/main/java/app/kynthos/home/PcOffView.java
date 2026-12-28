package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The calm full-screen page for a PC that does not answer (round 16, 3b): an orb, "Your PC is not
 * answering", and Wake my PC (only when the wake data is known) and Try again. It asks the PC again
 * every {@link PcOffState#RECHECK_MS} on its own and tells its host when the PC answers, so the
 * host can leave the page. Used by the Library and Downloads tabs and by the launcher.
 *
 * <p>The cause decides the words and buttons ({@link PcOffState}): when Tailscale is clearly the
 * problem the title and text say so and "Open Tailscale" replaces Wake my PC.
 */
final class PcOffView {
    private static final String TAILSCALE = "com.tailscale.ipn";
    private static final long READY_SHOW_MS = 700;

    interface Host {
        /** The PC answered: leave this page. */
        void onAnswered();

        /** "PC help" on the wake failure pill. */
        void onWakeHelp();
    }

    /**
     * What the view shows around the buttons. {@link #page} is the calm full page (round 16, 3b), with the
     * two route buttons when {@code routes}; {@link #banner} keeps {@code below} (the saved games or the
     * saved downloads) on screen under an amber banner (round 17, 1a and 1c).
     */
    static final class Layout {
        final boolean routes;
        final String title;
        final String text;
        final boolean wake;
        final View below;

        private Layout(boolean routes, String title, String text, boolean wake, View below) {
            this.routes = routes;
            this.title = title;
            this.text = text;
            this.wake = wake;
            this.below = below;
        }

        static Layout page(boolean routes) {
            return new Layout(routes, null, null, true, null);
        }

        static Layout banner(String title, String text, boolean wake, View below) {
            return new Layout(false, title, text, wake, below);
        }

        boolean isBanner() {
            return below != null;
        }
    }

    private final Activity a;
    private final TvUi ui;
    private final Layout layout;
    private final KynthosConfig config;
    /** What the page shows now; replaced (and the page rebuilt) when a re-check finds the cause changed. */
    private PcOffState state;
    private final Host host;
    private final boolean trapVertical;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final FrameLayout root;
    private final FrameLayout pillHost;
    /** Holds the title, text and buttons, so they can be rebuilt when the cause changes. */
    private final FrameLayout bodyHost;
    private final TextView status;
    private final List<TextView> buttons = new ArrayList<>();
    private WakeFlow wakeFlow;
    private boolean running;
    private boolean answered;
    private boolean checking;
    /** Set by {@link #stop()}: a late answer must not close a panel opened since or load a newer page. */
    private boolean stopped;
    private final Runnable answeredLater = this::notifyAnswered;

    /** The only way the host hears of an answer: never after {@link #stop()}. */
    private void notifyAnswered() {
        if (!stopped) host.onAnswered();
    }

    /**
     * @param trapVertical keep Up and Down on the buttons (the launcher's panel layer, where the
     *                     window's focus search could pick a card behind the page)
     */
    PcOffView(Activity a, TvUi ui, KynthosConfig config, PcOffState state, boolean trapVertical, Host host) {
        this(a, ui, config, state, trapVertical, host, Layout.page(false));
    }

    PcOffView(Activity a, TvUi ui, KynthosConfig config, PcOffState state, boolean trapVertical, Host host, Layout layout) {
        this.layout = layout;
        this.a = a;
        this.ui = ui;
        this.config = config;
        this.state = state;
        this.host = host;
        this.trapVertical = trapVertical;
        root = new FrameLayout(a);
        root.setBackground(new KynthosScene.Land(TvUi.PAIR, KynthosScene.Time.NIGHT, 0.6f));
        pillHost = new FrameLayout(a);
        pillHost.setVisibility(View.GONE);
        bodyHost = new FrameLayout(a);
        status =ui.text("", 1.3f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        build();
    }

    View view() {
        return root;
    }

    /** The state for right now: the VPN, the saved address, the saved wake data and the network. */
    static PcOffState currentState(Activity a, KynthosConfig config) {
        return PcOffState.decide(Tailscale.up(a), config == null ? null : config.host,
                KynthosWake.canWake(a), KynthosWake.canReachForWake(a));
    }

    /** Starts the 20 second re-check and, with {@code takeFocus}, puts the focus on the first button. */
    void start(boolean takeFocus) {
        running = true;
        main.removeCallbacks(recheck);
        main.postDelayed(recheck, PcOffState.RECHECK_MS);
        if (takeFocus && !buttons.isEmpty()) buttons.get(0).post(() -> buttons.get(0).requestFocus());
    }

    /** Stops the re-check and any wake in progress. */
    void stop() {
        stopped = true;
        running = false;
        main.removeCallbacks(recheck);
        main.removeCallbacks(answeredLater);
        if (wakeFlow != null) wakeFlow.onBack();
    }

    /** Back: closes the wake pill when it is up. Returns true when it did. */
    boolean onBack() {
        return wakeFlow != null && wakeFlow.onBack();
    }

    // ---------------------------------------------------------------- Views

    private void build() {
        root.addView(bodyHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        buildBody();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        lp.rightMargin = ui.cq(4f);
        lp.bottomMargin = ui.cq(1.6f);
        root.addView(KeyLegend.row(a, ui, new String[][]{{"OK", "choose"}, {"Back", "home"}}), lp);
        root.addView(pillHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** The orb, words and buttons for {@link #state}; run again when the cause changes. */
    private void buildBody() {
        buttons.clear();
        if (layout.isBanner()) {
            buildBanner();
            return;
        }
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        boolean tailscale = state.cause == PcOffState.Cause.TAILSCALE_OFF;

        View orb = new Orb(a);
        int orbSize = ui.cq(8f);
        col.addView(orb, new LinearLayout.LayoutParams(orbSize, orbSize));

        TextView title = ui.text(tailscale ? "Tailscale is off on this TV" : PcOffState.TITLE, 2.8f, TvUi.TEXT, KynthosUi.Weight.BOLD, 2);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = ui.cq(1.6f);
        col.addView(title, tp);

        TextView body = ui.text(tailscale
                ? "Kynthos reaches your PC through Tailscale. Turn it on, then come back."
                : PcOffState.BODY, 1.7f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 3);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ui.cq(46f), ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = ui.cq(1.4f);
        col.addView(body, bp);

        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER);
        row.setClipChildren(false);
        if (tailscale) {
            Intent open = tailscaleIntent();
            if (open != null) addButton(row, "Open Tailscale", v -> openTailscale(open));
            addButton(row, "Try again", v -> check(true));
        } else {
            if (state.showWake) addButton(row, "Wake my PC", v -> wake());
            addButton(row, "Try again", v -> check(true));
        }
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = ui.cq(2.4f);
        col.addView(row, rp);
        if (layout.routes) {
            LinearLayout.LayoutParams routeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            routeLp.topMargin = ui.cq(0.6f);
            col.addView(TvOfflineViews.routes(a, ui), routeLp);
        }

        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ui.cq(46f), ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = ui.cq(1.6f);
        col.addView(status, sp);

        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        bodyHost.addView(col, cp);
    }

    /**
     * The amber banner (dot, title, a line that doubles as the checking status, then Wake my PC and Try
     * again) over the saved content. Focus order: Wake my PC, Try again, the saved content, the routes.
     */
    private void buildBanner() {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(ui.cq(4), ui.cq(7.5f), ui.cq(4), 0);

        LinearLayout banner = new LinearLayout(a);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setClipChildren(false);
        int padH = ui.cq(1.8f);
        int padV = ui.cq(1.1f);
        banner.setPadding(padH, padV, padH, padV);
        banner.setBackground(bannerBackground());
        View dot = new View(a);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(TvUi.WARN);
        dot.setBackground(g);
        banner.addView(dot, new LinearLayout.LayoutParams(ui.cq(1.0f), ui.cq(1.0f)));

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(ui.text(layout.title, 1.7f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1));
        status.setGravity(Gravity.START);
        status.setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.cq(1.3f));
        if (status.getText().length() == 0) status.setText(layout.text);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = ui.cq(0.2f);
        words.addView(status, sp);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.setMarginStart(ui.cq(1.4f));
        banner.addView(words, wp);

        LinearLayout row = new LinearLayout(a);
        row.setClipChildren(false);
        if (layout.wake && state.showWake && state.cause != PcOffState.Cause.TAILSCALE_OFF) addButton(row, "Wake my PC", v -> wake());
        addButton(row, "Try again", v -> check(true));
        banner.addView(row);
        col.addView(banner, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bp.topMargin = ui.cq(1.5f);
        col.addView(layout.below, bp);
        bodyHost.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private GradientDrawable bannerBackground() {
        int warn = TvUi.WARN;
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.argb(20, Color.red(warn), Color.green(warn), Color.blue(warn)));
        d.setStroke(Math.max(1, ui.cq(0.1f)), Color.argb(102, Color.red(warn), Color.green(warn), Color.blue(warn)));
        d.setCornerRadius(ui.cq(1.4f));
        return d;
    }

    /** True when Wake my PC is offered here (a game pressed on the saved grid wakes through it). */
    boolean canWake() {
        return state.showWake && state.cause != PcOffState.Cause.TAILSCALE_OFF;
    }

    /** Starts the same wake as the Wake my PC button; the host hears {@link Host#onAnswered} when the PC is up. */
    void startWake() {
        wake();
    }

    /** Opens the Tailscale app; a TV without it (or that refuses) gets a plain line instead of a crash. */
    private void openTailscale(Intent open) {
        try {
            a.startActivity(open);
        } catch (android.content.ActivityNotFoundException | SecurityException e) {
            status.setText("Could not open Tailscale on this TV. Open it from the apps list.");
        }
    }

    /** A re-check found the PC still silent: show the words and buttons for what is true now. */
    private void refreshCause(KynthosConfig c) {
        PcOffState now = currentState(a, c);
        if (!now.differsFrom(state)) return;
        boolean hadFocus = root.hasFocus();
        state = now;
        if (status.getParent() instanceof ViewGroup) ((ViewGroup) status.getParent()).removeView(status);
        if (layout.below != null && layout.below.getParent() instanceof ViewGroup) ((ViewGroup) layout.below.getParent()).removeView(layout.below);
        bodyHost.removeAllViews();
        buildBody();
        if (hadFocus && !buttons.isEmpty()) buttons.get(0).requestFocus();
    }

    private void addButton(LinearLayout row, String label, View.OnClickListener click) {
        TextView b = ui.button(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.cq(1.6f));
        b.setPadding(ui.cq(2.4f), ui.cq(1.0f), ui.cq(2.4f), ui.cq(1.0f));
        b.setOnClickListener(click);
        b.setOnKeyListener((v, code, e) -> onButtonKey(b, code, e));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (!buttons.isEmpty()) lp.setMarginStart(ui.cq(1.4f));
        row.addView(b, lp);
        buttons.add(b);
    }

    /** Left and Right move between the buttons and stay on the page; Up and Down too when trapped. */
    private boolean onButtonKey(TextView b, int code, KeyEvent e) {
        boolean sideways = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean vertical = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (!sideways && !(vertical && trapVertical)) return false;
        if (sideways && e.getAction() == KeyEvent.ACTION_DOWN) {
            boolean right = code == KeyEvent.KEYCODE_DPAD_RIGHT;
            int at = buttons.indexOf(b);
            int next = buttons.size() == 2 && state.showWake && state.cause != PcOffState.Cause.TAILSCALE_OFF
                    ? (PcOffState.move(at == 0 ? PcOffState.Focus.WAKE : PcOffState.Focus.TRY_AGAIN, right, true)
                            == PcOffState.Focus.WAKE ? 0 : 1)
                    : Math.max(0, Math.min(buttons.size() - 1, at + (right ? 1 : -1)));
            buttons.get(next).requestFocus();
        }
        return true;
    }

    private Intent tailscaleIntent() {
        Intent i = a.getPackageManager().getLeanbackLaunchIntentForPackage(TAILSCALE);
        return i != null ? i : a.getPackageManager().getLaunchIntentForPackage(TAILSCALE);
    }

    /** The orb: a soft accent disc with a thin ring and a drawn power symbol (no emoji). */
    private final class Orb extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Orb(Activity c) {
            super(c);
            int accent = TvUi.ACCENT;
            GradientDrawable disc = new GradientDrawable();
            disc.setShape(GradientDrawable.OVAL);
            disc.setColor(Color.argb(38, Color.red(accent), Color.green(accent), Color.blue(accent)));
            disc.setStroke(Math.max(1, ui.cq(0.1f)), Color.argb(76, Color.red(accent), Color.green(accent), Color.blue(accent)));
            setBackground(disc);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float r = w * 0.2f;
            float cx = w / 2f;
            float cy = w / 2f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(w * 0.05f);
            paint.setColor(TvUi.TEXT);
            canvas.drawArc(new RectF(cx - r, cy - r + w * 0.02f, cx + r, cy + r + w * 0.02f), -60, 300, false, paint);
            canvas.drawLine(cx, cy - r * 1.15f, cx, cy - r * 0.1f, paint);
        }
    }

    // ---------------------------------------------------------------- Checking and waking

    private final Runnable recheck = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            main.postDelayed(this, PcOffState.RECHECK_MS);
            check(false);
        }
    };

    /** Asks the PC once, off the main thread; leaves the page by itself when it answers. */
    private void check(boolean manual) {
        if (checking || answered || stopped) return;
        KynthosConfig c = config != null ? config : KynthosConfig.load(a);
        if (c == null) return;
        checking = true;
        if (manual) status.setText("Checking...");
        new Thread(() -> {
            boolean ok;
            try {
                KynthosApi.quick(c).status();
                ok = true;
            } catch (Exception e) {
                ok = false;
            }
            boolean up = ok;
            a.runOnUiThread(() -> {
                checking = false;
                if (stopped || a.isFinishing() || answered) return;
                if (up) {
                    ready();
                    return;
                }
                // Still silent: the cause may have changed (Tailscale came on or went off, the network moved).
                refreshCause(c);
                if (manual) status.setText("Still not answering. Kynthos will keep checking.");
            });
        }, "kynthos-pcoff-check").start();
    }

    private void ready() {
        if (answered || stopped) return;
        answered = true;
        running = false;
        main.removeCallbacks(recheck);
        status.setText("Your PC is ready");
        status.setTextColor(TvUi.TEXT);
        main.postDelayed(answeredLater, READY_SHOW_MS);
    }

    /** Wake my PC: the saved MACs and the existing wake pill (waking, then ready or a plain failure). */
    private void wake() {
        KynthosConfig c = config != null ? config : KynthosConfig.load(a);
        if (c == null) return;
        if (wakeFlow == null) {
            wakeFlow = new WakeFlow(a, ui, pillHost, c, this::ready, host::onWakeHelp);
        }
        wakeFlow.start();
    }
}
