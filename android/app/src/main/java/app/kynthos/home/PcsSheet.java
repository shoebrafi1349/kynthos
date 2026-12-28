package app.kynthos.home;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.List;
import java.util.function.Consumer;

/**
 * The "Your PCs" bottom sheet opened from the Play tab PC chip (round 93, option A).
 */
final class PcsSheet {
    private PcsSheet() {}

    static BottomSheetDialog open(Activity a, LaptopStatus.Info inUseInfo, boolean libraryKnown, int gameCount,
                                  Consumer<KynthosPcs.Pc> onSwitched, Runnable onAddPc) {
        return open(a, inUseInfo, libraryKnown, gameCount, onSwitched, onAddPc, null);
    }

    /** {@code onAll} (Play only) adds the "All PCs" choice at the top. */
    static BottomSheetDialog open(Activity a, LaptopStatus.Info inUseInfo, boolean libraryKnown, int gameCount,
                                  Consumer<KynthosPcs.Pc> onSwitched, Runnable onAddPc, Runnable onAll) {
        LinearLayout body = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, body);

        TextView title = KynthosUi.text(a, "Your PCs", 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1);
        body.addView(title, KynthosUi.matchWidth());

        TextView sub = KynthosUi.text(a, "Pick the PC to play from. Each one keeps its own pairing.",
                13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 3);
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.topMargin = KynthosUi.dp(a, 4);
        sp.bottomMargin = KynthosUi.dp(a, 14);
        body.addView(sub, sp);

        List<KynthosPcs.Pc> pcs = KynthosPcs.list(a);
        String inUseId = KynthosPcs.inUseId(a);
        boolean allOn = KynthosPcs.allPcs(a);
        if (onAll != null && pcs.size() >= 2) {
            LinearLayout all = buildAllRow(a, allOn);
            all.setOnClickListener(v -> {
                d.dismiss();
                if (!allOn) onAll.run();
            });
            LinearLayout.LayoutParams alp = KynthosUi.matchWidth();
            alp.bottomMargin = KynthosUi.dp(a, 10);
            body.addView(all, alp);
        }
        for (int i = 0; i < pcs.size(); i++) {
            KynthosPcs.Pc pc = pcs.get(i);
            boolean inUse = pc.id.equals(inUseId) && !allOn;
            LinearLayout row = buildRow(a, d, pc, inUse, inUseInfo, libraryKnown, gameCount, onSwitched, allOn);
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            rp.bottomMargin = KynthosUi.dp(a, 10);
            body.addView(row, rp);
            KynthosMotion.enter(row, i);
        }

        TextView add = KynthosUi.text(a, "+ Add a PC", 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        add.setGravity(Gravity.CENTER);
        add.setPadding(0, KynthosUi.dp(a, 13), 0, KynthosUi.dp(a, 13));
        add.setBackground(PhoneTheme.isV79(a)
                ? KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, 22, a)
                : KynthosUi.rounded(KynthosBlocks.GLASS, KynthosBlocks.LINE, 22, a));
        KynthosViews.focusable(add);
        KynthosMotion.press(add);
        add.setOnClickListener(v -> {
            d.dismiss();
            if (onAddPc != null) onAddPc.run();
        });
        LinearLayout.LayoutParams ap = KynthosUi.matchWidth();
        ap.topMargin = KynthosUi.dp(a, 4);
        body.addView(add, ap);

        d.show();
        return d;
    }

    /** The "All PCs" choice: every game, with a badge for the PC it is on. */
    private static LinearLayout buildAllRow(Activity a, boolean selected) {
        LinearLayout row = KynthosUi.row(a);
        int px = KynthosUi.dp(a, 14);
        int py = KynthosUi.dp(a, 12);
        row.setPadding(px, py, px, py);
        int border = selected ? PhoneTheme.mix(KynthosUi.BORDER, KynthosUi.ACCENT, 0.45f) : KynthosUi.BORDER;
        row.setBackground(PhoneTheme.isV79(a) ? KynthosUi.glass(KynthosUi.SURFACE, border, 22, a) : KynthosUi.rounded(KynthosUi.SURFACE, border, 22, a));
        View icon = new KynthosBlocks.IconView(a, KynthosBlocks.Icon.MONITOR, KynthosUi.dp(a, 22), KynthosUi.ACCENT);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(KynthosUi.dp(a, 22), KynthosUi.dp(a, 22));
        ip.setMarginEnd(KynthosUi.dp(a, 12));
        row.addView(icon, ip);
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(KynthosUi.text(a, "All PCs", 15, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1));
        texts.addView(KynthosUi.text(a, "every game, with a badge for the PC it is on", 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2));
        row.addView(texts, KynthosUi.grow());
        if (selected) {
            LinearLayout.LayoutParams tp = KynthosUi.wrap();
            tp.setMarginStart(KynthosUi.dp(a, 8));
            row.addView(KynthosUi.chip(a, "Showing", KynthosUi.Kind.NORMAL), tp);
        }
        KynthosViews.focusable(row);
        KynthosMotion.press(row);
        return row;
    }

    private static LinearLayout buildRow(Activity a, BottomSheetDialog d, KynthosPcs.Pc pc, boolean inUse,
                                         LaptopStatus.Info inUseInfo, boolean libraryKnown, int gameCount,
                                         Consumer<KynthosPcs.Pc> onSwitched, boolean allOn) {
        LinearLayout row = KynthosUi.row(a);
        int px = KynthosUi.dp(a, 14);
        int py = KynthosUi.dp(a, 12);
        row.setPadding(px, py, px, py);
        int border = inUse ? PhoneTheme.mix(KynthosUi.BORDER, KynthosUi.ACCENT, 0.45f) : KynthosUi.BORDER;
        row.setBackground(PhoneTheme.isV79(a)
                ? KynthosUi.glass(KynthosUi.SURFACE, border, 22, a)
                : KynthosUi.rounded(KynthosUi.SURFACE, border, 22, a));

        View icon = new KynthosBlocks.IconView(a, pc.laptop ? KynthosBlocks.Icon.LAPTOP : KynthosBlocks.Icon.MONITOR,
                KynthosUi.dp(a, 22), KynthosUi.ACCENT);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(KynthosUi.dp(a, 22), KynthosUi.dp(a, 22));
        ip.setMarginEnd(KynthosUi.dp(a, 12));
        row.addView(icon, ip);

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(KynthosUi.text(a, pc.name, 15, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1));

        LinearLayout statusRow = KynthosUi.row(a);
        View dot = new View(a);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 8), KynthosUi.dp(a, 8));
        dp.setMarginEnd(KynthosUi.dp(a, 6));
        statusRow.addView(dot, dp);

        String initialWord;
        if (inUse && inUseInfo != null) {
            dotBg.setColor(LaptopIsland.toneColor(inUseInfo.tone));
            initialWord = PcsLogic.sheetStatusLine(PcsLogic.stateWord(inUseInfo.state), true, libraryKnown, gameCount);
        } else {
            dotBg.setColor(KynthosUi.MUTED);
            initialWord = "Checking...";
        }
        TextView statusText = KynthosUi.text(a, initialWord, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        statusRow.addView(statusText, KynthosUi.wrap());

        LinearLayout.LayoutParams srp = KynthosUi.matchWidth();
        srp.topMargin = KynthosUi.dp(a, 3);
        texts.addView(statusRow, srp);
        row.addView(texts, KynthosUi.grow());

        if (inUse) {
            TextView tag = KynthosUi.chip(a, "In use", KynthosUi.Kind.NORMAL);
            LinearLayout.LayoutParams tp = KynthosUi.wrap();
            tp.setMarginStart(KynthosUi.dp(a, 8));
            row.addView(tag, tp);
        } else {
            PcProbe.check(a, pc.id, (word, tone) -> {
                if (!d.isShowing()) return;
                dotBg.setColor(LaptopIsland.toneColor(tone));
                statusText.setText(word);
            }, games -> {
                if (d.isShowing()) {
                    statusText.setText(PcsLogic.sheetStatusLine("Ready", false, true, games));
                }
            });
        }

        KynthosViews.focusable(row);
        KynthosMotion.press(row);
        row.setOnClickListener(v -> {
            d.dismiss();
            boolean leavingAll = allOn;
            if (leavingAll) KynthosPcs.setAllPcs(a, false);
            if ((!inUse || leavingAll) && KynthosPcs.use(a, pc.id) && onSwitched != null) {
                onSwitched.accept(pc);
            }
        });
        return row;
    }
}
