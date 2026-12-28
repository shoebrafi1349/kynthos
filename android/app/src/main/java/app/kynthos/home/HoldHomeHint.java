package app.kynthos.home;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The hold-Home ring (round 26, the mock-up's ".hold"): a small dark pill at the bottom right with a
 * ring that fills while Home is held and the words "Hold Home to switch". It is one accessibility
 * overlay window (no extra permission) that never takes focus or touch. Every call is safe to make
 * at any time and never throws: the Home button must work whatever happens to the hint.
 */
final class HoldHomeHint {
    private static final String TAG = "HoldHomeHint";
    private static final int BORDER = 0x29FFFFFF;
    private static final int TRACK = 0x33FFFFFF;

    private final AccessibilityService service;
    private final WindowManager wm;
    private final float scale;
    private RingView ring;
    private View root;

    HoldHomeHint(AccessibilityService service) {
        this.service = service;
        this.wm = (WindowManager) service.getSystemService(AccessibilityService.WINDOW_SERVICE);
        float h = service.getResources().getDisplayMetrics().heightPixels;
        this.scale = h > 0 ? h / 1080f : 1f;
    }

    /** Shows the pill (if it is not up yet) with the ring filled to {@code progress}, 0 to 1. */
    void show(float progress) {
        try {
            if (root == null && !create()) return;
            if (ring != null) ring.setProgress(progress);
        } catch (RuntimeException ex) {
            Log.w(TAG, "hint failed: " + ex.getClass().getSimpleName());
            hide();
        }
    }

    void hide() {
        View v = root;
        root = null;
        ring = null;
        if (v == null) return;
        try {
            wm.removeViewImmediate(v);
        } catch (RuntimeException ignored) {
            // Already gone.
        }
    }

    private boolean create() {
        Context c = service;
        TvUi.applyLook(KynthosLook.load(c));
        LinearLayout pill = new LinearLayout(c);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(px(22), px(14), px(30), px(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor((TvUi.SURFACE & 0x00FFFFFF) | (0xF0 << 24));
        bg.setCornerRadius(px(22));
        bg.setStroke(Math.max(1, px(2)), BORDER);
        pill.setBackground(bg);

        RingView r = new RingView(c, px(4));
        pill.addView(r, new LinearLayout.LayoutParams(px(40), px(40)));
        TextView label = new TextView(c);
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, 26 * scale);
        label.setTextColor(TvUi.TEXT);
        label.setTypeface(KynthosUi.font(c, KynthosUi.Weight.MEDIUM));
        label.setText("Hold Home to switch");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = px(16);
        pill.addView(label, lp);

        WindowManager.LayoutParams wp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        wp.gravity = Gravity.BOTTOM | Gravity.END;
        wp.x = px(76);
        wp.y = px(54);
        try {
            wm.addView(pill, wp);
        } catch (RuntimeException ex) {
            Log.w(TAG, "hint window failed: " + ex.getClass().getSimpleName());
            return false;
        }
        root = pill;
        ring = r;
        return true;
    }

    private int px(int at1080) {
        return Math.round(at1080 * scale);
    }

    /** A track circle with an arc of the accent colour on it, clockwise from the top. */
    private static final class RingView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final float stroke;
        private float progress;

        RingView(Context c, int strokePx) {
            super(c);
            stroke = Math.max(2, strokePx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setProgress(float p) {
            progress = Math.max(0f, Math.min(1f, p));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float half = stroke / 2f;
            box.set(half, half, getWidth() - half, getHeight() - half);
            paint.setColor(TRACK);
            canvas.drawArc(box, 0, 360, false, paint);
            if (progress > 0f) {
                paint.setColor(TvUi.ACCENT);
                canvas.drawArc(box, -90, 360f * progress, false, paint);
            }
        }
    }
}
