package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The look of the in-stream tools (round-9-stream-tools.html): glass over the game, measured in
 * percent of the screen's long edge like the mock-up's cqw. The colours are the Kynthos tokens:
 * the phone's KynthosUi set by PhoneTheme, or the TV's TvUi set by KynthosLook, so a different
 * saved theme follows here with no colours of its own.
 */
final class StreamStyle {
    /** Above the stream engine's own overlays (the floating button sits at 9999dp). */
    static final float LAYER_ELEVATION = 1_000_000f;

    final Activity a;
    final boolean tv;
    private final float unit;

    final int surface;
    final int surface2;
    final int border;
    final int accent;
    final int accentDeep;
    final int accentDim;
    final int shine;
    final int text;
    final int muted;
    final int warn;
    final int ok;
    final int danger;
    /** The mock-up's --glass. */
    final int glass;
    final int glassLine = Color.argb(20, 255, 255, 255);

    /** True once a key moved the focus: the ring only shows then, not after a touch. */
    boolean keyNav;

    StreamStyle(Activity a, boolean tv) {
        this.a = a;
        this.tv = tv;
        if (tv) {
            TvUi.applyLook(KynthosLook.load(a));
            surface = TvUi.SURFACE;
            accent = TvUi.ACCENT;
            accentDeep = TvUi.ACCENT_DEEP;
            surface2 = PhoneTheme.mix(surface, Color.WHITE, 0.035f);
            border = Color.argb(26, 255, 255, 255);
            accentDim = TvUi.CHOSEN;
            shine = TvUi.ACCENT;
            text = TvUi.TEXT;
            muted = TvUi.MUTED;
            warn = TvUi.WARN;
            ok = TvUi.OK;
            danger = TvUi.DANGER;
            glass = TvUi.page(184);
        } else {
            PhoneTheme.ensure(a);
            boolean v79 = PhoneTheme.v79Applied();
            // Round 79 surfaces are see-through white; the stream draws them over a game, so it uses solid dark
            // equivalents (a see-through white made opaque turned the old panel white).
            surface = v79 ? KynthosUi.SURFACE : KynthosUi.SURFACE;
            surface2 = v79 ? KynthosUi.SURFACE_2 : KynthosUi.SURFACE_2;
            border = v79 ? PhoneTheme.mix(KynthosUi.SURFACE_2, Color.WHITE, 0.14f) : KynthosUi.BORDER;
            accent = KynthosUi.ACCENT;
            accentDeep = KynthosUi.ACCENT_DEEP;
            accentDim = KynthosUi.ACCENT_DIM;
            shine = KynthosUi.SHINE;
            text = KynthosUi.TEXT;
            muted = KynthosUi.MUTED;
            warn = KynthosUi.WARN;
            ok = KynthosUi.OK;
            danger = KynthosUi.DANGER;
            glass = Color.argb(184, 14, 12, 17);
        }
        int w, h;
        android.util.DisplayMetrics m = a.getResources().getDisplayMetrics();
        w = m.widthPixels;
        h = m.heightPixels;
        // A TV is read from across a room: its type is a little larger than the phone's.
        unit = Math.max(w, h) / 100f * (tv ? 1.12f : 1f);
    }

    /** Percent of the screen's long edge, in pixels (the mock-up's cqw). */
    int cq(float percent) {
        return Math.round(percent * unit);
    }

    int screenWidth() {
        return a.getResources().getDisplayMetrics().widthPixels;
    }

    TextView text(String s, float sizeCq, int color, KynthosUi.Weight weight) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeCq * unit);
        t.setTextColor(color);
        t.setTypeface(KynthosUi.font(a, weight));
        t.setIncludeFontPadding(false);
        return t;
    }

    /** A glyph in the system font, which has the symbols the Kynthos fonts lack. */
    TextView glyph(String s, float sizeCq, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeCq * unit);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    GradientDrawable round(int fill, int stroke, float radiusCq) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != 0) d.setStroke(Math.max(1, cq(0.1f)), stroke);
        d.setCornerRadius(cq(radiusCq));
        return d;
    }

    /** The focus ring: a filled wash with a crisp outline (TvUi.ringColor() on TV). */
    GradientDrawable ring(float radiusCq) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(accentDim);
        d.setStroke(Math.max(2, cq(0.25f)), tv ? TvUi.ringColor() : accent);
        d.setCornerRadius(cq(radiusCq));
        return d;
    }

    /**
     * Makes {@code v} a button that works with a finger, a remote, a gamepad and a keyboard: the
     * background is {@code normal} until a key moves the focus to it, then the focus ring.
     */
    void button(View v, GradientDrawable normal, float radiusCq, Runnable onClick) {
        v.setFocusable(true);
        v.setFocusableInTouchMode(true);
        v.setClickable(true);
        v.setBackground(normal);
        v.setOnFocusChangeListener((view, has) -> paint(view, normal, radiusCq, has));
        v.setTag(new Look(normal, radiusCq));
        if (onClick != null) v.setOnClickListener(x -> onClick.run());
        // Focusable in touch mode so a gamepad can focus it, yet one tap must click (Android would
        // spend the first tap on taking focus), so touches are handled here.
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    view.setPressed(true);
                    view.setAlpha(0.8f);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    view.setPressed(false);
                    view.setAlpha(1f);
                    if (e.getX() >= 0 && e.getX() <= view.getWidth() && e.getY() >= 0 && e.getY() <= view.getHeight()) {
                        view.performClick();
                    }
                    return true;
                case android.view.MotionEvent.ACTION_CANCEL:
                    view.setPressed(false);
                    view.setAlpha(1f);
                    return true;
                default:
                    return true;
            }
        });
    }

    /**
     * Makes v a button supporting tap and hold gestures.
     * On hold expiry, executes onHold and provides haptic feedback.
     * On release before hold expiry, executes onTap.
     */
    void holdableButton(View v, GradientDrawable normal, float radiusCq, Runnable onTap, Runnable onHold, long holdMs) {
        v.setFocusable(true);
        v.setFocusableInTouchMode(true);
        v.setClickable(true);
        v.setBackground(normal);
        v.setOnFocusChangeListener((view, has) -> paint(view, normal, radiusCq, has));
        v.setTag(new Look(normal, radiusCq));
        if (onTap != null) v.setOnClickListener(x -> onTap.run());

        int touchSlop = ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
        final boolean[] held = new boolean[1];
        final float[] startPos = new float[2];
        final Runnable holdTimer = () -> {
            held[0] = true;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (onHold != null) {
                onHold.run();
            }
        };

        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    held[0] = false;
                    startPos[0] = e.getX();
                    startPos[1] = e.getY();
                    view.setPressed(true);
                    view.setAlpha(0.8f);
                    v.postDelayed(holdTimer, holdMs);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getX() - startPos[0];
                    float dy = e.getY() - startPos[1];
                    if (Math.hypot(dx, dy) > touchSlop) {
                        v.removeCallbacks(holdTimer);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    v.removeCallbacks(holdTimer);
                    view.setPressed(false);
                    view.setAlpha(1f);
                    if (!held[0]) {
                        if (e.getX() >= 0 && e.getX() <= view.getWidth() && e.getY() >= 0 && e.getY() <= view.getHeight()) {
                            if (onTap != null) {
                                onTap.run();
                            }
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(holdTimer);
                    view.setPressed(false);
                    view.setAlpha(1f);
                    return true;
                default:
                    return true;
            }
        });
    }

    /** What a button looks like when it is not focused, kept on the view. */
    private static final class Look {
        final GradientDrawable normal;
        final float radiusCq;

        Look(GradientDrawable normal, float radiusCq) {
            this.normal = normal;
            this.radiusCq = radiusCq;
        }
    }

    private void paint(View view, GradientDrawable normal, float radiusCq, boolean focused) {
        boolean show = focused && keyNav;
        view.setBackground(show ? ring(radiusCq) : normal);
        view.animate().scaleX(show ? 1.03f : 1f).scaleY(show ? 1.03f : 1f).setDuration(100).start();
    }

    /** Repaints the focused view after the input kind changed (a touch hides the ring). */
    void refreshFocus(View root) {
        View f = root.findFocus();
        if (f == null) return;
        Object look = f.getTag();
        if (look instanceof Look) {
            paint(f, ((Look) look).normal, ((Look) look).radiusCq, true);
        }
    }

    /** The mock-up's switch: a pill with a thumb, accent when on. */
    View toggle(boolean on) {
        FrameLayout f = new FrameLayout(a);
        f.setBackground(round(on ? accent : surface2, on ? accent : border, 1.2f));
        View thumb = new View(a);
        GradientDrawable t = new GradientDrawable();
        t.setShape(GradientDrawable.OVAL);
        t.setColor(on ? 0xFFFFFFFF : muted);
        thumb.setBackground(t);
        int d = cq(1.75f);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(d, d, Gravity.CENTER_VERTICAL | (on ? Gravity.END : Gravity.START));
        tp.setMargins(cq(0.25f), 0, cq(0.25f), 0);
        f.addView(thumb, tp);
        f.setLayoutParams(new LinearLayout.LayoutParams(cq(4.2f), cq(2.4f)));
        return f;
    }

    TextView chip(String label, boolean on) {
        TextView t = text(label, 1.15f, on ? shine : muted, KynthosUi.Weight.REGULAR);
        t.setGravity(Gravity.CENTER);
        t.setPadding(cq(1.1f), cq(0.45f), cq(1.1f), cq(0.45f));
        t.setBackground(round(on ? accentDim : surface2, on ? withAlpha(accent, 90) : border, 3f));
        return t;
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    LinearLayout.LayoutParams weight(int margin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(margin, 0, margin, 0);
        return lp;
    }

    static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams match() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
