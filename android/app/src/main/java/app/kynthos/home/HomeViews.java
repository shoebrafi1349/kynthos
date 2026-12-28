package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RectShape;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * The pieces of the TV home screen, drawn to round-3-launcher.html screen 1
 * ("1 · Home (default layout)"): the wallpaper and its shade, the hero
 * poster, Continue Watching cards and app cards, with the mock-up's focus
 * rings. Sizes are in percent of the screen's width (TvUi.cq).
 */
final class HomeViews {
    private final Context c;
    private final TvUi ui;

    HomeViews(Context c, TvUi ui) {
        this.c = c;
        this.ui = ui;
    }

    // ---------------------------------------------------------------- Wallpaper

    /** The wallpaper: cover-cropped with its focus 20% from the top (.tvbg.hero "center 20% / cover"). */
    static final class FocalImageView extends ImageView {
        private static final float FOCUS_Y = 0.2f;

        private Drawable ghost;
        private final Matrix ghostMatrix = new Matrix();
        private android.animation.ValueAnimator fadeAnim;
        private android.animation.ValueAnimator driftAnim;
        private Drawable animatingDrawable;
        private boolean isDrifting;

        FocalImageView(Context c) {
            super(c);
            setScaleType(ScaleType.MATRIX);
        }

        static boolean animationsOn(Context c) {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                return android.animation.ValueAnimator.areAnimatorsEnabled();
            }
            return android.provider.Settings.Global.getFloat(c.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f;
        }

        private void captureGhost() {
            Drawable old = getDrawable();
            if (old != null && old != ghost) {
                ghost = old;
                updateGhostMatrix();
            }
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            captureGhost();
            super.setImageBitmap(bm);
            fitAndAnimate();
        }

        @Override
        public void setImageDrawable(Drawable d) {
            captureGhost();
            super.setImageDrawable(d);
            fitAndAnimate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            setPivotX(w / 2f);
            setPivotY(h / 2f);
            updateGhostMatrix();
            fit();
        }

        private void updateGhostMatrix() {
            if (ghost == null) return;
            int vw = getWidth(), vh = getHeight();
            if (vw == 0 || vh == 0 || ghost.getIntrinsicWidth() <= 0 || ghost.getIntrinsicHeight() <= 0) return;
            float dw = ghost.getIntrinsicWidth(), dh = ghost.getIntrinsicHeight();
            float s = Math.max(vw / dw, vh / dh);
            float dx = (vw - dw * s) / 2f;
            float dy = (vh - dh * s) * FOCUS_Y;
            ghostMatrix.setScale(s, s);
            ghostMatrix.postTranslate(dx, dy);
        }

        private void fit() {
            Drawable d = getDrawable();
            int vw = getWidth(), vh = getHeight();
            if (d == null || vw == 0 || vh == 0 || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) return;
            float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
            float s = Math.max(vw / dw, vh / dh);
            float dx = (vw - dw * s) / 2f;
            float dy = (vh - dh * s) * FOCUS_Y;
            Matrix m = new Matrix();
            m.setScale(s, s);
            m.postTranslate(dx, dy);
            setImageMatrix(m);
        }

        private void initFadeAnim() {
            if (fadeAnim != null) return;
            fadeAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
            fadeAnim.setDuration(600);
            fadeAnim.setInterpolator(new android.view.animation.LinearInterpolator());
            fadeAnim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(android.animation.ValueAnimator a) {
                    setImageAlpha((int) ((float) a.getAnimatedValue() * 255));
                    invalidate();
                }
            });
            fadeAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                boolean cancelled;
                @Override
                public void onAnimationStart(android.animation.Animator a) {
                    cancelled = false;
                }
                @Override
                public void onAnimationCancel(android.animation.Animator a) {
                    cancelled = true;
                }
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (!cancelled) {
                        ghost = null;
                        setImageAlpha(255);
                        invalidate();
                    }
                }
            });
        }

        private void fitAndAnimate() {
            fit();
            Drawable d = getDrawable();
            if (d == null) {
                if (fadeAnim != null) fadeAnim.cancel();
                setImageAlpha(255);
                animatingDrawable = null;
                return;
            }
            if (d == animatingDrawable) {
                return;
            }
            animatingDrawable = d;

            if (fadeAnim != null) fadeAnim.cancel();

            if (ghost != null && d != ghost && animationsOn(getContext())) {
                initFadeAnim();
                setImageAlpha(0);
                fadeAnim.start();
            } else {
                ghost = null;
                setImageAlpha(255);
            }

            if (isDrifting) {
                startDrift();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (ghost != null) {
                int saveCount = canvas.getSaveCount();
                canvas.save();
                canvas.concat(ghostMatrix);
                ghost.setColorFilter(getColorFilter());
                ghost.setBounds(0, 0, ghost.getIntrinsicWidth(), ghost.getIntrinsicHeight());
                ghost.draw(canvas);
                canvas.restoreToCount(saveCount);
            }
            super.onDraw(canvas);
        }

        private void initDriftAnim() {
            if (driftAnim != null) return;
            driftAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
            driftAnim.setDuration(20_000);
            driftAnim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            driftAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            driftAnim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            driftAnim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(android.animation.ValueAnimator a) {
                    float f = (float) a.getAnimatedValue();
                    setScaleX(1f + 0.1f * f);
                    setScaleY(1f + 0.1f * f);
                    setTranslationX(-0.02f * getWidth() * f);
                    setTranslationY(-0.02f * getHeight() * f);
                }
            });
        }

        public void startDrift() {
            isDrifting = true;
            if (driftAnim != null) driftAnim.cancel();
            if (!animationsOn(getContext())) {
                resetDrift();
                return;
            }
            setLayerType(View.LAYER_TYPE_HARDWARE, null);
            setPivotX(getWidth() / 2f);
            setPivotY(getHeight() / 2f);
            initDriftAnim();
            driftAnim.start();
        }

        public void stopDrift() {
            isDrifting = false;
            if (driftAnim != null) driftAnim.cancel();
            resetDrift();
        }

        private void resetDrift() {
            setScaleX(1f);
            setScaleY(1f);
            setTranslationX(0f);
            setTranslationY(0f);
            setLayerType(View.LAYER_TYPE_NONE, null);
        }
    }

    /**
     * The shade over the wallpaper (.tvbg.hero::after): dark on the left behind
     * the text, clear from 70% across; a touch of shade at the top, clear to 35%
     * down, then into the page at the bottom. {@code strength} 1 is the mock-up.
     */
    Drawable shade(float strength) {
        int p = TvUi.PAGE & 0x00FFFFFF;
        float k = Math.max(0f, Math.min(1.4f, strength));
        int[] across = {alpha(p, .94f * k), alpha(p, .55f * k), alpha(p, .15f * k), alpha(p, .15f * k)};
        float[] acrossAt = {0f, .42f, .70f, 1f};
        int[] down = {alpha(p, .2f * k), alpha(p, 0f), alpha(p, Math.min(1f, k))};
        float[] downAt = {0f, .35f, 1f};
        return new LayerDrawable(new Drawable[]{gradient(across, acrossAt, true), gradient(down, downAt, false)});
    }

    private static int alpha(int rgb, float a) {
        return (Math.round(Math.max(0f, Math.min(1f, a)) * 255) << 24) | rgb;
    }

    private static Drawable gradient(int[] colors, float[] at, boolean horizontal) {
        ShapeDrawable d = new ShapeDrawable(new RectShape());
        d.setShaderFactory(new ShapeDrawable.ShaderFactory() {
            @Override
            public Shader resize(int w, int h) {
                return horizontal
                        ? new LinearGradient(0, 0, w, 0, colors, at, Shader.TileMode.CLAMP)
                        : new LinearGradient(0, 0, 0, h, colors, at, Shader.TileMode.CLAMP);
            }
        });
        return d;
    }

    // ---------------------------------------------------------------- Rings

    /** .tile.focus: white against the art, the focus colour outside it (.3 and .25). */
    Drawable tileRing() {
        return ring(0.25f, 0.3f);
    }

    /** .app.focusapp: thinner, .2 white and .2 focus colour. */
    Drawable appRing() {
        return ring(0.2f, 0.2f);
    }

    private Drawable ring(float outerCq, float whiteCq) {
        GradientDrawable outer = new GradientDrawable();
        outer.setStroke(ui.cq(outerCq), TvUi.ringColor());
        outer.setCornerRadius(ui.cq(TvUi.CORNER));
        GradientDrawable gap = new GradientDrawable();
        gap.setStroke(Math.max(1, ui.cq(whiteCq) / 2), TvUi.page(190)); // a dark line keeps the ring off bright art
        gap.setCornerRadius(Math.max(0, ui.cq(TvUi.CORNER) - ui.cq(outerCq)));
        LayerDrawable ring = new LayerDrawable(new Drawable[]{outer, gap});
        int in = ui.cq(outerCq);
        ring.setLayerInset(1, in, in, in, in);
        return ring;
    }

    // ---------------------------------------------------------------- Cards

    /** A card: rounded and clipped, a thin inner rim, the art filling it. */
    static final class Card {
        final FrameLayout view;
        final ImageView image;
        final TextView label;

        Card(FrameLayout view, ImageView image, TextView label) {
            this.view = view;
            this.image = image;
            this.label = label;
        }
    }

    private FrameLayout rounded() {
        FrameLayout f = new FrameLayout(c);
        final int r = ui.cq(TvUi.CORNER);
        f.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
            }
        });
        f.setClipToOutline(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(TvUi.SURFACE);
        bg.setCornerRadius(r);
        f.setBackground(bg);
        return f;
    }

    /** A rim drawn over the art (box-shadow: inset 0 0 0 1px rgba(255,255,255,.06)). */
    private View rim() {
        View v = new View(c);
        GradientDrawable d = new GradientDrawable();
        d.setStroke(Math.max(1, ui.cq(0.06f)), Color.argb(15, 255, 255, 255));
        d.setCornerRadius(ui.cq(TvUi.CORNER));
        v.setBackground(d);
        return v;
    }

    /**
     * .tile with art: the picture, the bottom fade (::before, clear to 55%
     * then 70% page shade) and an optional caption (1.05 bold).
     */
    Card artCard(String caption) {
        FrameLayout f = rounded();
        ImageView img = new ImageView(c);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        f.addView(img, match());
        View fade = new View(c);
        fade.setBackground(gradient(new int[]{TvUi.page(0), TvUi.page(0), TvUi.page(178)},
                new float[]{0f, .55f, 1f}, false));
        f.addView(fade, match());
        f.addView(rim(), match());
        TextView label = ui.text(caption == null ? "" : caption, 1.05f,
                Color.argb(224, 255, 255, 255), KynthosUi.Weight.BOLD, 1);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.setMargins(ui.cq(0.8f), 0, ui.cq(0.8f), ui.cq(0.7f));
        f.addView(label, lp);
        label.setVisibility(caption == null || caption.isEmpty() ? View.GONE : View.VISIBLE);
        return new Card(f, img, label);
    }

    /**
     * .app: an app's card. Its TV banner fills the card; without one, its icon
     * sits on a solid card in the icon's own colour with the name under it.
     */
    /**
     * An app card from saved art (AppArt): the banner, else the icon on its
     * colour with the name; null art draws the plain card with the name until
     * the art arrives.
     */
    Card appCard(String name, AppArt.Art art, boolean icons) {
        FrameLayout f = rounded();
        ImageView img = new ImageView(c);
        TextView label = null;
        if (art != null && art.banner != null && !icons) {
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setImageBitmap(art.banner);
            f.addView(img, match());
        } else {
            ((GradientDrawable) f.getBackground()).setColor(art == null || art.icon == null ? TvUi.SURFACE : art.tint);
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if (art != null && art.icon != null) img.setImageBitmap(art.icon);
            FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(ui.cq(3.4f), ui.cq(3.4f), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
            ip.topMargin = ui.cq(1.1f);
            f.addView(img, ip);
            label = ui.text(name, 1.05f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
            label.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
            lp.setMargins(ui.cq(0.6f), 0, ui.cq(0.6f), ui.cq(0.9f));
            f.addView(label, lp);
        }
        f.addView(rim(), match());
        return new Card(f, img, label);
    }

    Card appCard(String name, Drawable banner, Drawable icon) {
        FrameLayout f = rounded();
        ImageView img = new ImageView(c);
        TextView label = null;
        if (banner != null) {
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setImageDrawable(banner);
            f.addView(img, match());
        } else {
            int tint = icon == null ? TvUi.SURFACE : cardColour(icon);
            ((GradientDrawable) f.getBackground()).setColor(tint);
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if (icon != null) img.setImageDrawable(icon);
            FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(ui.cq(3.4f), ui.cq(3.4f), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
            ip.topMargin = ui.cq(1.1f);
            f.addView(img, ip);
            label = ui.text(name, 1.05f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
            label.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
            lp.setMargins(ui.cq(0.6f), 0, ui.cq(0.6f), ui.cq(0.9f));
            f.addView(label, lp);
        }
        f.addView(rim(), match());
        return new Card(f, img, label);
    }

    /** The icon's average colour, darkened to sit behind it like the mock-up's brand cards. */
    private static int cardColour(Drawable icon) {
        Bitmap b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        Drawable d = icon.getConstantState() != null ? icon.getConstantState().newDrawable().mutate() : icon;
        d.setBounds(0, 0, 16, 16);
        d.draw(new Canvas(b));
        long r = 0, g = 0, bl = 0, n = 0;
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int p = b.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                r += Color.red(p);
                g += Color.green(p);
                bl += Color.blue(p);
                n++;
            }
        }
        b.recycle();
        if (n == 0) return TvUi.SURFACE;
        float k = 0.32f; // dark enough for white text and the icon to read
        return Color.rgb(Math.round(r / n * k), Math.round(g / n * k), Math.round(bl / n * k));
    }

    static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }
}
