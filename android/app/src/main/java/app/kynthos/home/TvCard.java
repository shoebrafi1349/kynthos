package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Round 90: the "Have an Android TV?" card on Home. Small landscape art at its true 920x430 shape (never cropped),
 * one line of words, Connect, and a cross that hides the card for good. It is only built while no TV is paired.
 */
final class TvCard {
    static final String TITLE = "Have an Android TV?";
    static final String BODY = "Use this phone as its remote, and play on the big screen.";

    private static final float ART_WIDTH_CQW = 21f;
    private static final float ART_RATIO = 430f / 920f;

    private TvCard() {}

    /** The card. {@code onHide} runs after the cross is tapped (the choice is saved here); Connect runs {@code onConnect}. */
    static View build(Activity a, Runnable onConnect, Runnable onHide) {
        FrameLayout card = new FrameLayout(a);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4f, a));

        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = KynthosBlocks.cqw(a, 3.6f);
        row.setPadding(p, p, KynthosBlocks.cqw(a, 8f), p);

        ImageView art = new ImageView(a);
        art.setImageResource(app.kynthos.stream.R.drawable.kynthos_tv_card_art);
        art.setScaleType(ImageView.ScaleType.FIT_XY); // the picture and the box share one ratio, so nothing is cropped
        art.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        PlayTiles.roundPx(art, KynthosBlocks.cqw(a, 2f));
        int w = KynthosBlocks.cqw(a, ART_WIDTH_CQW);
        row.addView(art, new LinearLayout.LayoutParams(w, Math.round(w * ART_RATIO)));

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, TITLE, 4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        TextView body = KynthosBlocks.text(a, BODY, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        words.addView(body);
        TextView connect = KynthosBlocks.button(a, "Connect", true);
        connect.setMinHeight(KynthosBlocks.cqw(a, 9.5f));
        connect.setOnClickListener(v -> onConnect.run());
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = KynthosBlocks.cqw(a, 2.6f);
        words.addView(connect, cp);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.setMarginStart(KynthosBlocks.cqw(a, 3.6f));
        row.addView(words, wp);
        card.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView x = KynthosBlocks.text(a, "✕", 3.6f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        x.setGravity(Gravity.CENTER);
        x.setContentDescription("Not now");
        KynthosViews.focusable(x);
        x.setOnClickListener(v -> onHide.run());
        int s = KynthosBlocks.cqw(a, 10f);
        card.addView(x, new FrameLayout.LayoutParams(s, s, Gravity.TOP | Gravity.END));
        return card;
    }
}
