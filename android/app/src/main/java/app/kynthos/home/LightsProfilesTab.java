package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * "Profiles" tab of Lights Plus: lists saved looks with colour preview, Apply,
 * Edit (opening {@link LightsProfileSheet}), Set default, and New profile.
 */
final class LightsProfilesTab {
    interface Host {
        void onApply(String profileId);
        void onSetDefault(String profileId);
        void onCreate(String name, LightsModels.Look look, LightsModels.LightsState restoreFrom);
        void onUpdate(String id, String name, LightsModels.Look look, LightsModels.LightsState restoreFrom);
        void onDuplicate(String id, LightsModels.LightsState restoreFrom);
        void onDelete(String id, LightsModels.LightsState restoreFrom);
        void onPreviewLook(LightsModels.Look look, boolean throttle, boolean done);
        void onDiscardPreview(LightsModels.LightsState previousState);
    }

    private LightsProfilesTab() {}

    static void render(Activity a, LinearLayout into, LightsModels.LightsState state, Host host) {
        TextView createBtn = KynthosBlocks.button(a, "New profile", true);
        createBtn.setMinHeight(KynthosUi.dp(a, 48));
        createBtn.setOnClickListener(v -> LightsProfileSheet.open(a, state, null, sheetListener(host)));
        into.addView(createBtn, SubPage.top(a, 1f));

        List<LightsModels.Profile> profiles = state.profiles;
        if (profiles == null || profiles.isEmpty()) {
            into.addView(SetBlocks.para(a, "No saved profiles yet. Create one to switch looks in one tap."),
                    SubPage.top(a, 3f));
            return;
        }

        into.addView(SetBlocks.groupLabel(a, "Saved profiles"), KynthosUi.matchWidth());
        for (LightsModels.Profile profile : profiles) {
            if (profile == null) continue;
            into.addView(profileCard(a, state, profile, host), SubPage.top(a, 2f));
        }
    }

    private static View profileCard(
            Activity a,
            LightsModels.LightsState state,
            LightsModels.Profile profile,
            Host host) {
        boolean isDefault = profile.id != null && profile.id.equals(state.default_profile_id);

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, isDefault ? KynthosUi.ACCENT : KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.2f);
        card.setPadding(p, p, p, p);

        LinearLayout top = KynthosUi.row(a);
        List<String> colors = LightsPlusLogic.previewColors(profile.look);
        int swatchColor = colors.isEmpty() ? KynthosUi.SURFACE_2 : KynthosHardware.colorOf(colors.get(0));
        View dot = LightsColorSheet.dotSwatch(a, swatchColor, false, 36);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 36), KynthosUi.dp(a, 36));
        dp.setMarginEnd(KynthosBlocks.cqw(a, 3f));
        top.addView(dot, dp);

        LinearLayout textCol = new LinearLayout(a);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.addView(KynthosBlocks.text(a, LightsPlusLogic.truncateName(profile.name), 3.9f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        textCol.addView(KynthosBlocks.text(a, LightsPlusLogic.lookSummary(profile.look, state.effects),
                3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        top.addView(textCol, KynthosUi.grow());

        if (isDefault) {
            TextView badge = KynthosUi.chip(a, "Default", KynthosUi.Kind.NORMAL);
            top.addView(badge, KynthosUi.wrap());
        }
        card.addView(top, KynthosUi.matchWidth());

        LinearLayout actions = KynthosUi.row(a);
        TextView applyBtn = KynthosBlocks.button(a, "Apply", true);
        applyBtn.setMinHeight(KynthosUi.dp(a, 48));
        applyBtn.setOnClickListener(v -> host.onApply(profile.id));

        TextView editBtn = KynthosBlocks.button(a, "Edit", false);
        editBtn.setMinHeight(KynthosUi.dp(a, 48));
        editBtn.setOnClickListener(v -> LightsProfileSheet.open(a, state, profile, sheetListener(host)));

        actions.addView(applyBtn, KynthosUi.grow());
        LinearLayout.LayoutParams ep = KynthosUi.grow();
        ep.setMarginStart(KynthosBlocks.cqw(a, 2f));
        actions.addView(editBtn, ep);

        if (!isDefault) {
            TextView defBtn = KynthosBlocks.text(a, "Set default", 3.1f, KynthosUi.SHINE, KynthosUi.Weight.SEMIBOLD);
            defBtn.setGravity(Gravity.CENTER);
            defBtn.setMinHeight(KynthosUi.dp(a, 48));
            defBtn.setPadding(KynthosBlocks.cqw(a, 2.5f), 0, KynthosBlocks.cqw(a, 2.5f), 0);
            defBtn.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 3f, a));
            KynthosViews.focusable(defBtn);
            defBtn.setOnClickListener(v -> host.onSetDefault(profile.id));
            LinearLayout.LayoutParams dfp = KynthosUi.wrap();
            dfp.setMarginStart(KynthosBlocks.cqw(a, 2f));
            actions.addView(defBtn, dfp);
        }

        card.addView(actions, SubPage.top(a, 2.4f));
        return card;
    }

    private static LightsProfileSheet.Listener sheetListener(Host host) {
        return new LightsProfileSheet.Listener() {
            @Override
            public void onSave(LightsModels.Profile existing, String name, LightsModels.Look look,
                    LightsModels.LightsState restoreFrom) {
                if (existing == null) host.onCreate(name, look, restoreFrom);
                else host.onUpdate(existing.id, name, look, restoreFrom);
            }

            @Override
            public void onDuplicate(LightsModels.Profile existing, LightsModels.LightsState restoreFrom) {
                if (existing != null) host.onDuplicate(existing.id, restoreFrom);
            }

            @Override
            public void onDelete(LightsModels.Profile existing, LightsModels.LightsState restoreFrom) {
                if (existing != null) host.onDelete(existing.id, restoreFrom);
            }

            @Override
            public void onPreviewLook(LightsModels.Look look, boolean throttle, boolean done) {
                host.onPreviewLook(look, throttle, done);
            }

            @Override
            public void onDiscardPreview(LightsModels.LightsState previousState) {
                host.onDiscardPreview(previousState);
            }
        };
    }
}
