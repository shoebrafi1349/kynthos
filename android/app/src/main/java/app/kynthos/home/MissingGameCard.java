package app.kynthos.home;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The "Not on this PC" card on PhoneGameActivity when a game's exe is missing:
 * Reinstall (when a store link exists), Keep in library (until kept), and Remove from Kynthos.
 */
final class MissingGameCard {
    interface Actions {
        void onReinstall();
        void onKeep();
        void onRemove();
    }

    private MissingGameCard() {}

    static View build(Activity a, KynthosApi.LibraryEntry game, boolean asleep, boolean busy,
                      String reinstallNote, Actions actions) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(PhoneTheme.isV79(a)
                ? KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, KynthosUi.RADIUS_OUTER, a)
                : KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, KynthosUi.RADIUS_OUTER, a));
        int px = KynthosUi.dp(a, 16);
        int py = KynthosUi.dp(a, 14);
        card.setPadding(px, py, px, py);

        LinearLayout header = new LinearLayout(a);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(a);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(!GameFinds.isBlank(reinstallNote) ? KynthosUi.OK : KynthosUi.WARN);
        dot.setBackground(dotBg);
        int dotPx = KynthosUi.dp(a, 10);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotPx, dotPx);
        dotLp.setMarginEnd(KynthosUi.dp(a, 12));
        header.addView(dot, dotLp);

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosUi.text(a, "Not on this PC", 14, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1));

        String subText;
        int subColor = KynthosUi.MUTED;
        if (!GameFinds.isBlank(reinstallNote)) {
            subText = reinstallNote;
            subColor = KynthosUi.OK;
        } else if (asleep) {
            subText = "Wake the PC to reinstall or remove it.";
        } else if (game != null && game.kept) {
            subText = "Kept in your library. Reinstall or remove it any time.";
        } else {
            subText = "The game files were not found on this PC.";
        }
        TextView sub = KynthosUi.text(a, subText, 12, subColor, KynthosUi.Weight.REGULAR, 2);
        LinearLayout.LayoutParams subLp = KynthosUi.matchWidth();
        subLp.topMargin = KynthosUi.dp(a, 2);
        words.addView(sub, subLp);
        header.addView(words, KynthosUi.grow());
        card.addView(header, KynthosUi.matchWidth());

        if (!asleep && game != null) {
            if (game.can_reinstall) {
                TextView reinstall = KynthosBlocks.button(a, busy ? "Working..." : "Reinstall", true);
                applyEnabled(reinstall, !busy, actions::onReinstall);
                LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
                lp.topMargin = KynthosUi.dp(a, 12);
                card.addView(reinstall, lp);
            }
            if (!game.kept) {
                TextView keep = KynthosBlocks.button(a, "Keep in library", false);
                applyEnabled(keep, !busy, actions::onKeep);
                LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
                lp.topMargin = KynthosUi.dp(a, 8);
                card.addView(keep, lp);
            }
            TextView remove = KynthosBlocks.button(a, "Remove from Kynthos", false);
            remove.setTextColor(KynthosUi.DANGER);
            applyEnabled(remove, !busy, actions::onRemove);
            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            lp.topMargin = KynthosUi.dp(a, 8);
            card.addView(remove, lp);
        }

        KynthosMotion.pressAll(card);
        return card;
    }

    private static void applyEnabled(TextView btn, boolean enabled, Runnable onClick) {
        btn.setEnabled(enabled);
        btn.setAlpha(enabled ? 1f : 0.55f);
        if (enabled && onClick != null) {
            btn.setOnClickListener(v -> onClick.run());
        }
    }
}
