package app.kynthos.home;

import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * Approved motion values (round 46):
 * ease = cubic-bezier(.32,.72,0,1), spring = cubic-bezier(.34,1.42,.64,1);
 * durations 450 ms to 1.1 s; follow-through stagger; only animate translation,
 * scale, alpha; all off when TvMotion.reduced is true.
 */
final class GameMotionConstants {
    static final Interpolator EASE = new PathInterpolator(0.32f, 0.72f, 0f, 1f);
    static final Interpolator SPRING = new PathInterpolator(0.34f, 1.42f, 0.64f, 1f);

    static final long WHEEL_SETTLE_MS = 700L;
    static final long COVER_CROSSFADE_MS = 550L;
    static final long STAGGER_MS = 28L;

    static final float HERO_SLIDE_CQ = 4.0f;
    static final float HERO_SCALE_START = 1.06f;
    static final long HERO_FADE_MS = 1000L;

    static final float LOGO_SLIDE_CQ = 1.6f;
    static final long LOGO_FADE_MS = 450L;
    static final long LOGO_DELAY_MS = 160L;

    static final float RING_PULSE_SCALE = 1.045f;
    static final long RING_PULSE_MS = 700L;

    static final float NUDGE_CQ = 1.6f;
    static final long NUDGE_MS = 500L;

    static final float FAST_FACTOR = 0.45f;

    static final long DETAILS_COVER_GLIDE_MS = 800L;
    static final long DETAILS_LOGO_DELAY_MS = 250L;
    static final long DETAILS_LOGO_FLOAT_MS = 600L;
    static final long DETAILS_BUTTONS_DELAY_MS = 380L;
    static final long DETAILS_BUTTONS_FLOAT_MS = 600L;
    static final long DETAILS_SHADE_FADE_MS = 600L;
    static final float DETAILS_FLOAT_Y_CQ = 1.4f;
    static final long DETAILS_CLOSE_MS = 380L;

    private GameMotionConstants() {}

    static long scaledDuration(long baseMs, boolean fast, boolean reduced) {
        if (reduced) return 0L;
        return fast ? Math.round(baseMs * FAST_FACTOR) : baseMs;
    }

    static long scaledDelay(long baseMs, boolean fast, boolean reduced) {
        if (reduced) return 0L;
        return fast ? Math.round(baseMs * FAST_FACTOR) : baseMs;
    }
}
