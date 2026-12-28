package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Stream quality profile screen:
 * - Subtitle explaining the per-screen profiles and network-change picker behavior
 * - Screen type tabs (Phone / TV / Tablet)
 * - Measured network card with Measure button (NetProbe)
 * - Profile cards (Very good to Very poor; no Very good on the TV) with Use / Active state and Edit sheet
 * - Remember per network / per game cards
 * - Battery saver (15%) single toggle
 * - Sound and vibration + Advanced accordion
 */
public class StreamQualityActivity extends Activity {

    private static final String[] NET_KEYS = {Hotspot.KEY, "home", "away", "mobile"};
    private static final String[] NET_NAMES = {"PC hotspot", "Home Wi-Fi", "Away (Tailscale)", "Mobile data"};
    private static final String[] NET_SUBS = {
            "Straight to your PC",
            "Home network, direct",
            "Private tunnel to your home",
            "Through the tunnel, mobile network"
    };

    private ScreenType.Type selectedScreen;
    private NetProbe.Result lastProbe;
    private boolean measuring = false;
    private boolean advOpen = false;

    // ------------------------------------------------------------ public API

    /** "Home Wi-Fi · Good": the line the menus show for this screen. */
    static String summaryLine(Context c) {
        Network now = StreamChoice.network(c);
        if (now == Network.TV) return "this TV";
        return StreamQualityText.networkName(now) + " · "
                + StreamQualityText.presetLabel(StreamChoice.preset(c, now));
    }

    /** "Good at home": the value Settings shows beside Stream quality. */
    static String summaryShort(Context c) {
        Network now = StreamChoice.network(c);
        return StreamQualityText.presetLabel(StreamChoice.preset(c, now)) + " " + where(now);
    }

    /** "at home", "on Wi-Fi", "on mobile data": where the choice applies. */
    static String where(Network n) {
        switch (n) {
            case HOME: return "at home";
            case OTHER_WIFI: return "on Wi-Fi";
            case MOBILE: return "on mobile data";
            default: return "on this TV";
        }
    }

    static void open(Activity a) {
        a.startActivity(new Intent(a, StreamQualityActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        selectedScreen = ScreenType.detect(this);
        lastProbe = NetProbe.lastOrDefault(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (selectedScreen == null) selectedScreen = ScreenType.detect(this);
        lastProbe = NetProbe.lastOrDefault(this);
        render();
    }

    private void render() {
        LinearLayout body = SetBlocks.body(this);

        String currentNetKey = StreamChoice.currentNetKey(this);
        String qualityNetKey = StreamChoice.qualityNetKey(this);
        Network currentNetwork = StreamChoice.network(this);
        StreamResolver.Result res = StreamResolver.resolve(this, null);
        Preset activePreset = res.preset;

        renderBatteryBanner(body);

        TextView subtitle = SetBlocks.para(this,
                "One profile for each kind of connection, per screen. Kynthos only opens the picker on Play when the network changes from last time.");
        body.addView(subtitle, KynthosUi.matchWidth());

        renderScreenTabs(body);
        renderProbeCard(body, currentNetwork, res.step);
        renderProfileCards(body, currentNetwork, activePreset);
        renderNetworkCard(body, qualityNetKey);
        renderGameCard(body);
        renderBatteryCard(body);
        renderSoundCard(body);
        renderAdvancedSection(body, currentNetKey);

        SetBlocks.show(this, "Stream quality", body);
    }

    // ------------------------------------------------------------ Top Battery Banner

    private void renderBatteryBanner(LinearLayout body) {
        boolean isTriggered = BatterySaver.isTriggered(this);
        boolean tempDisabled = BatterySaver.isTempDisabled();
        BatterySaver.State state = BatterySaver.readState(this);
        boolean wouldTrigger = state.enabled && (
                (state.battery <= BatterySaver.THRESHOLD_PERCENT && !state.charging)
                        || (state.heatEnabled && state.hot));

        if (isTriggered) {
            LinearLayout note = new LinearLayout(this);
            note.setOrientation(LinearLayout.VERTICAL);
            note.setBackground(KynthosBlocks.shape(Color.argb(40, 240, 160, 40), Color.argb(120, 240, 160, 40), 3.4f, this));
            int p = KynthosBlocks.cqw(this, 3.4f);
            note.setPadding(p, p, p, p);

            String why = BatterySaver.reasonText(this);
            TextView msg = KynthosBlocks.text(this,
                    "Battery saver is on because " + why + ". Streams drop to 30 fps and half bitrate until plugged in.",
                    3.4f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
            note.addView(msg);

            TextView offBtn = KynthosBlocks.button(this, "Turn off for this stream", false);
            offBtn.setOnClickListener(v -> {
                BatterySaver.setTempDisabled(true);
                render();
            });
            LinearLayout.LayoutParams bp = KynthosUi.wrap();
            bp.topMargin = KynthosBlocks.cqw(this, 2f);
            note.addView(offBtn, bp);

            body.addView(note, KynthosUi.matchWidth());
        } else if (tempDisabled && wouldTrigger) {
            LinearLayout note = new LinearLayout(this);
            note.setOrientation(LinearLayout.VERTICAL);
            note.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, this));
            int p = KynthosBlocks.cqw(this, 3.4f);
            note.setPadding(p, p, p, p);

            TextView msg = KynthosBlocks.text(this, "Battery saver is off for this stream.", 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            note.addView(msg);

            TextView onBtn = KynthosBlocks.button(this, "Turn it back on", false);
            onBtn.setOnClickListener(v -> {
                BatterySaver.setTempDisabled(false);
                render();
            });
            LinearLayout.LayoutParams bp = KynthosUi.wrap();
            bp.topMargin = KynthosBlocks.cqw(this, 2f);
            note.addView(onBtn, bp);

            body.addView(note, KynthosUi.matchWidth());
        }
    }

    // ------------------------------------------------------------ Screen Type Tabs

    private void renderScreenTabs(LinearLayout body) {
        ScreenType.Type[] types = ScreenType.Type.values();
        String[] labels = new String[types.length];
        int selected = 0;
        for (int i = 0; i < types.length; i++) {
            labels[i] = types[i].label;
            if (types[i] == selectedScreen) selected = i;
        }
        LinearLayout seg = KynthosBlocks.seg(this, labels, selected, idx -> {
            selectedScreen = types[idx];
            render();
        });
        body.addView(seg, SubPage.top(this, 1.5f));
    }

    // ------------------------------------------------------------ Measured Network Card

    private void renderProbeCard(LinearLayout body, Network net, Step effectiveNext) {
        TextView measureBtn = KynthosBlocks.button(this, measuring ? "Measuring..." : "Measure", false);
        measureBtn.setAlpha(measuring ? 0.5f : 1f);
        if (!measuring) {
            measureBtn.setOnClickListener(v -> runProbe());
        }

        LinearLayout card = card(body, StreamQualityText.networkName(net, Hotspot.onPcHotspot(this)), measureBtn);
        String stats = lastProbe != null ? lastProbe.statsLine() : "Not measured yet";
        String suggestion = (lastProbe != null && lastProbe.measured)
                ? " · Suggested: " + StreamQualityText.presetLabel(lastProbe.tier)
                : "";
        cardNote(card, stats + suggestion);

        if (effectiveNext != null) {
            LinearLayout.LayoutParams np = KynthosUi.matchWidth();
            np.topMargin = KynthosUi.dp(this, 8);
            card.addView(valueTile("Next stream on this device",
                    effectiveNext.sizeLabel() + " · " + effectiveNext.fps + " fps · " + StreamQualityText.mbps(effectiveNext.kbps) + " Mbps",
                    14), np);
        }
    }

    private void runProbe() {
        measuring = true;
        render();
        NetProbe.run(this, null, res -> {
            measuring = false;
            lastProbe = res;
            if (!isFinishing() && !isDestroyed()) {
                KynthosBlocks.toast(this, "Measured: " + res.statsLine());
                render();
            }
        });
    }

    // ------------------------------------------------------------ Profile cards

    private void renderProfileCards(LinearLayout body, Network currentNetwork, Preset activePreset) {
        Preset[] order = StreamSettingsLogic.orderFor(selectedScreen);
        for (Preset preset : order) {
            boolean active = preset == activePreset;
            boolean suggested = lastProbe != null && lastProbe.measured && lastProbe.tier == preset;
            Step step = StreamChoice.profileStep(this, selectedScreen, preset);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(PhoneTheme.isV79(this)
                    ? KynthosUi.glass(active ? KynthosUi.ACCENT_DIM : KynthosUi.SURFACE, active ? KynthosUi.ACCENT : KynthosUi.BORDER, KynthosUi.RADIUS_OUTER, this)
                    : KynthosBlocks.shape(active ? KynthosUi.ACCENT_DIM : KynthosBlocks.GLASS, active ? KynthosUi.ACCENT : KynthosBlocks.LINE, 3.4f, this));
            card.setPadding(KynthosUi.dp(this, 16), KynthosUi.dp(this, 14), KynthosUi.dp(this, 16), KynthosUi.dp(this, 16));

            LinearLayout head = KynthosUi.row(this);
            head.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout titleRow = KynthosUi.row(this);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            titleRow.addView(KynthosUi.text(this, StreamPicker.profileCardTitle(preset), 15,
                    active ? Color.WHITE : KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1), KynthosUi.wrap());
            if (suggested && !active) { // no room, and no news, next to "Active"
                TextView badge = KynthosUi.text(this, "Suggested", 10, KynthosUi.OK, KynthosUi.Weight.SEMIBOLD, 1);
                badge.setPadding(KynthosUi.dp(this, 8), KynthosUi.dp(this, 2), KynthosUi.dp(this, 8), KynthosUi.dp(this, 2));
                badge.setBackground(KynthosUi.rounded(Color.argb(38, 61, 220, 151), Color.argb(90, 61, 220, 151), 99, this));
                LinearLayout.LayoutParams bp = KynthosUi.wrap();
                bp.setMarginStart(KynthosUi.dp(this, 8));
                titleRow.addView(badge, bp);
            }
            head.addView(titleRow, KynthosUi.grow());

            LinearLayout btnGroup = KynthosUi.row(this);
            btnGroup.setGravity(Gravity.CENTER_VERTICAL);
            TextView editBtn = KynthosBlocks.button(this, "Edit", false);
            editBtn.setMinHeight(KynthosBlocks.cqw(this, 8.5f));
            editBtn.setPadding(KynthosBlocks.cqw(this, 3f), 0, KynthosBlocks.cqw(this, 3f), 0);
            editBtn.setOnClickListener(v -> showProfileEditorSheet(selectedScreen, preset));
            btnGroup.addView(editBtn, KynthosUi.wrap());

            TextView useBtn = KynthosBlocks.button(this, active ? "Active" : "Use", active);
            useBtn.setMinHeight(KynthosBlocks.cqw(this, 8.5f));
            useBtn.setPadding(KynthosBlocks.cqw(this, 3.2f), 0, KynthosBlocks.cqw(this, 3.2f), 0);
            if (!active) {
                useBtn.setOnClickListener(v -> {
                    StreamChoice.choose(this, currentNetwork, preset);
                    KynthosBlocks.toast(this, StreamQualityText.presetLabel(preset) + " active " + where(currentNetwork));
                    render();
                });
            }
            LinearLayout.LayoutParams ubp = KynthosUi.wrap();
            ubp.setMarginStart(KynthosUi.dp(this, 8));
            btnGroup.addView(useBtn, ubp);

            head.addView(btnGroup, KynthosUi.wrap());
            card.addView(head, KynthosUi.matchWidth());

            // 3 specs: Bitrate, FPS, Resolution (no Recovery / Error correction)
            LinearLayout specs = KynthosUi.row(this);
            LinearLayout t1 = valueTile("Bitrate", StreamQualityText.mbps(step.kbps) + " Mbps", 13);
            LinearLayout t2 = valueTile("FPS", step.fps + " fps", 13);
            LinearLayout t3 = valueTile("Size", ScreenType.resShortLabel(step.height), 13);
            specs.addView(t1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams m2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            m2.setMarginStart(KynthosUi.dp(this, 8));
            specs.addView(t2, m2);
            LinearLayout.LayoutParams m3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            m3.setMarginStart(KynthosUi.dp(this, 8));
            specs.addView(t3, m3);

            LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
            sp.topMargin = KynthosUi.dp(this, 10);
            card.addView(specs, sp);

            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            lp.topMargin = KynthosUi.dp(this, 12);
            body.addView(card, lp);
        }
    }

    // ------------------------------------------------------------ Profile Edit Bottom Sheet

    private void showProfileEditorSheet(ScreenType.Type screen, Preset preset) {
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog dialog = KynthosBlocks.sheet(this, sheetBody);

        Step initial = StreamChoice.profileStep(this, screen, preset);
        final int[] editKbps = {Math.max(ScreenType.MIN_PROFILE_KBPS, Math.min(ScreenType.MAX_PROFILE_KBPS, initial.kbps))};
        final int[] editFps = {initial.fps};
        final int[] editHeight = {initial.height};

        Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            while (sheetBody.getChildCount() > 1) {
                sheetBody.removeViewAt(1);
            }

            SetBlocks.sheetTitle(this, sheetBody, "Edit " + screen.label + " · " + StreamQualityText.presetLabel(preset));

            TextView note = KynthosBlocks.text(this,
                    "Auto adapts downward only if frames drop, staying at or below these limits.",
                    3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            note.setLineSpacing(0, 1.2f);
            LinearLayout.LayoutParams np = KynthosUi.matchWidth();
            np.bottomMargin = KynthosBlocks.cqw(this, 3f);
            sheetBody.addView(note, np);

            // Bitrate slider (0.8 - 60 Mbps)
            LinearLayout rateHdr = KynthosUi.row(this);
            rateHdr.setGravity(Gravity.CENTER_VERTICAL);
            rateHdr.addView(KynthosBlocks.text(this, "Bitrate", 3.6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.grow());
            TextView rateVal = KynthosBlocks.text(this, StreamQualityText.mbps(editKbps[0]) + " Mbps", 3.6f, KynthosUi.ACCENT, KynthosUi.Weight.MONO);
            rateHdr.addView(rateVal, KynthosUi.wrap());
            sheetBody.addView(rateHdr, KynthosUi.matchWidth());

            SeekBar bar = new SeekBar(this);
            bar.setMax(70);
            int initialProgress = editKbps[0] <= 2000
                    ? Math.max(0, Math.min(12, Math.round((editKbps[0] - ScreenType.MIN_PROFILE_KBPS) / 100f)))
                    : Math.max(13, Math.min(70, Math.round(editKbps[0] / 1000f) + 10));
            bar.setProgress(initialProgress);
            bar.getProgressDrawable().setTint(KynthosUi.ACCENT);
            bar.getThumb().setTint(KynthosUi.TEXT);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    editKbps[0] = progress <= 12
                            ? ScreenType.MIN_PROFILE_KBPS + progress * 100
                            : (progress - 10) * 1000;
                    rateVal.setText(StreamQualityText.mbps(editKbps[0]) + " Mbps");
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                @Override public void onStopTrackingTouch(SeekBar seekBar) {}
            });
            LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
            bp.topMargin = KynthosBlocks.cqw(this, 1.5f);
            bp.bottomMargin = KynthosBlocks.cqw(this, 3f);
            sheetBody.addView(bar, bp);

            // FPS chips
            sheetBody.addView(KynthosBlocks.text(this, "Frame rate", 3.6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.matchWidth());
            int[] fpsChoices = ScreenType.PROFILE_FPS_CHOICES;
            String[] fpsLabels = new String[fpsChoices.length];
            int fpsIdx = 0;
            for (int i = 0; i < fpsChoices.length; i++) {
                fpsLabels[i] = fpsChoices[i] + " fps";
                if (fpsChoices[i] == editFps[0]) fpsIdx = i;
            }
            LinearLayout fpsSeg = KynthosBlocks.seg(this, fpsLabels, fpsIdx, idx -> {
                editFps[0] = fpsChoices[idx];
                rebuild[0].run();
            });
            LinearLayout.LayoutParams fp = KynthosUi.matchWidth();
            fp.topMargin = KynthosBlocks.cqw(this, 1.5f);
            fp.bottomMargin = KynthosBlocks.cqw(this, 3f);
            sheetBody.addView(fpsSeg, fp);

            // Resolution chips
            sheetBody.addView(KynthosBlocks.text(this, "Resolution", 3.6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.matchWidth());
            // This phone's own panel limits the list; the other screens are not here to ask.
            int[] resChoices = ScreenType.heightsFor(screen,
                    screen == ScreenType.detect(this) ? StreamProfile.panelShortEdge(this) : 0);
            String[] resLabels = new String[resChoices.length];
            int resIdx = 0;
            for (int i = 0; i < resChoices.length; i++) {
                resLabels[i] = ScreenType.resShortLabel(resChoices[i]);
                if (resChoices[i] == editHeight[0]) resIdx = i;
            }
            LinearLayout resSeg = KynthosBlocks.seg(this, resLabels, resIdx, idx -> {
                editHeight[0] = resChoices[idx];
                rebuild[0].run();
            });
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            rp.topMargin = KynthosBlocks.cqw(this, 1.5f);
            rp.bottomMargin = KynthosBlocks.cqw(this, 3.5f);
            sheetBody.addView(resSeg, rp);

            // Reset / Cancel / Save row
            LinearLayout actions = KynthosUi.row(this);
            TextView resetBtn = KynthosBlocks.button(this, "Reset", false);
            resetBtn.setOnClickListener(v -> {
                Step def = StreamPlan.defaultStep(screen, preset);
                editKbps[0] = def.kbps;
                editFps[0] = def.fps;
                editHeight[0] = def.height;
                rebuild[0].run();
            });
            actions.addView(resetBtn, KynthosUi.wrap());

            TextView cancelBtn = KynthosBlocks.button(this, "Cancel", false);
            cancelBtn.setOnClickListener(v -> dialog.dismiss());
            LinearLayout.LayoutParams cp = KynthosUi.grow();
            cp.setMarginStart(KynthosBlocks.cqw(this, 2f));
            actions.addView(cancelBtn, cp);

            TextView saveBtn = KynthosBlocks.button(this, "Save", true);
            saveBtn.setOnClickListener(v -> {
                Step next = new Step(editHeight[0], editFps[0], editKbps[0], screen.shape);
                StreamChoice.setProfileStep(this, screen, preset, next);
                dialog.dismiss();
                KynthosBlocks.toast(this, screen.label + " " + StreamQualityText.presetLabel(preset) + " saved.");
                render();
            });
            LinearLayout.LayoutParams svp = KynthosUi.grow();
            svp.setMarginStart(KynthosBlocks.cqw(this, 2f));
            actions.addView(saveBtn, svp);

            sheetBody.addView(actions, KynthosUi.matchWidth());
        };

        rebuild[0].run();
        dialog.show();
    }

    // ------------------------------------------------------------ Remember per Network Card

    private void renderNetworkCard(LinearLayout body, String currentNet) {
        boolean master = StreamChoice.rememberPerNetwork(this);
        LinearLayout card = card(body, "Remember for each network", KynthosBlocks.toggle(this, master, on -> {
            StreamChoice.setRememberPerNetwork(this, on);
            render();
        }));
        cardNote(card, "Kynthos switches automatically between home, away, and mobile.");

        LinearLayout rows = KynthosBlocks.rows(this);
        for (int i = 0; i < NET_KEYS.length; i++) {
            String key = NET_KEYS[i];
            String name = NET_NAMES[i] + (key.equals(currentNet) ? " · now" : "");
            String sub = NET_SUBS[i];
            String chosen = StreamChoice.qualityForNetwork(this, key);
            Preset parsed = StreamResolver.parsePreset(chosen);
            String label = parsed != null ? StreamQualityText.presetLabel(parsed) : capitalize(chosen);

            TextView val = KynthosBlocks.value(this, SetBlocks.chevron(label));
            LinearLayout r = KynthosBlocks.row(this, rows, name, sub, val);
            if (!master) {
                r.setAlpha(0.45f);
            } else {
                r.setOnClickListener(v -> showNetworkQualitySheet(key, NET_NAMES[keyIndex(key)]));
            }
        }
        card.addView(rows, SubPage.top(this, 2f));
    }

    private int keyIndex(String key) {
        for (int i = 0; i < NET_KEYS.length; i++) if (NET_KEYS[i].equals(key)) return i;
        return 0;
    }

    private void showNetworkQualitySheet(String netKey, String networkName) {
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, "Profile on " + networkName);

        String current = StreamChoice.qualityForNetwork(this, netKey);
        LinearLayout rows = KynthosBlocks.rows(this);
        Preset[] order = StreamSettingsLogic.orderFor(ScreenType.detect(this));
        for (Preset p : order) {
            String q = p.name().toLowerCase(Locale.US);
            TextView v = KynthosBlocks.value(this, q.equalsIgnoreCase(current) ? "✓" : "");
            KynthosBlocks.row(this, rows, StreamQualityText.presetLabel(p), null, v).setOnClickListener(x -> {
                StreamChoice.setQualityForNetwork(this, netKey, q);
                d.dismiss();
                KynthosBlocks.toast(this, networkName + ": " + StreamQualityText.presetLabel(p));
                render();
            });
        }
        sheetBody.addView(rows, KynthosUi.matchWidth());
        d.show();
    }

    // ------------------------------------------------------------ Remember per Game Card

    private void renderGameCard(LinearLayout body) {
        boolean master = StreamChoice.rememberPerGame(this);
        LinearLayout card = card(body, "Remember for each game", KynthosBlocks.toggle(this, master, on -> {
            StreamChoice.setRememberPerGame(this, on);
            render();
        }));
        cardNote(card, "A game starts at the profile you chose for it, or follows the network.");

        List<KynthosApi.LibraryEntry> games = new ArrayList<>(PcMemory.savedLibrary(this));
        if (games.isEmpty()) {
            cardNote(card, "Your games show here once the PC has answered.");
            return;
        }
        java.util.Collections.sort(games, (x, y) -> KynthosText.cleanTitle(x.title).compareToIgnoreCase(KynthosText.cleanTitle(y.title)));
        LinearLayout rows = KynthosBlocks.rows(this);
        for (KynthosApi.LibraryEntry g : games) {
            if (g.game_key == null) continue;
            String id = g.game_key;
            String name = KynthosText.cleanTitle(g.title);
            String saved = StreamChoice.qualityForGame(this, id);
            String displayVal;
            if ("net".equalsIgnoreCase(saved)) {
                displayVal = "Like the network";
            } else {
                Preset parsed = StreamResolver.parsePreset(saved);
                displayVal = parsed != null ? StreamQualityText.presetLabel(parsed) : capitalize(saved);
            }
            TextView val = KynthosBlocks.value(this, SetBlocks.chevron(displayVal));
            LinearLayout r = KynthosBlocks.row(this, rows, name, null, val);
            if (!master) r.setAlpha(0.45f);
            else r.setOnClickListener(v -> showGameQualitySheet(id, name));
        }
        card.addView(rows, SubPage.top(this, 2f));
    }

    private void showGameQualitySheet(String gameId, String gameName) {
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, "Profile for " + gameName);

        String current = StreamChoice.qualityForGame(this, gameId);
        LinearLayout rows = KynthosBlocks.rows(this);

        String[] options = {"net", "very_good", "good", "ok", "poor", "very_poor"};
        String[] labels = {"Like the network", "Very good", "Good", "OK", "Poor", "Very poor"};

        for (int i = 0; i < options.length; i++) {
            String opt = options[i];
            String label = labels[i];
            TextView v = KynthosBlocks.value(this, opt.equalsIgnoreCase(current) ? "✓" : "");
            KynthosBlocks.row(this, rows, label, null, v).setOnClickListener(x -> {
                StreamChoice.setQualityForGame(this, gameId, opt);
                StreamChoice.setQualityForGame(this, gameName, opt);
                d.dismiss();
                KynthosBlocks.toast(this, gameName + ": " + label);
                render();
            });
        }
        sheetBody.addView(rows, KynthosUi.matchWidth());
        d.show();
    }

    // ------------------------------------------------------------ Battery Saver Card (15% rule)

    private void renderBatteryCard(LinearLayout body) {
        boolean master = StreamChoice.batterySaverEnabled(this);

        LinearLayout card = card(body, "Battery saver (15%)", KynthosBlocks.toggle(this, master, on -> {
            StreamChoice.setBatterySaverEnabled(this, on);
            BatterySaver.setTempDisabled(false);
            render();
        }));
        cardNote(card, "Drop phone stream to 30 fps until plugged in");
    }

    // ------------------------------------------------------------ Sound and Controls Card

    private android.content.SharedPreferences streamPrefs() {
        return app.kynthos.stream.profiles.ProfilesManager.getInstance().getOverlayingSharedPreferences(this);
    }

    private static final String[] AUDIO_VALUES = {"2", "51", "71"};
    private static final String[] AUDIO_NAMES = {"Stereo", "Surround 5.1", "Surround 7.1"};

    private String audioName() {
        String v = streamPrefs().getString("list_audio_config", "2");
        for (int i = 0; i < AUDIO_VALUES.length; i++) if (AUDIO_VALUES[i].equals(v)) return AUDIO_NAMES[i];
        return AUDIO_NAMES[0];
    }

    private void renderSoundCard(LinearLayout body) {
        LinearLayout card = card(body, "Sound and vibration", null);
        LinearLayout rows = KynthosBlocks.rows(this);
        TextView audioVal = KynthosBlocks.value(this, SetBlocks.chevron(audioName()));
        KynthosBlocks.row(this, rows, "Audio", "Stereo suits phones. Surround is for a TV box with a soundbar.", audioVal)
                .setOnClickListener(v -> showAudioSheet());
        SetBlocks.toggleRow(this, rows, "Vibrate the phone when a game rumbles",
                streamPrefs().getBoolean("checkbox_vibrate_fallback", false),
                on -> streamPrefs().edit().putBoolean("checkbox_vibrate_fallback", on).apply());
        card.addView(rows, SubPage.top(this, 2f));
        cardNote(card, "On-screen controls are set in the stream: open the panel with Back and hold Gamepad.");
    }

    private void showAudioSheet() {
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, "Audio");
        String current = audioName();
        LinearLayout rows = KynthosBlocks.rows(this);
        for (int i = 0; i < AUDIO_VALUES.length; i++) {
            String value = AUDIO_VALUES[i];
            String name = AUDIO_NAMES[i];
            KynthosBlocks.row(this, rows, name, null, KynthosBlocks.value(this, name.equals(current) ? "✓" : "")).setOnClickListener(x -> {
                streamPrefs().edit().putString("list_audio_config", value).apply();
                d.dismiss();
                KynthosBlocks.toast(this, "Audio: " + name + ", from the next stream.");
                render();
            });
        }
        sheetBody.addView(rows, KynthosUi.matchWidth());
        d.show();
    }

    // ------------------------------------------------------------ Advanced Accordion

    private void renderAdvancedSection(LinearLayout body, String currentNet) {
        LinearLayout card = card(body, null, null);
        LinearLayout advHeader = new LinearLayout(this);
        advHeader.setOrientation(LinearLayout.VERTICAL);
        TextView advChevron = KynthosBlocks.value(this, advOpen ? "hide" : "›");
        LinearLayout advRow = KynthosBlocks.row(this, advHeader, "Advanced", "Auto learning, video format, HDR and more", advChevron);
        advRow.setOnClickListener(v -> {
            advOpen = !advOpen;
            render();
        });
        card.addView(advHeader, KynthosUi.matchWidth());

        if (!advOpen) return;

        LinearLayout advContent = new LinearLayout(this);
        advContent.setOrientation(LinearLayout.VERTICAL);

        LinearLayout toggles = KynthosBlocks.rows(this);
        SetBlocks.toggleRow(this, toggles, "Auto adapt inside profile", StreamQuality.isAuto(this), on -> {
            StreamQuality.setAuto(this, on);
            render();
        });

        KynthosBlocks.row(this, toggles, "Reset Auto learning", "Clears learned step-downs so profiles start at full limits.", KynthosBlocks.value(this, "›"))
                .setOnClickListener(v -> {
                    StreamChoice.resetAuto(this);
                    KynthosBlocks.toast(this, "Auto learning cleared.");
                    render();
                });

        TextView codecVal = KynthosBlocks.value(this, SetBlocks.chevron(codecName()));
        KynthosBlocks.row(this, toggles, "Video format", "Auto picks the best format this phone can decode.", codecVal)
                .setOnClickListener(v -> showCodecSheet());

        SetBlocks.toggleRow(this, toggles, "Full colour range", streamPrefs().getBoolean("checkbox_full_range", false),
                on -> streamPrefs().edit().putBoolean("checkbox_full_range", on).apply());

        SetBlocks.toggleRow(this, toggles, "HDR", streamPrefs().getBoolean("checkbox_enable_hdr", false),
                on -> streamPrefs().edit().putBoolean("checkbox_enable_hdr", on).apply());

        boolean home = "home".equals(currentNet);
        SetBlocks.toggleRow(this, toggles, "120 fps", StreamFps.isActive(this), on -> {
            if (!home && on) {
                KynthosBlocks.toast(this, "120 fps needs your home network.");
                render();
                return;
            }
            StreamFps.save(this, on ? StreamFps.HIGH_FPS : 0);
            render();
        });

        SetBlocks.toggleRow(this, toggles, "Reconnect by itself", StreamPrefs.reconnect(this),
                on -> StreamPrefs.setReconnect(this, on));

        TextView hudVal = KynthosBlocks.value(this, SetBlocks.chevron(StreamPrefs.pill(this) ? "Small pill" : "Off"));
        KynthosBlocks.row(this, toggles, "Stats on screen", null, hudVal).setOnClickListener(v -> showHudSheet(hudVal));

        advContent.addView(toggles, SubPage.top(this, 2f));

        LinearLayout foot = KynthosBlocks.rows(this);
        SetBlocks.nav(this, foot, "All settings", "124 settings", () -> startActivity(new Intent(this, StreamAllSettingsActivity.class)));
        SetBlocks.nav(this, foot, "Legacy engine settings", "", this::openLegacySettings);

        TextView resetAllBtn = KynthosBlocks.value(this, "›");
        LinearLayout resetRow = KynthosBlocks.row(this, foot, "Reset all stream settings", "Back to defaults", resetAllBtn);
        resetRow.setOnClickListener(v -> confirmResetAll());

        advContent.addView(foot, SubPage.top(this, 2.5f));
        card.addView(advContent, SubPage.top(this, 1f));
    }

    private void confirmResetAll() {
        KynthosBlocks.confirm(this, "Reset all stream settings?",
                "All screen profiles return to their defaults. Your paired PCs stay.",
                "Cancel", "Reset", () -> {
                    StreamChoice.resetAll(this);
                    BatterySaver.setTempDisabled(false);
                    KynthosBlocks.toast(this, "All stream settings reset.");
                    render();
                }).show();
    }

    // ------------------------------------------------------------ Helpers

    private LinearLayout card(LinearLayout body, String title, View right) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(PhoneTheme.isV79(this)
                ? KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, KynthosUi.RADIUS_OUTER, this)
                : KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, this));
        c.setPadding(KynthosUi.dp(this, 16), KynthosUi.dp(this, 14), KynthosUi.dp(this, 16), KynthosUi.dp(this, 16));
        if (title != null) {
            LinearLayout head = KynthosUi.row(this);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(KynthosUi.text(this, title, 15, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2), KynthosUi.grow());
            if (right != null) {
                ViewGroup.LayoutParams own = right.getLayoutParams();
                LinearLayout.LayoutParams rl = KynthosUi.wrap();
                if (own != null && own.width > 0) rl.width = own.width;
                if (own != null && own.height > 0) rl.height = own.height;
                head.addView(right, rl);
            }
            c.addView(head, KynthosUi.matchWidth());
        }
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(this, 12);
        body.addView(c, lp);
        return c;
    }

    private void cardNote(LinearLayout card, String text) {
        TextView t = KynthosUi.text(this, text, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 4);
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(this, 6);
        card.addView(t, lp);
    }

    private LinearLayout valueTile(String label, String value, float valueSp) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setBackground(KynthosUi.rounded(Color.argb(14, 255, 255, 255), KynthosUi.BORDER, KynthosUi.RADIUS_INNER, this));
        t.setPadding(KynthosUi.dp(this, 12), KynthosUi.dp(this, 10), KynthosUi.dp(this, 12), KynthosUi.dp(this, 10));
        t.addView(KynthosUi.text(this, label, 11, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1));
        TextView v = KynthosUi.text(this, value, valueSp, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2);
        LinearLayout.LayoutParams vp = KynthosUi.matchWidth();
        vp.topMargin = KynthosUi.dp(this, 2);
        t.addView(v, vp);
        return t;
    }

    private static final String[] CODEC_VALUES = {"auto", "forceh265", "neverh265", "forceav1"};
    private static final String[] CODEC_NAMES = {"Auto", "HEVC (H.265)", "H.264", "AV1 (experimental)"};

    private String codecName() {
        String v = streamPrefs().getString("video_format", "auto");
        for (int i = 0; i < CODEC_VALUES.length; i++) if (CODEC_VALUES[i].equals(v)) return CODEC_NAMES[i];
        return CODEC_NAMES[0];
    }

    private void showCodecSheet() {
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, "Video format");
        String current = codecName();
        LinearLayout rows = KynthosBlocks.rows(this);
        for (int i = 0; i < CODEC_VALUES.length; i++) {
            String value = CODEC_VALUES[i];
            String name = CODEC_NAMES[i];
            KynthosBlocks.row(this, rows, name, null, KynthosBlocks.value(this, name.equals(current) ? "✓" : "")).setOnClickListener(x -> {
                streamPrefs().edit().putString("video_format", value).apply();
                d.dismiss();
                KynthosBlocks.toast(this, "Video format: " + name + ", from the next stream.");
                render();
            });
        }
        sheetBody.addView(rows, KynthosUi.matchWidth());
        d.show();
    }

    private void showHudSheet(TextView target) {
        String[] opts = {"Off", "Small pill", "Detailed"};
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, "Stats on screen");
        LinearLayout rows = KynthosBlocks.rows(this);
        for (String o : opts) {
            KynthosBlocks.row(this, rows, o, null, null).setOnClickListener(x -> {
                target.setText(SetBlocks.chevron(o));
                d.dismiss();
                StreamPrefs.setPill(this, !"Off".equals(o));
                StreamPrefs.setPillExpanded(this, "Detailed".equals(o));
                KynthosBlocks.toast(this, "Stats on screen: " + o);
            });
        }
        sheetBody.addView(rows, KynthosUi.matchWidth());
        d.show();
    }

    private void openLegacySettings() {
        startActivity(new Intent(this, app.kynthos.stream.preferences.StreamSettings.class));
    }

    private static String capitalize(String text) {
        if (text == null || text.isEmpty()) return "";
        return text.substring(0, 1).toUpperCase(Locale.US) + text.substring(1);
    }
}
