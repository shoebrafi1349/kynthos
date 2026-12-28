package app.kynthos.home;

import android.app.Activity;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.List;

/**
 * Bottom-sheet editor for a lights profile: name (max 28), all 10 effects via {@link EffectTile},
 * brightness, speed when supported, wave styles when supported, per-part on/off and colour slots,
 * plus Save, Duplicate and Delete with confirmation.
 */
final class LightsProfileSheet {
    interface Listener {
        void onSave(LightsModels.Profile existing, String name, LightsModels.Look look,
                LightsModels.LightsState restoreFrom);
        void onDuplicate(LightsModels.Profile existing, LightsModels.LightsState restoreFrom);
        void onDelete(LightsModels.Profile existing, LightsModels.LightsState restoreFrom);
        void onPreviewLook(LightsModels.Look look, boolean throttle, boolean done);
        void onDiscardPreview(LightsModels.LightsState previousState);
    }

    private LightsProfileSheet() {}

    static void open(
            Activity a,
            LightsModels.LightsState state,
            LightsModels.Profile existing,
            Listener listener) {
        LinearLayout sheetBody = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, sheetBody);
        final boolean[] previewed = {false};
        final boolean[] confirmed = {false};
        d.setOnDismissListener(x -> {
            if (!confirmed[0] && previewed[0]) {
                listener.onDiscardPreview(state);
            }
        });

        boolean editing = existing != null;
        SetBlocks.sheetTitle(a, sheetBody, editing ? "Edit profile" : "New profile");

        EditText nameInput = SetBlocks.typebox(a, "Profile name");
        nameInput.setFilters(new InputFilter[] {new InputFilter.LengthFilter(LightsPlusLogic.MAX_NAME)});
        if (editing && existing.name != null) {
            nameInput.setText(existing.name);
        }
        sheetBody.addView(nameInput, SubPage.top(a, 2f));

        List<LightsModels.EffectInfo> effects = LightsPlusLogic.effectsOrDefault(state.effects);
        LightsModels.Look initialLook = editing && existing.look != null
                ? existing.look
                : (state.now != null ? state.now : LightsPlusLogic.defaultLook(state.parts));
        final LightsModels.Look[] draft = {
                LightsPlusLogic.normalizeLookForEffect(
                        initialLook,
                        LightsPlusLogic.findEffect(effects, initialLook.effect),
                        state.parts)
        };

        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        sheetBody.addView(content, SubPage.top(a, 2f));

        final Runnable[] redraw = new Runnable[1];
        redraw[0] = () -> {
            content.removeAllViews();
            LightsModels.EffectInfo curFx = LightsPlusLogic.findEffect(effects, draft[0].effect);
            int baseColor = KynthosHardware.colorOf(LightsPlusLogic.firstColorOf(draft[0], "#3B82F6"));

            content.addView(SetBlocks.groupLabel(a, "Effect"), KynthosUi.matchWidth());
            for (int i = 0; i < effects.size(); i += 3) {
                LinearLayout line = KynthosUi.row(a);
                for (int j = i; j < i + 3; j++) {
                    LinearLayout.LayoutParams lp = KynthosUi.grow();
                    lp.setMarginEnd(j % 3 == 2 ? 0 : KynthosBlocks.cqw(a, 2f));
                    lp.height = KynthosUi.dp(a, 80);
                    if (j >= effects.size()) {
                        line.addView(new View(a), lp);
                        continue;
                    }
                    LightsModels.EffectInfo fx = effects.get(j);
                    EffectTile tile = new EffectTile(a);
                    tile.bind(fx.id, fx.name, LightsPlusLogic.slotLabel(fx),
                            fx == curFx, fx.slots_max > 0, baseColor);
                    tile.setOnClickListener(v -> {
                        draft[0] = LightsPlusLogic.normalizeLookForEffect(draft[0], fx, state.parts);
                        redraw[0].run();
                    });
                    line.addView(tile, lp);
                }
                LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
                rp.topMargin = KynthosBlocks.cqw(a, 2f);
                content.addView(line, rp);
            }

            content.addView(SetBlocks.groupLabel(a, "Brightness"), KynthosUi.matchWidth());
            content.addView(sliderRow(a, draft[0].brightness, "%", val -> draft[0].brightness = val), KynthosUi.matchWidth());

            if (curFx.has_speed) {
                content.addView(SetBlocks.groupLabel(a, "Speed"), KynthosUi.matchWidth());
                content.addView(sliderRow(a, draft[0].speed, "%", val -> draft[0].speed = val), KynthosUi.matchWidth());
            }

            if (LightsPlusLogic.hasStyles(curFx)) {
                content.addView(SetBlocks.groupLabel(a, "Wave style"), KynthosUi.matchWidth());
                LinearLayout styleRow = KynthosUi.row(a);
                for (int i = 0; i < curFx.styles.size(); i++) {
                    String st = curFx.styles.get(i);
                    boolean sel = st.equals(draft[0].wave_style);
                    View chip = LightsTimePicker.chip(a, st, sel, v -> {
                        draft[0].wave_style = st;
                        redraw[0].run();
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                    if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(a, 2f));
                    styleRow.addView(chip, lp);
                }
                content.addView(styleRow, KynthosUi.matchWidth());
            }

            addPartSlots(a, content, state, curFx, draft[0], redraw[0], previewed, listener);

            TextView saveBtn = KynthosBlocks.button(a, editing ? "Save profile" : "Create profile", true);
            saveBtn.setMinHeight(KynthosUi.dp(a, 48));
            saveBtn.setOnClickListener(v -> {
                String cleanName = LightsPlusLogic.truncateName(nameInput.getText().toString());
                if (cleanName.isEmpty()) {
                    KynthosBlocks.toast(a, "Enter a profile name", NoticeLogic.Kind.ERROR, null, null);
                    return;
                }
                confirmed[0] = true;
                d.dismiss();
                listener.onSave(existing, cleanName, draft[0], previewed[0] ? state : null);
            });
            content.addView(saveBtn, SubPage.top(a, 4f));

            if (editing) {
                TextView dupBtn = KynthosBlocks.button(a, "Duplicate", false);
                dupBtn.setMinHeight(KynthosUi.dp(a, 48));
                dupBtn.setOnClickListener(v -> {
                    confirmed[0] = true;
                    d.dismiss();
                    listener.onDuplicate(existing, previewed[0] ? state : null);
                });
                if (!LightsPlusLogic.isBuiltInOff(existing)) {
                    TextView delBtn = KynthosUi.button(a, "Delete", KynthosUi.Kind.DANGER);
                    delBtn.setMinHeight(KynthosUi.dp(a, 48));
                    delBtn.setOnClickListener(v -> KynthosBlocks.confirm(a,
                            "Delete " + LightsPlusLogic.truncateName(existing.name) + "?",
                            "Schedules using this profile will switch to your default profile.",
                            "Keep it", "Delete", () -> {
                                confirmed[0] = true;
                                d.dismiss();
                                listener.onDelete(existing, previewed[0] ? state : null);
                            }).show());
                    content.addView(SubPage.split(a, dupBtn, delBtn), SubPage.top(a, 2.5f));
                } else {
                    content.addView(dupBtn, SubPage.top(a, 2.5f));
                }
            }
            KynthosMotion.pressAll(content);
        };

        redraw[0].run();
        d.show();
    }

    private static void addPartSlots(
            Activity a,
            LinearLayout into,
            LightsModels.LightsState state,
            LightsModels.EffectInfo fx,
            LightsModels.Look look,
            Runnable redraw,
            boolean[] previewed,
            Listener listener) {
        List<LightsModels.LightsPartInfo> visible = LightsPlusLogic.visibleParts(state.parts);
        into.addView(SetBlocks.groupLabel(a, "Parts and colours"), KynthosUi.matchWidth());

        if (visible.isEmpty()) {
            LightsModels.PartLook pl = LightsPlusLogic.partLookFor(look, "default");
            if (look.parts == null) look.parts = new java.util.LinkedHashMap<>();
            if (!look.parts.containsKey("default")) look.parts.put("default", pl);
            into.addView(partSlotCard(a, "All lights", state, look, pl, fx, false, null, redraw, previewed, listener),
                    SubPage.top(a, 1.5f));
            return;
        }

        for (LightsModels.LightsPartInfo p : visible) {
            LightsModels.PartLook pl = ensurePartLook(look, p.id, fx);
            String label = LightsPlusLogic.partDisplayName(p);
            boolean offerCopy = visible.size() > 1 && fx.slots_max > 0;
            into.addView(partSlotCard(a, label, state, look, pl, fx, offerCopy, () -> {
                for (LightsModels.LightsPartInfo other : visible) {
                    LightsModels.PartLook target = ensurePartLook(look, other.id, fx);
                    target.on = pl.on;
                    target.colors = new ArrayList<>(pl.colors);
                }
                KynthosBlocks.toast(a, "Copied to all parts");
                redraw.run();
            }, redraw, previewed, listener), SubPage.top(a, 2f));
        }
    }

    private static LightsModels.PartLook ensurePartLook(
            LightsModels.Look look, String partId, LightsModels.EffectInfo fx) {
        if (look.parts == null) look.parts = new java.util.LinkedHashMap<>();
        LightsModels.PartLook existing = look.parts.get(partId);
        if (existing != null) {
            existing.colors = LightsPlusLogic.normalizeColors(existing.colors, fx.slots_min, fx.slots_max);
            return existing;
        }
        LightsModels.PartLook base = LightsPlusLogic.partLookFor(look, partId);
        LightsModels.PartLook copy = new LightsModels.PartLook();
        copy.on = base.on;
        copy.colors = LightsPlusLogic.normalizeColors(base.colors, fx.slots_min, fx.slots_max);
        look.parts.put(partId, copy);
        return copy;
    }

    private static View partSlotCard(
            Activity a,
            String title,
            LightsModels.LightsState state,
            LightsModels.Look draftLook,
            LightsModels.PartLook pl,
            LightsModels.EffectInfo fx,
            boolean offerCopy,
            Runnable onCopyAll,
            Runnable redraw,
            boolean[] previewed,
            Listener listener) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.2f, a));
        int p = KynthosBlocks.cqw(a, 3f);
        card.setPadding(p, p, p, p);

        LinearLayout header = KynthosUi.row(a);
        header.addView(KynthosBlocks.text(a, title, 3.6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.grow());
        View toggle = KynthosBlocks.toggle(a, pl.on, on -> {
            pl.on = on;
            redraw.run();
        });
        toggle.setContentDescription("Toggle " + title);
        header.addView(toggle);
        card.addView(header, KynthosUi.matchWidth());

        if (pl.on && fx.slots_max > 0) {
            LinearLayout slots = KynthosUi.row(a);
            slots.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < pl.colors.size(); i++) {
                int idx = i;
                String hex = pl.colors.get(i);
                View dot = LightsColorSheet.dotSwatch(a, KynthosHardware.colorOf(hex), false, 48);
                dot.setContentDescription(title + " colour " + (i + 1) + " " + hex);
                KynthosViews.focusable(dot);
                dot.setOnClickListener(v -> {
                    final boolean hadPreviewBeforeColor = previewed[0];
                    final boolean[] colorPreviewed = {false};
                    final LightsModels.Look lookBeforeColor = LightsPlusLogic.copyLook(draftLook);
                    LightsColorSheet.open(a, title + " colour " + (idx + 1), hex,
                            picked -> {
                                pl.colors.set(idx, picked);
                                redraw.run();
                                if (colorPreviewed[0] || previewed[0]) {
                                    listener.onPreviewLook(LightsPlusLogic.copyLook(draftLook), false, true);
                                }
                            },
                            previewHex -> {
                                previewed[0] = true;
                                colorPreviewed[0] = true;
                                listener.onPreviewLook(
                                        lookWithPartColor(draftLook, pl, idx, previewHex), true, false);
                            },
                            () -> {
                                if (!colorPreviewed[0]) return;
                                if (hadPreviewBeforeColor) {
                                    listener.onPreviewLook(lookBeforeColor, false, true);
                                } else {
                                    previewed[0] = false;
                                    listener.onDiscardPreview(state);
                                }
                            });
                });
                LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48));
                if (i > 0) dp.setMarginStart(KynthosBlocks.cqw(a, 2f));
                slots.addView(dot, dp);
            }
            if (pl.colors.size() < fx.slots_max) {
                View add = slotAdjustChip(a, "+", "Add colour slot", v -> {
                    List<String> expanded = new ArrayList<>(pl.colors);
                    expanded.add("#FFFFFF");
                    pl.colors = LightsPlusLogic.normalizeColors(expanded, expanded.size(), fx.slots_max);
                    redraw.run();
                });
                LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48));
                ap.setMarginStart(KynthosBlocks.cqw(a, 2f));
                slots.addView(add, ap);
            }
            if (pl.colors.size() > fx.slots_min) {
                View rem = slotAdjustChip(a, "-", "Remove last colour slot", v -> {
                    if (!pl.colors.isEmpty()) pl.colors.remove(pl.colors.size() - 1);
                    redraw.run();
                });
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48));
                rp.setMarginStart(KynthosBlocks.cqw(a, 1.5f));
                slots.addView(rem, rp);
            }
            android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(a);
            hsv.setHorizontalScrollBarEnabled(false);
            hsv.addView(slots);
            card.addView(hsv, SubPage.top(a, 2.2f));

            if (offerCopy && onCopyAll != null) {
                TextView copy = KynthosBlocks.text(a, "Apply these colours to all parts", 3.1f, KynthosUi.SHINE, KynthosUi.Weight.MEDIUM);
                copy.setMinimumHeight(KynthosUi.dp(a, 48));
                copy.setGravity(Gravity.CENTER_VERTICAL);
                KynthosViews.focusable(copy);
                copy.setOnClickListener(v -> onCopyAll.run());
                card.addView(copy, SubPage.top(a, 1f));
            }
        }
        return card;
    }

    private static LightsModels.Look lookWithPartColor(
            LightsModels.Look base, LightsModels.PartLook targetPart, int idx, String hex) {
        LightsModels.Look copy = LightsPlusLogic.copyLook(base);
        if (base == null || base.parts == null || copy.parts == null) return copy;
        for (java.util.Map.Entry<String, LightsModels.PartLook> e : base.parts.entrySet()) {
            if (e.getValue() == targetPart) {
                LightsModels.PartLook copiedPart = copy.parts.get(e.getKey());
                if (copiedPart != null && copiedPart.colors != null && idx >= 0 && idx < copiedPart.colors.size()) {
                    copiedPart.colors.set(idx, hex);
                }
            }
        }
        return copy;
    }

    private static TextView slotAdjustChip(Activity a, String glyph, String description, View.OnClickListener onClick) {
        TextView t = KynthosBlocks.text(a, glyph, 4.6f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 20f, a));
        t.setContentDescription(description);
        KynthosViews.focusable(t);
        t.setOnClickListener(onClick);
        return t;
    }

    private static View sliderRow(Activity a, int initial, String suffix, java.util.function.IntConsumer onChange) {
        LinearLayout row = KynthosUi.row(a);
        TextView readout = KynthosBlocks.text(a, initial + suffix, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        PcBlocks.Slider s = new PcBlocks.Slider(a, initial, false);
        s.setOnChange((v, done) -> {
            readout.setText(v + suffix);
            onChange.accept(v);
        });
        row.addView(s, KynthosUi.grow());
        readout.setPadding(KynthosBlocks.cqw(a, 3f), 0, 0, 0);
        row.addView(readout);
        return row;
    }
}
