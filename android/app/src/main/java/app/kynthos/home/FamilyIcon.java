package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import androidx.core.graphics.PathParser;

/**
 * The Family home's drawn icons (round 53), from the approved page's own SVG paths in a 24 by 24 box: the
 * bar's Wi-Fi, bell and gear, the weather's thermometer and umbrella, and the high-state warning triangle.
 * Line icons use the current colour ({@link #setColor}), like the page's {@code currentColor}.
 */
final class FamilyIcon extends View {
    enum Kind { WIFI, BELL, GEAR, THERMOMETER, UMBRELLA, WARNING }

    private static final float BOX = 24f;
    private static final float LINE = 1.7f;
    private static final int RED = 0xFFE63946;

    private final Kind kind;
    private final Path[] paths;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix fit = new Matrix();
    private final Path scratch = new Path();
    private int color = 0xFFF3F1F6;

    FamilyIcon(Context c, Kind kind) {
        super(c);
        this.kind = kind;
        this.paths = parse(data(kind));
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
        setFocusable(false);
    }

    void setColor(int c) {
        if (c == color) return;
        color = c;
        invalidate();
    }

    private static String[] data(Kind k) {
        switch (k) {
            case WIFI:
                return new String[]{"M2.5 9a15 15 0 0 1 19 0", "M5.5 12.5a10.5 10.5 0 0 1 13 0", "M8.7 16a6 6 0 0 1 6.6 0"};
            case BELL:
                return new String[]{"M6 17V11a6 6 0 0 1 12 0v6l1.5 2h-15z", "M10 21.5h4"};
            case GEAR:
                return new String[]{"M15 12a3 3 0 1 1-6 0a3 3 0 1 1 6 0z",
                        "M19.4 14.8a1.7 1.7 0 0 0 .3 1.9l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.9-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.9.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.9 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.9l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.9.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.9-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.9V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"};
            case THERMOMETER:
                return new String[]{"M14 14.8V5a2 2 0 0 0-4 0v9.8a4 4 0 1 0 4 0z", "M12 9v7"};
            case UMBRELLA:
                return new String[]{"M3 12a9 9 0 0 1 18 0z", "M12 12v7a2 2 0 0 1-4 0"};
            default:
                return new String[]{"M12 3 22 20H2z", "M12 9.5v5"};
        }
    }

    private static Path[] parse(String[] d) {
        Path[] out = new Path[d.length];
        for (int i = 0; i < d.length; i++) {
            Path p = PathParser.createPathFromPathData(d[i]);
            out[i] = p != null ? p : new Path();
        }
        return out;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float s = Math.min(getWidth(), getHeight()) / BOX;
        if (s <= 0) return;
        fit.setScale(s, s);
        fit.postTranslate((getWidth() - BOX * s) / 2f, (getHeight() - BOX * s) / 2f);
        if (kind == Kind.WARNING) {
            drawPath(canvas, paths[0], fill, RED, 0);
            drawPath(canvas, paths[1], stroke, 0xFFFFFFFF, 2.4f * s);
            fill.setColor(0xFFFFFFFF);
            canvas.drawCircle(mapX(12f, s), mapY(17.4f, s), 1.3f * s, fill);
            return;
        }
        for (Path p : paths) drawPath(canvas, p, stroke, color, LINE * s);
        if (kind == Kind.WIFI) {
            fill.setColor(color);
            canvas.drawCircle(mapX(12f, s), mapY(19.2f, s), 1.1f * s, fill);
        }
    }

    private void drawPath(Canvas canvas, Path p, Paint paint, int c, float width) {
        scratch.reset();
        p.transform(fit, scratch);
        paint.setColor(c);
        if (paint.getStyle() == Paint.Style.STROKE) paint.setStrokeWidth(width);
        canvas.drawPath(scratch, paint);
    }

    private float mapX(float x, float s) {
        return (getWidth() - BOX * s) / 2f + x * s;
    }

    private float mapY(float y, float s) {
        return (getHeight() - BOX * s) / 2f + y * s;
    }
}
