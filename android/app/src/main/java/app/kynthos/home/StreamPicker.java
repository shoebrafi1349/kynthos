package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

import java.util.Locale;

/**
 * Network-change pre-launch sheet: shown by KynthosLaunch only when the network changed
 * since the previous stream start. Displays NetProbe results, Very good to Very poor
 * profiles per screen, and a Start stream confirmation CTA.
 */
final class StreamPicker {
    private StreamPicker() {}

    static Preset initialPreset(String serverProfile, NetProbe.Result probe) {
        Preset override = StreamResolver.parsePreset(serverProfile);
        if (override != null) return override;
        return probe != null && probe.tier != null ? probe.tier : Preset.OK;
    }

    static void show(Activity activity, String gameName, String gameUuid,
                     String lastNetKey, String nowNetKey,
                     NetProbe.Result probe, Runnable onStart) {
        String serverProfile = (gameUuid != null && !gameUuid.isEmpty())
                ? StreamChoice.serverProfileForGame(activity, gameUuid) : null;
        show(activity, gameName, gameUuid, serverProfile, lastNetKey, nowNetKey, probe, onStart);
    }

    static void show(Activity activity, String gameName, String gameUuid, String serverProfile,
                     String lastNetKey, String nowNetKey,
                     NetProbe.Result probe, Runnable onStart) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        LinearLayout body = new LinearLayout(activity);
        BottomSheetDialog dialog = KynthosBlocks.sheet(activity, body);

        String title = (gameName == null || gameName.trim().isEmpty()) ? "Start stream" : KynthosText.cleanTitle(gameName);
        String lastLabel = StreamChoice.netChangeLabel(lastNetKey);
        String nowLabel = StreamChoice.netChangeLabel(nowNetKey);

        ScreenType.Type detectedScreen = ScreenType.detect(activity);
        final ScreenType.Type[] selectedScreen = {detectedScreen};
        final Preset[] selectedPreset = {initialPreset(serverProfile, probe)};

        ScreenType.Type[] screens = ScreenType.Type.values();
        String[] screenLabels = new String[screens.length];
        for (int i = 0; i < screens.length; i++) screenLabels[i] = screens[i].label;

        Runnable[] rerender = new Runnable[1];
        rerender[0] = () -> {
            // Preserve the grab handle added at index 0 by KynthosBlocks.sheet
            while (body.getChildCount() > 1) {
                body.removeViewAt(1);
            }

            SetBlocks.sheetTitle(activity, body, title);

            TextView sub = KynthosBlocks.text(activity,
                    "Network changed (" + lastLabel + " -> " + nowLabel + "). Confirm profile before launch.",
                    3.3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            sub.setLineSpacing(0, 1.2f);
            LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
            sp.bottomMargin = KynthosBlocks.cqw(activity, 3.2f);
            body.addView(sub, sp);

            int screenIdx = 0;
            for (int i = 0; i < screens.length; i++) {
                if (screens[i] == selectedScreen[0]) {
                    screenIdx = i;
                    break;
                }
            }
            LinearLayout screenTabs = KynthosBlocks.seg(activity, screenLabels, screenIdx, idx -> {
                selectedScreen[0] = screens[idx];
                rerender[0].run();
            });
            LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
            tp.bottomMargin = KynthosBlocks.cqw(activity, 3.2f);
            body.addView(screenTabs, tp);

            // Header row: measured stats + Edit in Settings link
            LinearLayout hdr = KynthosUi.row(activity);
            hdr.setGravity(Gravity.CENTER_VERTICAL);
            String stats = probe != null ? probe.statsLine() : "Not measured";
            hdr.addView(KynthosBlocks.text(activity, "Stream profile (" + stats + ")", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.MEDIUM),
                    KynthosUi.grow());
            TextView editLink = KynthosBlocks.text(activity, "Edit in Settings", 3.2f, KynthosUi.ACCENT, KynthosUi.Weight.SEMIBOLD);
            KynthosViews.focusable(editLink);
            editLink.setOnClickListener(v -> {
                dialog.dismiss();
                StreamQualityActivity.open(activity);
            });
            hdr.addView(editLink, KynthosUi.wrap());
            LinearLayout.LayoutParams hp = KynthosUi.matchWidth();
            hp.bottomMargin = KynthosBlocks.cqw(activity, 2.2f);
            body.addView(hdr, hp);

            Preset[] order = StreamSettingsLogic.orderFor(selectedScreen[0]);
            for (Preset preset : order) {
                boolean active = preset == selectedPreset[0];
                boolean suggested = probe != null && probe.measured && probe.tier == preset;
                Step step = StreamChoice.profileStep(activity, selectedScreen[0], preset);

                LinearLayout card = new LinearLayout(activity);
                card.setOrientation(LinearLayout.VERTICAL);
                int pad = KynthosBlocks.cqw(activity, 2.5f);
                card.setPadding(pad, pad, pad, pad);
                card.setBackground(KynthosBlocks.shape(
                        active ? KynthosUi.ACCENT_DIM : KynthosBlocks.GLASS,
                        active ? KynthosUi.ACCENT : KynthosBlocks.LINE,
                        3.4f, activity));
                KynthosViews.focusable(card);

                LinearLayout top = KynthosUi.row(activity);
                top.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout nameWrap = KynthosUi.row(activity);
                nameWrap.setGravity(Gravity.CENTER_VERTICAL);
                nameWrap.addView(KynthosBlocks.text(activity, profileCardTitle(preset), 3.6f,
                        active ? Color.WHITE : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.wrap());
                if (suggested) {
                    TextView pill = KynthosBlocks.text(activity, "Suggested", 2.6f, KynthosUi.OK, KynthosUi.Weight.SEMIBOLD);
                    pill.setPadding(KynthosBlocks.cqw(activity, 2f), KynthosBlocks.cqw(activity, 0.5f),
                            KynthosBlocks.cqw(activity, 2f), KynthosBlocks.cqw(activity, 0.5f));
                    pill.setBackground(KynthosBlocks.shape(Color.argb(38, 61, 220, 151), Color.argb(90, 61, 220, 151), 99f, activity));
                    LinearLayout.LayoutParams pp = KynthosUi.wrap();
                    pp.setMarginStart(KynthosBlocks.cqw(activity, 2f));
                    nameWrap.addView(pill, pp);
                }
                top.addView(nameWrap, KynthosUi.grow());

                String rate = StreamQualityText.mbps(step.kbps) + " Mbps, " + step.fps + " fps";
                top.addView(KynthosBlocks.text(activity, rate, 3.1f, active ? Color.WHITE : KynthosUi.TEXT, KynthosUi.Weight.MONO),
                        KynthosUi.wrap());
                card.addView(top, KynthosUi.matchWidth());

                String detail = ScreenType.resLabel(step.height) + ", " + profileBlurb(preset);
                TextView detailView = KynthosBlocks.text(activity, detail, 3.0f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
                LinearLayout.LayoutParams dp = KynthosUi.matchWidth();
                dp.topMargin = KynthosBlocks.cqw(activity, 0.6f);
                card.addView(detailView, dp);

                card.setOnClickListener(v -> {
                    selectedPreset[0] = preset;
                    rerender[0].run();
                });

                LinearLayout.LayoutParams cp = KynthosUi.matchWidth();
                cp.bottomMargin = KynthosBlocks.cqw(activity, 1.5f);
                body.addView(card, cp);
            }

            // Compute launch FPS for CTA button (accounting for battery saver if triggered on this device)
            Step chosenStep = StreamChoice.profileStep(activity, detectedScreen, selectedPreset[0]);
            int launchFps = chosenStep.fps;
            if (detectedScreen != ScreenType.Type.TV && BatterySaver.isTriggered(activity)) {
                launchFps = StreamPlan.applyBatterySaver(chosenStep).fps;
            }

            LinearLayout actions = KynthosUi.row(activity);
            TextView cancelBtn = KynthosBlocks.button(activity, "Cancel", false);
            cancelBtn.setOnClickListener(v -> dialog.dismiss());
            actions.addView(cancelBtn, KynthosUi.grow());

            TextView startBtn = KynthosBlocks.button(activity, "Start stream (" + launchFps + " fps)", true);
            startBtn.setOnClickListener(v -> {
                saveSelection(activity, gameUuid, nowNetKey, selectedPreset[0]);
                dialog.dismiss();
                if (onStart != null) onStart.run();
            });
            LinearLayout.LayoutParams sbp = KynthosUi.grow();
            sbp.setMarginStart(KynthosBlocks.cqw(activity, 2.4f));
            actions.addView(startBtn, sbp);

            LinearLayout.LayoutParams ap = KynthosUi.matchWidth();
            ap.topMargin = KynthosBlocks.cqw(activity, 2f);
            body.addView(actions, ap);
        };

        rerender[0].run();
        dialog.show();
    }

    private static void saveSelection(Activity activity, String gameUuid, String nowNetKey, Preset chosen) {
        StreamPlan.Network net = StreamChoice.network(activity);
        StreamChoice.choose(activity, net, chosen);
        String q = chosen.name().toLowerCase(Locale.US);
        if (StreamChoice.rememberPerGame(activity)
                && gameUuid != null && !gameUuid.isEmpty()
                && !"net".equalsIgnoreCase(StreamChoice.qualityForGame(activity, gameUuid))) {
            StreamChoice.setQualityForGame(activity, gameUuid, q);
        }
        StreamChoice.setLastLaunchNetKey(activity, nowNetKey);
    }

    static String profileCardTitle(Preset p) {
        if (p == Preset.VERY_GOOD) return "Very good network";
        if (p == Preset.GOOD) return "Good network";
        if (p == Preset.POOR) return "Poor network";
        if (p == Preset.VERY_POOR) return "Very poor network";
        return "OK network";
    }

    static String profileBlurb(Preset p) {
        if (p == Preset.VERY_GOOD) return "for the PC's own hotspot";
        if (p == Preset.GOOD) return "highest detail";
        if (p == Preset.POOR) return "steady on weak links";
        if (p == Preset.VERY_POOR) return "keeps going on the worst links";
        return "balanced speed and quality";
    }
}
