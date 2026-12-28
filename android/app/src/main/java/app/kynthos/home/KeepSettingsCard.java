package app.kynthos.home;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** "Keep your changes for TV?" on the phone's Home and game pages. Empty and hidden unless the PC is asking. */
final class KeepSettingsCard extends LinearLayout {
    private final Activity activity;
    private final KynthosApi api;
    private final String gameKey;

    /** {@code gameKey} null shows every game's question. */
    KeepSettingsCard(Activity activity, KynthosApi api, String gameKey) {
        super(activity);
        this.activity = activity;
        this.api = api;
        this.gameKey = gameKey;
        setOrientation(VERTICAL);
        setVisibility(View.GONE);
    }

    void refresh() {
        if (api == null || KynthosTv.isTv(activity)) return;
        // Quiet: a PC that is asleep or too old to know the question shows nothing.
        KynthosTasks.runQuiet(activity, () -> api.optional().settingsQuestions(), this::show, null);
    }

    private void show(java.util.List<KynthosApi.SettingsQuestion> all) {
        removeAllViews();
        for (KynthosApi.SettingsQuestion q : KeepSettingsLogic.shown(all, gameKey)) {
            LayoutParams lp = KynthosUi.matchWidth();
            lp.topMargin = KynthosBlocks.cqw(activity, 3);
            addView(card(q), lp);
        }
        setVisibility(getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }

    private View card(KynthosApi.SettingsQuestion q) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, activity));
        int pad = KynthosBlocks.cqw(activity, 4);
        card.setPadding(pad, pad, pad, pad);
        card.addView(KynthosBlocks.text(activity, KeepSettingsLogic.heading(q), 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        card.addView(KynthosBlocks.text(activity, KeepSettingsLogic.detail(q), 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        LinearLayout split = KynthosUi.row(activity);
        TextView keep = KynthosBlocks.button(activity, "Keep", true);
        TextView undo = KynthosBlocks.button(activity, "Undo", false);
        keep.setOnClickListener(v -> answer(q, true));
        undo.setOnClickListener(v -> answer(q, false));
        split.addView(keep, KynthosUi.grow());
        LinearLayout.LayoutParams up = KynthosUi.grow();
        up.setMarginStart(KynthosBlocks.cqw(activity, 2));
        split.addView(undo, up);
        LayoutParams sp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = KynthosBlocks.cqw(activity, 3);
        card.addView(split, sp);
        return card;
    }

    private void answer(KynthosApi.SettingsQuestion q, boolean keep) {
        // A refusal (the game is running, say) shows the PC's own words, and the card stays.
        KynthosTasks.run(activity, () -> {
            api.answerSettingsQuestion(q.game_id, keep);
            return null;
        }, done -> refresh());
    }
}
