package app.kynthos.home;

import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.ImageView;

import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Focal-point cover crop (object-fit: cover + object-position) for wide game hero/banner ImageViews
 * and drop-shadow/glow presets for game logos. Pure math helpers stay separate so they are unit tested.
 */
final class FocalCrop {
    static final float DEFAULT_FOCUS = 0.5f;
    static final String LOGO_SHADOW = "shadow";
    static final String LOGO_GLOW = "glow";

    private static final Map<ImageView, CropState> CROP_STATES = new WeakHashMap<>();
    private static final Map<ImageView, LogoState> LOGO_STATES = new WeakHashMap<>();

    private FocalCrop() {}

    static final class CropParams {
        final float scale;
        final float dx;
        final float dy;

        CropParams(float scale, float dx, float dy) {
            this.scale = scale;
            this.dx = dx;
            this.dy = dy;
        }
    }

    static float clamp01(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return DEFAULT_FOCUS;
        return Math.max(0f, Math.min(1f, v));
    }

    static float[] normalizeFocus(float[] focus) {
        if (focus == null || focus.length < 2) {
            return new float[]{DEFAULT_FOCUS, DEFAULT_FOCUS};
        }
        return new float[]{clamp01(focus[0]), clamp01(focus[1])};
    }

    static CropParams compute(int viewW, int viewH, int srcW, int srcH, float[] focus) {
        float[] f = normalizeFocus(focus);
        return compute(viewW, viewH, srcW, srcH, f[0], f[1]);
    }

    static CropParams compute(int viewW, int viewH, int srcW, int srcH, float focusX, float focusY) {
        if (viewW <= 0 || viewH <= 0 || srcW <= 0 || srcH <= 0) {
            return new CropParams(1f, 0f, 0f);
        }
        float scale = Math.max((float) viewW / srcW, (float) viewH / srcH);
        float dx = (viewW - srcW * scale) * clamp01(focusX);
        float dy = (viewH - srcH * scale) * clamp01(focusY);
        return new CropParams(scale, dx, dy);
    }

    static Matrix matrixFor(int viewW, int viewH, int srcW, int srcH, float[] focus) {
        CropParams p = compute(viewW, viewH, srcW, srcH, focus);
        Matrix m = new Matrix();
        m.setScale(p.scale, p.scale);
        m.postTranslate(p.dx, p.dy);
        return m;
    }

    static String normalizeLogoStyle(String style) {
        if (style == null) return null;
        String s = style.trim().toLowerCase(Locale.US);
        if (LOGO_SHADOW.equals(s) || LOGO_GLOW.equals(s)) {
            return s;
        }
        return null;
    }

    /**
     * Replaces CENTER_CROP on a wide hero/banner ImageView with MATRIX cropping centered on {@code focus}
     * (normalized [x, y] in 0..1; null defaults to 0.5, 0.5). Safe with KynthosImages async loads and view reuse.
     */
    static void apply(ImageView view, float[] focus) {
        if (view == null) return;
        float[] norm = normalizeFocus(focus);
        view.setScaleType(ImageView.ScaleType.MATRIX);
        CropState state = CROP_STATES.get(view);
        if (state == null) {
            state = new CropState(view, norm[0], norm[1]);
            CROP_STATES.put(view, state);
            state.attach();
        } else {
            state.fx = norm[0];
            state.fy = norm[1];
            state.lastDrawable = null;
        }
        state.updateIfReady();
    }

    /**
     * Applies "shadow" (deep drop shadow) or "glow" (ice glow) behind a game logo ImageView when its bitmap loads.
     * Passing null or "original" leaves the logo unmodified.
     */
    static void applyLogoStyle(ImageView view, String logoStyle) {
        if (view == null) return;
        String normalized = normalizeLogoStyle(logoStyle);
        LogoState existing = LOGO_STATES.get(view);
        if (normalized == null) {
            if (existing != null) {
                existing.detach();
                LOGO_STATES.remove(view);
            }
            return;
        }
        if (existing == null) {
            existing = new LogoState(view, normalized);
            LOGO_STATES.put(view, existing);
            existing.attach();
        } else {
            existing.style = normalized;
            existing.styledBitmap = null;
        }
        existing.applyIfReady();
    }

    static Bitmap styleLogoBitmap(Bitmap src, String style) {
        if (src == null) return null;
        String norm = normalizeLogoStyle(style);
        if (norm == null) return src;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) return src;
        try {
            boolean glow = LOGO_GLOW.equals(norm);
            float radius = Math.max(4f, Math.min(28f, h * 0.14f));
            float dy = glow ? 0f : Math.max(2f, radius * 0.33f);
            int color = glow ? Color.argb(153, 125, 211, 252) : Color.argb(242, 0, 0, 0);
            int pad = (int) Math.ceil(radius);
            int extraBottom = (int) Math.ceil(dy);
            int outW = w + 2 * pad;
            int outH = h + 2 * pad + extraBottom;
            Bitmap alpha = src.extractAlpha();
            Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            shadowPaint.setColor(color);
            shadowPaint.setMaskFilter(new BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL));
            canvas.drawBitmap(alpha, pad, pad + dy, shadowPaint);
            canvas.drawBitmap(src, pad, pad, null);
            alpha.recycle();
            return out;
        } catch (Exception ignored) {
            return src;
        }
    }

    private static final class CropState
            implements View.OnLayoutChangeListener, ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private final ImageView view;
        private ViewTreeObserver registeredVto;
        float fx;
        float fy;
        Drawable lastDrawable;
        int lastW;
        int lastH;

        CropState(ImageView view, float fx, float fy) {
            this.view = view;
            this.fx = fx;
            this.fy = fy;
        }

        void attach() {
            view.addOnLayoutChangeListener(this);
            view.addOnAttachStateChangeListener(this);
            if (view.isAttachedToWindow()) {
                registerPreDraw();
            }
        }

        private void registerPreDraw() {
            if (registeredVto != null) return;
            ViewTreeObserver vto = view.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.addOnPreDrawListener(this);
                registeredVto = vto;
            }
        }

        private void unregisterPreDraw() {
            if (registeredVto != null) {
                if (registeredVto.isAlive()) {
                    registeredVto.removeOnPreDrawListener(this);
                }
                registeredVto = null;
            }
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            registerPreDraw();
            updateIfReady();
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            unregisterPreDraw();
        }

        @Override
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            updateIfReady();
        }

        @Override
        public boolean onPreDraw() {
            updateIfReady();
            return true;
        }

        void updateIfReady() {
            Drawable d = view.getDrawable();
            int vw = view.getWidth() - view.getPaddingLeft() - view.getPaddingRight();
            int vh = view.getHeight() - view.getPaddingTop() - view.getPaddingBottom();
            if (d == null || vw <= 0 || vh <= 0) return;
            int dw = d.getIntrinsicWidth();
            int dh = d.getIntrinsicHeight();
            if (dw <= 0 || dh <= 0) return;
            if (d == lastDrawable && vw == lastW && vh == lastH) return;
            lastDrawable = d;
            lastW = vw;
            lastH = vh;
            view.setImageMatrix(matrixFor(vw, vh, dw, dh, new float[]{fx, fy}));
        }
    }

    private static final class LogoState
            implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private final ImageView view;
        private ViewTreeObserver registeredVto;
        String style;
        Bitmap styledBitmap;

        LogoState(ImageView view, String style) {
            this.view = view;
            this.style = style;
        }

        void attach() {
            view.addOnAttachStateChangeListener(this);
            if (view.isAttachedToWindow()) {
                registerPreDraw();
            }
        }

        void detach() {
            view.removeOnAttachStateChangeListener(this);
            unregisterPreDraw();
            styledBitmap = null;
        }

        private void registerPreDraw() {
            if (registeredVto != null) return;
            ViewTreeObserver vto = view.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.addOnPreDrawListener(this);
                registeredVto = vto;
            }
        }

        private void unregisterPreDraw() {
            if (registeredVto != null) {
                if (registeredVto.isAlive()) {
                    registeredVto.removeOnPreDrawListener(this);
                }
                registeredVto = null;
            }
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            registerPreDraw();
            applyIfReady();
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            unregisterPreDraw();
        }

        @Override
        public boolean onPreDraw() {
            return !applyIfReady();
        }

        /** Returns true if the drawable was replaced on this pass. */
        boolean applyIfReady() {
            Drawable d = view.getDrawable();
            if (!(d instanceof BitmapDrawable)) return false;
            Bitmap src = ((BitmapDrawable) d).getBitmap();
            if (src == null || src == styledBitmap) return false;
            Bitmap styled = styleLogoBitmap(src, style);
            styledBitmap = styled;
            if (styled != src) {
                view.setImageBitmap(styled);
                return true;
            }
            return false;
        }
    }
}
