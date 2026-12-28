package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The message and answer cards (round 20): a dark card with a small caps line, the text, and the keys
 * that dismiss it. Plain text only, set with setText, so nothing a phone sends can be
 * read as markup. Sizes are given for a 1080p screen and scaled; the body text is 32 px there, the
 * smallest text 24 px, as the TV design system asks.
 */
final class TvOverlayCard {
    private TvOverlayCard() {}

    /**
     * A full-window layer holding one card. {@code atBottom} puts it low (answers, as in the mock-up),
     * otherwise it sits in the upper middle (messages, notices).
     */
    static View build(Context c, float scale, String eyebrow, String text, boolean atBottom) {
        TvUi.applyLook(KynthosLook.load(c));
        FrameLayout layer = new FrameLayout(c);
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        int padH = px(scale, 50);
        int padV = px(scale, 38);
        card.setPadding(padH, padV, padH, padV);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor((TvUi.SURFACE & 0x00FFFFFF) | (0xF2 << 24));
        bg.setCornerRadius(px(scale, 28));
        bg.setStroke(Math.max(1, px(scale, 2)), Color.argb(30, 255, 255, 255));
        card.setBackground(bg);
        card.setElevation(px(scale, 24));

        TextView top = text(c, scale, 24, TvUi.ACCENT, Typeface.DEFAULT_BOLD);
        top.setText(eyebrow);
        TextView body = text(c, scale, 32, TvUi.TEXT, Typeface.DEFAULT);
        body.setLineSpacing(0, 1.25f);
        body.setText(text);
        body.setMaxLines(atBottom ? 14 : 6);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = px(scale, 16);
        TextView foot = text(c, scale, 24, TvUi.MUTED, Typeface.DEFAULT);
        foot.setText("OK or Back to close");
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(-1, -2);
        fp.topMargin = px(scale, 22);
        card.addView(top);
        card.addView(body, bp);
        card.addView(foot, fp);

        int side = px(scale, 115);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                atBottom ? -1 : px(scale, 1100), -2,
                atBottom ? Gravity.BOTTOM : Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        if (atBottom) {
            lp.leftMargin = side;
            lp.rightMargin = side;
            lp.bottomMargin = px(scale, 54);
        } else {
            lp.topMargin = px(scale, 86);
        }
        layer.addView(card, lp);
        return layer;
    }

    private static TextView text(Context c, float scale, int sizeAt1080, int color, Typeface face) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeAt1080 * scale);
        t.setTextColor(color);
        t.setTypeface(Fonts.typeface(c, Fonts.load(c).family("body"), face == Typeface.DEFAULT_BOLD));
        return t;
    }

    private static int px(float scale, int at1080) {
        return Math.round(at1080 * scale);
    }
}
