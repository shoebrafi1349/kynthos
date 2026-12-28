package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * The TV's Family home, round 53 (with tuned slider values,
 * {@code pc/doc/mockups/round-53-family-home-rows-sketch.html}). Top left: the glass bar, today's weather, the
 * greeting by the hour and the folding music player. Top right: the big bold clock (the time is read from it
 * while getting ready) and one tilted sketch from the phone. Below: the app rows, only the focused one in full
 * and the next peeking. Bottom: key hints (can be hidden) and "hold Home  Games home". Behind it all, the lamp
 * by the hour. Every position comes from {@link FamilyLayout}.
 */
final class FamilyHome {
    static final String TAG_GAME = "gm:";
    /** The top part slides up by this much (cq at scale 1, the page's --scroll) when a lower row is focused. */
    private static final float ASIDE_LIFT = 18f;
    private static final long ASIDE_MS = 450;

    private final HomeHost host;
    private final TvUi ui;
    private Runnable onWifi;
    private Runnable onSettings;

    private Stage stage;
    private WashView wash;
    private TextView clockText;
    private TextView dateText;
    private TextView greeting;
    private FamilyWeatherRow weather;
    private View weatherView;
    private FamilyPlayer player;
    private View playerView;
    private FamilySketchCard sketch;
    private View sketchView;
    private LinearLayout bar;
    private FamilyRows rows;
    private TonightRow tonight;
    private FamilyHints hints;
    private HomeComfort comfort;
    private View vignetteView;
    private int rowsIndex;
    private boolean aside;

    FamilyHome(HomeHost host) {
        this.host = host;
        this.ui = host.ui();
    }

    /** Round 64: the Tonight row, drawn second among the rows and refreshed on its own schedule. */
    void setTonight(TonightRow tonight) {
        this.tonight = tonight;
        if (rows != null) rows.setTonight(tonight);
    }

    void setActions(Runnable onWifi, Runnable onSettings) {
        this.onWifi = onWifi;
        this.onSettings = onSettings;
    }

    boolean isShowing() {
        return stage != null && stage.getVisibility() == View.VISIBLE;
    }

    View view() {
        return stage;
    }

    void show(FrameLayout hostView, String keep) {
        if (stage == null) buildStage();
        if (stage.getParent() == null) {
            hostView.addView(stage, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        stage.setVisibility(View.VISIBLE);
        rows.rebuild(stage, rowsIndex);
        player.start();
        sketch.start();
        weather.show(FamilyWeather.saved(host.activity()));
        applyHints();
        wash.start();
        comfort.applySafe(stage, wash, vignetteView);
        comfort.start();
        updateClock();
        View target = keep != null ? stage.findViewWithTag(keep) : null;
        if ((target == null || !target.requestFocus()) && !rows.focus(rows.focusedRow(), false)) focusBar();
        onFocusMoved(stage.findFocus());
    }

    void hide() {
        if (stage != null) stage.setVisibility(View.GONE);
        if (wash != null) wash.stop();
        if (comfort != null) comfort.stop();
        if (player != null) player.stop();
        if (sketch != null) sketch.stop();
    }

    void release() {
        hide();
    }

    /** Safe margins or Protect the screen changed in the Look. */
    void refreshComfort() {
        if (comfort == null) return;
        comfort.applySafe(stage, wash, vignetteView);
        comfort.refresh();
    }

    /** The gear's "Key hints" changed: show or hide both hint lines. */
    void applyHints() {
        if (hints != null) hints.setVisible(FamilyHints.enabled(host.activity()));
    }

    // ---------------------------------------------------------------- Building

    private void buildStage() {
        Activity a = host.activity();
        stage = new Stage(a);
        stage.setFocusable(false);
        stage.setClipChildren(false);
        stage.setBackgroundColor(TvUi.PAGE);
        wash = new WashView(a, ui);
        stage.addView(wash, match());
        View vignette = vignetteView = new View(a);
        vignette.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{TvUi.page(204), TvUi.page(0), TvUi.page(0)}));
        stage.addView(vignette, match());

        rowsIndex = stage.getChildCount();

        bar = FamilyBar.build(ui, () -> run(onWifi), () -> run(onSettings));
        put(bar, FamilyLayout.El.BAR, ViewGroup.LayoutParams.WRAP_CONTENT, ui.cq(FamilyBar.HEIGHT));

        weather = new FamilyWeatherRow(ui);
        weatherView = weather.build();
        put(weatherView, FamilyLayout.El.WEATHER, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);

        greeting = ui.text("", 3.7f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        greeting.setShadowLayer(ui.cq(1.2f), 0, ui.cq(0.1f), Color.argb(128, 0, 0, 0));
        greeting.setLetterSpacing(-0.01f);
        put(greeting, FamilyLayout.El.GREETING, ui.cq(46f), ViewGroup.LayoutParams.WRAP_CONTENT);

        player = new FamilyPlayer(ui);
        playerView = player.build();
        player.setOnShownChanged(() -> onFocusMoved(stage.findFocus()));
        put(playerView, FamilyLayout.El.PLAYER, ui.cq(40f), ui.cq(6.2f));

        sketch = new FamilySketchCard(a, ui);
        sketchView = sketch.build();
        put(sketchView, FamilyLayout.El.SKETCH, sketch.widthPx(), sketch.heightPx());

        View clockBox = buildClock();
        put(clockBox, FamilyLayout.El.CLOCK, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);

        hints = new FamilyHints(ui);
        put(hints.buildLegend(), FamilyLayout.El.HINTS, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        put(hints.buildGamesNote(), FamilyLayout.El.GAMES_HINT, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        comfort = new HomeComfort(host);
        comfort.setStill(clockBox, stage.getChildAt(stage.getChildCount() - 2), stage.getChildAt(stage.getChildCount() - 1));
        comfort.applySafe(stage, wash, vignetteView);

        rows = new FamilyRows(host);
        rows.setTonight(tonight);
        stage.getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> {
            if (isShowing()) onFocusMoved(now);
        });
    }

    private View buildClock() {
        LinearLayout col = new LinearLayout(host.activity());
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.END);
        clockText = ui.text("", 12f, Color.WHITE, KynthosUi.Weight.SEMIBOLD, 1);
        clockText.setGravity(Gravity.END);
        clockText.setEllipsize(null);
        // One line, measured whole: with the small am/pm span and tight letter spacing it wrapped after "7:" (2026-11-08).
        clockText.setSingleLine(true);
        clockText.setLetterSpacing(-0.035f);
        clockText.setShadowLayer(ui.cq(1.4f), 0, ui.cq(0.2f), Color.argb(128, 0, 0, 0));
        clockText.setFontFeatureSettings("tnum");
        // A fixed box, right-aligned: measured to the text's own width the tight spacing clipped the first digit.
        col.addView(clockText, new LinearLayout.LayoutParams(ui.cq(46f), ViewGroup.LayoutParams.WRAP_CONTENT));
        dateText = ui.text("", 2f, (TvUi.TEXT & 0x00FFFFFF) | (224 << 24), KynthosUi.Weight.MEDIUM, 1);
        dateText.setGravity(Gravity.END);
        dateText.setEllipsize(null);
        dateText.setSingleLine(true);
        dateText.setShadowLayer(ui.cq(0.8f), 0, ui.cq(0.1f), Color.argb(153, 0, 0, 0));
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dp.topMargin = ui.cq(1.4f);
        col.addView(dateText, dp);
        return col;
    }

    /**
     * Adds {@code v} where the approved layout puts {@code el}: its anchor corner at the computed point, scaled by
     * the element's size times its group's scale about that corner.
     */
    private void put(View v, FamilyLayout.El el, int w, int h) {
        FamilyLayout.Place p = FamilyLayout.place(el);
        FrameLayout.LayoutParams lp = p.fromRight
                ? TvUi.atRight(ui.cq(p.right()), ui.cq(p.y), w, h)
                : TvUi.at(ui.cq(p.x), ui.cq(p.y), w, h);
        stage.addView(v, lp);
        v.setScaleX(p.scale);
        v.setScaleY(p.scale);
        v.setPivotY(0f);
        if (p.fromRight) {
            v.addOnLayoutChangeListener((x, l, t, r, b, ol, ot, or, ob) -> x.setPivotX(r - l));
        } else {
            v.setPivotX(0f);
        }
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private static void run(Runnable r) {
        if (r != null) r.run();
    }

    // ---------------------------------------------------------------- Clock, greeting, lamp, weather

    /** Every clock tick (and on show): the time, the date, the greeting and lamp by the hour, the weather. */
    void updateClock() {
        if (clockText == null) return;
        Activity a = host.activity();
        Date now = new Date();
        // The clock follows the TV's font and the Home clock size row (Settings, Look and fonts).
        clockText.setTypeface(Fonts.roleFace(a, "clock", KynthosUi.Weight.SEMIBOLD));
        clockText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.cq(12f * KynthosLook.load(a).clockScale() / 1.3f));
        greeting.setTypeface(Fonts.roleFace(a, "title", KynthosUi.Weight.MEDIUM));
        if (KynthosClock.is24()) {
            clockText.setText(new SimpleDateFormat("HH:mm", Locale.US).format(now));
        } else {
            String time = new SimpleDateFormat("h:mm", Locale.US).format(now);
            String half = new SimpleDateFormat("a", Locale.US).format(now).toLowerCase(Locale.US);
            SpannableString s = new SpannableString(time + " " + half);
            int from = time.length();
            s.setSpan(new RelativeSizeSpan(0.25f), from, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new ForegroundColorSpan(Color.argb(224, 255, 255, 255)), from, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            clockText.setText(s);
        }
        dateText.setText(new SimpleDateFormat("EEEE, d MMMM", Locale.US).format(now));
        HourLook look = HourLook.at(Calendar.getInstance().get(Calendar.HOUR_OF_DAY));
        greeting.setText(look.greeting);
        wash.setLamp(look);
        player.setLineColor(TvUi.ACCENT);
        if (isShowing()) {
            FamilyWeather.refreshIfDue(a, today -> weather.show(today));
            // Tonight asks the PC when its picks are an hour old (never within ten minutes of a try); it never waits on it.
            if (tonight != null) tonight.refreshIfDue(false);
            onFocusMoved(stage.findFocus()); // the player's hint follows play and pause
        }
    }

    // ---------------------------------------------------------------- Focus, keys and hints

    private void onFocusMoved(View now) {
        if (rows == null) return;
        int row = now == null ? -1 : rows.rowOf(now);
        if (row >= 0) rows.onFocus(row, now);
        setAside(row > 0);
        hints.show(where(now, row));
    }

    private FamilyHints.Where where(View now, int row) {
        if (host.panelOpen()) return FamilyHints.Where.PANEL;
        if (host.movingApp()) return FamilyHints.Where.MOVE;
        if (now != null && now == playerView) {
            return player.isPlaying() ? FamilyHints.Where.PLAYER_PLAYING : FamilyHints.Where.PLAYER_PAUSED;
        }
        if (now != null && now.getTag() instanceof String && ((String) now.getTag()).startsWith(FamilyBar.TAG_PREFIX)) {
            return FamilyHints.Where.BAR;
        }
        return FamilyHints.Where.APP;
    }

    /** A lower row is focused: the weather, greeting, player and sketch slide up and fade (the page's --scroll). */
    private void setAside(boolean on) {
        if (on == aside) return;
        aside = on;
        sketch.setAside(on);
        float lift = on ? -ui.cq(ASIDE_LIFT * FamilyLayout.LAYOUT) : 0f;
        for (View v : new View[]{weatherView, greeting, playerView, sketchView}) {
            v.animate().cancel();
            if (TvMotion.reduced) {
                v.setAlpha(on ? 0f : 1f);
                v.setTranslationY(lift);
            } else {
                v.animate().alpha(on ? 0f : 1f).translationY(lift).setDuration(ASIDE_MS).setInterpolator(TvMotion.EASE).start();
            }
        }
    }

    /**
     * Up, Down, Left (in the bar) and Back on the Family home, decided here rather than by Android's nearest-view search: rows that
     * are hidden or peeking would otherwise take the focus. Down from the bar goes to the player (or the first row),
     * Down from the player to the row in view; Up from the first row goes to the player (or the bar). Back on any
     * row other than the first app of the first row goes there.
     */
    private boolean onKey(KeyEvent e) {
        int code = e.getKeyCode();
        if (code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN && code != KeyEvent.KEYCODE_BACK
                && code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
        if (host.movingApp() || host.panelOpen()) return false;
        View now = stage.findFocus();
        if (now == null) {
            // Nothing focused (the focus was lost): Up and Down must still land somewhere.
            if (code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                go(code == KeyEvent.KEYCODE_DPAD_UP ? FamilyNav.Target.BAR : FamilyNav.Target.FIRST_ROW, -1);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK) return onBack(e, now);
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            // N1: inside the bar Left and Right are routed by hand (the bar is scaled, which Android's search ignores).
            if (!isInBar(now)) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN) stepBar(now, code == KeyEvent.KEYCODE_DPAD_RIGHT);
            return true;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        boolean down = code == KeyEvent.KEYCODE_DPAD_DOWN;
        int row = rows.rowOf(now);
        FamilyNav.Where where = row >= 0 ? FamilyNav.Where.ROW
                : now == playerView ? FamilyNav.Where.PLAYER
                : isInBar(now) ? FamilyNav.Where.BAR : FamilyNav.Where.OTHER;
        FamilyNav.Target to = down ? FamilyNav.down(where, player.isShown()) : FamilyNav.up(where, row, player.isShown());
        go(to, row);
        return true;
    }

    /** Moves the focus to {@code to}; when the player will not take it, the next stop on the way does. */
    private void go(FamilyNav.Target to, int row) {
        switch (to) {
            case ROW_ABOVE:
                rows.focus(row - 1, false);
                break;
            case ROW_BELOW:
                rows.focus(row + 1, false);
                break;
            case FIRST_ROW:
                rows.focus(0, false);
                break;
            case PLAYER:
                if (playerView.requestFocus()) break;
                if (row < 0) rows.focus(0, false); // on the way down from the bar
                else focusBar();
                break;
            case BAR:
                focusBar();
                break;
            default:
                break;
        }
    }

    /**
     * Back, as on the page: from the bar or the player to the first row where it was; on an app that is not a
     * row's first, to that row's first app; on a lower row's first app, to the first app of the first row. On the
     * very first app it is left to the launcher. Acted on at release: a held Back (the quick menu) never gets here.
     */
    private boolean onBack(KeyEvent e, View now) {
        int row = rows.rowOf(now);
        if (row == 0 && rows.remembered(0) == 0) return false;
        if (e.getAction() != KeyEvent.ACTION_UP || e.isCanceled()) return true;
        if (row < 0) rows.focus(0, false);
        else if (rows.remembered(row) > 0) rows.focus(row, true);
        else rows.focus(0, true);
        return true;
    }

    private boolean isInBar(View v) {
        for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
            if (p == bar) return true;
        }
        return false;
    }

    /** Moves the focus one button along the bar and stops at the ends. */
    private void stepBar(View now, boolean right) {
        View button = now;
        while (button != null && button.getParent() != bar) button = button.getParent() instanceof View ? (View) button.getParent() : null;
        if (button == null) return;
        int at = bar.indexOfChild(button) + (right ? 1 : -1);
        if (at >= 0 && at < bar.getChildCount()) bar.getChildAt(at).requestFocus();
    }

    private void focusBar() {
        for (int i = 0; i < bar.getChildCount(); i++) {
            if (bar.getChildAt(i).requestFocus()) return;
        }
    }

    /** The stage routes Up, Down and Back through {@link #onKey} before the focused view sees them. */
    private final class Stage extends FrameLayout {
        Stage(Activity a) {
            super(a);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent e) {
            if (comfort != null) comfort.onKey(e);
            return onKey(e) || super.dispatchKeyEvent(e);
        }
    }
}
