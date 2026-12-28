package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.List;

/**
 * "Games" tab of Lights Plus: master automatic game-colour switch plus per-game
 * 4-way mode picker (From art, My colour, Profile, Off).
 */
final class LightsGamesTab {
    interface Host {
        void onSetGamesAuto(boolean enabled);
        void onSetGameLights(KynthosApi.LibraryEntry game, String mode, String color, String profileId);
        void onSetGameCustomColor(KynthosApi.LibraryEntry game, String color, LightsModels.LightsState restoreFrom);
        void onPreviewColor(LightsModels.LightsState state, String hex);
        void onDiscardColorPreview(LightsModels.LightsState previousState);
    }

    private LightsGamesTab() {}

    static void render(
            Activity a,
            LinearLayout into,
            LightsModels.LightsState state,
            List<KynthosApi.LibraryEntry> library,
            boolean libraryLoading,
            Host host) {
        LinearLayout autoRows = KynthosBlocks.rows(a);
        View autoToggle = KynthosBlocks.toggle(a, state.games_auto, host::onSetGamesAuto);
        autoToggle.setContentDescription("Match each game automatically");
        LinearLayout autoRow = KynthosBlocks.row(a, autoRows,
                "Match games automatically",
                "Games set to From art take their cover colour while you play",
                autoToggle);
        autoRow.setMinimumHeight(KynthosUi.dp(a, 48));
        autoRow.setOnClickListener(v -> autoToggle.performClick());
        into.addView(autoRows, SubPage.top(a, 1f));

        into.addView(SetBlocks.groupLabel(a, "Per game"), KynthosUi.matchWidth());

        if (libraryLoading && (library == null || library.isEmpty())) {
            into.addView(SetBlocks.para(a, "Loading your games..."), KynthosUi.matchWidth());
            return;
        }
        if (library == null || library.isEmpty()) {
            into.addView(SetBlocks.para(a, "No games found on this PC yet."), KynthosUi.matchWidth());
            return;
        }

        for (KynthosApi.LibraryEntry game : library) {
            if (game == null || LightsPlusLogic.isBlank(game.game_key)) continue;
            into.addView(gameCard(a, state, game, host), SubPage.top(a, 2f));
        }
    }

    private static View gameCard(
            Activity a,
            LightsModels.LightsState state,
            KynthosApi.LibraryEntry game,
            Host host) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.2f);
        card.setPadding(p, p, p, p);

        String mode = LightsPlusLogic.effectiveGameMode(game);
        String dotHex = gameDotHex(state, game, mode);

        LinearLayout top = KynthosUi.row(a);
        View dot = LightsColorSheet.dotSwatch(a, KynthosHardware.colorOf(dotHex), false, 24);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 24), KynthosUi.dp(a, 24));
        dp.setMarginEnd(KynthosBlocks.cqw(a, 2.5f));
        top.addView(dot, dp);

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, KynthosText.cleanTitle(game.title), 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(a, LightsPlusLogic.gameModeSubtitle(game, state.profiles),
                3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        top.addView(words, KynthosUi.grow());
        card.addView(top, KynthosUi.matchWidth());

        String[] modes = {"auto", "custom", "profile", "off"};
        String[] labels = {"From art", "My colour", "Profile", "Off"};
        LinearLayout modeRow = KynthosUi.row(a);
        for (int i = 0; i < modes.length; i++) {
            String targetMode = modes[i];
            boolean selected = targetMode.equals(mode);
            TextView chip = KynthosBlocks.text(a, labels[i], 2.9f, selected ? Color.WHITE : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setMinHeight(KynthosUi.dp(a, 48));
            chip.setBackground(KynthosBlocks.shape(selected ? KynthosUi.ACCENT : KynthosUi.SURFACE_2,
                    selected ? KynthosUi.ACCENT : KynthosUi.BORDER, 2.8f, a));
            KynthosViews.focusable(chip);
            chip.setOnClickListener(v -> handleModePick(a, state, game, targetMode, host));
            LinearLayout.LayoutParams lp = KynthosUi.grow();
            if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(a, 1.4f));
            modeRow.addView(chip, lp);
        }
        card.addView(modeRow, SubPage.top(a, 2.2f));
        return card;
    }

    static void handleModePick(
            Activity a,
            LightsModels.LightsState state,
            KynthosApi.LibraryEntry game,
            String mode,
            Host host) {
        if ("custom".equals(mode)) {
            String initial = LightsPlusLogic.normalizeHex(game.light_color, "#3B82F6");
            final boolean[] previewed = {false};
            LightsColorSheet.open(a, KynthosText.cleanTitle(game.title) + " colour", initial,
                    picked -> {
                        if (previewed[0]) {
                            host.onSetGameCustomColor(game, picked, state);
                        } else {
                            host.onSetGameLights(game, "custom", picked, null);
                        }
                    },
                    previewHex -> {
                        previewed[0] = true;
                        host.onPreviewColor(state, previewHex);
                    },
                    () -> {
                        if (previewed[0]) host.onDiscardColorPreview(state);
                    });
            return;
        }
        if ("profile".equals(mode)) {
            openProfilePicker(a, state, game, profileId -> host.onSetGameLights(game, "profile", null, profileId));
            return;
        }
        host.onSetGameLights(game, mode, null, null);
    }

    static void openProfilePicker(
            Activity a,
            LightsModels.LightsState state,
            KynthosApi.LibraryEntry game,
            java.util.function.Consumer<String> onPick) {
        LinearLayout sheetBody = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, sheetBody);
        SetBlocks.sheetTitle(a, sheetBody, "Pick a profile");
        sheetBody.addView(KynthosBlocks.text(a,
                "Choose what the lights show while playing " + KynthosText.cleanTitle(game.title) + ".",
                3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));

        if (state == null || state.profiles == null || state.profiles.isEmpty()) {
            sheetBody.addView(SetBlocks.para(a, "No profiles available yet."), SubPage.top(a, 2f));
            d.show();
            return;
        }
        LinearLayout rows = KynthosBlocks.rows(a);
        for (LightsModels.Profile p : state.profiles) {
            if (p == null || p.id == null) continue;
            boolean selected = p.id.equals(game.light_profile_id);
            String sub = LightsPlusLogic.lookSummary(p.look, state.effects);
            LinearLayout r = KynthosBlocks.row(a, rows, LightsPlusLogic.truncateName(p.name), sub, KynthosUi.check(a, selected));
            r.setMinimumHeight(KynthosUi.dp(a, 48));
            r.setOnClickListener(v -> {
                d.dismiss();
                onPick.accept(p.id);
            });
        }
        sheetBody.addView(rows, SubPage.top(a, 2.5f));
        KynthosMotion.pressAll(sheetBody);
        d.show();
    }

    private static String gameDotHex(LightsModels.LightsState state, KynthosApi.LibraryEntry game, String mode) {
        if ("off".equals(mode)) return "#3A3644";
        if ("custom".equals(mode) && game.light_color != null) return game.light_color;
        if ("profile".equals(mode) && state != null && state.profiles != null) {
            for (LightsModels.Profile p : state.profiles) {
                if (p != null && p.id != null && p.id.equals(game.light_profile_id)) {
                    return LightsPlusLogic.firstColorOf(p.look, "#3B82F6");
                }
            }
        }
        return game.light_color != null ? game.light_color : "#3B82F6";
    }
}
