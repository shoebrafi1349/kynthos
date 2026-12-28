package app.kynthos.home;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Motion helpers (round 46 approved motion set).
 */
final class TvMotion {
    static final long DUR = 600;
    /** A row or card arriving on the home screen. */
    static final long ENTER_MS = 420;
    /** Only this many cells stagger in; the rest arrive with the last of them. */
    static final int STAGGER_CELLS = 8;
    static final Interpolator SPRING = new PathInterpolator(0.34f, 1.42f, 0.64f, 1f);
    static final Interpolator EASE = new PathInterpolator(0.32f, 0.72f, 0f, 1f);
    /**
     * Focus moves with the remote: quick, with only a small overshoot, so holding a direction never lags behind
     * the keys (was 500 ms on the big SPRING).
     */
    static final Interpolator FOCUS_SPRING = new PathInterpolator(0.34f, 1.18f, 0.64f, 1f);
    static final long FOCUS_IN_MS = 240;
    static final long FOCUS_OUT_MS = 180;
    /** Leaving: gets out of the way at the end, shorter than the entrance. */
    static final Interpolator EXIT = new PathInterpolator(0.55f, 0f, 1f, 0.45f);
    /** Ease-out for legacy focus moves. */
    static final Interpolator FOCUS_EASE = new DecelerateInterpolator(1.8f);

    private static TextView toastView;
    private static Runnable toastHide;
    private static final Handler motionHandler = new Handler(Looper.getMainLooper());

    static boolean enabled(View v) {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            return ValueAnimator.areAnimatorsEnabled();
        } else {
            return Settings.Global.getFloat(v.getContext().getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f;
        }
    }

    /** Look, Comfort, "Reduce motion": no zoom or slide, only quick fades. */
    static volatile boolean reduced = false;

    static void grow(View v, boolean on, float scale) {
        v.animate().cancel();
        float target = on ? scale : 1f;
        if (reduced) {
            v.setScaleX(1f);
            v.setScaleY(1f);
            if (on) {
                float rest = v.getAlpha();
                v.setAlpha(rest * 0.6f);
                v.animate().alpha(rest).setDuration(KynthosComfort.QUICK_FADE_MS).start();
            }
            return;
        }
        if (!enabled(v)) {
            v.setScaleX(target);
            v.setScaleY(target);
        } else {
            v.animate()
             .scaleX(target)
             .scaleY(target)
             .setDuration(on ? FOCUS_IN_MS : FOCUS_OUT_MS)
             .setInterpolator(on ? FOCUS_SPRING : EASE)
             .withLayer()
             .start();
        }
    }

    /**
     * Focus move for app tiles (round 46 approved):
     * The focused tile scales 1.08 with spring curve over 500 ms; ring and glow follow.
     */
    static void focusAppTile(View tile, View ringView, boolean hasFocus, TvUi ui) {
        if (tile == null) return;
        tile.animate().cancel();
        if (ringView != null) ringView.animate().cancel();

        if (reduced) {
            tile.setScaleX(1f);
            tile.setScaleY(1f);
            if (ringView != null) {
                ringView.setScaleX(1f);
                ringView.setScaleY(1f);
                ringView.setAlpha(hasFocus ? 1f : 0f);
            }
            if (ui != null) tile.setElevation(hasFocus ? ui.cq(2.4f) : 0);
            return;
        }

        if (!enabled(tile)) {
            float s = hasFocus ? 1.08f : 1f;
            tile.setScaleX(s);
            tile.setScaleY(s);
            if (ringView != null) {
                ringView.setScaleX(1f);
                ringView.setScaleY(1f);
                ringView.setAlpha(hasFocus ? 1f : 0f);
            }
            return;
        }

        float targetScale = hasFocus ? 1.08f : 1f;
        long duration = hasFocus ? FOCUS_IN_MS : FOCUS_OUT_MS;
        Interpolator curve = hasFocus ? FOCUS_SPRING : EASE;

        tile.animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .setDuration(duration)
            .setInterpolator(curve)
            .withLayer()
            .start();

        if (ringView != null) {
            float ringTargetAlpha = hasFocus ? 1f : 0f;
            float ringTargetScale = hasFocus ? 1f : 0.95f;
            if (hasFocus) {
                ringView.setScaleX(0.95f);
                ringView.setScaleY(0.95f);
                ringView.setAlpha(0f);
            }
            ringView.animate()
                    .alpha(ringTargetAlpha)
                    .scaleX(ringTargetScale)
                    .scaleY(ringTargetScale)
                    .setDuration(duration)
                    .setInterpolator(curve)
                    .start();
        }

        if (ui != null) {
            tile.setElevation(hasFocus ? ui.cq(2.4f) : 0);
        }
    }

    /**
     * Switching homes motion (round 46 approved):
     * Old home drifts translateX -2.4cqw and scales .985 while fading out (alpha 550 ms, 800 ms total ease).
     * New home drifts in from +2.4cqw scale 1.015 settling to 1 (alpha 550 ms, 800 ms total ease).
     */
    static void animateHomeDrift(View leaving, View arriving, float dxPx, Runnable onFinished) {
        if (leaving != null) leaving.animate().cancel();
        if (arriving != null) arriving.animate().cancel();

        if (reduced) {
            resetHomeDrift(leaving, arriving);
            if (onFinished != null) onFinished.run();
            return;
        }

        if (leaving != null) {
            leaving.animate()
                   .translationX(-dxPx)
                   .scaleX(0.985f)
                   .scaleY(0.985f)
                   .setDuration(800)
                   .setInterpolator(EASE)
                   .withLayer()
                   .start();
            ValueAnimator fadeOut = ValueAnimator.ofFloat(1f, 0f);
            fadeOut.setDuration(550);
            fadeOut.setInterpolator(EASE);
            fadeOut.addUpdateListener(a -> leaving.setAlpha((float) a.getAnimatedValue()));
            fadeOut.start();
        }

        if (arriving != null) {
            arriving.setTranslationX(dxPx);
            arriving.setScaleX(1.015f);
            arriving.setScaleY(1.015f);
            arriving.setAlpha(0f);

            arriving.animate()
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(800)
                    .setInterpolator(EASE)
                    .withLayer()
                    .withEndAction(() -> {
                        resetHomeDrift(leaving, null);
                        if (onFinished != null) onFinished.run();
                    })
                    .start();

            ValueAnimator fadeIn = ValueAnimator.ofFloat(0f, 1f);
            fadeIn.setDuration(550);
            fadeIn.setInterpolator(EASE);
            fadeIn.addUpdateListener(a -> arriving.setAlpha((float) a.getAnimatedValue()));
            fadeIn.start();
        } else {
            if (onFinished != null) onFinished.run();
        }
    }

    private static void resetHomeDrift(View leaving, View arriving) {
        if (leaving != null) {
            leaving.setTranslationX(0f);
            leaving.setScaleX(1f);
            leaving.setScaleY(1f);
            leaving.setAlpha(1f);
        }
        if (arriving != null) {
            arriving.setTranslationX(0f);
            arriving.setScaleX(1f);
            arriving.setScaleY(1f);
            arriving.setAlpha(1f);
        }
    }

    /**
     * Toast motion (round 46 approved):
     * Rises 3cqw with scale .94 to 1, spring curve, 450 ms, shown 2.4 s, leaves the same way.
     */
    static void showToast(FrameLayout host, String message, TvUi ui) {
        if (host == null || message == null || ui == null) return;
        if (toastHide != null) motionHandler.removeCallbacks(toastHide);
        if (toastView != null) {
            toastView.animate().cancel();
            host.removeView(toastView);
            toastView = null;
        }

        TextView t = new TextView(host.getContext());
        t.setText(message);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.cq(1.5f));
        t.setTextColor(TvUi.TEXT);
        t.setTypeface(KynthosUi.font(host.getContext(), KynthosUi.Weight.MEDIUM));
        t.setGravity(Gravity.CENTER);
        t.setPadding(ui.cq(2.4f), ui.cq(0.9f), ui.cq(2.4f), ui.cq(0.9f));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(217, 14, 11, 18));
        bg.setCornerRadius(ui.cq(4f));
        bg.setStroke(Math.max(1, ui.cq(0.08f)), Color.argb(51, 255, 255, 255));
        t.setBackground(bg);
        t.setElevation(ui.cq(40));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = ui.cq(3f);
        host.addView(t, lp);
        toastView = t;

        int riseDy = ui.cq(3f);
        if (reduced) {
            t.setTranslationY(0f);
            t.setScaleX(1f);
            t.setScaleY(1f);
            t.setAlpha(1f);
            toastHide = () -> {
                host.removeView(t);
                if (toastView == t) toastView = null;
            };
            motionHandler.postDelayed(toastHide, 2400);
            return;
        }

        t.setTranslationY(riseDy);
        t.setScaleX(0.94f);
        t.setScaleY(0.94f);
        t.setAlpha(0f);

        t.animate()
         .translationY(0f)
         .scaleX(1f)
         .scaleY(1f)
         .alpha(1f)
         .setDuration(450)
         .setInterpolator(SPRING)
         .withLayer()
         .start();

        toastHide = () -> {
            t.animate().cancel();
            t.animate()
             .translationY(riseDy)
             .scaleX(0.94f)
             .scaleY(0.94f)
             .alpha(0f)
             .setDuration(300)
             .setInterpolator(EXIT)
             .withLayer()
             .withEndAction(() -> {
                 host.removeView(t);
                 if (toastView == t) toastView = null;
             })
             .start();
        };
        motionHandler.postDelayed(toastHide, 450 + 2400);
    }

    static void enter(View v, float fromDxPx, long delayMs) {
        v.animate().cancel();
        if (reduced && enabled(v)) {
            v.setTranslationX(0f);
            v.setAlpha(0f);
            v.animate().alpha(1f).setDuration(KynthosComfort.QUICK_FADE_MS).setStartDelay(0).start();
        } else if (!enabled(v)) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
        } else {
            v.setAlpha(0f);
            v.setTranslationX(fromDxPx);
            v.animate()
             .alpha(1f)
             .translationX(0f)
             .setDuration(ENTER_MS)
             .setInterpolator(SPRING)
             .setStartDelay(delayMs)
             .withLayer()
             .start();
        }
    }

    static void pressPulse(View v, float restScale) {
        v.animate().cancel();
        if (!enabled(v) || reduced) return;
        v.animate()
         .scaleX(0.9f)
         .scaleY(0.9f)
         .setDuration(70)
         .setInterpolator(new DecelerateInterpolator())
         .withLayer()
         .withEndAction(() -> {
             v.animate()
              .scaleX(restScale)
              .scaleY(restScale)
              .setDuration(90)
              .setInterpolator(SPRING)
              .withLayer()
              .start();
         })
         .start();
    }

    static void ripple(View v, int cornerRadiusPx) {
        if (!enabled(v)) return;
        Ripple ripple = new Ripple(v, cornerRadiusPx);
        v.getOverlay().add(ripple);
        ripple.start();
    }

    private static final class Ripple extends Drawable {
        private final View v;
        private final Paint paint;
        private final Path clip;
        private float progress = 0f;
        private final ValueAnimator anim;

        Ripple(View v, int cornerRadiusPx) {
            this.v = v;
            paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(0x66FFFFFF);

            clip = new Path();
            RectF rect = new RectF(0, 0, v.getWidth(), v.getHeight());
            clip.addRoundRect(rect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);

            setBounds(0, 0, v.getWidth(), v.getHeight());

            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(600);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                invalidateSelf();
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    v.getOverlay().remove(Ripple.this);
                }
                @Override
                public void onAnimationCancel(Animator animation) {
                    v.getOverlay().remove(Ripple.this);
                }
            });
        }

        void start() {
            anim.start();
        }

        @Override
        public void draw(Canvas canvas) {
            canvas.save();
            canvas.clipPath(clip);
            float cx = v.getWidth() / 2f;
            float cy = v.getHeight() / 2f;
            float maxRadius = (float) Math.hypot(cx, cy);
            float radius = 10f + (maxRadius - 10f) * progress;
            paint.setAlpha((int) (102 * (1f - progress)));
            canvas.drawCircle(cx, cy, radius, paint);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {}
        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {}
        @Override
        public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static View newSheen(Context c) {
        return new Sheen(c);
    }

    static void runSheen(View sheen, int cardWidthPx) {
        int width = cardWidthPx / 2;
        ViewGroup.LayoutParams lp = sheen.getLayoutParams();
        if (lp != null && lp.width != width) {
            lp.width = width;
            sheen.requestLayout();
        }
        sheen.animate().cancel();
        if (!enabled(sheen)) return;

        sheen.setVisibility(View.VISIBLE);
        sheen.setTranslationX(-0.75f * cardWidthPx);
        sheen.animate()
             .translationX(1.25f * cardWidthPx)
             .setDuration(800)
             .setInterpolator(new DecelerateInterpolator())
             .withLayer()
             .withEndAction(() -> sheen.setVisibility(View.INVISIBLE))
             .start();
    }

    private static final class Sheen extends View {
        private final Paint paint;
        private final Path path;
        private Shader shader;
        private int lastW = 0, lastH = 0;

        Sheen(Context c) {
            super(c);
            setVisibility(INVISIBLE);
            setClickable(false);
            setFocusable(false);
            paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            path = new Path();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w == lastW && h == lastH) return;
            lastW = w;
            lastH = h;
            path.reset();

            float dx = h * 0.364f; 
            if (dx >= w) dx = w * 0.8f;

            path.moveTo(dx, 0);
            path.lineTo(w, 0);
            path.lineTo(w - dx, h);
            path.lineTo(0, h);
            path.close();

            shader = new LinearGradient(0, 0, w, 0,
                    new int[]{0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP);
            paint.setShader(shader);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (shader != null) {
                canvas.drawPath(path, paint);
            }
        }
    }
}