package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.view.MotionEvent;
import android.view.View;

/** A round colour picker: angle is the hue, distance from the centre is the strength (centre white, edge full). */
final class ColorWheel extends View {
    interface OnPick {
        void picked(int hue, int sat, boolean done);
    }

    private final Paint huePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint whitePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int hue;
    private int sat;
    private OnPick onPick;

    ColorWheel(Context c) {
        super(c);
        thumbRing.setStyle(Paint.Style.STROKE);
        thumbRing.setColor(Color.WHITE);
        thumbRing.setStrokeWidth(KynthosUi.dp(c, 3));
        thumbRing.setShadowLayer(KynthosUi.dp(c, 3), 0, KynthosUi.dp(c, 1), Color.argb(140, 0, 0, 0));
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        setContentDescription("Colour wheel");
        KynthosViews.focusable(this);
    }

    void setOnPick(OnPick p) {
        onPick = p;
    }

    /** Moves the thumb; does not call back. */
    void setColour(int h, int s) {
        hue = ((h % 360) + 360) % 360;
        sat = Math.max(0, Math.min(100, s));
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int size = MeasureSpec.getSize(w);
        setMeasuredDimension(size, size);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float c = w / 2f;
        int[] colours = new int[7];
        for (int i = 0; i < 7; i++) colours[i] = Color.HSVToColor(new float[] {(i * 60f) % 360f, 1f, 1f});
        // SweepGradient starts at 3 o clock; onDraw turns it so red (hue 0) is at 12 o clock.
        huePaint.setShader(new SweepGradient(c, c, colours, null));
        whitePaint.setShader(new RadialGradient(c, c, Math.max(1f, c - KynthosUi.dp(getContext(), 14)), Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float c = getWidth() / 2f;
        float pad = KynthosUi.dp(getContext(), 14);
        float r = c - pad;
        canvas.save();
        canvas.rotate(-90f, c, c);
        canvas.drawCircle(c, c, r, huePaint);
        canvas.restore();
        canvas.save();
        canvas.translate(0, 0);
        canvas.drawCircle(c, c, r, whitePaint);
        canvas.restore();
        double a = Math.toRadians(hue);
        float d = r * sat / 100f;
        float x = c + d * (float) Math.sin(a);
        float y = c - d * (float) Math.cos(a);
        thumbFill.setColor(Color.HSVToColor(new float[] {hue, sat / 100f, 1f}));
        float tr = KynthosUi.dp(getContext(), 14);
        canvas.drawCircle(x, y, tr, thumbFill);
        canvas.drawCircle(x, y, tr, thumbRing);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP) {
            return true;
        }
        float c = getWidth() / 2f;
        float r = c - KynthosUi.dp(getContext(), 14);
        float dx = e.getX() - c;
        float dy = e.getY() - c;
        hue = (int) ((Math.toDegrees(Math.atan2(dx, -dy)) + 360.0) % 360.0);
        sat = Math.round(Math.min(1f, (float) Math.hypot(dx, dy) / r) * 100f);
        invalidate();
        if (onPick != null) onPick.picked(hue, sat, action == MotionEvent.ACTION_UP);
        return true;
    }
}
