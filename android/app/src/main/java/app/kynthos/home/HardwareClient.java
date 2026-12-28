package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Calls the PC hardware API (docs/pc-hardware-api.md) and keeps the last answer per PC so screens can paint at once.
 * A PC app that does not have these routes yet answers 404: a release build then shows no hardware rows at all (the
 * PC "does not report" any), a phone with the marker file uses {@link HardwareStub} so the screens can be checked on a device.
 */
final class HardwareClient {
    private static final Gson GSON = new Gson();
    private static final Map<String, KynthosHardware.Hardware> LAST = new ConcurrentHashMap<>();
    private static final Map<String, KynthosHardware.Hardware> STUBS = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> STUBBING = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> STUB_GAME_LIGHTS = new ConcurrentHashMap<>();
    /**
     * The pretend PC is wanted only while this marker file exists in the app's own folder (put there with adb for a
     * check on a device). The app that is published is also a "debug" build, so the build type cannot decide this.
     */
    private static final java.io.File STUB_MARKER =
            new java.io.File("/sdcard/Android/data/app.kynthos.android/files/hardware-stub");
    private static volatile Boolean stubOverride;

    private HardwareClient() {}

    static void setStubAllowedForTest(Boolean allowed) {
        stubOverride = allowed;
    }

    private static boolean stubAllowed() {
        Boolean o = stubOverride;
        return o != null ? o : STUB_MARKER.exists();
    }

    /** The last answer seen for a PC (or null), for painting before the next call returns. */
    static KynthosHardware.Hardware last(String pcId) {
        return pcId == null ? null : LAST.get(pcId);
    }

    /** GET /pc/hardware; null when this PC app has no such route (and no stub applies). */
    static KynthosHardware.Hardware get(KynthosApi api, String pcId, boolean laptop) throws IOException {
        return call(api, pcId, laptop, "GET", "/pc/hardware", null);
    }

    /** One POST from the contract (for example {@code /pc/lights}); returns the full body the PC answered with. */
    static KynthosHardware.Hardware post(KynthosApi api, String pcId, boolean laptop, String path, Map<String, Object> body)
            throws IOException {
        return call(api, pcId, laptop, "POST", path, body == null ? new HashMap<String, Object>() : body);
    }

    private static KynthosHardware.Hardware call(KynthosApi api, String pcId, boolean laptop, String method, String path,
                                             Map<String, Object> body) throws IOException {
        try {
            JsonObject raw = api.hardwareCall(method, path, body);
            KynthosHardware.Hardware h = raw == null ? null : GSON.fromJson(raw, KynthosHardware.Hardware.class);
            if (h == null || (h.cpu == null && h.gpu == null && h.lights == null && h.power == null)) {
                // A short answer (such as 202 waitingOnPc): ask for the full picture.
                if ("POST".equals(method)) return call(api, pcId, laptop, "GET", "/pc/hardware", null);
                return null;
            }
            remember(pcId, h);
            return h;
        } catch (KynthosApi.ApiException e) {
            android.util.Log.i("KynthosHardware", method + " " + path + " answered " + e.status + " " + e.getMessage());
            if (e.status == 404 && stubAllowed()) {
                KynthosHardware.Hardware pretend = HardwareStub.answer(stubFor(pcId, laptop), method, path, body);
                remember(pcId, pretend);
                STUBBING.put(pcId == null ? "" : pcId, Boolean.TRUE);
                return pretend;
            }
            if (e.status == 404 || e.status == 501) {
                if (pcId != null) LAST.remove(pcId);
                return null;
            }
            throw e;
        } catch (IOException e) {
            android.util.Log.i("KynthosHardware", method + " " + path + " failed: " + e);
            throw e;
        }
    }

    private static KynthosHardware.Hardware stubFor(String pcId, boolean laptop) {
        String key = pcId == null ? "" : pcId;
        return STUBS.computeIfAbsent(key, k -> HardwareStub.initial(laptop));
    }

    private static void remember(String pcId, KynthosHardware.Hardware h) {
        if (pcId != null) LAST.put(pcId, h);
    }

    /** True while this PC's answers are pretend ones (debug build, PC app without the routes). */
    static boolean isStubbing(String pcId) {
        return STUBBING.containsKey(pcId == null ? "" : pcId);
    }

    /** POST /games/{key}/lights; the pretend PC just remembers the choice. */
    static void setGameLights(KynthosApi api, String pcId, String gameKey, boolean enabled) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("enabled", enabled);
        try {
            api.hardwareCall("POST", "/games/" + android.net.Uri.encode(gameKey) + "/lights", body);
        } catch (KynthosApi.ApiException e) {
            if (e.status == 404 && stubAllowed()) {
                STUB_GAME_LIGHTS.put((pcId == null ? "" : pcId) + "|" + gameKey, enabled);
                return;
            }
            throw e;
        }
    }

    /** Whether a game's lights are on: what the PC said in its library, or the pretend choice made on this phone. */
    static boolean gameLightsOn(String pcId, KynthosApi.LibraryEntry g) {
        Boolean pretend = STUB_GAME_LIGHTS.get((pcId == null ? "" : pcId) + "|" + g.game_key);
        return pretend != null ? pretend : (g.lights_enabled || (isStubbing(pcId) && g.light_color == null));
    }

    /** The colour a game's lights take: the PC's, or (pretend PC only) one made from the title. */
    static String gameColor(String pcId, KynthosApi.LibraryEntry g) {
        if (g.light_color != null) return g.light_color;
        return isStubbing(pcId) ? HardwareStub.colorFor(g.title) : null;
    }
}
