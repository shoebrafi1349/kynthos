package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

import java.util.List;

/**
 * The 60-second strip of Connection details, Speed tab (round 80): one speed line coloured by how the stream is
 * doing, a soft fill, a dashed line at the picture's target speed, red ticks along the bottom for seconds with lost
 * frames, and a dot at now. It only draws numbers already in memory.
 */
final class StreamStripView extends View {
    /** A second with at least this share of lost frames gets a red tick. */
    private static final float LOSS_TICK_PERCENT = 1f;

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();

    private StreamTrace trace = StreamTrace.EMPTY;
    private float targetMbps;
    private int color;

    StreamStripView(Context c, int bad) {
        super(c);
        color = KynthosUi.MUTED;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(KynthosUi.dp(c, 2f));
        stroke.setStrokeJoin(Paint.Join.ROUND);
        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(KynthosUi.dp(c, 1.3f));
        dash.setColor(Color.argb(72, 255, 255, 255));
        dash.setPathEffect(new DashPathEffect(new float[]{KynthosUi.dp(c, 4), KynthosUi.dp(c, 5)}, 0));
        tick.setColor(Color.argb(204, Color.red(bad), Color.green(bad), Color.blue(bad)));
    }

    void set(StreamTrace trace, float targetMbps, int color) {
        this.trace = trace;
        this.targetMbps = targetMbps;
        this.color = color;
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(resolveSize(0, w), (int) KynthosUi.dp(getContext(), 56));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        float top = KynthosUi.dp(getContext(), 6);
        float base = h - KynthosUi.dp(getContext(), 5);
        float max = StreamTrace.axisMax(targetMbps, trace.maxRate());
        if (targetMbps > 0) {
            float ty = base - Math.min(1f, targetMbps / max) * (base - top);
            c.drawLine(0, ty, w, ty, dash);
        }
        List<Float> rate = trace.rate();
        List<Float> loss = trace.loss();
        int n = rate.size();
        if (n == 0) return;
        float step = (w - KynthosUi.dp(getContext(), 8)) / (StreamTrace.SECONDS - 1);
        float right = w - KynthosUi.dp(getContext(), 4);
        float tickW = KynthosUi.dp(getContext(), 2.5f);
        linePath.reset();
        fillPath.reset();
        float firstX = 0;
        float lastX = 0;
        float lastY = base;
        for (int i = 0; i < n; i++) {
            float x = right - (n - 1 - i) * step;
            float y = base - Math.min(1f, Math.max(0f, rate.get(i)) / max) * (base - top);
            if (i == 0) {
                linePath.moveTo(x, y);
                fillPath.moveTo(x, y);
                firstX = x;
            } else {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
            if (loss.get(i) >= LOSS_TICK_PERCENT) {
                c.drawRect(x - tickW / 2f, h - KynthosUi.dp(getContext(), 5), x + tickW / 2f, h, tick);
            }
            lastX = x;
            lastY = y;
        }
        fillPath.lineTo(lastX, h);
        fillPath.lineTo(firstX, h);
        fillPath.close();
        fill.setShader(new LinearGradient(0, top, 0, h, StreamStyle.withAlpha(color, 76), StreamStyle.withAlpha(color, 0),
                Shader.TileMode.CLAMP));
        c.drawPath(fillPath, fill);
        stroke.setColor(color);
        c.drawPath(linePath, stroke);
        dot.setColor(color);
        c.drawCircle(lastX - KynthosUi.dp(getContext(), 1.5f), lastY, KynthosUi.dp(getContext(), 3), dot);
    }
}
