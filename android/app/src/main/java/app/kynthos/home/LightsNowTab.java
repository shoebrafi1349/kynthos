package app.kynthos.home;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * "Now" tab of Lights Plus: master switch, active source label, manual-override resume,
 * quick profile chips, brightness, all 10 effects, speed, wave style, colour slots,
 * discovered parts (with Find it, Rename, Hide) and Give the lights back.
 */
final class LightsNowTab {
    interface Host {
        void setMasterOn(boolean on);
        void setLook(LightsModels.Look look, boolean throttle, boolean done);
        void discardLook(LightsModels.LightsState previousState, LightsModels.Look previousLook);
        void setDragging(boolean done);
        void resumeSchedule();
        void applyProfile(String profileId);
        void turnOffScreenMatch();
        void findPart(LightsModels.LightsPartInfo part);
        void renamePart(LightsModels.LightsPartInfo part, String name);
        void setPartHidden(LightsModels.LightsPartInfo part, boolean hidden);
        void giveBack();
        void dismissSignal();
    }

    private LightsNowTab() {}

    static void render(Activity a, LinearLayout into, LightsModels.LightsState state, Host host) {
        List<LightsModels.EffectInfo> effects = LightsPlusLogic.effectsOrDefault(state.effects);
        LightsModels.Look baseLook = state.now != null ? state.now
                : (state.manual != null ? state.manual : LightsPlusLogic.defaultLook(state.parts));
        LightsModels.EffectInfo curFx = LightsPlusLogic.findEffect(effects, baseLook.effect);
        LightsModels.Look normalizedLook = LightsPlusLogic.normalizeLookForEffect(baseLook, curFx, state.parts);

        if (LightsSignalLogic.hasActiveSignal(state)) {
            into.addView(activeSignalBanner(a, state.active_signal, host), SubPage.top(a, 1f));
        }

        into.addView(colourBand(a, state.on, normalizedLook, curFx), SubPage.top(a, 1f));

        LinearLayout masterRow = KynthosUi.row(a);
        masterRow.setMinimumHeight(KynthosUi.dp(a, 56));
        LinearLayout titleCol = new LinearLayout(a);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(KynthosBlocks.text(a, state.on ? "Lights on" : "Lights off", 5f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        String sourceText = !LightsPlusLogic.isBlank(state.source_label)
                ? state.source_label
                : (state.on ? LightsPlusLogic.lookSummary(normalizedLook, effects) : "");
        if (state.on && !LightsPlusLogic.isBlank(sourceText)) titleCol.addView(KynthosBlocks.text(a, sourceText, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        masterRow.addView(titleCol, KynthosUi.grow());
        View masterToggle = KynthosBlocks.toggle(a, state.on, host::setMasterOn);
        masterToggle.setContentDescription("Master lights switch");
        masterRow.addView(masterToggle);
        masterRow.setOnClickListener(v -> masterToggle.performClick());
        KynthosViews.focusable(masterRow);
        into.addView(masterRow, SubPage.top(a, 2f));

        boolean isManual = "manual".equals(state.source) || state.manual != null;
        if (state.on && isManual) {
            into.addView(actionBanner(a,
                    "Manual look active",
                    "Schedules will wait until the next change, or you can switch back now.",
                    "Use schedule",
                    host::resumeSchedule), SubPage.top(a, 2f));
        }

        if (state.on && ("screen_match".equals(state.source) || state.screen_match)) {
            into.addView(actionBanner(a,
                    "Screen match is active",
                    "Lights are following your PC screen.",
                    "Turn off",
                    host::turnOffScreenMatch), SubPage.top(a, 2f));
        }

        LinearLayout controls = new LinearLayout(a);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setAlpha(state.on ? 1f : 0.45f);

        addQuickProfiles(a, controls, state, host);
        addBrightness(a, controls, normalizedLook, host);
        addColours(a, controls, curFx, normalizedLook, state, host);
        addEffects(a, controls, effects, curFx, normalizedLook, state.parts, host);

        into.addView(controls, KynthosUi.matchWidth());

        LightsPartsBlock.addTo(a, into, state, normalizedLook, new LightsPartsBlock.Actions() {
            @Override
            public void onTogglePart(String partId, boolean on) {
                LightsModels.Look next = LightsPlusLogic.copyLook(normalizedLook);
                if (next.parts == null) next.parts = new java.util.LinkedHashMap<>();
                LightsModels.PartLook pl = next.parts.get(partId);
                if (pl == null) {
                    LightsModels.PartLook template = LightsPlusLogic.partLookFor(next, partId);
                    pl = new LightsModels.PartLook();
                    pl.colors = template.colors == null ? new ArrayList<String>() : new ArrayList<>(template.colors);
                    next.parts.put(partId, pl);
                }
                pl.on = on;
                host.setLook(next, false, true);
            }

            @Override
            public void onFindPart(LightsModels.LightsPartInfo part) {
                host.findPart(part);
            }

            @Override
            public void onRenamePart(LightsModels.LightsPartInfo part, String newName) {
                host.renamePart(part, newName);
            }

            @Override
            public void onSetPartHidden(LightsModels.LightsPartInfo part, boolean hidden) {
                host.setPartHidden(part, hidden);
            }
        });

        TextView back = KynthosBlocks.button(a, "Give the lights back", false);
        back.setMinHeight(KynthosUi.dp(a, 48));
        back.setOnClickListener(v -> KynthosBlocks.confirm(a, "Give the lights back?",
                "The other lights app takes over again. Kynthos stops changing them until you take them back.",
                "Keep Kynthos in charge", "Give them back", host::giveBack).show());
        into.addView(back, SubPage.top(a, 5f));
    }

    private static View colourBand(
            Activity a, boolean on, LightsModels.Look look, LightsModels.EffectInfo fx) {
        View v = new View(a);
        List<String> preview = LightsPlusLogic.previewColors(look);
        GradientDrawable g;
        if (fx.slots_max <= 0) {
            g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {
                    0xFFFF3B3B, 0xFFFFB020, 0xFF22C55E, 0xFF38BDF8, 0xFFA855F7});
        } else if (preview.size() >= 2) {
            int[] cols = new int[preview.size()];
            for (int i = 0; i < preview.size(); i++) cols[i] = KynthosHardware.colorOf(preview.get(i));
            g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, cols);
        } else {
            g = new GradientDrawable();
            String hex = preview.isEmpty() ? LightsPlusLogic.firstColorOf(look, "#3B82F6") : preview.get(0);
            g.setColor(KynthosHardware.colorOf(hex));
        }
        g.setCornerRadius(KynthosBlocks.cqw(a, 3f));
        v.setBackground(g);
        v.setAlpha(on ? 1f : 0.3f);
        v.setMinimumHeight(KynthosUi.dp(a, 52));
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, KynthosUi.dp(a, 52)));
        return v;
    }

    /**
     * Phase 2 active signal banner shown at the top of the Now tab while a signal is pulsing.
     * Displays the signal dot, plain-words title, pulsing status line, and a Dismiss button.
     */
    private static View activeSignalBanner(Activity a, LightsModels.ActiveSignal signal, Host host) {
        LinearLayout card = KynthosUi.row(a);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosUi.BORDER, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.2f);
        card.setPadding(p, p, p, p);

        int dotColor = LightsSignalLogic.parseColorArgb(LightsSignalLogic.signalColorHex(signal), "#7DD3FC");
        View dot = LightsColorSheet.dotSwatch(a, dotColor, false, 24);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 24), KynthosUi.dp(a, 24));
        dp.setMarginEnd(KynthosBlocks.cqw(a, 2.8f));
        card.addView(dot, dp);

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, LightsSignalLogic.bannerTitle(signal), 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(a, LightsSignalLogic.BANNER_SUBTITLE, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        card.addView(words, KynthosUi.grow());

        TextView dismissBtn = KynthosBlocks.button(a, "Dismiss", true);
        dismissBtn.setMinHeight(KynthosUi.dp(a, 48));
        dismissBtn.setContentDescription("Dismiss light signal");
        LinearLayout.LayoutParams bp = KynthosUi.wrap();
        bp.setMarginStart(KynthosBlocks.cqw(a, 2.5f));
        dismissBtn.setOnClickListener(v -> {
            dismissBtn.setEnabled(false);
            dismissBtn.setAlpha(0.55f);
            host.dismissSignal();
        });
        card.addView(dismissBtn, bp);
        return card;
    }

    private static View actionBanner(Activity a, String title, String body, String actionLabel, Runnable action) {
        LinearLayout card = KynthosUi.row(a);
        card.setBackground(KynthosBlocks.shape(KynthosUi.ACCENT_DIM, KynthosUi.BORDER, 3.2f, a));
        int p = KynthosBlocks.cqw(a, 3f);
        card.setPadding(p, p, p, p);

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, title, 3.6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(a, body, 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        card.addView(words, KynthosUi.grow());

        TextView btn = KynthosBlocks.button(a, actionLabel, true);
        btn.setMinHeight(KynthosUi.dp(a, 48));
        LinearLayout.LayoutParams bp = KynthosUi.wrap();
        bp.setMarginStart(KynthosBlocks.cqw(a, 2.5f));
        btn.setOnClickListener(v -> action.run());
        card.addView(btn, bp);
        return card;
    }

    private static void addQuickProfiles(
            Activity a, LinearLayout into, LightsModels.LightsState state, Host host) {
        if (state.profiles == null || state.profiles.isEmpty()) return;
        into.addView(SetBlocks.groupLabel(a, "Quick profiles"), KynthosUi.matchWidth());
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = KynthosUi.row(a);
        for (int i = 0; i < state.profiles.size(); i++) {
            LightsModels.Profile p = state.profiles.get(i);
            if (p == null || p.id == null) continue;
            TextView chip = KynthosBlocks.text(a, LightsPlusLogic.truncateName(p.name), 3.3f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(KynthosUi.dp(a, 48));
            chip.setPadding(KynthosBlocks.cqw(a, 3.4f), 0, KynthosBlocks.cqw(a, 3.4f), 0);
            chip.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 3f, a));
            KynthosViews.focusable(chip);
            chip.setOnClickListener(v -> host.applyProfile(p.id));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(a, 2f));
            row.addView(chip, lp);
        }
        scroll.addView(row);
        into.addView(scroll, KynthosUi.matchWidth());
    }

    private static void addBrightness(
            Activity a, LinearLayout into, LightsModels.Look look, Host host) {
        into.addView(SetBlocks.groupLabel(a, "Brightness"), KynthosUi.matchWidth());
        LinearLayout line = KynthosUi.row(a);
        TextView readout = KynthosBlocks.text(a, look.brightness + "%", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        PcBlocks.Slider slider = new PcBlocks.Slider(a, look.brightness, false);
        slider.setOnChange((v, done) -> {
            readout.setText(v + "%");
            host.setDragging(done);
            LightsModels.Look next = LightsPlusLogic.copyLook(look);
            next.brightness = v;
            host.setLook(next, true, done);
        });
        line.addView(slider, KynthosUi.grow());
        readout.setPadding(KynthosBlocks.cqw(a, 3f), 0, 0, 0);
        line.addView(readout);
        into.addView(line, KynthosUi.matchWidth());
    }

    private static void addColours(
            Activity a,
            LinearLayout into,
            LightsModels.EffectInfo fx,
            LightsModels.Look look,
            LightsModels.LightsState state,
            Host host) {
        if (fx.slots_max <= 0) return;
        into.addView(SetBlocks.groupLabel(a, "Colour"), KynthosUi.matchWidth());
        LightsModels.PartLook pl = LightsPlusLogic.partLookFor(look, null);
        List<String> colors = LightsPlusLogic.normalizeColors(pl.colors, fx.slots_min, fx.slots_max);

        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = KynthosUi.row(a);
        for (int i = 0; i < colors.size(); i++) {
            int idx = i;
            String hex = colors.get(i);
            View dot = LightsColorSheet.dotSwatch(a, KynthosHardware.colorOf(hex), false, 48);
            dot.setContentDescription("Change colour " + (i + 1));
            KynthosViews.focusable(dot);
            dot.setOnClickListener(v -> {
                final boolean[] previewed = {false};
                LightsColorSheet.open(a, "Colour " + (idx + 1), hex,
                        picked -> {
                            LightsModels.Look next = lookWithColour(look, fx, idx, picked);
                            if (next != null) host.setLook(next, false, true);
                        },
                        // Live preview: every change shows on the real lights (throttled) ...
                        previewHex -> {
                            previewed[0] = true;
                            LightsModels.Look next = lookWithColour(look, fx, idx, previewHex);
                            if (next != null) host.setLook(next, true, false);
                        },
                        // ... and closing the sheet without "Use this colour" restores the previous state.
                        () -> {
                            if (previewed[0]) host.discardLook(state, look);
                        });
            });
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48));
            if (i > 0) dp.setMarginStart(KynthosBlocks.cqw(a, 2f));
            row.addView(dot, dp);
        }
        if (colors.size() < fx.slots_max) {
            TextView add = slotBtn(a, "+", "Add colour slot", v -> {
                LightsModels.Look next = LightsPlusLogic.copyLook(look);
                for (LightsModels.PartLook item : next.parts.values()) {
                    List<String> list = new ArrayList<>(LightsPlusLogic.normalizeColors(item.colors, fx.slots_min, fx.slots_max));
                    if (list.size() < fx.slots_max) {
                        String first = list.isEmpty() ? null : list.get(0);
                        list.add(LightsColors.oppositeHex(first));
                        item.colors = LightsPlusLogic.normalizeColors(list, list.size(), fx.slots_max);
                    }
                }
                host.setLook(next, false, true);
            });
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48));
            ap.setMarginStart(KynthosBlocks.cqw(a, 2f));
            row.addView(add, ap);
        }
        if (colors.size() > fx.slots_min) {
            TextView rem = slotBtn(a, "-", "Remove last colour slot", v -> {
                LightsModels.Look next = LightsPlusLogic.copyLook(look);
                for (LightsModels.PartLook item : next.parts.values()) {
                    List<String> list = new ArrayList<>(LightsPlusLogic.normalizeColors(item.colors, fx.slots_min, fx.slots_max));
                    if (list.size() > fx.slots_min && !list.isEmpty()) {
                        list.remove(list.size() - 1);
                        item.colors = list;
                    }
                }
                host.setLook(next, false, true);
            });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48));
            rp.setMarginStart(KynthosBlocks.cqw(a, 1.5f));
            row.addView(rem, rp);
        }
        scroll.addView(row);
        into.addView(scroll, KynthosUi.matchWidth());
    }

    /** A copy of {@code look} with colour slot {@code idx} set to {@code hex} on every part, or null. */
    private static LightsModels.Look lookWithColour(
            LightsModels.Look look, LightsModels.EffectInfo fx, int idx, String hex) {
        LightsModels.Look next = LightsPlusLogic.copyLook(look);
        if (next.parts == null) return null;
        for (LightsModels.PartLook item : next.parts.values()) {
            List<String> list = LightsPlusLogic.normalizeColors(item.colors, fx.slots_min, fx.slots_max);
            if (idx < list.size()) list.set(idx, hex);
            item.colors = list;
        }
        return next;
    }

    private static TextView slotBtn(Activity a, String glyph, String desc, View.OnClickListener onClick) {
        TextView t = KynthosBlocks.text(a, glyph, 4.6f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 20f, a));
        t.setContentDescription(desc);
        KynthosViews.focusable(t);
        t.setOnClickListener(onClick);
        return t;
    }

    private static void addEffects(
            Activity a,
            LinearLayout into,
            List<LightsModels.EffectInfo> effects,
            LightsModels.EffectInfo curFx,
            LightsModels.Look look,
            List<LightsModels.LightsPartInfo> parts,
            Host host) {
        into.addView(SetBlocks.groupLabel(a, "Effect"), KynthosUi.matchWidth());
        int base = KynthosHardware.colorOf(LightsPlusLogic.firstColorOf(look, "#3B82F6"));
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
                        fx == curFx, fx.slots_max > 0, base);
                tile.setOnClickListener(v -> host.setLook(LightsPlusLogic.normalizeLookForEffect(look, fx, parts), false, true));
                line.addView(tile, lp);
            }
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            rp.topMargin = KynthosBlocks.cqw(a, 2f);
            into.addView(line, rp);
        }

        if (curFx.has_speed) {
            into.addView(SetBlocks.groupLabel(a, "Speed"), KynthosUi.matchWidth());
            LinearLayout line = KynthosUi.row(a);
            line.addView(KynthosBlocks.text(a, "Slow", 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
            PcBlocks.Slider s = new PcBlocks.Slider(a, look.speed, false);
            s.setOnChange((v, done) -> {
                host.setDragging(done);
                LightsModels.Look next = LightsPlusLogic.copyLook(look);
                next.speed = v;
                host.setLook(next, true, done);
            });
            LinearLayout.LayoutParams sp = KynthosUi.grow();
            sp.setMarginStart(KynthosBlocks.cqw(a, 2.5f));
            sp.setMarginEnd(KynthosBlocks.cqw(a, 2.5f));
            line.addView(s, sp);
            line.addView(KynthosBlocks.text(a, "Fast", 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
            into.addView(line, KynthosUi.matchWidth());
        }

        if (LightsPlusLogic.hasStyles(curFx)) {
            into.addView(SetBlocks.groupLabel(a, "Wave style"), KynthosUi.matchWidth());
            LinearLayout row = KynthosUi.row(a);
            for (int i = 0; i < curFx.styles.size(); i++) {
                String st = curFx.styles.get(i);
                boolean sel = st.equals(look.wave_style);
                View chip = LightsTimePicker.chip(a, st, sel, v -> {
                    LightsModels.Look next = LightsPlusLogic.copyLook(look);
                    next.wave_style = st;
                    host.setLook(next, false, true);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(a, 2f));
                row.addView(chip, lp);
            }
            into.addView(row, KynthosUi.matchWidth());
        }
    }
}
