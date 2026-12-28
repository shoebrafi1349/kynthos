package app.kynthos.home;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;

/**
 * Draws the phone's parsed strokes onto a canvas (round 22's drawing code, kept for round 29): strokes
 * are fractions of a 16:9 area, a batch with the same stroke number as the one before continues that
 * line, and the eraser clears pixels of the canvas's bitmap (so it should be a transparent layer).
 * No view and no Context: the receiver (SketchReceiver) owns the bitmap.
 */
final class StrokePainter {
    private final Canvas canvas;
    private final int width;
    private final int height;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final PorterDuffXfermode eraser = new PorterDuffXfermode(PorterDuff.Mode.CLEAR);
    private long lastStrokeId = -1;
    private float lastX;
    private float lastY;
    private boolean hasLast;

    StrokePainter(Canvas canvas, int width, int height) {
        this.canvas = canvas;
        this.width = width;
        this.height = height;
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
    }

    /** Forgets the line in progress (the caller clears the bitmap itself). */
    void reset() {
        hasLast = false;
        lastStrokeId = -1;
    }

    void draw(TvEventsLogic.Stroke s) {
        boolean continues = hasLast && s.strokeId == lastStrokeId;
        pen.setStrokeWidth(Math.max(1f, s.width * width));
        pen.setXfermode(s.erase ? eraser : null);
        pen.setColor(s.color);
        float[] p = s.points;
        path.reset();
        int from = 0;
        if (continues) {
            path.moveTo(lastX, lastY);
        } else {
            path.moveTo(px(p[0], width), px(p[1], height));
            from = 2;
        }
        for (int i = from; i < p.length; i += 2) path.lineTo(px(p[i], width), px(p[i + 1], height));
        if (p.length == 2 && !continues) {
            canvas.drawPoint(px(p[0], width), px(p[1], height), pen);
        } else {
            canvas.drawPath(path, pen);
        }
        lastX = px(p[p.length - 2], width);
        lastY = px(p[p.length - 1], height);
        lastStrokeId = s.strokeId;
        hasLast = true;
    }

    private static float px(float fraction, int size) {
        return TvEventsLogic.toPixel(fraction, size);
    }
}
