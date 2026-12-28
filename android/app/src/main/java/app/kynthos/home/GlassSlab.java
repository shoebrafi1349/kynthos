package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;

/**
 * The one glass focus highlight of the TV home (round 19, screen 1). A single frosted slab sits on the
 * focused tile and travels to the next one when focus moves: 150 ms, ease-out, and interruptible (a new
 * move starts from wherever the slab is). It follows its tile live, so a row that scrolls or a tile that
 * is still growing never leaves it behind. Its rim is the focus line (TvUi.ringColor).
 *
 * Cheap on purpose: one view, no blur, no shader allocations. It is a
 * transparent full-screen overlay that draws only its own rounded rect and invalidates only the old and
 * new rect. Place it above the rows and below the status bar; it never takes focus or touch.
 */
final class GlassSlab extends View implements ViewTreeObserver.OnPreDrawListener {
    private static final int FILL_ALPHA = 34;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF shown = new RectF();
    private final int[] where = new int[2];
    private final int[] mine = new int[2];
    private final float radiusPx;
    private final float outsetPx;
    private final float rimPx;

    private View target;
    private float[] from = new float[4];
    private long startedMs;
    private boolean hasShown;
    /** Reduce motion: the slab jumps instead of travelling. */
    private boolean snap;
    private final RectF dirty = new RectF();

    GlassSlab(Context c, TvUi ui) {
        super(c);
        setFocusable(false);
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        radiusPx = ui.cq(TvUi.CORNER + SlabMath.OUTSET_CQ);
        outsetPx = ui.cq(SlabMath.OUTSET_CQ);
        rimPx = Math.max(2, ui.cq(0.22f));
        paint.setStyle(Paint.Style.FILL);
    }

    /** Reduce motion on or off (TvMotion.reduced). */
    void setSnap(boolean on) {
        snap = on;
    }

    /** The slab leaves where it is now and heads for {@code tile}. */
    void moveTo(View tile) {
        if (tile == null || !tile.isAttachedToWindow()) {
            hide();
            return;
        }
        if (hasShown) {
            from = new float[]{shown.left, shown.top, shown.right, shown.bottom};
        } else {
            float[] now = liveRect(tile);
            from = now == null ? new float[4] : now;
        }
        target = tile;
        startedMs = SystemClock.uptimeMillis();
        setVisibility(VISIBLE);
        invalidate();
    }

    /** Focus left the tiles (a panel, the status bar): the slab goes away. */
    void hide() {
        target = null;
        hasShown = false;
        setVisibility(INVISIBLE);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(this);
        super.onDetachedFromWindow();
    }

    /** The tile's rect where it really draws now (grown included), in this view's own coordinates. */
    private float[] liveRect(View t) {
        if (!t.isAttachedToWindow() || t.getWidth() == 0) return null;
        t.getLocationInWindow(where);
        getLocationInWindow(mine);
        float l = where[0] - mine[0];
        float tp = where[1] - mine[1];
        float w = t.getWidth() * t.getScaleX();
        float h = t.getHeight() * t.getScaleY();
        return new float[]{l - outsetPx, tp - outsetPx, l + w + outsetPx, tp + h + outsetPx};
    }

    /** Before each frame: work out where the slab is, and ask for a redraw only when that changed. */
    @Override
    public boolean onPreDraw() {
        if (target == null || getVisibility() != VISIBLE) return true;
        float[] live = liveRect(target);
        if (live == null) return true;
        long duration = snap ? 0 : TvTokens.FOCUS_MS;
        float t = SlabMath.ease(SlabMath.progress(startedMs, SystemClock.uptimeMillis(), duration));
        float[] at = hasShown && t < 1f ? SlabMath.between(from, live, t) : live;
        if (!hasShown && !snap) {
            // First placement: appear on the tile at once.
            at = live;
        }
        RectF next = new RectF(at[0], at[1], at[2], at[3]);
        if (!hasShown || !next.equals(shown)) {
            dirty.set(shown);
            dirty.union(next);
            float pad = rimPx + 2;
            shown.set(next);
            hasShown = true;
            invalidate((int) (dirty.left - pad), (int) (dirty.top - pad), (int) (dirty.right + pad), (int) (dirty.bottom + pad));
        }
        if (t < 1f) postInvalidateOnAnimation();
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!hasShown || target == null) return;
        // The frosted slab and its rim.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Math.min(255, FILL_ALPHA) << 24 | 0x00FFFFFF);
        canvas.drawRoundRect(shown, radiusPx, radiusPx, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(rimPx);
        paint.setColor(TvUi.ringColor());
        canvas.drawRoundRect(shown, radiusPx, radiusPx, paint);
    }
}
