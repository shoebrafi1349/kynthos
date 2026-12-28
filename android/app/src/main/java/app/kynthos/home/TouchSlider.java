package app.kynthos.home;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * The editor panel's thin slider (round-9-stream-tools.html, frame 8: See-through and Size): an
 * accent bar with a round thumb. {@code onChange} fires while the finger drags.
 */
@SuppressLint("ViewConstructor")
final class TouchSlider extends View {
    interface Listener {
        void onChange(int value);
    }

    private final StreamStyle st;
    private final int min;
    private final int max;
    private final Listener listener;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private int value;

    TouchSlider(Context c, StreamStyle st, int min, int max, int value, Listener listener) {
        super(c);
        this.st = st;
        this.min = min;
        this.max = max;
        this.value = Math.max(min, Math.min(max, value));
        this.listener = listener;
    }

    /** The value for a finger at {@code x} on a track from {@code left} to {@code right}. */
    static int valueAt(float x, float left, float right, int min, int max) {
        if (right <= left) return min;
        float f = Math.max(0f, Math.min(1f, (x - left) / (right - left)));
        return min + Math.round(f * (max - min));
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), st.cq(3.2f));
    }

    private float inset() {
        return st.cq(1f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float left = inset();
        float right = getWidth() - inset();
        float cy = getHeight() / 2f;
        float bar = Math.max(3f, st.cq(0.5f));
        float f = (value - min) / (float) Math.max(1, max - min);
        float thumbX = left + (right - left) * f;
        rect.set(left, cy - bar / 2f, right, cy + bar / 2f);
        paint.setColor(st.surface2);
        canvas.drawRoundRect(rect, bar, bar, paint);
        rect.set(left, cy - bar / 2f, thumbX, cy + bar / 2f);
        paint.setColor(st.accent);
        canvas.drawRoundRect(rect, bar, bar, paint);
        paint.setColor(st.text);
        canvas.drawCircle(thumbX, cy, st.cq(0.95f), paint);
    }

    @Override
    @SuppressLint("ClickableViewAccessibility")
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                setFrom(e.getX());
                return true;
            case MotionEvent.ACTION_MOVE:
                setFrom(e.getX());
                return true;
            default:
                return true;
        }
    }

    private void setFrom(float x) {
        int v = valueAt(x, inset(), getWidth() - inset(), min, max);
        if (v == value) return;
        value = v;
        invalidate();
        listener.onChange(v);
    }
}
