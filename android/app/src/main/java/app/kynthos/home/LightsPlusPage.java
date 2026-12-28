package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

import okhttp3.Call;

/**
 * The 5-tab Lights Plus experience (Now, Profiles, Schedules, Games, Signals) hosted by
 * {@link HardwareActivity} when the PC supports {@code /pc/lights/state}.
 */
final class LightsPlusPage {
    private static final String[] TABS = {"Now", "Profiles", "Schedules", "Games", "Signals"};

    private final Activity a;
    private final LinearLayout body;
    private final KynthosApi api;
    private final String pcId;
    private final boolean laptop;
    private final LightsLookSender lookSender;

    private LightsModels.LightsState state;
    private LightsModels.LightsState deferredState;
    private boolean loaded;
    private boolean loadFailed;
    private String error;
    private int activeTab;
    private int prevTab;
    private int dragging;

    private List<KynthosApi.LibraryEntry> library;
    private boolean libraryLoading;
    private Call events;

    LightsPlusPage(Activity a, LinearLayout body, KynthosApi api, String pcId, boolean laptop) {
        this.a = a;
        this.body = body;
        this.api = api;
        this.pcId = pcId;
        this.laptop = laptop;
        this.state = LightsClient.last(pcId);
        this.loaded = this.state != null;
        this.lookSender = new LightsLookSender(a, api, pcId,
                next -> {
                    error = null;
                    if (next != null) applyState(next);
                },
                e -> {
                    error = KynthosTasks.failureText(e);
                    render();
                });
    }

    void applyInitialState(LightsModels.LightsState s) {
        this.state = s;
        this.loaded = true;
        this.loadFailed = false;
        render();
        startEvents();
    }

    void refresh() {
        if (api == null) return;
        startEvents();
        boolean sendSeen = LightsSignalLogic.shouldSendSeen(LightsSignalLogic.FetchReason.REFRESH, true);
        KynthosTasks.runQuietWith(a, () -> LightsClient.getState(api, pcId, sendSeen), res -> {
            loaded = true;
            if (res != null && res.kind == LightsClient.StateResult.Kind.OK) {
                loadFailed = false;
                applyState(res.state);
            }
        }, e -> {
            loaded = true;
            if (state == null) {
                loadFailed = true;
                render();
            }
        });
    }

    void stop() {
        lookSender.stop();
        if (events != null) {
            events.cancel();
            events = null;
        }
    }

    private void startEvents() {
        if (api == null || events != null) return;
        events = api.openEvents((event, data) -> a.runOnUiThread(() -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            if ("lights::changed".equals(event)) {
                LightsModels.LightsState next = LightsModels.parseState(data);
                if (next != null) {
                    LightsClient.remember(pcId, next);
                    applyState(next);
                }
            }
        }));
    }

    private void applyState(LightsModels.LightsState next) {
        if (dragging > 0) {
            deferredState = next;
            return;
        }
        state = next;
        deferredState = null;
        render();
    }

    void render() {
        body.removeAllViews();
        if (!loaded) {
            body.addView(SetBlocks.para(a, "Asking the PC..."), KynthosUi.matchWidth());
            return;
        }
        if (state == null) {
            String msg = loadFailed
                    ? "The PC is asleep, or not answering. Wake it to control its lights."
                    : "Could not load lights.";
            body.addView(SetBlocks.para(a, msg), KynthosUi.matchWidth());
            TextView retry = KynthosBlocks.button(a, "Try again", false);
            retry.setMinHeight(KynthosUi.dp(a, 48));
            retry.setOnClickListener(v -> {
                loaded = false;
                loadFailed = false;
                render();
                refresh();
            });
            body.addView(retry, SubPage.top(a, 3f));
            KynthosMotion.pressAll(body);
            return;
        }

        if (error != null) {
            body.addView(errorBanner(error), SubPage.top(a, 1f));
        }

        if (!state.openrgb_installed) {
            body.addView(openRgbMissingCard(), SubPage.top(a, 1.5f));
            KynthosMotion.pressAll(body);
            return;
        }

        if (!state.available) {
            body.addView(SetBlocks.para(a, "There are no lights Kynthos can control on this PC."), KynthosUi.matchWidth());
            TextView check = KynthosBlocks.button(a, "Open Setup and health", false);
            check.setMinHeight(KynthosUi.dp(a, 48));
            check.setOnClickListener(v -> HardwareActivity.open(a, HardwareActivity.HEALTH, pcId));
            body.addView(check, SubPage.top(a, 3f));
            KynthosMotion.pressAll(body);
            return;
        }

        if (!"kynthos".equals(state.owner)) {
            renderVendorSetup();
            KynthosMotion.pressAll(body);
            return;
        }

        body.addView(tabBar(), SubPage.top(a, 0.5f));
        LinearLayout tabContent = new LinearLayout(a);
        tabContent.setOrientation(LinearLayout.VERTICAL);
        body.addView(tabContent, SubPage.top(a, 2f));

        switch (activeTab) {
            case 0:
                LightsNowTab.render(a, tabContent, state, nowHost);
                break;
            case 1:
                LightsProfilesTab.render(a, tabContent, state, profilesHost);
                break;
            case 2:
                LightsSchedulesTab.render(a, tabContent, api, state, schedulesHost);
                break;
            case 3:
                ensureLibraryLoaded();
                LightsGamesTab.render(a, tabContent, state, library, libraryLoading, gamesHost);
                break;
            case 4:
                LightsSignalsTab.render(a, tabContent, state, signalsHost);
                break;
            default:
                LightsNowTab.render(a, tabContent, state, nowHost);
                break;
        }

        if (activeTab != prevTab) {
            KynthosMotion.slideIn(tabContent, activeTab > prevTab);
            prevTab = activeTab;
        }
        KynthosMotion.pressAll(body);
    }

    private View tabBar() {
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = KynthosUi.row(a);
        row.setBackground(KynthosUi.rounded(Color.argb(15, 255, 255, 255), KynthosUi.BORDER, 99, a));
        int p = KynthosBlocks.cqw(a, 0.8f);
        row.setPadding(p, p, p, p);

        for (int i = 0; i < TABS.length; i++) {
            int idx = i;
            boolean selected = i == activeTab;
            TextView t = KynthosBlocks.text(a, TABS[i], 3.2f, selected ? KynthosUi.ON_ACCENT : KynthosUi.MUTED,
                    selected ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.MEDIUM);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setMinHeight(KynthosUi.dp(a, 48));
            t.setPadding(KynthosBlocks.cqw(a, 3.2f), 0, KynthosBlocks.cqw(a, 3.2f), 0);
            if (selected) {
                t.setBackground(KynthosUi.rounded(KynthosUi.ACCENT, 0, 99, a));
            }
            KynthosViews.focusable(t);
            t.setOnClickListener(v -> {
                if (activeTab == idx) return;
                prevTab = activeTab;
                activeTab = idx;
                render();
            });
            row.addView(t, KynthosUi.wrap());
        }
        scroll.addView(row);
        return scroll;
    }

    private View errorBanner(String text) {
        TextView t = KynthosBlocks.text(a, text, 3.3f, KynthosUi.DANGER, KynthosUi.Weight.REGULAR);
        int p = KynthosBlocks.cqw(a, 3.2f);
        t.setPadding(p, p, p, p);
        t.setBackground(KynthosBlocks.shape(KynthosUi.DANGER_DIM, Color.TRANSPARENT, 3f, a));
        return t;
    }

    private View openRgbMissingCard() {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosUi.WARN, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.6f);
        card.setPadding(p, p, p, p);
        card.addView(KynthosBlocks.text(a, "OpenRGB is needed for lights", 4.2f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        card.addView(SetBlocks.para(a,
                "Kynthos uses OpenRGB to control your PC's lights. Open Setup and health to install or check it."),
                SubPage.top(a, 1.5f));
        TextView btn = KynthosBlocks.button(a, "Open Setup and health", true);
        btn.setMinHeight(KynthosUi.dp(a, 48));
        btn.setOnClickListener(v -> HardwareActivity.open(a, HardwareActivity.HEALTH, pcId));
        card.addView(btn, SubPage.top(a, 2.5f));
        return card;
    }

    private void renderVendorSetup() {
        LinearLayout banner = new LinearLayout(a);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setBackground(KynthosBlocks.shape(Color.parseColor("#231A2C"), Color.parseColor("#4A2F5A"), 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.2f);
        banner.setPadding(p, p, p, p);
        banner.addView(KynthosBlocks.text(a, "One-time setup", 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        banner.addView(KynthosBlocks.text(a,
                "Another app is running the lights now. Kynthos can take them over; you can hand them back any time.",
                3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        body.addView(banner, SubPage.top(a, 1f));

        TextView take = KynthosBlocks.button(a, "Let Kynthos control the lights", true);
        take.setMinHeight(KynthosUi.dp(a, 48));
        take.setOnClickListener(v -> KynthosTasks.run(a,
                () -> {
                    HardwareClient.post(api, pcId, laptop, "/pc/lights/takeover", null);
                    return LightsClient.getState(api, pcId);
                },
                res -> {
                    if (res != null && res.kind == LightsClient.StateResult.Kind.OK) {
                        applyState(res.state);
                    }
                }));
        body.addView(take, SubPage.top(a, 3.5f));
        body.addView(SetBlocks.para(a,
                "This runs on the PC once (it may ask Windows for permission there). After that every option works from your phone."),
                SubPage.top(a, 2f));
    }

    private void ensureLibraryLoaded() {
        if (library != null || libraryLoading) return;
        libraryLoading = true;
        List<KynthosApi.LibraryEntry> cached = PcMemory.savedLibrary(a);
        if (cached != null && !cached.isEmpty()) library = cached;
        KynthosTasks.runQuietWith(a, () -> api.optional().library(), list -> {
            libraryLoading = false;
            library = list;
            if (activeTab == 3) render();
        }, err -> {
            libraryLoading = false;
            if (activeTab == 3) render();
        });
    }

    private void runAction(KynthosTasks.Work<LightsModels.LightsState> work) {
        runAction(work, null);
    }

    private void runAction(KynthosTasks.Work<LightsModels.LightsState> work, String successToast) {
        lookSender.cancelAndBumpGeneration();
        KynthosTasks.runQuietWith(a, work, next -> {
            error = null;
            if (successToast != null && !successToast.isEmpty()) KynthosBlocks.toast(a, successToast);
            if (next != null) applyState(next);
        }, e -> {
            error = KynthosTasks.failureText(e);
            render();
        });
    }

    // ---------------------------------------------------------------- Tab hosts

    private final LightsNowTab.Host nowHost = new LightsNowTab.Host() {
        @Override
        public void setMasterOn(boolean on) {
            runAction(() -> LightsClient.setLights(api, pcId, null, on));
        }

        @Override
        public void setLook(LightsModels.Look look, boolean throttle, boolean done) {
            lookSender.sendLook(look, throttle, done);
        }

        @Override
        public void discardLook(LightsModels.LightsState previousState, LightsModels.Look previousLook) {
            lookSender.restore(previousState, previousLook);
        }

        @Override
        public void setDragging(boolean done) {
            if (!done) {
                dragging = Math.max(dragging, 1);
                return;
            }
            dragging = 0;
            if (deferredState != null) applyState(deferredState);
        }

        @Override
        public void resumeSchedule() {
            runAction(() -> LightsClient.resume(api, pcId), "Back on schedule");
        }

        @Override
        public void applyProfile(String profileId) {
            runAction(() -> LightsClient.applyProfile(api, pcId, profileId));
        }

        @Override
        public void turnOffScreenMatch() {
            runAction(() -> LightsClient.setScreenMatch(api, pcId, false));
        }

        @Override
        public void findPart(LightsModels.LightsPartInfo part) {
            String name = LightsPlusLogic.partDisplayName(part);
            runAction(() -> LightsClient.findPart(api, pcId, part.id),
                    "Blinking " + name + " white for 3 seconds");
        }

        @Override
        public void renamePart(LightsModels.LightsPartInfo part, String newName) {
            runAction(() -> LightsClient.setPart(api, pcId, part.id, newName, null), "Name saved");
        }

        @Override
        public void setPartHidden(LightsModels.LightsPartInfo part, boolean hidden) {
            runAction(() -> LightsClient.setPart(api, pcId, part.id, null, hidden));
        }

        @Override
        public void giveBack() {
            KynthosTasks.run(a, () -> {
                HardwareClient.post(api, pcId, laptop, "/pc/lights/handback", null);
                return LightsClient.getState(api, pcId);
            }, res -> {
                if (res != null && res.kind == LightsClient.StateResult.Kind.OK) {
                    applyState(res.state);
                }
            });
        }

        @Override
        public void dismissSignal() {
            runAction(() -> LightsClient.dismissSignal(api, pcId));
        }
    };

    private final LightsProfilesTab.Host profilesHost = new LightsProfilesTab.Host() {
        @Override
        public void onApply(String profileId) {
            runAction(() -> LightsClient.applyProfile(api, pcId, profileId));
        }

        @Override
        public void onSetDefault(String profileId) {
            runAction(() -> LightsClient.setDefaultProfile(api, pcId, profileId), "Default profile updated");
        }

        @Override
        public void onCreate(String name, LightsModels.Look look, LightsModels.LightsState restoreFrom) {
            runAction(() -> {
                if (restoreFrom != null) LightsLookSender.restoreSync(api, pcId, restoreFrom, null);
                return LightsClient.createProfile(api, pcId, name, look);
            }, "Profile created");
        }

        @Override
        public void onUpdate(String id, String name, LightsModels.Look look, LightsModels.LightsState restoreFrom) {
            runAction(() -> {
                if (restoreFrom != null) LightsLookSender.restoreSync(api, pcId, restoreFrom, null);
                return LightsClient.updateProfile(api, pcId, id, name, look);
            }, "Profile saved");
        }

        @Override
        public void onDuplicate(String id, LightsModels.LightsState restoreFrom) {
            runAction(() -> {
                if (restoreFrom != null) LightsLookSender.restoreSync(api, pcId, restoreFrom, null);
                return LightsClient.duplicateProfile(api, pcId, id);
            }, "Profile duplicated");
        }

        @Override
        public void onDelete(String id, LightsModels.LightsState restoreFrom) {
            runAction(() -> {
                if (restoreFrom != null) LightsLookSender.restoreSync(api, pcId, restoreFrom, null);
                return LightsClient.deleteProfile(api, pcId, id);
            }, "Profile deleted");
        }

        @Override
        public void onPreviewLook(LightsModels.Look look, boolean throttle, boolean done) {
            lookSender.sendLook(look, throttle, done);
        }

        @Override
        public void onDiscardPreview(LightsModels.LightsState previousState) {
            lookSender.restore(previousState, null);
        }
    };

    private final LightsSchedulesTab.Host schedulesHost = new LightsSchedulesTab.Host() {
        @Override
        public void onPauseAll(boolean paused) {
            runAction(() -> LightsClient.pauseSchedules(api, pcId, paused));
        }

        @Override
        public void onPickCity(LightsModels.City city) {
            runAction(() -> LightsClient.setDaylight(api, pcId, city.id), "Daylight city set to " + city.name);
        }

        @Override
        public void onCreateSchedule(LightsModels.Schedule s) {
            runAction(() -> LightsClient.createSchedule(api, pcId, s), "Schedule created");
        }

        @Override
        public void onUpdateSchedule(String id, LightsModels.Schedule s) {
            runAction(() -> LightsClient.updateSchedule(api, pcId, id, s), "Schedule saved");
        }

        @Override
        public void onDeleteSchedule(String id) {
            runAction(() -> LightsClient.deleteSchedule(api, pcId, id), "Schedule deleted");
        }

        @Override
        public void onReorderSchedules(List<String> ids) {
            runAction(() -> LightsClient.reorderSchedules(api, pcId, ids));
        }
    };

    private final LightsGamesTab.Host gamesHost = new LightsGamesTab.Host() {
        @Override
        public void onSetGamesAuto(boolean enabled) {
            runAction(() -> LightsClient.setGamesAuto(api, pcId, enabled));
        }

        @Override
        public void onSetGameLights(KynthosApi.LibraryEntry game, String mode, String color, String profileId) {
            runAction(() -> {
                LightsModels.LightsState next = LightsClient.setGameLights(
                        api, pcId, game.game_key, mode, color, profileId);
                game.light_mode = mode;
                game.lights_enabled = !"off".equals(mode);
                if (color != null) game.light_color = color;
                if (profileId != null) game.light_profile_id = profileId;
                return next;
            });
        }

        @Override
        public void onSetGameCustomColor(KynthosApi.LibraryEntry game, String color, LightsModels.LightsState restoreFrom) {
            runAction(() -> {
                LightsClient.setGameLights(api, pcId, game.game_key, "custom", color, null);
                game.light_mode = "custom";
                game.lights_enabled = true;
                game.light_color = color;
                return LightsLookSender.restoreSync(api, pcId, restoreFrom, null);
            });
        }

        @Override
        public void onPreviewColor(LightsModels.LightsState prevState, String hex) {
            lookSender.sendLook(LightsPlusLogic.solidLookForPreview(prevState, hex), true, false);
        }

        @Override
        public void onDiscardColorPreview(LightsModels.LightsState previousState) {
            lookSender.restore(previousState, null);
        }
    };

    private final LightsSignalsTab.Host signalsHost = new LightsSignalsTab.Host() {
        @Override
        public void onSetScreenMatch(boolean on) {
            runAction(() -> LightsClient.setScreenMatch(api, pcId, on));
        }

        @Override
        public void onSetSignal(String signalId, boolean enabled) {
            runAction(() -> LightsClient.setSignal(api, pcId, signalId, enabled));
        }

        @Override
        public void onPreviewSignal(LightsModels.Signal signal) {
            String title = LightsPlusLogic.isBlank(signal.name) ? signal.id : signal.name;
            runAction(() -> LightsClient.previewSignal(api, pcId, signal.id), "Flashing " + title);
        }
    };
}
