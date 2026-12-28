package app.kynthos.home;

import android.app.Activity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The "Remote feel" sheet (round 62): vibration strength, swipe ticks and click sound, for this phone only. Each row
 * has its caption under the label and its control at the right, as the prototype's .opt rows do.
 */
final class RemoteFeelSheet {
    private static final String[] LEVELS = {RemoteFeel.LEVEL_OFF, RemoteFeel.LEVEL_LIGHT, RemoteFeel.LEVEL_STRONG};
    private static final String[] LEVEL_LABELS = {"Off", "Light", "Strong"};

    private RemoteFeelSheet() {}

    /** The word after "Feel:" on the TV header's chip. */
    static String levelLabel(String level) {
        int i = java.util.Arrays.asList(LEVELS).indexOf(level);
        return LEVEL_LABELS[Math.max(0, i)];
    }

    /** Opens the sheet; {@code onLevel} hears the new strength label so the header chip can follow. */
    static void open(Activity a, RemoteFeel feel, View anchor, java.util.function.Consumer<String> onLevel) {
        LinearLayout body = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosUi.sheet(a, body);
        SetBlocks.sheetTitle(a, body, "Remote feel");
        TextView intro = SubPage.para(a, "Applies to this phone only. Vibration follows the phone's own setting: "
                + "on silent or with touch vibration off, it stays still.");
        body.addView(intro, KynthosUi.matchWidth());

        LinearLayout rows = KynthosBlocks.rows(a);
        int current = java.util.Arrays.asList(LEVELS).indexOf(feel.level());
        LinearLayout seg = KynthosUi.seg(a, LEVEL_LABELS, Math.max(0, current), index -> {
            feel.setLevel(LEVELS[index]);
            feel.play(anchor, RemoteFeel.Kind.CLICK); // let the person feel the new strength
            if (onLevel != null) onLevel.accept(LEVEL_LABELS[index]);
        });
        KynthosBlocks.row(a, rows, "Vibration", "How strong each press feels", seg);
        KynthosBlocks.row(a, rows, "Tick while swiping", "One tick per step, like a scroll wheel",
                KynthosUi.toggle(a, feel.swipeTicks(), feel::setSwipeTicks));
        KynthosBlocks.row(a, rows, "Bump at the end of a row", "Only when Kynthos is on the TV screen",
                KynthosUi.toggle(a, feel.endBump(), feel::setEndBump));
        KynthosBlocks.row(a, rows, "Click sound", "Soft click, muted when the phone is on silent",
                KynthosUi.toggle(a, feel.clickSound(), feel::setClickSound));
        body.addView(rows, KynthosUi.matchWidth());

        TextView done = KynthosBlocks.button(a, "Done", true);
        done.setOnClickListener(v -> d.dismiss());
        LinearLayout.LayoutParams dp = KynthosUi.matchWidth();
        dp.topMargin = KynthosBlocks.cqw(a, 4f);
        body.addView(done, dp);
        d.show();
    }
}
