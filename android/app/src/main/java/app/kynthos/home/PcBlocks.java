package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Small pieces the Get and PC pages share beyond {@link KynthosBlocks}: the thin progress bar (.bar), the state chip of a
 * switch row (.state), a small round glass button, and the 3cqw gap helpers.
 */
final class PcBlocks {
    /** .state.is-on, the prototype's --ok on a faint tint. */
    private static final int ON_TEXT = Color.parseColor("#6FD08C");
    private static final int ON_FILL = Color.argb(31, 111, 208, 140);
    private static final int OFF_FILL = Color.argb(18, 255, 255, 255);
    private static final int WAIT_FILL = Color.argb(31, 233, 196, 106);
    private static final int WAIT_TEXT = Color.parseColor("#E9C46A");

    private PcBlocks() {}

    /** The state beside a switch: on, off, or waiting (asking the PC, after a restart). */
    enum State { ON, OFF, WAIT }

    /** .bar: a 1.2cqw track of rgba white 10%, the fill in the accent (or amber when {@code warn}). */
    static final class Bar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float fraction;
        private boolean warn;

        Bar(Context c, float fraction, boolean warn) {
            super(c);
            this.fraction = fraction;
            this.warn = warn;
        }

        void set(float fraction, boolean warn) {
            this.fraction = fraction;
            this.warn = warn;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float h = getHeight();
            float r = h / 2f;
            paint.setColor(Color.argb(26, 255, 255, 255));
            rect.set(0, 0, getWidth(), h);
            canvas.drawRoundRect(rect, r, r, paint);
            float f = Math.max(0f, Math.min(1f, fraction));
            if (f <= 0f) return;
            paint.setColor(warn ? KynthosUi.WARN : KynthosUi.ACCENT);
            rect.set(0, 0, Math.max(h, getWidth() * f), h);
            canvas.drawRoundRect(rect, r, r, paint);
        }
    }

    /** A bar view with its layout params: full width, 1.2cqw high, {@code topCqw} below the thing above. */
    static Bar bar(Activity a, float fraction, boolean warn, float topCqw) {
        Bar b = new Bar(a, fraction, warn);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(2, KynthosBlocks.cqw(a, 1.2f)));
        lp.topMargin = KynthosBlocks.cqw(a, topCqw);
        b.setLayoutParams(lp);
        return b;
    }

    /** .state: a mono 2.9cqw chip, green when on, muted when off, amber while waiting. */
    static TextView state(Context c, State s, String text) {
        int color = s == State.ON ? ON_TEXT : s == State.WAIT ? WAIT_TEXT : KynthosUi.MUTED;
        int fill = s == State.ON ? ON_FILL : s == State.WAIT ? WAIT_FILL : OFF_FILL;
        TextView t = KynthosBlocks.text(c, text, 2.9f, color, KynthosUi.Weight.MEDIUM);
        t.setTypeface(KynthosUi.font(c, KynthosUi.Weight.MONO));
        t.setGravity(Gravity.CENTER);
        t.setPadding(KynthosBlocks.cqw(c, 1.8f), KynthosBlocks.cqw(c, 0.6f), KynthosBlocks.cqw(c, 1.8f), KynthosBlocks.cqw(c, 0.6f));
        t.setBackground(KynthosBlocks.shape(fill, 0, 2f, c));
        return t;
    }

    /** A small round glass button (8cqw, the downloads card's pause and cancel) holding a glyph. */
    static TextView roundButton(Context c, String glyph, String description, View.OnClickListener onClick) {
        TextView t = KynthosBlocks.text(c, glyph, 3f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        t.setGravity(Gravity.CENTER);
        t.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 50, c));
        t.setContentDescription(description);
        KynthosViews.focusable(t);
        t.setOnClickListener(onClick);
        t.setLayoutParams(new LinearLayout.LayoutParams(KynthosBlocks.cqw(c, 8), KynthosBlocks.cqw(c, 8)));
        return t;
    }

    /** Matching-width layout params with a top margin in cqw. */
    static LinearLayout.LayoutParams top(Context c, float cqw) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosBlocks.cqw(c, cqw);
        return lp;
    }

    /** .vol input: a 1.6cqw track filled with the accent up to the value, a 5.4cqw white thumb; muted fades it. */
    static final class Slider extends View {
        interface OnChange {
            void changed(int value, boolean done);
        }

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float thumb;
        private final float track;
        private int value;
        private OnChange onChange;

        Slider(Context c, int value, boolean muted) {
            super(c);
            this.value = value;
            thumb = KynthosBlocks.cqw(c, 5.4f);
            track = KynthosBlocks.cqw(c, 1.6f);
            setAlpha(muted ? 0.45f : 1f);
            KynthosViews.focusable(this);
        }

        void setOnChange(OnChange o) {
            onChange = o;
        }

        /** Shows another level (0 to 100), except under the finger. */
        void show(int newValue, boolean muted) {
            setAlpha(muted ? 0.45f : 1f);
            if (isPressed()) return;
            value = Math.max(0, Math.min(100, newValue));
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), Math.round(thumb * 1.3f));
        }

        @Override
        protected void onDraw(Canvas c) {
            float cy = getHeight() / 2f;
            float left = thumb / 2f;
            float right = getWidth() - thumb / 2f;
            float x = left + (right - left) * value / 100f;
            paint.setColor(Color.argb(31, 255, 255, 255));
            rect.set(left, cy - track / 2, right, cy + track / 2);
            c.drawRoundRect(rect, track, track, paint);
            paint.setColor(KynthosUi.ACCENT);
            rect.set(left, cy - track / 2, x, cy + track / 2);
            c.drawRoundRect(rect, track, track, paint);
            paint.setColor(Color.WHITE);
            paint.setShadowLayer(thumb * 0.2f, 0, thumb * 0.1f, Color.argb(128, 0, 0, 0));
            c.drawCircle(x, cy, thumb / 2f, paint);
            paint.clearShadowLayer();
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            float left = thumb / 2f;
            float right = getWidth() - thumb / 2f;
            int action = e.getActionMasked();
            setPressed(action == android.view.MotionEvent.ACTION_DOWN || action == android.view.MotionEvent.ACTION_MOVE);
            if (action == android.view.MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
            if (action == android.view.MotionEvent.ACTION_DOWN || action == android.view.MotionEvent.ACTION_MOVE
                    || action == android.view.MotionEvent.ACTION_UP) {
                value = Math.max(0, Math.min(100, Math.round((e.getX() - left) / (right - left) * 100f)));
                invalidate();
                if (onChange != null) onChange.changed(value, action == android.view.MotionEvent.ACTION_UP);
            }
            return true;
        }
    }
}
