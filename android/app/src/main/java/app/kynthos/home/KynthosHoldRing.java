package app.kynthos.home;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

/** The ring that fills around OK or Home while it is held (round 62). Drawn in the view's overlay. */
final class KynthosHoldRing extends Drawable {
    private static final float STROKE_DP = 3f;
    private static final float GAP_DP = 4f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private float progress;
    private ValueAnimator anim;
    private final View owner;

    private KynthosHoldRing(View owner) {
        this.owner = owner;
        float d = owner.getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(STROKE_DP * d);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(KynthosUi.ACCENT);
    }

    /** Starts filling around the view over {@code ms}. */
    static void start(View v, int ms) {
        stop(v);
        KynthosHoldRing ring = new KynthosHoldRing(v);
        float d = v.getResources().getDisplayMetrics().density;
        int gap = Math.round(GAP_DP * d);
        ring.setBounds(-gap, -gap, v.getWidth() + gap, v.getHeight() + gap);
        v.getOverlay().add(ring);
        v.setTag(R_TAG, ring);
        ring.anim = ValueAnimator.ofFloat(0f, 1f).setDuration(ms);
        ring.anim.addUpdateListener(a -> {
            ring.progress = (float) a.getAnimatedValue();
            ring.invalidateSelf();
        });
        ring.anim.start();
    }

    /** Removes the ring (the hold counted, or the finger lifted). */
    static void stop(View v) {
        Object t = v.getTag(R_TAG);
        if (!(t instanceof KynthosHoldRing)) return;
        KynthosHoldRing ring = (KynthosHoldRing) t;
        if (ring.anim != null) ring.anim.cancel();
        v.getOverlay().remove(ring);
        v.setTag(R_TAG, null);
    }

    private static final int R_TAG = app.kynthos.stream.R.id.kynthos_hold_ring;

    @Override
    public void draw(Canvas c) {
        float half = paint.getStrokeWidth() / 2f;
        box.set(getBounds());
        box.inset(half, half);
        c.drawArc(box, -90f, 360f * progress, false, paint);
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
