package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.Call;

/**
 * Settings > (a PC) > Games: store switches, custom folders (Remove, Add folder which opens
 * the picker on the PC and waits with "Pick a folder on the PC."), Hidden finds with Undo,
 * and "Check for games". Built like {@link SetupHealthPage}.
 */
final class GamesPage {
    private static final long POLL_INTERVAL_MS = 4_000L;
    private static final long POLL_MAX_MS = 60_000L;
    private static final String MSG_UPDATE_PC = "Update Kynthos on the PC to see Games settings.";

    private final Activity a;
    private final LinearLayout body;
    private final KynthosApi api;
    private final String pcId;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private GameFinds.GamesSettings settings;
    private GameFinds.FoundState foundState;
    private boolean loaded;
    private boolean unsupported;
    private boolean loadFailed;

    private boolean scanning;
    private boolean pickerWaiting;
    private String pickerNotice;
    private boolean pickerNoticeIsWarning;
    private String scanNotice;

    private Call events;
    private int pollGeneration;
    private Runnable pendingPoll;
    private List<String> foldersBeforePicker = Collections.emptyList();

    GamesPage(Activity a, LinearLayout body, KynthosApi api, String pcId) {
        this.a = a;
        this.body = body;
        this.api = api;
        this.pcId = pcId;
        this.settings = GameFindsClient.lastSettings(pcId);
        this.foundState = GameFindsClient.lastFound(pcId);
        this.loaded = this.settings != null;
    }

    void refresh() {
        if (api == null) return;
        startEvents();
        if (pickerWaiting || scanning) return;
        KynthosTasks.runQuietWith(a, () -> {
            GameFinds.GamesSettings s = GameFindsClient.getSettings(api, pcId);
            GameFinds.FoundState f = null;
            if (s != null) {
                try {
                    f = GameFindsClient.getFound(api, pcId);
                } catch (Exception ignored) {
                    // Found state only supplies last_scan; settings still render without it.
                }
            }
            return new Object[]{s, f};
        }, r -> {
            loaded = true;
            GameFinds.GamesSettings s = (GameFinds.GamesSettings) r[0];
            GameFinds.FoundState f = (GameFinds.FoundState) r[1];
            if (s == null) {
                unsupported = true;
                loadFailed = false;
                settings = null;
            } else {
                unsupported = false;
                loadFailed = false;
                settings = s;
                if (f != null) {
                    foundState = f;
                    scanning = f.scanning;
                }
            }
            render();
        }, e -> {
            loaded = true;
            if (settings == null) {
                loadFailed = true;
                render();
            }
        });
    }

    void stop() {
        stopPolling();
        if (events != null) {
            events.cancel();
            events = null;
        }
    }

    private void startEvents() {
        if (api == null || events != null) return;
        events = api.openEvents((event, data) -> a.runOnUiThread(() -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            if ("discovery::settings".equals(event)) {
                GameFinds.GamesSettings s = GameFinds.parseGamesSettings(data);
                if (s != null) {
                    unsupported = false;
                    loadFailed = false;
                    settings = s;
                    GameFindsClient.rememberSettings(pcId, s);
                    if (pickerWaiting) {
                        pickerWaiting = false;
                        pickerNotice = null;
                        stopPollingIfIdle();
                    }
                    render();
                }
            } else if ("discovery::updated".equals(event)) {
                GameFinds.FoundState f = GameFinds.parseFoundState(data);
                if (f != null) {
                    foundState = f;
                    GameFindsClient.rememberFound(pcId, f);
                    if (!f.scanning && scanning) {
                        scanning = false;
                        scanNotice = scanFinishedText(f);
                        stopPollingIfIdle();
                    }
                    render();
                }
            }
        }));
    }

    void render() {
        body.removeAllViews();
        if (!loaded) {
            body.addView(SetBlocks.para(a, "Asking the PC..."), KynthosUi.matchWidth());
            return;
        }
        if (unsupported) {
            body.addView(SetBlocks.para(a, MSG_UPDATE_PC), KynthosUi.matchWidth());
            return;
        }
        if (settings == null) {
            String msg = loadFailed
                    ? "The PC is asleep, or not answering. Wake it to see Games settings."
                    : "Could not load Games settings.";
            body.addView(SetBlocks.para(a, msg), KynthosUi.matchWidth());
            TextView retry = KynthosBlocks.button(a, "Try again", false);
            retry.setOnClickListener(v -> {
                loaded = false;
                loadFailed = false;
                render();
                refresh();
            });
            body.addView(retry, SubPage.top(a, 3));
            KynthosMotion.pressAll(body);
            return;
        }

        body.addView(scanCard(), SubPage.top(a, 1));
        renderStoresSection();
        renderFoldersSection();
        renderHiddenSection();
        KynthosMotion.pressAll(body);
    }

    // ---------------------------------------------------------------- Check for games

    private View scanCard() {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.8f, a));
        int pad = KynthosBlocks.cqw(a, 3.6f);
        card.setPadding(pad, pad, pad, pad);

        card.addView(KynthosBlocks.text(a, "Find games on this PC", 4.1f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        String last = GameFinds.lastScanText(foundState);
        String subText = last.isEmpty() ? "Checks enabled stores and custom folders." : last;
        TextView sub = KynthosBlocks.text(a, subText, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        LinearLayout.LayoutParams slp = KynthosUi.matchWidth();
        slp.topMargin = KynthosBlocks.cqw(a, 0.8f);
        card.addView(sub, slp);

        if (!GameFinds.isBlank(scanNotice)) {
            card.addView(noticeBox(scanNotice, false), SubPage.top(a, 2.2f));
        }

        TextView checkBtn = KynthosBlocks.button(a, scanning ? "Checking..." : "Check for games", true);
        if (scanning) {
            checkBtn.setAlpha(0.55f);
            checkBtn.setEnabled(false);
        } else {
            checkBtn.setOnClickListener(v -> checkForGames());
        }
        card.addView(checkBtn, SubPage.top(a, 2.8f));
        return card;
    }

    // ---------------------------------------------------------------- Game stores

    private void renderStoresSection() {
        body.addView(SetBlocks.groupLabel(a, "Game stores"), KynthosUi.matchWidth());
        if (settings.stores == null || settings.stores.isEmpty()) {
            body.addView(SetBlocks.para(a, "No game stores reported by this PC."), KynthosUi.matchWidth());
            return;
        }
        LinearLayout rows = KynthosBlocks.rows(a);
        for (GameFinds.StoreRow store : settings.stores) {
            if (store == null || GameFinds.isBlank(store.id)) continue;
            String sub = GameFinds.storeSubtitle(store);
            LinearLayout row = KynthosBlocks.row(a, rows, GameFinds.storeRowName(store),
                    sub.isEmpty() ? null : sub,
                    KynthosBlocks.toggle(a, store.enabled, on -> toggleStore(store.id, on)));
            if (!store.installed) row.setAlpha(0.65f);
        }
        body.addView(rows, KynthosUi.matchWidth());
    }

    // ---------------------------------------------------------------- Custom folders

    private void renderFoldersSection() {
        body.addView(SetBlocks.groupLabel(a, "Custom folders"), KynthosUi.matchWidth());
        if (settings.folders != null && !settings.folders.isEmpty()) {
            LinearLayout rows = KynthosBlocks.rows(a);
            for (String folder : settings.folders) {
                if (GameFinds.isBlank(folder)) continue;
                TextView remove = actionLink("Remove", KynthosUi.DANGER, () -> removeFolder(folder));
                KynthosBlocks.row(a, rows, folder.trim(), null, remove);
            }
            body.addView(rows, KynthosUi.matchWidth());
        } else {
            body.addView(SetBlocks.para(a, "No custom folders added. Each game folder inside counts as a game."), KynthosUi.matchWidth());
        }

        if (!GameFinds.isBlank(pickerNotice)) {
            body.addView(noticeBox(pickerNotice, pickerNoticeIsWarning), SubPage.top(a, 2.2f));
        }

        TextView addBtn = KynthosBlocks.button(a, pickerWaiting ? "Waiting on PC..." : "Add folder", false);
        if (pickerWaiting) {
            addBtn.setAlpha(0.55f);
            addBtn.setEnabled(false);
        } else {
            addBtn.setOnClickListener(v -> addFolder());
        }
        body.addView(addBtn, SubPage.top(a, 2.6f));
    }

    // ---------------------------------------------------------------- Hidden finds

    private void renderHiddenSection() {
        body.addView(SetBlocks.groupLabel(a, "Hidden finds"), KynthosUi.matchWidth());
        if (settings.hidden == null || settings.hidden.isEmpty()) {
            body.addView(SetBlocks.para(a, "No hidden games. Games where you tap Never ask appear here."), KynthosUi.matchWidth());
            return;
        }
        LinearLayout rows = KynthosBlocks.rows(a);
        for (GameFinds.HiddenFind item : settings.hidden) {
            if (item == null || GameFinds.isBlank(item.id)) continue;
            String storeName = GameFinds.storeDisplayName(item.store);
            TextView undo = actionLink("Undo", KynthosUi.ACCENT, () -> restoreHidden(item));
            KynthosBlocks.row(a, rows, safe(item.title), storeName.isEmpty() ? null : storeName, undo);
        }
        body.addView(rows, KynthosUi.matchWidth());
    }

    // ---------------------------------------------------------------- Actions

    private void checkForGames() {
        if (scanning) return;
        scanning = true;
        scanNotice = null;
        render();
        KynthosTasks.runQuietWith(a, () -> GameFindsClient.scan(api), outcome -> {
            if (outcome.kind == GameFindsClient.ScanOutcome.Kind.UNSUPPORTED) {
                scanning = false;
                unsupported = true;
                settings = null;
                stopPolling();
                render();
            } else if (outcome.kind == GameFindsClient.ScanOutcome.Kind.ERROR) {
                scanning = false;
                KynthosBlocks.toast(a, outcome.message, NoticeLogic.Kind.ERROR, null, null);
                render();
            } else {
                startPolling();
            }
        }, e -> {
            scanning = false;
            KynthosTasks.toast(a, KynthosTasks.failureText(e));
            render();
        });
    }

    private void toggleStore(String storeId, boolean enabled) {
        KynthosTasks.run(a, () -> GameFindsClient.setStoreEnabled(api, pcId, storeId, enabled), updated -> {
            if (updated == null) {
                unsupported = true;
                settings = null;
            } else {
                settings = updated;
            }
            render();
        }, this::render);
    }

    private void removeFolder(String folder) {
        KynthosTasks.run(a, () -> GameFindsClient.removeFolder(api, pcId, folder), updated -> {
            if (updated == null) {
                unsupported = true;
                settings = null;
            } else {
                settings = updated;
            }
            render();
        }, this::render);
    }

    private void addFolder() {
        if (pickerWaiting) return;
        foldersBeforePicker = settings != null && settings.folders != null
                ? new ArrayList<>(settings.folders)
                : Collections.emptyList();
        pickerWaiting = true;
        pickerNotice = "Pick a folder on the PC.";
        pickerNoticeIsWarning = false;
        render();
        KynthosTasks.runQuietWith(a, () -> GameFindsClient.openFolderPicker(api), outcome -> {
            switch (outcome.kind) {
                case UNSUPPORTED:
                    pickerWaiting = false;
                    pickerNotice = null;
                    unsupported = true;
                    settings = null;
                    stopPolling();
                    render();
                    break;
                case ERROR:
                    pickerWaiting = false;
                    pickerNotice = outcome.message;
                    pickerNoticeIsWarning = true;
                    render();
                    break;
                case WAITING_ON_PC:
                default:
                    pickerWaiting = true;
                    pickerNotice = outcome.message;
                    pickerNoticeIsWarning = false;
                    startPolling();
                    render();
                    break;
            }
        }, e -> {
            pickerWaiting = false;
            pickerNotice = KynthosTasks.failureText(e);
            pickerNoticeIsWarning = true;
            render();
        });
    }

    private void restoreHidden(GameFinds.HiddenFind item) {
        KynthosTasks.run(a, () -> GameFindsClient.restoreHidden(api, pcId, item.id), updated -> {
            if (updated == null) {
                unsupported = true;
                settings = null;
            } else {
                settings = updated;
                KynthosTasks.toast(a, "Kynthos will ask about " + safe(item.title) + " again on the next check.");
            }
            render();
        });
    }

    // ---------------------------------------------------------------- Polling (202 waitingOnPc & scanning)

    private void startPolling() {
        stopPolling();
        final int gen = ++pollGeneration;
        final long deadlineMs = SystemClock.uptimeMillis() + POLL_MAX_MS;
        scheduleNextPoll(gen, deadlineMs);
    }

    private void scheduleNextPoll(int gen, long deadlineMs) {
        pendingPoll = () -> {
            if (gen != pollGeneration || a.isFinishing() || a.isDestroyed()) return;
            if (!pickerWaiting && !scanning) return;
            if (SystemClock.uptimeMillis() >= deadlineMs) {
                pickerWaiting = false;
                scanning = false;
                stopPolling();
                render();
                return;
            }
            KynthosTasks.runQuietWith(a, () -> {
                GameFinds.GamesSettings s = GameFindsClient.getSettings(api, pcId);
                GameFinds.FoundState f = scanning ? GameFindsClient.getFound(api, pcId) : null;
                return new Object[]{s, f};
            }, r -> {
                if (gen != pollGeneration) return;
                GameFinds.GamesSettings s = (GameFinds.GamesSettings) r[0];
                GameFinds.FoundState f = (GameFinds.FoundState) r[1];
                if (s == null) {
                    unsupported = true;
                    settings = null;
                    pickerWaiting = false;
                    scanning = false;
                    stopPolling();
                    render();
                    return;
                }
                settings = s;
                if (pickerWaiting && foldersChanged(s.folders)) {
                    pickerWaiting = false;
                    pickerNotice = null;
                }
                if (f != null) {
                    foundState = f;
                    if (scanning && !f.scanning) {
                        scanning = false;
                        scanNotice = scanFinishedText(f);
                    }
                }
                render();
                if ((pickerWaiting || scanning) && SystemClock.uptimeMillis() < deadlineMs) {
                    scheduleNextPoll(gen, deadlineMs);
                } else {
                    pickerWaiting = false;
                    scanning = false;
                    stopPolling();
                    render();
                }
            }, e -> {
                if (gen != pollGeneration) return;
                if ((pickerWaiting || scanning) && SystemClock.uptimeMillis() < deadlineMs) {
                    scheduleNextPoll(gen, deadlineMs);
                } else {
                    pickerWaiting = false;
                    scanning = false;
                    stopPolling();
                    render();
                }
            });
        };
        handler.postDelayed(pendingPoll, POLL_INTERVAL_MS);
    }

    private boolean foldersChanged(List<String> current) {
        List<String> now = current == null ? Collections.emptyList() : current;
        return !now.equals(foldersBeforePicker);
    }

    private void stopPollingIfIdle() {
        if (!pickerWaiting && !scanning) stopPolling();
    }

    private void stopPolling() {
        pollGeneration++;
        if (pendingPoll != null) {
            handler.removeCallbacks(pendingPoll);
            pendingPoll = null;
        }
    }

    // ---------------------------------------------------------------- UI helpers

    private TextView actionLink(String label, int color, Runnable onClick) {
        TextView t = KynthosBlocks.text(a, label, 3.2f, color, KynthosUi.Weight.SEMIBOLD);
        t.setSingleLine(true);
        t.setPadding(KynthosBlocks.cqw(a, 2.8f), KynthosBlocks.cqw(a, 1.4f), KynthosBlocks.cqw(a, 2.8f), KynthosBlocks.cqw(a, 1.4f));
        t.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 50, a));
        KynthosViews.focusable(t);
        t.setOnClickListener(v -> onClick.run());
        return t;
    }

    private View noticeBox(String message, boolean isWarning) {
        int fg = isWarning ? KynthosUi.WARN : KynthosUi.TEXT;
        int bg = isWarning ? KynthosUi.WARN_DIM : KynthosUi.ACCENT_DIM;
        int edge = isWarning
                ? Color.argb(77, Color.red(KynthosUi.WARN), Color.green(KynthosUi.WARN), Color.blue(KynthosUi.WARN))
                : Color.argb(77, Color.red(KynthosUi.ACCENT), Color.green(KynthosUi.ACCENT), Color.blue(KynthosUi.ACCENT));
        TextView note = KynthosBlocks.text(a, message, 3.2f, fg, KynthosUi.Weight.REGULAR);
        note.setLineSpacing(0, 1.25f);
        int np = KynthosBlocks.cqw(a, 2.8f);
        note.setPadding(np, np, np, np);
        note.setBackground(KynthosBlocks.shape(bg, edge, 2.4f, a));
        return note;
    }

    private static String scanFinishedText(GameFinds.FoundState f) {
        int count = GameFinds.validFinds(f).size();
        if (count == 0) return "No new games found.";
        if (count == 1) return "Found 1 new game on your PC.";
        return "Found " + count + " new games on your PC.";
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
