package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * The mouse-mode button's picture (round 80): a different drawing for each mode, so the dock shows which mode is on
 * without reading a number. Trackpad, Trackpad (gaming), Touch, Multi-touch and Off, in the mock-up's line style.
 */
final class MouseModeIcon extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final Path path = new Path();
    private int index;

    MouseModeIcon(Context c, int color) {
        super(c);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(color);
    }

    /** {@code mode} is a Kynthos mouse mode (see MouseModeLogic). */
    void setMode(int mode) {
        index = MouseModeLogic.cycleIndex(mode);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float size = Math.min(getWidth(), getHeight());
        float u = size / 24f;
        float x = (getWidth() - size) / 2f;
        float y = (getHeight() - size) / 2f;
        paint.setStrokeWidth(1.7f * u);
        switch (index) {
            case 0:
            case 1:
                box.set(x + 3 * u, y + 5 * u, x + 21 * u, y + 19 * u);
                c.drawRoundRect(box, 3 * u, 3 * u, paint);
                c.drawLine(x + 3 * u, y + 15 * u, x + 21 * u, y + 15 * u, paint);
                c.drawLine(x + 12 * u, y + 15 * u, x + 12 * u, y + 19 * u, paint);
                if (index == 1) c.drawCircle(x + 12 * u, y + 10 * u, 1.6f * u, paint);
                break;
            case 2:
                path.reset();
                path.moveTo(x + 5 * u, y + 3 * u);
                path.lineTo(x + 19 * u, y + 10 * u);
                path.lineTo(x + 13 * u, y + 12 * u);
                path.lineTo(x + 11 * u, y + 18 * u);
                path.close();
                c.drawPath(path, paint);
                break;
            case 3:
                c.drawCircle(x + 8 * u, y + 10 * u, 3 * u, paint);
                c.drawCircle(x + 16 * u, y + 14 * u, 3 * u, paint);
                break;
            default:
                c.drawCircle(x + 12 * u, y + 12 * u, 8 * u, paint);
                c.drawLine(x + 6 * u, y + 6 * u, x + 18 * u, y + 18 * u, paint);
                break;
        }
    }
}
