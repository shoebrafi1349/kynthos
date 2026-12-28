package app.kynthos.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

/**
 * Round 88, "Laptop ring": a 44 dp round header button with the laptop icon and a 2.5 dp ring in the state's colour.
 * While the laptop wakes the ring is one third of a circle that spins once a second. Tap opens the status sheet.
 */
final class LaptopRing extends FrameLayout {
    private static final int SIZE_DP = 44;
    private static final float RING_DP = 2.5f;
    private static final long SPIN_MS = 1000;
    private static final float ARC_DEGREES = 120f;
    private static final int WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final KynthosBlocks.IconView icon;
    private ValueAnimator spin;
    private float angle;
    private boolean waking;

    LaptopRing(Context c, LaptopStatus.Info info, View.OnClickListener onTap) {
        super(c);
        setTag(KynthosBlocks.CHIP_TAG); // keeps this view's own size in the header
        setWillNotDraw(false);
        int s = KynthosUi.dp(c, SIZE_DP);
        setMinimumWidth(s);
        setMinimumHeight(s);
        setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 50, c));
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(KynthosUi.dp(c, RING_DP));
        ring.setStrokeCap(Paint.Cap.ROUND);
        icon = (KynthosBlocks.IconView) KynthosBlocks.icon(c, PcWord.kindIcon(c), 4.8f, KynthosUi.TEXT);
        addView(icon, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));
        setOnClickListener(v -> {
            KynthosMotion.tick(v);
            onTap.onClick(v);
        });
        KynthosViews.focusable(this);
        KynthosMotion.press(this);
        set(info);
    }

    @Override
    protected void onMeasure(int w, int h) {
        int s = KynthosUi.dp(getContext(), SIZE_DP);
        super.onMeasure(MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY));
    }

    /** Shows a new state: the ring colour, and the spin while waking. */
    void set(LaptopStatus.Info info) {
        ring.setColor(LaptopIsland.toneColor(info.tone));
        waking = info.state == LaptopStatus.State.WAKING;
        setContentDescription("PC status: " + info.title);
        if (waking && !KynthosMotion.reduced(getContext())) startSpin();
        else stopSpin();
        invalidate();
    }

    private void startSpin() {
        if (spin != null) return;
        spin = ValueAnimator.ofFloat(0f, 360f);
        spin.setDuration(SPIN_MS);
        spin.setInterpolator(new LinearInterpolator());
        spin.setRepeatCount(ValueAnimator.INFINITE);
        spin.addUpdateListener(a -> {
            angle = (float) a.getAnimatedValue();
            invalidate();
        });
        spin.start();
    }

    private void stopSpin() {
        if (spin != null) spin.cancel();
        spin = null;
        angle = 0f;
    }

    @Override
    protected void onDetachedFromWindow() {
        stopSpin();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (waking && !KynthosMotion.reduced(getContext())) startSpin();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float inset = ring.getStrokeWidth() / 2f + KynthosUi.dp(getContext(), 1);
        box.set(inset, inset, getWidth() - inset, getHeight() - inset);
        if (waking) c.drawArc(box, angle - 90f, ARC_DEGREES, false, ring);
        else c.drawArc(box, 0f, 360f, false, ring);
    }
}
