package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * The PC sub pages of round 57, one per {@link PcActivity} page: Live, Scaling and display, Files on the PC, and the
 * two older Settings pages (Streaming, Updates). Each draws into {@link #body} in the shared sub page frame
 * ({@link SubPage}); volume and mute live on the PC tab.
 */
final class PcPanel {
    /** The scaling segments, as in the prototype. */
    private static final int[] SCALES = {100, 125, 150, 175};
    private static final String[] SCALE_LABELS = {"100%", "125%", "150%", "175%"};
    private static final int FILES_SHOWN = 12;

    private final Activity a;
    private final KynthosApi api;
    /** Which category this page shows (PcActivity's page names). */
    private final String page;
    private final LinearLayout body;

    private KynthosApi.Status status;
    private KynthosApi.DisplayState display;
    private final PcLive live;
    private boolean unanswered;
    private PhoneWake phoneWake;

    PcPanel(Activity a, KynthosApi api, String page, PcLive.OnOpenDesktop desktop) {
        this.a = a;
        this.api = api;
        this.page = page;
        live = new PcLive(a, api, desktop);
        body = SubPage.body(a);
    }

    /** The page's content; the activity puts it in the sub page frame. */
    View view() {
        return body;
    }

    /** The live card polls only while its page is in front. */
    void setLive(boolean on) {
        live.setActive(on);
    }

    void refresh() {
        KynthosTasks.runQuietWith(a, () -> {
            Object[] r = new Object[2];
            r[0] = api.status();
            try { r[1] = api.display(); } catch (Exception ignored) { }
            return r;
        }, r -> {
            unanswered = false;
            status = (KynthosApi.Status) r[0];
            display = (KynthosApi.DisplayState) r[1];
            filesLoaded = false;
            render();
        }, e -> {
            unanswered = true;
            render();
        });
    }

    /** Stops a wake in progress (the page is being left). */
    void stopWake() {
        if (phoneWake != null) phoneWake.cancel();
    }

    private void render() {
        body.removeAllViews();
        if (unanswered && OfflinePages.needsPc(page)) {
            body.addView(offlineCard(), KynthosUi.matchWidth());
            return;
        }
        switch (page) {
            case PcActivity.LIVE:
                body.addView(live.view(), KynthosUi.matchWidth());
                body.addView(SubPage.para(a, "Stops updating when you leave this page."), SubPage.top(a, 3));
                break;
            case PcActivity.DISPLAY:
                if (display != null) displayRows();
                break;
            case PcActivity.FILES:
                filesRows();
                break;
            case PcActivity.STREAMING:
                streamingRows();
                break;
            default:
                updateRows();
                break;
        }
    }

    // ---------------------------------------------------------------- PC did not answer

    /** Round 17, 2c: one card with Wake my PC (only when waking is possible) and Try again. */
    private View offlineCard() {
        return StatePage.build(a, OfflinePages.pcPage(page, KynthosWake.canWake(a), KynthosWake.cannotWake(a)), act -> {
            if (act == KynthosPcState.Act.WAKE) wake();
            else refresh();
        });
    }

    /** The same wake as the Library tab: only on Wi-Fi or Ethernet; the page asks the PC again once it is ready. */
    private void wake() {
        String refusal = KynthosPcState.wakeRefusal(
                KynthosPcState.wakeAction(false, KynthosWake.canWake(a), KynthosWake.canReachForWake(a), KynthosWake.cannotWake(a)));
        KynthosConfig config = KynthosConfig.load(a);
        if (refusal != null || config == null) {
            PhoneWake.notice(a, refusal == null ? KynthosPcState.WAKE_NO_ADDRESS : refusal);
            return;
        }
        if (phoneWake == null) phoneWake = new PhoneWake(a, config);
        phoneWake.start(() -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            refresh();
        });
    }

    // ---------------------------------------------------------------- Files

    /** Request code for "Send a file" (KynthosActivity passes the result back). */
    static final int PICK_FILES = 7301;
    private java.util.List<KynthosApi.SharedFile> files;
    private boolean filesLoaded;

    /** Files on the PC: the shared folder's newest files (tap saves to Downloads, hold deletes), and Send a file. */
    private void filesRows() {
        body.addView(SubPage.para(a, "The PC's D:\\Shared folder. Tap to save to the phone; hold to delete."));
        if (!filesLoaded) {
            filesLoaded = true;
            KynthosTasks.run(a, () -> {
                try {
                    return api.sharedFiles();
                } catch (KynthosApi.ApiException e) {
                    return null; // an older Kynthos
                }
            }, list -> {
                files = list;
                render();
            });
        }
        if (files == null) {
            body.addView(KynthosBlocks.text(a, "Loading the shared folder...", 3.6f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR), SubPage.top(a, 4));
        } else if (files.isEmpty()) {
            TextView empty = KynthosBlocks.text(a, "Nothing shared yet. Use Send a file, or Send to PC in any app's share menu.", 3.6f,
                    KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, KynthosBlocks.cqw(a, 10), 0, KynthosBlocks.cqw(a, 10));
            body.addView(empty, KynthosUi.matchWidth());
        } else {
            for (int i = 0; i < Math.min(FILES_SHOWN, files.size()); i++) body.addView(fileRow(files.get(i)), KynthosUi.matchWidth());
        }
        TextView send = KynthosBlocks.button(a, "⇪ Send a file to the PC", false);
        send.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            a.startActivityForResult(pick, PICK_FILES);
        });
        body.addView(send, SubPage.top(a, 2.6f));
    }

    /** .file: a 9cqw icon tile, the name and a mono size, on a hairline. */
    private View fileRow(KynthosApi.SharedFile f) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = KynthosUi.row(a);
        row.setPadding(0, KynthosBlocks.cqw(a, 3), 0, KynthosBlocks.cqw(a, 3));
        TextView icon = KynthosBlocks.text(a, fileGlyph(f.name), 4f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(KynthosBlocks.shape(android.graphics.Color.argb(15, 255, 255, 255), 0, 2f, a));
        row.addView(icon, new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 9), KynthosBlocks.cqw(a, 9)));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(KynthosBlocks.text(a, f.name, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM));
        col.addView(KynthosBlocks.text(a, KynthosText.bytes(f.size_bytes) + (f.modified == null ? "" : " · " + Widgets.when(f.modified)),
                3f, KynthosUi.MUTED, KynthosUi.Weight.MONO));
        LinearLayout.LayoutParams cp = KynthosUi.grow();
        cp.setMarginStart(KynthosBlocks.cqw(a, 3));
        row.addView(col, cp);
        KynthosViews.focusable(row);
        row.setOnClickListener(v -> {
            KynthosTasks.toast(a, "Saving " + f.name + " to Downloads...");
            KynthosFiles.receive(a, api, f, (ok, failed, error) ->
                    KynthosTasks.toast(a, failed == 0 ? f.name + " is in Downloads" : "Could not save: " + error));
        });
        row.setOnLongClickListener(v -> {
            KynthosBlocks.confirm(a, "Delete " + f.name + "?", "It is removed from the PC's shared folder.", "Keep", "Delete", () ->
                    KynthosTasks.run(a, () -> { api.deleteSharedFile(f.name); return null; }, r -> {
                        filesLoaded = false;
                        render();
                    })).show();
            return true;
        });
        wrap.addView(row, KynthosUi.matchWidth());
        View line = new View(a);
        line.setBackgroundColor(KynthosBlocks.LINE);
        wrap.addView(line, new LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return wrap;
    }

    private static String fileGlyph(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        if (n.endsWith(".mp3") || n.endsWith(".wav") || n.endsWith(".flac") || n.endsWith(".m4a")) return "♫";
        return "▤";
    }

    /** The files picked for "Send a file". */
    void onFilesPicked(Intent data) {
        java.util.List<android.net.Uri> uris = new java.util.ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        KynthosTasks.toast(a, uris.size() == 1 ? "Sending to the PC..." : "Sending " + uris.size() + " files to the PC...");
        KynthosFiles.send(a, api, uris, null, (ok, failed, error) -> {
            KynthosTasks.toast(a, failed == 0 ? (ok == 1 ? "Sent to the PC" : ok + " files sent to the PC") : "Not sent: " + error);
            filesLoaded = false;
            render();
        });
    }

    // ---------------------------------------------------------------- Kynthos updates

    private KynthosApi.KynthosLatest latest;
    private boolean checked;

    /** Updates: "Kynthos on this phone", "Available", and Install the update (or Check again when up to date). */
    private void updateRows() {
        boolean newer = KynthosUpdate.isNewer(a, latest);
        if (!checked) {
            KynthosUpdate.latest(a, api, l -> {
                latest = l;
                checked = true;
                render();
            });
        }
        LinearLayout rows = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, rows, "Kynthos on this phone", null, mono(SettingsActivity.shortVersion(KynthosUpdate.installedVersionName(a))));
        String available = !checked ? "checking..." : latest == null ? "nothing on the PC" : newer ? latest.version_name : "up to date";
        TextView availableValue = mono(available);
        if (newer) availableValue.setTextColor(KynthosUi.WARN);
        KynthosBlocks.row(a, rows, "Available", null, availableValue);
        body.addView(rows, KynthosUi.matchWidth());
        TextView button = KynthosBlocks.button(a, newer ? "Install the update" : "Check again", newer);
        button.setOnClickListener(v -> {
            if (KynthosUpdate.isNewer(a, latest)) {
                KynthosUpdate.updateNow(a, api, latest);
            } else {
                checked = false;
                render();
            }
        });
        body.addView(button, SubPage.top(a, 2.6f));
        if (newer) {
            body.addView(SubPage.para(a, String.format(Locale.US, "Version %s is on the PC (%.0f MB).", latest.version_name,
                    latest.size_bytes / 1048576.0)), SubPage.top(a, 3));
        }
    }

    private TextView mono(String text) {
        return KynthosBlocks.value(a, text);
    }

    // ---------------------------------------------------------------- Display

    /** Scaling and display: scaling segments, the rules, the taskbar switch and the stream's screen layout. */
    private void displayRows() {
        KynthosApi.DisplayInfo d = display.displays == null || display.displays.isEmpty() ? null : display.displays.get(0);
        int selected = -1;
        if (d != null) {
            for (int i = 0; i < SCALES.length; i++) {
                if (SCALES[i] == d.scale) selected = i;
            }
        }
        LinearLayout rows = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, rows, "Windows scaling", d == null ? "no display on" : "current: " + d.width + "x" + d.height,
                KynthosBlocks.seg(a, SCALE_LABELS, selected, i -> setDisplay(SCALES[i], null)));
        KynthosBlocks.row(a, rows, "Scaling rules", "portrait 175%, landscape recommended", null).setOnClickListener(v -> showRules());
        KynthosBlocks.row(a, rows, "Taskbar always visible", null,
                KynthosBlocks.toggle(a, !display.taskbar_autohide, on -> setDisplay(null, on)));
        KynthosBlocks.row(a, rows, "Screen layout while streaming", "only the stream", null);
        body.addView(rows, KynthosUi.matchWidth());
        body.addView(SubPage.para(a, "Volume and mute sit on the PC tab itself, beside the heat."), SubPage.top(a, 3));
    }

    private void setDisplay(Integer scale, Boolean taskbarVisible) {
        KynthosTasks.run(a, () -> api.setDisplay(scale, taskbarVisible), s -> {
            display = s;
            render();
        });
    }

    /** The prototype's Scaling rules sheet: three rows. */
    private void showRules() {
        LinearLayout sheetBody = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(a, sheetBody);
        LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
        tp.bottomMargin = KynthosBlocks.cqw(a, 1.5f);
        sheetBody.addView(KynthosBlocks.text(a, "Scaling rules", 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), tp);
        LinearLayout rows = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, rows, "Portrait streams", null, mono("175%"));
        KynthosBlocks.row(a, rows, "Landscape streams", null, KynthosBlocks.value(a, "Windows recommended"));
        KynthosBlocks.row(a, rows, "1366x768", null, mono("100%"));
        sheetBody.addView(rows, KynthosUi.matchWidth());
        sheetBody.addView(SubPage.para(a, "The taskbar stays visible in portrait and goes back to how it was afterwards. "
                + "These rules run on the PC each time a stream starts."), SubPage.top(a, 3));
        d.show();
    }

    // ---------------------------------------------------------------- Streaming

    /** the stream engine's own screens, reached from here now that Kynthos is one app. */
    private void streamingRows() {
        if (KynthosConfig.hostPairMissing(a)) {
            // Set when first run was continued without connecting screen sharing: tap to finish it now.
            TextView notice = SubPage.para(a, "Screen sharing is not connected yet. Tap here to finish connecting.");
            KynthosViews.focusable(notice);
            notice.setOnClickListener(v -> a.startActivity(new Intent(a, SetupFinishActivity.class)));
            body.addView(notice, KynthosUi.matchWidth());
        }
        LinearLayout rows = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, rows, "PCs and pairing", null, KynthosBlocks.value(a, "›"))
                .setOnClickListener(v -> a.startActivity(new Intent(a, app.kynthos.stream.PcView.class)));
        KynthosBlocks.row(a, rows, "Stream settings", null, KynthosBlocks.value(a, "›"))
                .setOnClickListener(v -> a.startActivity(new Intent(a, app.kynthos.stream.preferences.StreamSettings.class)));
        body.addView(rows, SubPage.top(a, 2));
    }
}
