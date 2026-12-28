package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The shared TV components that later screens (both homes, Tonight, the answer card, the drawing board)
 * build on, next to TvUi's tile, button, menu row, panel and hints (design system section 10). Each is
 * small, takes its sizes from TvTokens and obeys the 24 px information floor and the 150 ms ease-out
 * focus rule. The focus component itself is GlassSlab; cards are TvUi.tile.
 *
 * Here: {@link #drawer} (the right-hand panel every list opens in), {@link #rowLabel}, {@link #pill} and
 * {@link #statPill}, {@link #toast} and {@link #holdRing} (the progress ring while a key is held).
 */
final class TvKit {
    private final Activity a;
    private final TvUi ui;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private TextView toastView;
    private Runnable toastHide;

    TvKit(Activity a, TvUi ui) {
        this.a = a;
        this.ui = ui;
    }

    /**
     * The drawer: a flat panel against the right safe margin, {@code widthCq} wide, with a small kick line
     * on top, put into {@code host} (which is dimmed and shown). Add rows to the returned column. A later
     * screen reuses it for lists, options and the power section.
     */
    LinearLayout drawer(FrameLayout host, String kick, float widthCq) {
        host.removeAllViews();
        host.setBackgroundColor(TvUi.page(168));
        LinearLayout p = ui.panel();
        if (kick != null && !kick.isEmpty()) {
            TextView k = ui.text(kick, TvTokens.INFO_MIN_CQ, TvUi.ACCENT, KynthosUi.Weight.SEMIBOLD, 1);
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            kp.bottomMargin = ui.cq(0.8f);
            p.addView(k, kp);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ui.cq(widthCq), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        lp.rightMargin = ui.cq(TvTokens.SAFE_MARGIN_CQ);
        host.addView(p, lp);
        host.setVisibility(View.VISIBLE);
        return p;
    }

    /** A row label (34 px, medium) for a row of cards. */
    TextView rowLabel(String s) {
        return ui.text(s, TvTokens.ROW_LABEL_CQ, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
    }

    /** A flat translucent pill: status text (Home network, PC online). Information size. */
    TextView pill(String s, int textColor) {
        TextView t = ui.text(s, TvTokens.INFO_MIN_CQ, textColor, KynthosUi.Weight.MEDIUM, 1);
        t.setPadding(ui.cq(1.2f), ui.cq(0.5f), ui.cq(1.2f), ui.cq(0.5f));
        GradientDrawable d = new GradientDrawable();
        d.setColor((TvUi.SHEET & 0x00FFFFFF) | (224 << 24));
        d.setCornerRadius(ui.cq(3f));
        d.setStroke(Math.max(1, ui.cq(0.06f)), Color.argb(36, 255, 255, 255));
        t.setBackground(d);
        return t;
    }

    /** A pill in a game's own colour (stat pill): its text and rim take {@code gameColor}. */
    TextView statPill(String s, int gameColor) {
        TextView t = pill(s, gameColor);
        GradientDrawable d = (GradientDrawable) t.getBackground();
        d.setStroke(Math.max(1, ui.cq(0.08f)), (gameColor & 0x00FFFFFF) | (120 << 24));
        return t;
    }

    /**
     * A message at the bottom centre: slides up and fades in for 350 ms, stays 1.7 s, then goes. A new
     * toast replaces a showing one. Added to {@code host} (the activity's root FrameLayout).
     */
    void toast(FrameLayout host, String message) {
        if (toastHide != null) handler.removeCallbacks(toastHide);
        if (toastView != null) host.removeView(toastView);
        TextView t = pill(message, TvUi.TEXT);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.cq(TvTokens.CARD_NAME_CQ));
        t.setElevation(ui.cq(40));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = ui.cq(TvTokens.SAFE_MARGIN_CQ + 2f);
        host.addView(t, lp);
        toastView = t;
        t.setAlpha(0f);
        t.setTranslationY(ui.cq(1.5f));
        t.animate().alpha(1f).translationY(0f).setDuration(TvTokens.TOAST_IN_MS).setInterpolator(new DecelerateInterpolator()).start();
        toastHide = () -> t.animate().alpha(0f).setDuration(TvTokens.TOAST_IN_MS)
                .withEndAction(() -> host.removeView(t)).start();
        handler.postDelayed(toastHide, TvTokens.TOAST_IN_MS + TvTokens.TOAST_SHOWN_MS);
    }

    /**
     * The hold ring: a thin arc that fills while a key is held (hold Home: 700 ms). Set the fraction 0 to 1
     * with {@link HoldRing#setProgress}; it is invisible at 0.
     */
    HoldRing holdRing(float sizeCq) {
        return new HoldRing(a, ui.cq(sizeCq), Math.max(2, ui.cq(0.3f)), TvUi.ACCENT);
    }

    static final class HoldRing extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final int size;
        private float progress;

        HoldRing(Context c, int sizePx, int strokePx, int colour) {
            super(c);
            size = sizePx;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(strokePx);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(colour);
            float half = strokePx / 2f;
            box.set(half, half, sizePx - half, sizePx - half);
            setVisibility(INVISIBLE);
        }

        void setProgress(float fraction) {
            progress = Math.max(0f, Math.min(1f, fraction));
            setVisibility(progress <= 0f ? INVISIBLE : VISIBLE);
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(size, size);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawArc(box, -90f, 360f * progress, false, paint);
        }
    }
}
