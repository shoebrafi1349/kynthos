package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * "Signals" tab of Lights Plus: Screen match toggle and event alert flashes with
 * preview ("Test") and enable switches.
 */
final class LightsSignalsTab {
    interface Host {
        void onSetScreenMatch(boolean on);
        void onSetSignal(String signalId, boolean enabled);
        void onPreviewSignal(LightsModels.Signal signal);
    }

    private LightsSignalsTab() {}

    static void render(Activity a, LinearLayout into, LightsModels.LightsState state, Host host) {
        into.addView(SetBlocks.groupLabel(a, "Screen match"), KynthosUi.matchWidth());
        LinearLayout matchRows = KynthosBlocks.rows(a);
        View matchToggle = KynthosBlocks.toggle(a, state.screen_match, host::onSetScreenMatch);
        matchToggle.setContentDescription("Match the PC screen");
        LinearLayout matchRow = KynthosBlocks.row(a, matchRows,
                "Match the PC screen",
                "Lights softly follow the main colour on your PC screen",
                matchToggle);
        matchRow.setMinimumHeight(KynthosUi.dp(a, 48));
        matchRow.setOnClickListener(v -> matchToggle.performClick());
        into.addView(matchRows, KynthosUi.matchWidth());

        into.addView(SetBlocks.groupLabel(a, "Alert flashes"), KynthosUi.matchWidth());
        into.addView(SetBlocks.para(a,
                "Brief 2-second flashes when something happens on your PC, then back to normal."),
                KynthosUi.matchWidth());

        List<LightsModels.Signal> signals = state.signals;
        if (signals == null || signals.isEmpty()) {
            into.addView(SetBlocks.para(a, "No alert signals reported by this PC."), SubPage.top(a, 2f));
            return;
        }

        for (LightsModels.Signal sig : signals) {
            if (sig == null || sig.id == null) continue;
            into.addView(signalCard(a, sig, host), SubPage.top(a, 2f));
        }
    }

    private static View signalCard(Activity a, LightsModels.Signal sig, Host host) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.2f);
        card.setPadding(p, p, p, p);

        String title = LightsPlusLogic.isBlank(sig.name) ? sig.id : sig.name;
        LinearLayout top = KynthosUi.row(a);
        View dot = LightsColorSheet.dotSwatch(a, KynthosHardware.colorOf(sig.color), false, 28);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 28), KynthosUi.dp(a, 28));
        dp.setMarginEnd(KynthosBlocks.cqw(a, 2.5f));
        top.addView(dot, dp);

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, title, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(a, LightsPlusLogic.signalDescription(sig.id),
                3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        top.addView(words, KynthosUi.grow());

        View toggle = KynthosBlocks.toggle(a, sig.enabled, on -> host.onSetSignal(sig.id, on));
        toggle.setContentDescription("Toggle " + title);
        top.addView(toggle);
        card.addView(top, KynthosUi.matchWidth());

        TextView previewBtn = KynthosBlocks.text(a, "Test flash", 3.1f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        previewBtn.setGravity(Gravity.CENTER);
        previewBtn.setMinHeight(KynthosUi.dp(a, 48));
        previewBtn.setPadding(KynthosBlocks.cqw(a, 3f), 0, KynthosBlocks.cqw(a, 3f), 0);
        previewBtn.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 3f, a));
        previewBtn.setContentDescription("Test flash for " + title);
        KynthosViews.focusable(previewBtn);
        previewBtn.setOnClickListener(v -> host.onPreviewSignal(sig));
        card.addView(previewBtn, SubPage.top(a, 2f));

        return card;
    }
}
