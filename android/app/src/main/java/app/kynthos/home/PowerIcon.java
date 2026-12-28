package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * The power symbol, drawn with shapes. The TV's font has no glyph for the Unicode power symbols
 * (they showed as empty boxes in the quick menu's PC row), so Wake and Shut down draw this instead.
 * {@code ringed} puts a circle around it, to tell Shut down from Wake at a glance.
 */
final class PowerIcon extends View {
    /** The gap at the top of the arc, in degrees, where the bar goes through. */
    private static final float GAP_DEGREES = 60f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final boolean ringed;

    PowerIcon(Context c, boolean ringed, int colour) {
        super(c);
        this.ringed = ringed;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(colour);
    }

    /** Follows the tile's focus colour, like a glyph's text colour. */
    void setColour(int colour) {
        paint.setColor(colour);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float size = Math.min(getWidth(), getHeight());
        if (size <= 0) return;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float stroke = size * 0.09f;
        paint.setStrokeWidth(stroke);
        if (ringed) {
            canvas.drawCircle(cx, cy, size / 2f - stroke, paint);
        }
        float r = size * (ringed ? 0.24f : 0.32f);
        box.set(cx - r, cy - r, cx + r, cy + r);
        // The arc starts just right of the top and sweeps the long way round to just left of it.
        canvas.drawArc(box, -90f + GAP_DEGREES / 2f, 360f - GAP_DEGREES, false, paint);
        canvas.drawLine(cx, cy - r * 1.15f, cx, cy - r * 0.1f, paint);
    }
}
