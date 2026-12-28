package app.kynthos.home;

import java.util.Arrays;
import java.util.Map;

/**
 * A pretend PC hardware answer for debug builds, used only while the PC app has no /pc/hardware route yet (a 404).
 * It follows the contract in docs/pc-hardware-api.md, including "not available" for a laptop, and its POSTs change
 * the pretend state so every control on the new pages can be tried on a phone. Never used in a release build.
 */
final class HardwareStub {
    private HardwareStub() {}

    static KynthosHardware.Hardware initial(boolean laptop) {
        KynthosHardware.Hardware h = new KynthosHardware.Hardware();
        h.is_laptop = laptop;
        h.cpu = new KynthosHardware.Cpu();
        h.cpu.name = laptop ? "AMD Ryzen 7 4800H" : "AMD Ryzen 5 7600X";
        h.cpu.celsius = laptop ? 61.0 : 44.0;
        h.cpu.load_percent = 18;
        h.gpu = new KynthosHardware.Gpu();
        h.gpu.name = laptop ? "NVIDIA GeForce RTX 3050" : "AMD Radeon RX 9070 GRE";
        h.gpu.celsius = laptop ? 58.0 : 51.0;
        h.gpu.load_percent = 9;
        h.gpu.mem_used_mb = laptop ? 1126 : 2400;
        h.gpu.mem_total_mb = laptop ? 4096 : 12288;
        h.lights = new KynthosHardware.Lights();
        h.lights.available = !laptop;
        h.lights.owner = laptop ? "none" : "vendor";
        h.lights.on = true;
        h.lights.color = "#7dd3fc";
        h.lights.effect = "still";
        h.lights.brightness = 70;
        h.lights.match_game = true;
        h.lights.off_at_night = true;
        h.power = new KynthosHardware.Power();
        h.power.plan = "balanced";
        h.power.plans = Arrays.asList("quiet", "balanced", "performance");
        h.power.stay_awake_streaming = true;
        return h;
    }

    /** A steady colour from a title, so each pretend game has its own. */
    static String colorFor(String title) {
        int h = title == null ? 0 : title.hashCode();
        return KynthosHardware.SWATCHES[Math.floorMod(h, KynthosHardware.SWATCHES.length)];
    }

    /** Applies one request to the pretend state and returns it (the same object, as the real PC returns its state). */
    static synchronized KynthosHardware.Hardware answer(KynthosHardware.Hardware h, String method, String path,
                                                    Map<String, Object> body) {
        if ("POST".equals(method) && body != null) apply(h, path, body);
        return h;
    }

    private static void apply(KynthosHardware.Hardware h, String path, Map<String, Object> b) {
        switch (path) {
            case "/pc/lights":
                if (b.get("on") instanceof Boolean) h.lights.on = (Boolean) b.get("on");
                if (b.get("color") instanceof String) h.lights.color = (String) b.get("color");
                if (b.get("effect") instanceof String) h.lights.effect = (String) b.get("effect");
                if (b.get("brightness") instanceof Number) h.lights.brightness = ((Number) b.get("brightness")).intValue();
                if (b.get("match_game") instanceof Boolean) h.lights.match_game = (Boolean) b.get("match_game");
                if (b.get("off_at_night") instanceof Boolean) h.lights.off_at_night = (Boolean) b.get("off_at_night");
                break;
            case "/pc/lights/takeover":
                h.lights.owner = "kynthos";
                break;
            case "/pc/lights/handback":
                h.lights.owner = "vendor";
                break;
            case "/pc/power/plan":
                if (b.get("plan") instanceof String) h.power.plan = (String) b.get("plan");
                break;
            case "/pc/power/stay-awake":
                if (b.get("enabled") instanceof Boolean) h.power.stay_awake_streaming = (Boolean) b.get("enabled");
                break;
            default:
                break;
        }
    }
}
