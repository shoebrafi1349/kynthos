package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * Round 88: the row of glass chips under the hero (Desktop, Mouse, Start the evening, Sleep, Laptop muted) and the
 * Sleep sheet. These are the actions the old Your PC and Living room cards held.
 */
final class PlayChips {
    /** What each chip does. */
    interface Actions {
        void desktop();

        void mouse();

        void evening();

        void sleepLaptop();

        void sleepBoth();

        void mute();

        void pickForMe();
    }

    private static final int HEIGHT_DP = 40;
    private static final int GAP_DP = 8;

    private PlayChips() {}

    /**
     * The chips in a sideways scroll. {@code muteOn} is null until the laptop has said, and the mute chip is dimmed
     * until then.
     */
    static View row(Activity a, Boolean muteOn, boolean desktopLive, Actions actions) {
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        int side = KynthosUi.dp(a, 16);
        scroll.setPadding(side, 0, side, 0);
        LinearLayout line = new LinearLayout(a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(chip(a, KynthosBlocks.Icon.STACK, "Pick for me", false, true, v -> actions.pickForMe()));
        line.addView(chip(a, KynthosBlocks.Icon.MONITOR, desktopLive ? "Back to desktop" : "Desktop", false, true, v -> actions.desktop()));
        line.addView(chip(a, KynthosBlocks.Icon.MOUSE, "Mouse", false, true, v -> actions.mouse()));
        line.addView(chip(a, KynthosBlocks.Icon.SOFA, "Start the evening", false, true, v -> actions.evening()));
        line.addView(chip(a, KynthosBlocks.Icon.MOON, "Sleep", false, true, v -> sleepSheet(a, actions)));
        boolean on = muteOn != null && muteOn;
        line.addView(chip(a, on ? KynthosBlocks.Icon.SPEAKER_MUTED : KynthosBlocks.Icon.SPEAKER, "PC muted", on, muteOn != null, v -> actions.mute()));
        scroll.addView(line);
        return scroll;
    }

    private static View chip(Activity a, KynthosBlocks.Icon icon, String label, boolean tinted, boolean known, View.OnClickListener onClick) {
        LinearLayout c = new LinearLayout(a);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setMinimumHeight(KynthosUi.dp(a, HEIGHT_DP));
        c.setPadding(KynthosUi.dp(a, 14), 0, KynthosUi.dp(a, 16), 0);
        int fill = tinted ? KynthosUi.ACCENT_DIM : KynthosBlocks.GLASS;
        int edge = tinted ? KynthosUi.ACCENT : KynthosBlocks.LINE;
        c.setBackground(PhoneTheme.isV79(a) ? KynthosUi.glass(fill, edge, 99, a) : KynthosUi.rounded(fill, edge, 99, a));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ip.setMarginEnd(KynthosUi.dp(a, 8));
        c.addView(KynthosBlocks.icon(a, icon, 4.6f, KynthosUi.ACCENT), ip);
        c.addView(KynthosUi.text(a, label, 13, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(KynthosUi.dp(a, GAP_DP));
        c.setLayoutParams(lp);
        c.setAlpha(known ? 1f : 0.45f);
        c.setContentDescription(label);
        c.setOnClickListener(onClick);
        KynthosViews.focusable(c);
        KynthosMotion.press(c);
        return c;
    }

    /** Sleep: just the laptop, or the laptop and the TV together. */
    private static void sleepSheet(Activity a, Actions actions) {
        LinearLayout body = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, body);
        body.addView(KynthosBlocks.text(a, "Sleep", 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        LinearLayout rows = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, rows, "Just the PC", "You can wake it again from here", null).setOnClickListener(v -> {
            d.dismiss();
            actions.sleepLaptop();
        });
        KynthosBlocks.row(a, rows, "The PC and the TV", "Good night, both go quiet", null).setOnClickListener(v -> {
            d.dismiss();
            actions.sleepBoth();
        });
        LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
        rp.topMargin = KynthosBlocks.cqw(a, 2f);
        body.addView(rows, rp);
        d.show();
    }
}
