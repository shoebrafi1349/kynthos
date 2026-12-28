package app.kynthos.home;

import android.app.Activity;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.List;
import java.util.function.Consumer;

/**
 * Renders the PC's discovered light parts with per-part on/off switch, Find it (3 s white blink),
 * Rename sheet, and Hide / Show hidden parts.
 */
final class LightsPartsBlock {
    interface Actions {
        void onTogglePart(String partId, boolean on);
        void onFindPart(LightsModels.LightsPartInfo part);
        void onRenamePart(LightsModels.LightsPartInfo part, String newName);
        void onSetPartHidden(LightsModels.LightsPartInfo part, boolean hidden);
    }

    private LightsPartsBlock() {}

    static void addTo(
            Activity a,
            LinearLayout into,
            LightsModels.LightsState state,
            LightsModels.Look activeLook,
            Actions actions) {
        List<LightsModels.LightsPartInfo> visible = LightsPlusLogic.visibleParts(state.parts);
        List<LightsModels.LightsPartInfo> hidden = LightsPlusLogic.hiddenParts(state.parts);

        LinearLayout head = KynthosUi.row(a);
        head.setGravity(Gravity.BOTTOM);
        head.addView(SetBlocks.groupLabel(a, "Parts"), KynthosUi.grow());
        if (!visible.isEmpty()) {
            int lit = 0;
            for (LightsModels.LightsPartInfo p : visible) {
                LightsModels.PartLook pl = LightsPlusLogic.partLookFor(activeLook, p.id);
                if (state.on && pl.on) lit++;
            }
            TextView right = KynthosBlocks.text(a, lit + " of " + visible.size() + " lit", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            right.setPadding(0, 0, 0, KynthosBlocks.cqw(a, 1f));
            head.addView(right);
        }
        into.addView(head, KynthosUi.matchWidth());

        if (visible.isEmpty()) {
            into.addView(SetBlocks.para(a, "All light parts are hidden. Show them below when you want them back."),
                    KynthosUi.matchWidth());
        } else {
            for (LightsModels.LightsPartInfo part : visible) {
                into.addView(partCard(a, state.on, part, activeLook, actions), SubPage.top(a, 2f));
            }
        }

        if (!hidden.isEmpty()) {
            LinearLayout extra = SetBlocks.more(a, into, "Hidden parts (" + hidden.size() + ")");
            LinearLayout rows = KynthosBlocks.rows(a);
            for (LightsModels.LightsPartInfo part : hidden) {
                String name = LightsPlusLogic.partDisplayName(part);
                TextView show = actionChip(a, "Show", "Show " + name, v -> actions.onSetPartHidden(part, false));
                KynthosBlocks.row(a, rows, name, LightsPlusLogic.partKindLabel(part.kind), show);
            }
            extra.addView(rows, KynthosUi.matchWidth());
        }
    }

    private static View partCard(
            Activity a,
            boolean masterOn,
            LightsModels.LightsPartInfo part,
            LightsModels.Look activeLook,
            Actions actions) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.2f);
        card.setPadding(p, p, p, p);

        String name = LightsPlusLogic.partDisplayName(part);
        LightsModels.PartLook pl = LightsPlusLogic.partLookFor(activeLook, part.id);

        LinearLayout top = KynthosUi.row(a);
        LinearLayout titleCol = new LinearLayout(a);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(KynthosBlocks.text(a, name, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        titleCol.addView(KynthosBlocks.text(a, LightsPlusLogic.partKindLabel(part.kind), 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        top.addView(titleCol, KynthosUi.grow());

        if (activeLook != null) {
            View toggle = KynthosBlocks.toggle(a, pl.on, on -> actions.onTogglePart(part.id, on));
            toggle.setAlpha(masterOn ? 1f : 0.45f);
            toggle.setContentDescription("Toggle " + name);
            top.addView(toggle);
        }
        card.addView(top, KynthosUi.matchWidth());

        LinearLayout btns = KynthosUi.row(a);
        View find = actionChip(a, "Find it", "Blink " + name + " white for 3 seconds", v -> actions.onFindPart(part));
        View rename = actionChip(a, "Rename", "Rename " + name, v -> openRenameSheet(a, part, newName -> actions.onRenamePart(part, newName)));
        View hide = actionChip(a, "Hide", "Hide " + name, v -> actions.onSetPartHidden(part, true));

        btns.addView(find, KynthosUi.grow());
        LinearLayout.LayoutParams rp = KynthosUi.grow();
        rp.setMarginStart(KynthosBlocks.cqw(a, 2f));
        btns.addView(rename, rp);
        LinearLayout.LayoutParams hp = KynthosUi.grow();
        hp.setMarginStart(KynthosBlocks.cqw(a, 2f));
        btns.addView(hide, hp);
        card.addView(btns, SubPage.top(a, 2.4f));

        return card;
    }

    private static TextView actionChip(Activity a, String label, String description, View.OnClickListener onClick) {
        TextView t = KynthosBlocks.text(a, label, 3.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(KynthosUi.dp(a, 48));
        t.setPadding(KynthosBlocks.cqw(a, 3f), 0, KynthosBlocks.cqw(a, 3f), 0);
        t.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 3f, a));
        t.setContentDescription(description);
        KynthosViews.focusable(t);
        t.setOnClickListener(onClick);
        return t;
    }

    static void openRenameSheet(Activity a, LightsModels.LightsPartInfo part, Consumer<String> onSave) {
        LinearLayout sheetBody = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, sheetBody);
        SetBlocks.sheetTitle(a, sheetBody, "Rename light part");
        if (!LightsPlusLogic.isBlank(part.default_name)) {
            sheetBody.addView(KynthosBlocks.text(a, "Detected as " + part.default_name, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        }
        EditText input = SetBlocks.typebox(a, "Name (e.g. CPU cooler)");
        input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(LightsPlusLogic.MAX_NAME)});
        input.setText(LightsPlusLogic.partDisplayName(part));
        sheetBody.addView(input, SubPage.top(a, 3f));

        TextView save = KynthosBlocks.button(a, "Save name", true);
        save.setMinHeight(KynthosUi.dp(a, 48));
        save.setOnClickListener(v -> {
            String trimmed = LightsPlusLogic.truncateName(input.getText().toString());
            if (trimmed.isEmpty()) {
                KynthosBlocks.toast(a, "Enter a name for this part", NoticeLogic.Kind.ERROR, null, null);
                return;
            }
            d.dismiss();
            onSave.accept(trimmed);
        });
        sheetBody.addView(save, SubPage.top(a, 3.5f));
        KynthosMotion.pressAll(sheetBody);
        d.show();
    }
}
