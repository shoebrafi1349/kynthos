package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The three round 96 pages that read and drive the PC's hardware (docs/pc-hardware-api.md): "Temperatures",
 * "Lights" and one PC's "Lights and waking" setup page from Settings. They look like every other sub page
 * (back button, title, hairline rows) and follow pc/doc/mockups/round-96-app-map.html. Every change is one POST;
 * the answer is the whole new state, which repaints the page.
 */
public class HardwareActivity extends Activity {
    static final String EXTRA_PAGE = "app.kynthos.home.HW_PAGE";
    static final String EXTRA_PC = "app.kynthos.home.HW_PC";
    static final String TEMPS = "temps";
    static final String LIGHTS = "lights";
    static final String SETUP = "setup";
    static final String HEALTH = "health";
    static final String GAMES = "games";

    static void open(Activity a, String page) {
        a.startActivity(new Intent(a, HardwareActivity.class).putExtra(EXTRA_PAGE, page));
    }

    /** Opens a page for one PC (Settings > Your PCs > a PC > Lights and waking). */
    static void open(Activity a, String page, String pcId) {
        a.startActivity(new Intent(a, HardwareActivity.class).putExtra(EXTRA_PAGE, page).putExtra(EXTRA_PC, pcId));
    }

    private String page;
    private String pcId;
    private boolean laptop;
    private String pcName = "";
    private KynthosApi api;
    private LinearLayout body;
    private KynthosHardware.Hardware hw;
    private SetupHealthPage healthPage;
    private GamesPage gamesPage;
    private LightsPlusPage lightsPlusPage;
    /** True once the first answer (or failure) is in, so the page does not flash "asleep" before it asks. */
    private boolean loaded;
    /** Tracks whether the first Lights+ open fetch has already sent {@code ?seen=1}. */
    private boolean lightsOpenedOnce;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        page = getIntent().getStringExtra(EXTRA_PAGE);
        if (page == null) page = TEMPS;
        if ((HEALTH.equals(page) || GAMES.equals(page) || LIGHTS.equals(page)) && KynthosTv.isTv(this)) {
            finish();
            return;
        }
        pcId = getIntent().getStringExtra(EXTRA_PC);
        if (pcId == null) pcId = KynthosPcs.inUseId(this);
        KynthosConfig config = pcId == null ? null : KynthosConfig.loadForPc(this, pcId);
        if (config == null) {
            finish();
            return;
        }
        KynthosPcs.Pc pc = KynthosPcs.find(this, pcId);
        laptop = pc != null && pc.laptop;
        pcName = pc == null ? "" : pc.name;
        api = new KynthosApi(config);
        body = SubPage.body(this);
        String title = HEALTH.equals(page) ? "Setup and health"
                : GAMES.equals(page) ? "Games"
                : SETUP.equals(page) ? pcName + " setup" : LIGHTS.equals(page) ? "Lights" : "Temperatures";
        SetBlocks.show(this, title, body);
        if (HEALTH.equals(page)) {
            healthPage = new SetupHealthPage(this, body, api, pcId);
            healthPage.render();
            return;
        }
        if (GAMES.equals(page)) {
            gamesPage = new GamesPage(this, body, api, pcId);
            gamesPage.render();
            return;
        }
        if (LIGHTS.equals(page) && LightsClient.last(pcId) != null) {
            lightsPlusPage = new LightsPlusPage(this, body, api, pcId, laptop);
            lightsPlusPage.render();
            return;
        }
        hw = HardwareClient.last(pcId);
        loaded = !LIGHTS.equals(page) && hw != null;
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (api == null) return;
        if (HEALTH.equals(page)) {
            if (healthPage != null) healthPage.refresh();
            return;
        }
        if (GAMES.equals(page)) {
            if (gamesPage != null) gamesPage.refresh();
            return;
        }
        if (LIGHTS.equals(page)) {
            refreshLights();
            return;
        }
        KynthosTasks.runQuiet(this, () -> HardwareClient.get(api, pcId, laptop), h -> {
            hw = h;
            loaded = true;
            render();
        }, () -> {
            loaded = true;
            hw = null;
            render();
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (healthPage != null) healthPage.stop();
        if (gamesPage != null) gamesPage.stop();
        if (lightsPlusPage != null) lightsPlusPage.stop();
    }

    @Override
    protected void onDestroy() {
        if (healthPage != null) healthPage.stop();
        if (gamesPage != null) gamesPage.stop();
        if (lightsPlusPage != null) lightsPlusPage.stop();
        super.onDestroy();
    }

    private void refreshLights() {
        final boolean sendSeen = LightsSignalLogic.shouldSendSeen(
                LightsSignalLogic.FetchReason.OPEN, lightsOpenedOnce);
        lightsOpenedOnce = true;
        KynthosTasks.runQuietWith(this, () -> LightsClient.getState(api, pcId, sendSeen), res -> {
            if (res != null && res.kind == LightsClient.StateResult.Kind.OK) {
                lightsPage = null;
                if (lightsPlusPage == null) {
                    lightsPlusPage = new LightsPlusPage(this, body, api, pcId, laptop);
                }
                loaded = true;
                lightsPlusPage.applyInitialState(res.state);
                return;
            }
            if (lightsPlusPage != null) {
                lightsPlusPage.stop();
                lightsPlusPage = null;
            }
            KynthosTasks.runQuiet(this, () -> HardwareClient.get(api, pcId, laptop), h -> {
                hw = h;
                loaded = true;
                render();
            }, () -> {
                loaded = true;
                hw = null;
                render();
            });
        }, e -> {
            if (lightsPlusPage != null) {
                lightsPlusPage.render();
                return;
            }
            KynthosTasks.runQuiet(this, () -> HardwareClient.get(api, pcId, laptop), h -> {
                hw = h;
                loaded = true;
                render();
            }, () -> {
                loaded = true;
                hw = null;
                render();
            });
        });
    }

    private void post(String path, Map<String, Object> change) {
        KynthosTasks.run(this, () -> HardwareClient.post(api, pcId, laptop, path, change), h -> {
            if (h != null) hw = h;
            render();
        }, this::render);
    }

    private static Map<String, Object> one(String key, Object value) {
        Map<String, Object> m = new HashMap<>();
        m.put(key, value);
        return m;
    }

    private void render() {
        if (HEALTH.equals(page)) {
            if (healthPage != null) healthPage.render();
            return;
        }
        if (GAMES.equals(page)) {
            if (gamesPage != null) gamesPage.render();
            return;
        }
        if (LIGHTS.equals(page) && lightsPlusPage != null) {
            lightsPlusPage.render();
            return;
        }
        if (LIGHTS.equals(page) && lightsPage != null && hw != null && KynthosHardware.lightsVisible(hw)
                && !KynthosHardware.lightsNeedSetup(hw)) {
            renderLights();
            return;
        }
        body.removeAllViews();
        if (SETUP.equals(page)) renderSetup();
        else if (LIGHTS.equals(page)) renderLights();
        else renderTemps();
        KynthosMotion.pressAll(body);
    }

    // ---------------------------------------------------------------- Temperatures

    private void renderTemps() {
        if (!loaded) return;
        if (hw == null || !KynthosHardware.hasTemps(hw)) {
            body.addView(SetBlocks.para(this, "The PC is asleep, or not answering. Wake it to see its temperatures."), KynthosUi.matchWidth());
            return;
        }
        body.addView(sensorCard(), SubPage.top(this, 1));
    }

    /** The temperature and graphics readings: CPU, GPU and graphics memory. */
    private View sensorCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, this));
        int pad = KynthosBlocks.cqw(this, 3f);
        card.setPadding(pad, pad, pad, pad);
        KynthosHardware.Cpu cpu = hw.cpu;
        KynthosHardware.Gpu gpu = hw.gpu;
        List<View> cells = new java.util.ArrayList<>();
        // No CPU reading: leave the CPU out instead of showing "-".
        if (cpu != null && cpu.celsius != null) cells.add(sensor("CPU", degrees(cpu.celsius), cpuLine(cpu)));
        cells.add(sensor("GPU", degrees(gpu == null ? null : gpu.celsius), gpuLine(gpu)));
        cells.add(sensor("GPU memory", memory(gpu), memoryLine(gpu)));
        for (int i = 0; i < cells.size(); i += 2) {
            LinearLayout line = KynthosUi.row(this);
            line.addView(cells.get(i), KynthosUi.grow());
            if (i + 1 < cells.size()) line.addView(cells.get(i + 1), KynthosUi.grow());
            else line.addView(new View(this), KynthosUi.grow());
            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            if (i > 0) lp.topMargin = KynthosBlocks.cqw(this, 3f);
            card.addView(line, lp);
        }
        return card;
    }

    private View sensor(String label, String big, String small) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = KynthosBlocks.cqw(this, 3f);
        box.setPadding(p, p, p, p);
        box.addView(KynthosBlocks.text(this, label, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        box.addView(KynthosBlocks.text(this, big, 6f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        box.addView(KynthosBlocks.text(this, small, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        return box;
    }

    private static String degrees(Double c) {
        return c == null ? "-" : Math.round(c) + "°";
    }

    private static String cpuLine(KynthosHardware.Cpu c) {
        if (c == null) return "";
        return (c.name == null ? "" : c.name) + (c.load_percent == null ? "" : " · " + c.load_percent + "%");
    }

    private static String gpuLine(KynthosHardware.Gpu g) {
        if (g == null) return "";
        return (g.name == null ? "" : g.name) + (g.load_percent == null ? "" : " · " + g.load_percent + "%");
    }

    private static String memory(KynthosHardware.Gpu g) {
        return g == null || g.mem_used_mb == null ? "-" : String.format(Locale.US, "%.1f GB", g.mem_used_mb / 1024f);
    }

    private static String memoryLine(KynthosHardware.Gpu g) {
        return g == null || g.mem_total_mb == null ? "" : "of " + Math.round(g.mem_total_mb / 1024f) + " GB";
    }

    // ---------------------------------------------------------------- Lights

    private void renderLights() {
        if (!loaded) return;
        if (hw == null || !KynthosHardware.lightsVisible(hw)) {
            String why = hw == null ? "The PC is asleep, or not answering." : "There are no lights Kynthos can control on this PC.";
            body.addView(SetBlocks.para(this, why), KynthosUi.matchWidth());
            return;
        }
        if (KynthosHardware.lightsNeedSetup(hw)) {
            renderLightsSetup();
            return;
        }
        if (lightsPage == null) lightsPage = new LightsPage(this, body, lightsHost);
        lightsPage.render(hw.lights);
    }

    private LightsPage lightsPage;
    private final LightsPage.Host lightsHost = new LightsPage.Host() {
        @Override
        public void post(Map<String, Object> change) {
            postLights(change);
        }

        @Override
        public void takeOver() {
            takeOverLights();
        }

        @Override
        public void giveBack() {
            HardwareActivity.this.post("/pc/lights/handback", null);
        }
    };

    /** One lights change; a plain sentence from the PC (400) shows inside the page instead of a toast. */
    private void postLights(Map<String, Object> change) {
        KynthosTasks.runQuietWith(this, () -> HardwareClient.post(api, pcId, laptop, "/pc/lights", change), h -> {
            if (h != null) hw = h;
            if (lightsPage != null) lightsPage.showError(null);
            render();
        }, e -> {
            if (lightsPage != null && hw != null && KynthosHardware.lightsVisible(hw)) lightsPage.showError(e instanceof KynthosApi.ApiException && ((KynthosApi.ApiException) e).status == 400
                    && e.getMessage() != null ? e.getMessage() : KynthosTasks.failureText(e));
        });
    }

    /** The first-time screen: a banner, one button, and what it does. */
    private void renderLightsSetup() {
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setBackground(KynthosBlocks.shape(Color.parseColor("#231A2C"), Color.parseColor("#4A2F5A"), 3.4f, this));
        int p = KynthosBlocks.cqw(this, 3.2f);
        banner.setPadding(p, p, p, p);
        banner.addView(KynthosBlocks.text(this, "One-time setup", 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        banner.addView(KynthosBlocks.text(this, "Another app (such as Gigabyte Control Center) is running the lights now. "
                + "Kynthos can take them over; you can hand them back any time.", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        body.addView(banner, SubPage.top(this, 1));
        TextView take = KynthosBlocks.button(this, "Let Kynthos control the lights", true);
        take.setOnClickListener(v -> takeOverLights());
        body.addView(take, SubPage.top(this, 4));
        body.addView(SetBlocks.para(this, "This runs on the PC once (it asks Windows for permission there). "
                + "After that every option works from the phone."), SubPage.top(this, 2));
    }

    private void takeOverLights() {
        KynthosTasks.run(this, () -> HardwareClient.post(api, pcId, laptop, "/pc/lights/takeover", null), h -> {
            if (h != null) hw = h;
            if (KynthosHardware.lightsNeedSetup(hw)) {
                KynthosTasks.toast(this, "Waiting for you to approve it on the PC");
            }
            render();
        });
    }

    // ---------------------------------------------------------------- One PC's setup page

    private void renderSetup() {
        body.addView(SetBlocks.para(this, "One-time hardware setup for this PC. Each step runs on the PC once."), KynthosUi.matchWidth());
        if (!loaded) return;
        LinearLayout rows = KynthosBlocks.rows(this);
        if (hw == null) {
            body.addView(SetBlocks.para(this, "The PC is asleep, or not answering. Wake it to change its setup."), KynthosUi.matchWidth());
            return;
        }
        boolean lights = KynthosHardware.lightsVisible(hw);
        if (!lights) {
            KynthosBlocks.row(this, rows, "Lights", "no lights Kynthos can control", null).setAlpha(0.45f);
        } else {
            boolean mine = !KynthosHardware.lightsNeedSetup(hw);
            KynthosBlocks.row(this, rows, "Lights", mine ? "Kynthos controls them" : "another app has them",
                    KynthosBlocks.value(this, SetBlocks.chevron(mine ? "done" : "set up")))
                    .setOnClickListener(v -> open(this, LIGHTS, pcId));
        }
        TextView wake = KynthosBlocks.value(this, SetBlocks.chevron(hw.is_laptop ? "not possible" : "from the home server"));
        KynthosBlocks.row(this, rows, "Wake from the home server",
                hw.is_laptop ? "a laptop cannot be woken remotely" : "needs the PC's Ethernet reachable from the home server", wake)
                .setOnClickListener(v -> KynthosTasks.toast(this, hw.is_laptop
                        ? "A laptop can only be woken by opening its lid or pressing its power button."
                        : "Waking from the home server is set up with the PC's Ethernet cable."));
        body.addView(rows, KynthosUi.matchWidth());
        if (lights && !KynthosHardware.lightsNeedSetup(hw)) {
            TextView back = KynthosBlocks.button(this, "Give the lights back to the other app", false);
            back.setOnClickListener(v -> post("/pc/lights/handback", null));
            body.addView(back, SubPage.top(this, 5));
        }
    }
}
