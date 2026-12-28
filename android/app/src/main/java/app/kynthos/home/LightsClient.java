package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * HTTP client for all Lights phase 1 endpoints over {@link KynthosApi#callRaw}.
 * Caches the last {@link LightsModels.LightsState} per PC, translates 404/501 on
 * {@code /pc/lights/state} into {@link StateResult.Kind#UNSUPPORTED} so older PCs fall
 * back to {@link LightsPage}, and surfaces plain-words {@code {error, message}} errors.
 */
final class LightsClient {
    private static final Gson GSON = new Gson();
    private static final Map<String, LightsModels.LightsState> LAST = new ConcurrentHashMap<>();

    private LightsClient() {}

    static final class StateResult {
        enum Kind { OK, UNSUPPORTED }

        final Kind kind;
        final LightsModels.LightsState state;

        StateResult(Kind kind, LightsModels.LightsState state) {
            this.kind = kind;
            this.state = state;
        }
    }

    static LightsModels.LightsState last(String pcId) {
        return pcId == null ? null : LAST.get(pcId);
    }

    static void remember(String pcId, LightsModels.LightsState state) {
        if (pcId != null && state != null) LAST.put(pcId, state);
    }

    static void clearCache(String pcId) {
        if (pcId != null) LAST.remove(pcId);
    }

    /** GET /pc/lights/state; returns UNSUPPORTED when an older PC answers 404/501. */
    static StateResult getState(KynthosApi api, String pcId) throws IOException {
        return getState(api, pcId, false);
    }

    /**
     * GET /pc/lights/state, or {@code /pc/lights/state?seen=1} when {@code seen} is true on the
     * first page open. Returns UNSUPPORTED when an older PC answers 404/501.
     */
    static StateResult getState(KynthosApi api, String pcId, boolean seen) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw("GET", LightsSignalLogic.statePath(seen), null);
        if (isUnsupported(raw.status, raw.body)) {
            clearCache(pcId);
            return new StateResult(StateResult.Kind.UNSUPPORTED, null);
        }
        LightsModels.LightsState state = handleStateResponse(pcId, raw, "Could not load lights.");
        return new StateResult(StateResult.Kind.OK, state);
    }

    /** POST /pc/lights with look and/or on. */
    static LightsModels.LightsState setLights(KynthosApi api, String pcId, LightsModels.Look look, Boolean on)
            throws IOException {
        return callState(api, pcId, "POST", "/pc/lights", LightsPlusLogic.lightsSetBody(look, on),
                "Could not update lights.");
    }

    /** POST /pc/lights/resume: clears manual override and returns to the active schedule. */
    static LightsModels.LightsState resume(KynthosApi api, String pcId) throws IOException {
        return callState(api, pcId, "POST", "/pc/lights/resume", new HashMap<>(), "Could not resume schedule.");
    }

    /** POST /pc/lights/profiles. */
    static LightsModels.LightsState createProfile(KynthosApi api, String pcId, String name, LightsModels.Look look)
            throws IOException {
        return callState(api, pcId, "POST", "/pc/lights/profiles", LightsPlusLogic.profileBody(name, look),
                "Could not create profile.");
    }

    /** PUT /pc/lights/profiles/{id}. */
    static LightsModels.LightsState updateProfile(
            KynthosApi api, String pcId, String id, String name, LightsModels.Look look) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "PUT", "/pc/lights/profiles/" + seg,
                LightsPlusLogic.profileBody(name, look), "Could not save profile.");
    }

    /** DELETE /pc/lights/profiles/{id}. */
    static LightsModels.LightsState deleteProfile(KynthosApi api, String pcId, String id) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "DELETE", "/pc/lights/profiles/" + seg, new HashMap<>(),
                "Could not delete profile.");
    }

    /** POST /pc/lights/profiles/{id}/duplicate. */
    static LightsModels.LightsState duplicateProfile(KynthosApi api, String pcId, String id) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "POST", "/pc/lights/profiles/" + seg + "/duplicate", new HashMap<>(),
                "Could not duplicate profile.");
    }

    /** POST /pc/lights/profiles/{id}/apply. */
    static LightsModels.LightsState applyProfile(KynthosApi api, String pcId, String id) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "POST", "/pc/lights/profiles/" + seg + "/apply", new HashMap<>(),
                "Could not apply profile.");
    }

    /** POST /pc/lights/default. */
    static LightsModels.LightsState setDefaultProfile(KynthosApi api, String pcId, String profileId) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("profile_id", profileId);
        return callState(api, pcId, "POST", "/pc/lights/default", body, "Could not set default profile.");
    }

    /** POST /pc/lights/schedules. */
    static LightsModels.LightsState createSchedule(KynthosApi api, String pcId, LightsModels.Schedule schedule)
            throws IOException {
        return callState(api, pcId, "POST", "/pc/lights/schedules", LightsPlusLogic.scheduleBody(schedule),
                "Could not create schedule.");
    }

    /** PUT /pc/lights/schedules/{id}. */
    static LightsModels.LightsState updateSchedule(
            KynthosApi api, String pcId, String id, LightsModels.Schedule schedule) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "PUT", "/pc/lights/schedules/" + seg,
                LightsPlusLogic.scheduleBody(schedule), "Could not save schedule.");
    }

    /** DELETE /pc/lights/schedules/{id}. */
    static LightsModels.LightsState deleteSchedule(KynthosApi api, String pcId, String id) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "DELETE", "/pc/lights/schedules/" + seg, new HashMap<>(),
                "Could not delete schedule.");
    }

    /** PUT /pc/lights/schedules/order. */
    static LightsModels.LightsState reorderSchedules(KynthosApi api, String pcId, List<String> ids) throws IOException {
        return callState(api, pcId, "PUT", "/pc/lights/schedules/order",
                LightsPlusLogic.scheduleOrderBody(ids), "Could not reorder schedules.");
    }

    /** POST /pc/lights/schedules/pause. */
    static LightsModels.LightsState pauseSchedules(KynthosApi api, String pcId, boolean paused) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("paused", paused);
        return callState(api, pcId, "POST", "/pc/lights/schedules/pause", body, "Could not update schedules.");
    }

    /** GET /pc/lights/cities?q=. */
    static List<LightsModels.City> searchCities(KynthosApi api, String query) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw("GET", LightsPlusLogic.citySearchPath(query), null);
        if (raw.status < 200 || raw.status >= 300) {
            throw apiError(raw, "Could not search cities.");
        }
        return LightsModels.parseCities(raw.body);
    }

    /** POST /pc/lights/daylight. */
    static LightsModels.LightsState setDaylight(KynthosApi api, String pcId, String cityId) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("city_id", cityId);
        return callState(api, pcId, "POST", "/pc/lights/daylight", body, "Could not set daylight city.");
    }

    /** POST /pc/lights/games/auto. */
    static LightsModels.LightsState setGamesAuto(KynthosApi api, String pcId, boolean enabled) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("enabled", enabled);
        return callState(api, pcId, "POST", "/pc/lights/games/auto", body, "Could not update automatic game lights.");
    }

    /** POST /games/{game_key}/lights. */
    static LightsModels.LightsState setGameLights(
            KynthosApi api, String pcId, String gameKey, String mode, String color, String profileId) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(gameKey);
        return callState(api, pcId, "POST", "/games/" + seg + "/lights",
                LightsPlusLogic.gameLightsBody(mode, color, profileId), "Could not save game lights.");
    }

    /** POST /pc/lights/signals/{id}. */
    static LightsModels.LightsState setSignal(KynthosApi api, String pcId, String id, boolean enabled)
            throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        Map<String, Object> body = new HashMap<>();
        body.put("enabled", enabled);
        return callState(api, pcId, "POST", "/pc/lights/signals/" + seg, body, "Could not update signal.");
    }

    /** POST /pc/lights/signals/{id}/preview. */
    static LightsModels.LightsState previewSignal(KynthosApi api, String pcId, String id) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "POST", "/pc/lights/signals/" + seg + "/preview", new HashMap<>(),
                "Could not preview signal.");
    }

    /** POST /pc/lights/signal/dismiss (no body); stops the pulsing signal and returns the updated state. */
    static LightsModels.LightsState dismissSignal(KynthosApi api, String pcId) throws IOException {
        return callState(api, pcId, "POST", "/pc/lights/signal/dismiss", null,
                "Could not dismiss signal.");
    }

    /** POST /pc/lights/screen-match. */
    static LightsModels.LightsState setScreenMatch(KynthosApi api, String pcId, boolean on) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("on", on);
        return callState(api, pcId, "POST", "/pc/lights/screen-match", body, "Could not update screen match.");
    }

    /** POST /pc/lights/parts/{id}. */
    static LightsModels.LightsState setPart(
            KynthosApi api, String pcId, String id, String name, Boolean hidden) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "POST", "/pc/lights/parts/" + seg,
                LightsPlusLogic.partBody(name, hidden), "Could not update light part.");
    }

    /** POST /pc/lights/parts/{id}/find. */
    static LightsModels.LightsState findPart(KynthosApi api, String pcId, String id) throws IOException {
        String seg = LightsPlusLogic.encodePathSegment(id);
        return callState(api, pcId, "POST", "/pc/lights/parts/" + seg + "/find", new HashMap<>(),
                "Could not blink light part.");
    }

    // ---------------------------------------------------------------- Helpers (unit tested)

    private static LightsModels.LightsState callState(
            KynthosApi api, String pcId, String method, String path, Object body, String fallbackError) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw(method, path, body);
        return handleStateResponse(pcId, raw, fallbackError);
    }

    private static LightsModels.LightsState handleStateResponse(
            String pcId, KynthosApi.RawResponse raw, String fallbackError) throws IOException {
        if (raw.status < 200 || raw.status >= 300) {
            throw apiError(raw, fallbackError);
        }
        LightsModels.LightsState state = LightsModels.parseState(raw.body);
        if (state == null) {
            throw new IOException("The PC sent an empty lights answer.");
        }
        remember(pcId, state);
        return state;
    }

    static boolean isUnsupported(int status, String body) {
        if (status == 501) return true;
        return status == 404 && LightsPlusLogic.isBlank(extractString(body, "error"));
    }

    static KynthosApi.ApiException apiError(KynthosApi.RawResponse raw, String fallback) {
        String code = extractString(raw.body, "error");
        String msg = parseErrorMessage(raw.status, raw.body, fallback);
        return new KynthosApi.ApiException(raw.status, msg, code == null ? "" : code, 0).at(raw.answered);
    }

    static String parseErrorMessage(int status, String body, String fallback) {
        String message = extractString(body, "message");
        if (!LightsPlusLogic.isBlank(message)) return message;
        String code = extractString(body, "error");
        if ("no_openrgb".equals(code)) {
            return "The lights program is not running on the PC yet.";
        }
        if (!LightsPlusLogic.isBlank(code)) return code;
        return fallback != null ? fallback : "Something went wrong (HTTP " + status + ").";
    }

    static String extractString(String json, String field) {
        if (LightsPlusLogic.isBlank(json)) return null;
        try {
            JsonObject obj = GSON.fromJson(json, JsonObject.class);
            if (obj != null && obj.has(field)) {
                JsonElement el = obj.get(field);
                if (el != null && el.isJsonPrimitive()) return el.getAsString().trim();
            }
        } catch (Exception ignored) {
            // Non-JSON error body.
        }
        return null;
    }
}
