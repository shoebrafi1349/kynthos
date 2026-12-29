package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.stream.R;

/**
 * Settings, as in the round 57 prototype (SCREENS.settings): who this phone is, then Streaming, Look, Notifications,
 * TV remote and More, each a hairline group of rows with the value at the right. No tab bar: the Settings tree has
 * none. Every row opens a page built from {@link SetBlocks} or a bottom sheet.
 */
public class SettingsActivity extends Activity {
    private static final String[] WARN_LABELS = {"15%", "20%", "30%"};
    private static final int[] WARN_VALUES = {15, 20, 30};

    private TextView pairValue;
    private LinearLayout yourPcsRows;
    private TextView pcsSummaryValue;
    private String shownPaletteKey;
    private static String pendingSettingsToast;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        boolean onlyTv = OnlyTv.isOn(this);
        LinearLayout body = SetBlocks.body(this);
        KynthosConfig config = KynthosConfig.load(this);
        body.addView(SetBlocks.who(this, DeviceName.get(this),
                whoLine(config == null ? null : config.name, shortVersion(KynthosUpdate.installedVersionName(this)))), KynthosUi.matchWidth());
        // Only TV: no stream quality, no PC alerts, no tabs to go back to.
        if (!onlyTv) {
            yourPcsGroup(body);
            streamingGroup(body, config);
        }
        lookGroup(body);
        if (onlyTv) onlyTvNotifications(body);
        else notificationsGroup(body);
        tvRemoteGroup(body);
        moreGroup(body, onlyTv);
        if (!onlyTv) extraNotifications(body);
        // Quiet, at the very bottom.
        LinearLayout about = SetBlocks.group(this, body, "About");
        if (!onlyTv && !KynthosTv.isTv(this)) {
            SetBlocks.nav(this, about, "Report a problem", "", () -> ProblemReportActivity.open(this));
        }
        KynthosBlocks.row(this, about, "Support Kynthos", "UPI or GitHub Sponsors", KynthosBlocks.value(this, SetBlocks.chevron("")))
                .setOnClickListener(v -> SupportActivity.open(this));
        SetBlocks.nav(this, about, "Licences and credits", "", () -> CreditsSheet.open(this));
        SetBlocks.show(this, "Settings", body);
        if (pendingSettingsToast != null) {
            String msg = pendingSettingsToast;
            pendingSettingsToast = null;
            KynthosTasks.toast(this, msg);
        }
    }

    /** "paired with MY-LAPTOP · Kynthos 261110"; "not paired yet" without a PC. */
    static String whoLine(String pcName, String version) {
        String pc = pcName == null || pcName.trim().isEmpty() ? "not paired yet" : "paired with " + pcName.trim();
        return pc + " · Kynthos " + version;
    }

    /** The build tag after "kynthos." ("20.2.6-kynthos.261113.0003" gives "261113.0003"); anything else as it is. */
    static String shortVersion(String version) {
        if (version == null) return "";
        int at = version.indexOf("kynthos.");
        return at < 0 ? version : version.substring(at + "kynthos.".length());
    }

    // ---------------------------------------------------------------- Your PCs

    private void yourPcsGroup(LinearLayout body) {
        yourPcsRows = SetBlocks.group(this, body, "Your PCs");
        populateYourPcsRows();
    }

    private void populateYourPcsRows() {
        if (yourPcsRows == null) return;
        yourPcsRows.removeAllViews();
        View top = new View(this);
        top.setBackgroundColor(KynthosBlocks.LINE);
        yourPcsRows.addView(top, new LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1));
        for (KynthosPcs.Pc pc : KynthosPcs.list(this)) {
            TextView stateView = KynthosBlocks.value(this, SetBlocks.chevron("..."));
            LinearLayout row = KynthosBlocks.row(this, yourPcsRows, pc.name, null, stateView);
            row.setOnClickListener(v -> openPcSheet(pc));
            PcProbe.check(this, pc.id, (word, tone) -> {
                stateView.setText(SetBlocks.chevron(word));
                stateView.setTextColor(LaptopIsland.toneColor(tone));
            });
        }
        SetBlocks.nav(this, yourPcsRows, "Add a PC", "", () -> AddPcSheet.open(this));
        KynthosMotion.pressAll(yourPcsRows);
    }

    private void openPcSheet(KynthosPcs.Pc pc) {
        LinearLayout sheetBody = new LinearLayout(this);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, pc.name);
        LinearLayout rows = KynthosBlocks.rows(this);

        KynthosBlocks.row(this, rows, "Rename", null, KynthosBlocks.value(this, "›"))
                .setOnClickListener(v -> {
                    d.dismiss();
                    openRenameSheet(pc);
                });

        boolean isDef = pc.id.equals(KynthosPcs.defaultId(this));
        KynthosBlocks.row(this, rows, "Use by default", null, KynthosBlocks.value(this, isDef ? "default" : "›"))
                .setOnClickListener(v -> {
                    d.dismiss();
                    KynthosPcs.useByDefault(this, pc.id);
                    pendingSettingsToast = pc.name + " set as default";
                    recreate();
                });

        KynthosBlocks.row(this, rows, "Lights and waking", null, KynthosBlocks.value(this, SetBlocks.chevron("setup")))
                .setOnClickListener(v -> {
                    d.dismiss();
                    HardwareActivity.open(this, HardwareActivity.SETUP, pc.id);
                });

        if (!KynthosTv.isTv(this)) {
            KynthosBlocks.row(this, rows, "Setup and health", null,
                    KynthosBlocks.value(this, SetBlocks.chevron(SetupHealth.rowValue(SetupHealthClient.last(pc.id)))))
                    .setOnClickListener(v -> {
                        d.dismiss();
                        HardwareActivity.open(this, HardwareActivity.HEALTH, pc.id);
                    });
            KynthosBlocks.row(this, rows, "Games", null,
                    KynthosBlocks.value(this, SetBlocks.chevron("")))
                    .setOnClickListener(v -> {
                        d.dismiss();
                        HardwareActivity.open(this, HardwareActivity.GAMES, pc.id);
                    });
        }

        PcRemover.addRemoveRow(this, rows, () -> {
            d.dismiss();
            PcRemover.confirmRemovePc(this, pc, () -> {
                pendingSettingsToast = getString(R.string.kynthos_remove_pc_done, PcRemover.displayName(pc.name));
                recreate();
            });
        });

        sheetBody.addView(rows, KynthosUi.matchWidth());
        KynthosMotion.pressAll(rows);
        d.show();
    }

    private void openRenameSheet(KynthosPcs.Pc pc) {
        LinearLayout sheetBody = new LinearLayout(this);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, "Rename " + pc.name);
        android.widget.EditText input = SetBlocks.typebox(this, "PC name");
        input.setText(pc.name);
        input.setSelection(input.getText().length());
        LinearLayout.LayoutParams ip = KynthosUi.matchWidth();
        ip.topMargin = KynthosBlocks.cqw(this, 2f);
        sheetBody.addView(input, ip);

        TextView cancel = KynthosBlocks.button(this, "Cancel", false);
        cancel.setOnClickListener(v -> d.dismiss());
        TextView save = KynthosBlocks.button(this, "Save", true);
        save.setOnClickListener(v -> {
            String next = input.getText().toString().trim();
            if (next.isEmpty()) {
                KynthosTasks.toast(this, "Enter a name");
                return;
            }
            if (KynthosPcs.rename(this, pc.id, next)) {
                d.dismiss();
                pendingSettingsToast = "Renamed to " + next;
                recreate();
            }
        });
        LinearLayout split = SubPage.split(this, cancel, save);
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.topMargin = KynthosBlocks.cqw(this, 4f);
        sheetBody.addView(split, sp);
        KynthosMotion.pressAll(split);
        d.show();
        input.requestFocus();
    }

    // ---------------------------------------------------------------- Streaming

    private void streamingGroup(LinearLayout body, KynthosConfig config) {
        LinearLayout rows = SetBlocks.group(this, body, "Streaming");
        SetBlocks.nav(this, rows, "Stream quality", StreamQualityActivity.summaryShort(this),
                () -> StreamQualityActivity.open(this));
        pcsSummaryValue = SetBlocks.nav(this, rows, "PCs and pairing",
                PcsLogic.pcsSummary(KynthosPcs.list(this).size()),
                () -> startActivity(new Intent(this, PcsActivity.class)));
        SetBlocks.nav(this, rows, "Controllers", PhoneControllersActivity.summary(this),
                () -> startActivity(new Intent(this, PhoneControllersActivity.class)));
    }

    // ---------------------------------------------------------------- Look

    private void lookGroup(LinearLayout body) {
        LinearLayout rows = SetBlocks.group(this, body, "Look");
        KynthosBlocks.row(this, rows, "PC status on Play", "Where the PC's state shows", KynthosBlocks.seg(this,
                new String[]{"Top island", "PC ring"}, LaptopIsland.useIsland(this) ? 0 : 1,
                i -> {
                    LaptopIsland.setUseIsland(this, i == 0);
                    recreate();
                }));
        if (PhoneTheme.isV79(this)) {
            shownPaletteKey = PhoneTheme.palette(this).key;
            SetBlocks.nav(this, rows, "Colours and icon", PhoneTheme.palette(this).name,
                    () -> startActivity(new Intent(this, LookActivity.class)));
            SetBlocks.toggleRow(this, rows, "Old look", false, on -> {
                PhoneTheme.setV79(this, false);
                PhoneTheme.ensure(this);
                recreate();
            });
            return;
        }
        SetBlocks.toggleRow(this, rows, "New look (Kynthos)", false, on -> {
            PhoneTheme.setV79(this, true);
            PhoneTheme.ensure(this);
            recreate();
        });
        LinearLayout dots = new LinearLayout(this);
        String current = PhoneTheme.key(this);
        for (int i = 0; i < KynthosLook.OLD_THEMES.length; i++) {
            KynthosLook.Theme t = KynthosLook.OLD_THEMES[i];
            View dot = new View(this);
            dot.setBackground(dot(t.accent, t.key.equals(current)));
            dot.setContentDescription(t.name);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(this, 6f), KynthosBlocks.cqw(this, 6f));
            if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(this, 1.8f));
            KynthosViews.focusable(dot);
            dot.setOnClickListener(v -> {
                if (!t.key.equals(PhoneTheme.key(this))) PhoneTheme.choose(this, t.key, 0);
            });
            dots.addView(dot, lp);
        }
        KynthosBlocks.row(this, rows, "Theme", null, dots);
        boolean custom = PhoneTheme.CUSTOM.equals(current);
        SetBlocks.nav(this, rows, "Custom theme", custom ? "in use" : "make your own", this::customSheet);
    }

    /** .themes i: a 6cqw round dot in the theme's accent, ringed in white when it is the one in use. */
    private GradientDrawable dot(int color, boolean on) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(Math.max(2, KynthosBlocks.cqw(this, 0.5f)), on ? Color.WHITE : Color.TRANSPARENT);
        return d;
    }

    /** The prototype's Custom theme sheet: pick an accent, then Create. */
    private void customSheet() {
        LinearLayout sheetBody = new LinearLayout(this);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, "Custom theme");
        sheetBody.addView(SetBlocks.para(this, "Pick an accent and a second colour; the app icon follows."),
                KynthosUi.matchWidth());
        int[] chosen = {PhoneTheme.CUSTOM.equals(PhoneTheme.key(this)) ? PhoneTheme.customAccent(this) : PhoneTheme.CUSTOM_ACCENTS[0]};
        LinearLayout swatches = new LinearLayout(this);
        View[] views = new View[PhoneTheme.CUSTOM_ACCENTS.length];
        Runnable paint = () -> {
            for (int i = 0; i < views.length; i++) {
                int accent = PhoneTheme.CUSTOM_ACCENTS[i];
                views[i].setBackground(dot(accent, accent == chosen[0]));
            }
        };
        for (int i = 0; i < views.length; i++) {
            int accent = PhoneTheme.CUSTOM_ACCENTS[i];
            views[i] = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(this, 6f), KynthosBlocks.cqw(this, 6f));
            if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(this, 3f));
            KynthosViews.focusable(views[i]);
            views[i].setOnClickListener(v -> {
                chosen[0] = accent;
                paint.run();
            });
            swatches.addView(views[i], lp);
        }
        paint.run();
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.topMargin = KynthosBlocks.cqw(this, 3f);
        sheetBody.addView(swatches, sp);
        TextView create = KynthosBlocks.button(this, "Create", true);
        create.setOnClickListener(v -> {
            d.dismiss();
            PhoneTheme.choose(this, PhoneTheme.CUSTOM, chosen[0]);
        });
        LinearLayout.LayoutParams cp = KynthosUi.matchWidth();
        cp.topMargin = KynthosBlocks.cqw(this, 4f);
        sheetBody.addView(create, cp);
        d.show();
    }

    // ---------------------------------------------------------------- Notifications

    private void notificationsGroup(LinearLayout body) {
        LinearLayout rows = SetBlocks.group(this, body, "Notifications");
        SetBlocks.toggleRow(this, rows, "Messages from the PC", KynthosAlerts.wants(this, KynthosAlerts.ALERT_DOWNLOADS),
                on -> KynthosAlerts.setWants(this, KynthosAlerts.ALERT_DOWNLOADS, on));
        SetBlocks.toggleRow(this, rows, "Kynthos updates", OnlyTv.wantsUpdateNotice(this),
                on -> OnlyTv.setWantsUpdateNotice(this, on));
        SetBlocks.toggleRow(this, rows, getString(R.string.kynthos_notify_pc_hot), KynthosAlerts.wants(this, KynthosAlerts.ALERT_HEAT),
                on -> KynthosAlerts.setWants(this, KynthosAlerts.ALERT_HEAT, on));
        int selected = -1;
        for (int i = 0; i < WARN_VALUES.length; i++) if (WARN_VALUES[i] == PowerPrefs.percent(this)) selected = i;
        KynthosBlocks.row(this, rows, "Warn when the battery is under", null,
                KynthosBlocks.seg(this, WARN_LABELS, selected, i -> {
                    PowerPrefs.setPercent(this, WARN_VALUES[i]);
                    recreate();
                }));
        // Instant alerts while you are away.
        SetBlocks.toggleRow(this, rows, "Stay connected for instant alerts", StayConnected.isOn(this), on -> {
            if (on) askForNotifications();
            StayConnected.setOn(this, on);
        });
    }

    /** The stream warning is not in the prototype's Notifications group; it waits behind one row at the end. */
    private void extraNotifications(LinearLayout body) {
        LinearLayout extra = SetBlocks.more(this, body, "More details");
        LinearLayout rows = SetBlocks.group(this, extra, "Notifications");
        KynthosBlocks.row(this, rows, "Warnings during a stream", "when the PC loses its charger or runs low", KynthosBlocks.toggle(this,
                PowerPrefs.enabled(this), on -> {
                    if (on) askForNotifications();
                    PowerPrefs.setEnabled(this, on);
                }));
    }

    /** Only TV keeps one notification: that a new version of the app is ready. */
    private void onlyTvNotifications(LinearLayout body) {
        LinearLayout rows = SetBlocks.group(this, body, "Notifications");
        SetBlocks.toggleRow(this, rows, "Kynthos updates", OnlyTv.wantsUpdateNotice(this),
                on -> OnlyTv.setWantsUpdateNotice(this, on));
    }

    private void askForNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    // ---------------------------------------------------------------- TV remote

    private void tvRemoteGroup(LinearLayout body) {
        LinearLayout rows = SetBlocks.group(this, body, "TV remote");
        RemoteFeel feel = new RemoteFeel(this);
        // Round 90: while no TV is paired, the same steps as the Home card (also after the card was closed).
        if (!TvPaired.isPaired(this)) {
            SetBlocks.nav(this, rows, "Connect a TV", "", () -> ConnectTvSheet.open(this, this::recreate, null));
        }
        // Round 69: a way back to the set up screen at any time, also after the TV forgot this phone.
        pairValue = SetBlocks.nav(this, rows, PAIR_ROW, pairWord(GoogleRemoteIdentity.of(this).isPaired(), null),
                () -> ConnectTvSheet.open(this, this::refreshPairRow, null));
        SetBlocks.nav(this, rows, "Remote feel", "", () -> RemoteFeelSheet.open(this, feel, rows, null));
    }

    static final String PAIR_ROW = "Pair with the TV";

    /**
     * The value beside "Pair with the TV": "set up" before the first pairing, "pair again" when the TV turned the
     * phone down, otherwise "paired" (also while the TV is off or out of reach). Pure.
     */
    static String pairWord(boolean paired, TvRemote.State state) {
        if (!paired) return "set up";
        return state == TvRemote.State.UNKNOWN ? "pair again" : "paired";
    }

    /** Asks the TV (home path only) whether it still knows the phone and updates the row's value. */
    private void refreshPairRow() {
        if (pairValue == null) return;
        boolean paired = GoogleRemoteIdentity.of(this).isPaired();
        pairValue.setText(SetBlocks.chevron(pairWord(paired, null)));
        if (!paired) return;
        new GoogleRemote(this).status((status, problem) -> {
            if (status == null || isFinishing() || isDestroyed()) return;
            pairValue.setText(SetBlocks.chevron(pairWord(true, status.state)));
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (shownPaletteKey != null && !shownPaletteKey.equals(PhoneTheme.palette(this).key)) {
            recreate();
            return;
        }
        String addedMsg = AddPcHelper.consumePendingAddedToast();
        if (addedMsg != null) KynthosTasks.toast(this, addedMsg);
        if (yourPcsRows != null) {
            populateYourPcsRows();
        }
        if (pcsSummaryValue != null) {
            pcsSummaryValue.setText(SetBlocks.chevron(PcsLogic.pcsSummary(KynthosPcs.list(this).size())));
        }
        refreshPairRow();
    }

    // ---------------------------------------------------------------- More

    private void moreGroup(LinearLayout body, boolean onlyTv) {
        LinearLayout rows = SetBlocks.group(this, body, "More");
        SetBlocks.nav(this, rows, "Only TV mode", onlyTv ? "on" : "off", () -> startActivity(new Intent(this, OnlyTvModeActivity.class)));
        if (onlyTv) return;
        TextView hidden = SetBlocks.nav(this, rows, MenuMap.label(MenuMap.Entry.HIDDEN_GAMES), "",
                () -> HiddenGamesActivity.open(this));
        fillHiddenCount(hidden);
        TextView updates = SetBlocks.nav(this, rows, "Updates", "", () -> PcActivity.openFromSettings(this, PcActivity.UPDATES));
        KynthosConfig config = KynthosConfig.load(this);
        if (config != null) {
            KynthosUpdate.latest(this, new KynthosApi(config), l -> {
                if (!KynthosUpdate.isNewer(this, l)) return;
                updates.setTextColor(KynthosUi.WARN);
                updates.setText(SetBlocks.chevron("new version"));
            });
        }
        body.addView(SetBlocks.para(this, "Home-screen widgets keep their own setup: long-press the phone's home screen, add a Kynthos widget."),
                KynthosUi.matchWidth());
    }

    /** Puts how many games are hidden beside the Hidden games row once the PC says; stays blank when it cannot. */
    private void fillHiddenCount(TextView hint) {
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) return;
        KynthosApi api = new KynthosApi(config);
        KynthosTasks.<Integer>run(this, () -> {
            try {
                return HiddenGames.fromPc(api.hiddenGames()).size();
            } catch (Exception e) {
                return -1;
            }
        }, n -> {
            if (n >= 0) hint.setText(SetBlocks.chevron(n + " hidden"));
        });
    }
}
