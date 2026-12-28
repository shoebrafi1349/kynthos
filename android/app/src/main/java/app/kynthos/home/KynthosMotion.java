package app.kynthos.home;

import android.content.Context;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * The motion of the round 79 style, in one place: touch answers (a press shrinks a thing to 96 percent), a soft
 * entrance for the first rows of a page, and the sliding switch knob. Nothing here moves by itself, and every
 * call does nothing visible when the phone's animations are switched off (reduced motion).
 */
final class KynthosMotion {
    /** A press or a hover: 100 to 150 ms. */
    static final long PRESS_MS = 120;
    /** A card or row coming in: 200 to 300 ms. */
    static final long ENTER_MS = 260;
    /** Gap between the first rows of a page. */
    static final long STAGGER_MS = 40;
    /** Only this many rows stagger; the rest just appear. */
    static final int STAGGER_ROWS = 6;
    /** Press scale; never below 0.95. */
    static final float PRESS_SCALE = 0.96f;
    /** A fetched picture fading in. */
    static final long IMAGE_FADE_MS = 200;
    /** A switch knob sliding: 150 to 250 ms. */
    static final long KNOB_MS = 170;

    /** Easing for things coming in: fast out, no ease-in. */
    private static final Interpolator ENTER = new PathInterpolator(0.32f, 0.72f, 0f, 1f);

    private KynthosMotion() {}

    /** True when the phone's animator scale is 0 (Settings, Accessibility, Remove animations). */
    static boolean reduced(Context c) {
        try {
            return Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** True when animations should play for this view (the phone's animator scale is not 0). */
    static boolean enabledFor(View v) {
        return !reduced(v.getContext());
    }

    /** The scale a pressed view animates to; 1 when motion is reduced. */
    static float pressScale(boolean reduced) {
        return reduced ? 1f : PRESS_SCALE;
    }

    /** The delay of row {@code index} in an entrance, in ms; none after the first {@link #STAGGER_ROWS}. */
    static long staggerDelay(int index) {
        return index < 0 || index >= STAGGER_ROWS ? 0 : index * STAGGER_MS;
    }

    /** Wider than this, a surface lights up when pressed instead of shrinking (4 percent of a wide card is a jump). */
    static final int WIDE_DP = 200;

    /** True when a pressed surface this wide should light up instead of shrinking. */
    static boolean isWide(int widthPx, float density) {
        return widthPx > WIDE_DP * density;
    }

    /**
     * Press feedback: a button shrinks a little while a finger is on it; a wide row or card gets a soft light
     * instead. Clicks and long presses keep working, and letting go mid-press glides back.
     */
    static void press(View v) {
        press(v, v);
    }

    /**
     * Press feedback where the touch lands on {@code v} but {@code shown} is the view that shrinks or lights up:
     * for a cell whose own scale belongs to something else (a carousel scales its covers by distance).
     */
    static void press(View v, View shown) {
        if (reduced(v.getContext())) return;
        v.setOnTouchListener((view, e) -> {
            boolean wide = isWide(shown.getWidth(), view.getResources().getDisplayMetrics().density);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (wide) highlight(shown, true);
                    else shown.animate().scaleX(PRESS_SCALE).scaleY(PRESS_SCALE).setDuration(PRESS_MS).setInterpolator(ENTER).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (wide) highlight(shown, false);
                    else shown.animate().scaleX(1f).scaleY(1f).setDuration(PRESS_MS).setInterpolator(ENTER).start();
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    /** A white veil over the view, faded in on press and out on release. */
    private static void highlight(View v, boolean on) {
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        android.graphics.drawable.Drawable fg = v.getForeground();
        if (!(fg instanceof PressVeil)) {
            fg = new PressVeil(cornerOf(v.getBackground()));
            v.setForeground(fg);
        }
        ((PressVeil) fg).fadeTo(on ? 20 : 0, on ? PRESS_MS : PRESS_MS * 2);
    }

    /** The corner radius of a view's own background (a plain or layered rounded shape), so the veil matches it. */
    private static float cornerOf(android.graphics.drawable.Drawable bg) {
        if (bg instanceof android.graphics.drawable.LayerDrawable && ((android.graphics.drawable.LayerDrawable) bg).getNumberOfLayers() > 0) {
            bg = ((android.graphics.drawable.LayerDrawable) bg).getDrawable(0);
        }
        if (bg instanceof android.graphics.drawable.GradientDrawable && android.os.Build.VERSION.SDK_INT >= 24) {
            return ((android.graphics.drawable.GradientDrawable) bg).getCornerRadius();
        }
        return 0f;
    }

    /** A rounded white veil whose alpha animates; corners follow the view's outline radius when there is one. */
    private static final class PressVeil extends android.graphics.drawable.GradientDrawable {
        private android.animation.ValueAnimator anim;
        private int level;

        PressVeil(float radius) {
            setColor(android.graphics.Color.WHITE);
            setCornerRadius(radius);
            setAlpha(0);
        }

        void fadeTo(int target, long ms) {
            if (anim != null) anim.cancel();
            anim = android.animation.ValueAnimator.ofInt(level, target);
            anim.setDuration(ms);
            anim.setInterpolator(ENTER);
            anim.addUpdateListener(a -> {
                level = (int) a.getAnimatedValue();
                setAlpha(level);
            });
            anim.start();
        }
    }

    /** A light tick for the moments that should be felt: Play, a switch flipping, a carousel settling on a game. */
    static void tick(View v) {
        v.performHapticFeedback(android.os.Build.VERSION.SDK_INT >= 23
                ? android.view.HapticFeedbackConstants.CONTEXT_CLICK : android.view.HapticFeedbackConstants.VIRTUAL_KEY);
    }

    /** A row of a page coming in: it fades up from 14 dp below, one after another for the first rows. */
    static void enter(View v, int index) {
        if (reduced(v.getContext())) return;
        float rise = KynthosUi.dp(v.getContext(), 14);
        v.setAlpha(0f);
        v.setTranslationY(rise);
        v.animate().alpha(1f).translationY(0f).setStartDelay(staggerDelay(index)).setDuration(ENTER_MS)
                .setInterpolator(ENTER).start();
    }

    /** A tab switch: short, because people switch tabs often. */
    static final long TAB_MS = 180;

    /** A tab's page arriving: it fades in from 16 dp toward the side it came from (right when moving right). */
    static void slideIn(View v, boolean fromRight) {
        if (reduced(v.getContext())) return;
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationX(KynthosUi.dp(v.getContext(), 16) * (fromRight ? 1f : -1f));
        v.animate().alpha(1f).translationX(0f).setStartDelay(0).setDuration(TAB_MS).setInterpolator(ENTER).start();
    }

    /** Slides a switch knob across ({@code distancePx}, negative for back) and then runs {@code after}. */
    static void slideKnob(View knob, float distancePx, Runnable after) {
        if (reduced(knob.getContext())) {
            after.run();
            return;
        }
        knob.animate().translationX(distancePx).setDuration(KNOB_MS).setInterpolator(ENTER)
                .withEndAction(after).start();
    }

    /** {@link #press} on every tappable view under {@code root} (sliders keep their own touch handling). */
    static void pressAll(View root) {
        if (root instanceof android.widget.SeekBar) return;
        // Only plain tap targets: a view without a click listener may run its own touch handling (a drag, a slider).
        if (root.isClickable() && root.hasOnClickListeners()) press(root);
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) pressAll(g.getChildAt(i));
        }
    }

    /** {@link #enter} for each direct child of a page's column, so a screen settles in row by row. */
    static void enterChildren(android.view.ViewGroup column) {
        for (int i = 0; i < column.getChildCount(); i++) enter(column.getChildAt(i), i);
    }
}
