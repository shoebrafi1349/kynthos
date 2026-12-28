package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.List;

/**
 * The "Add a PC" bottom sheet: discovers Kynthos PCs on the same Wi-Fi via {@link Discovery} and
 * opens the pairing step in add mode so existing PCs stay paired and the in-use PC stays unchanged.
 */
final class AddPcSheet {
    private AddPcSheet() {}

    static BottomSheetDialog open(Activity a) {
        LinearLayout body = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, body);

        TextView title = KynthosUi.text(a, "Add a PC", 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1);
        body.addView(title, KynthosUi.matchWidth());

        TextView sub = KynthosUi.text(a, "Open Kynthos on the other PC, then tap it here. Your other PCs stay paired.",
                13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 3);
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.topMargin = KynthosUi.dp(a, 4);
        sp.bottomMargin = KynthosUi.dp(a, 14);
        body.addView(sub, sp);

        LinearLayout listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(listBox, KynthosUi.matchWidth());

        LinearLayout waitRow = KynthosUi.row(a);
        ProgressBar spinner = new ProgressBar(a);
        spinner.setIndeterminate(true);
        int spinnerSize = KynthosUi.dp(a, 18);
        waitRow.addView(spinner, new LinearLayout.LayoutParams(spinnerSize, spinnerSize));
        TextView waitLabel = KynthosUi.text(a, "Looking for your PC...", 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        LinearLayout.LayoutParams wlp = KynthosUi.wrap();
        wlp.setMarginStart(KynthosUi.dp(a, 10));
        waitRow.addView(waitLabel, wlp);
        LinearLayout.LayoutParams wrp = KynthosUi.matchWidth();
        wrp.topMargin = KynthosUi.dp(a, 4);
        wrp.bottomMargin = KynthosUi.dp(a, 12);
        body.addView(waitRow, wrp);

        TextView cantSee = KynthosUi.text(a, "I can't see my PC", 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        cantSee.setGravity(Gravity.CENTER);
        cantSee.setPadding(0, KynthosUi.dp(a, 13), 0, KynthosUi.dp(a, 13));
        cantSee.setBackground(PhoneTheme.isV79(a)
                ? KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, 22, a)
                : KynthosUi.rounded(KynthosBlocks.GLASS, KynthosBlocks.LINE, 22, a));
        KynthosViews.focusable(cantSee);
        KynthosMotion.press(cantSee);
        cantSee.setOnClickListener(v -> {
            d.dismiss();
            a.startActivity(AddPcHelper.startAddIntent(a, new Intent(a, CantFindActivity.class)));
        });
        body.addView(cantSee, KynthosUi.matchWidth());

        List<KynthosPcInfo> seen = new ArrayList<>();
        Discovery discovery = new Discovery(a, list -> {
            if (!d.isShowing() || a.isFinishing() || a.isDestroyed()) return;
            seen.clear();
            seen.addAll(list);
            renderFound(a, d, listBox, seen, waitLabel);
        });
        d.setOnDismissListener(x -> discovery.stop());
        discovery.start();
        d.show();
        return d;
    }

    private static void renderFound(Activity a, BottomSheetDialog d, LinearLayout listBox,
                                    List<KynthosPcInfo> pcs, TextView waitLabel) {
        listBox.removeAllViews();
        waitLabel.setText(pcs.isEmpty() ? "Looking for your PC..." : "Looking for more...");
        for (int i = 0; i < pcs.size(); i++) {
            KynthosPcInfo pc = pcs.get(i);
            LinearLayout row = KynthosUi.row(a);
            int px = KynthosUi.dp(a, 14);
            int py = KynthosUi.dp(a, 12);
            row.setPadding(px, py, px, py);
            row.setBackground(PhoneTheme.isV79(a)
                    ? KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, 22, a)
                    : KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, 22, a));

            View icon = new KynthosBlocks.IconView(a, KynthosBlocks.Icon.MONITOR, KynthosUi.dp(a, 22), KynthosUi.ACCENT);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(KynthosUi.dp(a, 22), KynthosUi.dp(a, 22));
            ip.setMarginEnd(KynthosUi.dp(a, 12));
            row.addView(icon, ip);

            LinearLayout texts = new LinearLayout(a);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(KynthosUi.text(a, pc.name, 15, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1));
            TextView sub = KynthosUi.text(a, subtitle(a, pcs, pc), 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
            LinearLayout.LayoutParams slp = KynthosUi.wrap();
            slp.topMargin = KynthosUi.dp(a, 2);
            texts.addView(sub, slp);
            row.addView(texts, KynthosUi.grow());

            row.addView(KynthosUi.text(a, "›", 16, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1));
            KynthosViews.focusable(row);
            KynthosMotion.press(row);
            row.setOnClickListener(v -> {
                d.dismiss();
                a.startActivity(AddPcHelper.startAddIntent(a, new Intent(a, CodeEntryActivity.class)
                        .putExtra(CodeEntryActivity.EXTRA_HOST, pc.ip)
                        .putExtra(CodeEntryActivity.EXTRA_PORT, pc.port)
                        .putExtra(CodeEntryActivity.EXTRA_ID, pc.hostId)
                        .putExtra(CodeEntryActivity.EXTRA_NAME, pc.name)
                        .putExtra(CodeEntryActivity.EXTRA_FP, pc.fp)));
            });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = KynthosUi.dp(a, 10);
            listBox.addView(row, rp);
        }
    }

    private static String subtitle(Activity a, List<KynthosPcInfo> pcs, KynthosPcInfo pc) {
        int same = 0;
        for (KynthosPcInfo other : pcs) {
            if (other.name.equals(pc.name)) same++;
        }
        String base = same > 1 ? "Windows PC · " + pc.ip : "Windows PC · on this Wi-Fi";
        if (!pc.hostId.isEmpty() && KynthosPcs.find(a, pc.hostId) != null) {
            return base + " · Already paired";
        }
        return base;
    }
}
