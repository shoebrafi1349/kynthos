package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Calls the PC's game discovery, Games settings and missing-game routes over HTTPS
 * via {@link KynthosApi#callRaw}. Answers 404 (without an API error code) or 501 from an
 * older PC as UNSUPPORTED / null so callers hide discovery features quietly.
 */
final class GameFindsClient {
    private static final Gson GSON = new Gson();
    private static final Map<String, GameFinds.FoundState> LAST_FOUND = new ConcurrentHashMap<>();
    private static final Map<String, GameFinds.GamesSettings> LAST_SETTINGS = new ConcurrentHashMap<>();

    private GameFindsClient() {}

    static final class AddOutcome {
        enum Kind { ADDING, NO_HOST, NOT_FOUND, ERROR, UNSUPPORTED }

        final Kind kind;
        final String message;

        AddOutcome(Kind kind, String message) {
            this.kind = kind;
            this.message = message;
        }
    }

    static final class ScanOutcome {
        enum Kind { STARTED, ERROR, UNSUPPORTED }

        final Kind kind;
        final String message;

        ScanOutcome(Kind kind, String message) {
            this.kind = kind;
            this.message = message;
        }
    }

    static final class PickerOutcome {
        enum Kind { WAITING_ON_PC, ERROR, UNSUPPORTED }

        final Kind kind;
        final String message;

        PickerOutcome(Kind kind, String message) {
            this.kind = kind;
            this.message = message;
        }
    }

    static final class ReinstallOutcome {
        enum Kind { OK, NO_STORE, ERROR, UNSUPPORTED }

        final Kind kind;
        final String message;

        ReinstallOutcome(Kind kind, String message) {
            this.kind = kind;
            this.message = message;
        }
    }

    static GameFinds.FoundState lastFound(String pcId) {
        return pcId == null ? null : LAST_FOUND.get(pcId);
    }

    static GameFinds.GamesSettings lastSettings(String pcId) {
        return pcId == null ? null : LAST_SETTINGS.get(pcId);
    }

    static void rememberFound(String pcId, GameFinds.FoundState state) {
        if (pcId != null && state != null) LAST_FOUND.put(pcId, state);
    }

    static void rememberSettings(String pcId, GameFinds.GamesSettings settings) {
        if (pcId != null && settings != null) LAST_SETTINGS.put(pcId, settings);
    }

    /** GET /games/found; returns null when an older PC does not support the route (404/501). */
    static GameFinds.FoundState getFound(KynthosApi api, String pcId) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw("GET", "/games/found", null);
        return handleFoundResponse(pcId, raw);
    }

    /** POST /games/found/{id}/add. */
    static AddOutcome addFound(KynthosApi api, String id) throws IOException {
        String seg = GameFinds.encodePathSegment(id);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/games/found/" + seg + "/add", new HashMap<>());
        AddOutcome out = parseAddOutcome(raw.status, raw.body);
        if (out == null) throw apiError(raw, "Could not add that game.");
        return out;
    }

    /** POST /games/found/{id}/not-now. */
    static GameFinds.FoundState notNow(KynthosApi api, String pcId, String id) throws IOException {
        String seg = GameFinds.encodePathSegment(id);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/games/found/" + seg + "/not-now", new HashMap<>());
        return handleFoundResponse(pcId, raw);
    }

    /** POST /games/found/{id}/never-ask. */
    static GameFinds.FoundState neverAsk(KynthosApi api, String pcId, String id) throws IOException {
        String seg = GameFinds.encodePathSegment(id);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/games/found/" + seg + "/never-ask", new HashMap<>());
        return handleFoundResponse(pcId, raw);
    }

    /** POST /games/scan. */
    static ScanOutcome scan(KynthosApi api) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw("POST", "/games/scan", new HashMap<>());
        ScanOutcome out = parseScanOutcome(raw.status, raw.body);
        if (out == null) throw apiError(raw, "Could not check for games.");
        return out;
    }

    /** GET /settings/games; returns null when an older PC does not support the route (404/501). */
    static GameFinds.GamesSettings getSettings(KynthosApi api, String pcId) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw("GET", "/settings/games", null);
        return handleSettingsResponse(pcId, raw);
    }

    /** POST /settings/games to toggle one store. */
    static GameFinds.GamesSettings setStoreEnabled(KynthosApi api, String pcId, String storeId, boolean enabled) throws IOException {
        Map<String, Boolean> stores = new HashMap<>();
        stores.put(storeId, enabled);
        Map<String, Object> body = new HashMap<>();
        body.put("stores", stores);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/settings/games", body);
        return handleSettingsResponse(pcId, raw);
    }

    /** POST /settings/games to remove a custom folder. */
    static GameFinds.GamesSettings removeFolder(KynthosApi api, String pcId, String folder) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("remove_folder", folder);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/settings/games", body);
        return handleSettingsResponse(pcId, raw);
    }

    /** POST /settings/games/folder-picker. */
    static PickerOutcome openFolderPicker(KynthosApi api) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw("POST", "/settings/games/folder-picker", new HashMap<>());
        PickerOutcome out = parsePickerOutcome(raw.status, raw.body);
        if (out == null) throw apiError(raw, "Could not open the folder picker on the PC.");
        return out;
    }

    /** POST /games/hidden/{id}/restore. */
    static GameFinds.GamesSettings restoreHidden(KynthosApi api, String pcId, String id) throws IOException {
        String seg = GameFinds.encodePathSegment(id);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/games/hidden/" + seg + "/restore", new HashMap<>());
        return handleSettingsResponse(pcId, raw);
    }

    /** POST /library/missing/keep; returns false if unsupported on an older PC. */
    static boolean keepMissing(KynthosApi api, String gameKey) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("game_key", gameKey);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/library/missing/keep", body);
        return handleOkResponse(raw, "Could not keep this game.");
    }

    /** POST /library/missing/remove; returns false if unsupported on an older PC. */
    static boolean removeMissing(KynthosApi api, String gameKey) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("game_key", gameKey);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/library/missing/remove", body);
        return handleOkResponse(raw, "Could not remove this game.");
    }

    /** POST /library/missing/reinstall. */
    static ReinstallOutcome reinstallMissing(KynthosApi api, String gameKey) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("game_key", gameKey);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/library/missing/reinstall", body);
        ReinstallOutcome out = parseReinstallOutcome(raw.status, raw.body);
        if (out == null) throw apiError(raw, "Could not start the reinstall.");
        return out;
    }

    // ---------------------------------------------------------------- Parsers (unit tested)

    static AddOutcome parseAddOutcome(int status, String body) {
        if (status == 501) return new AddOutcome(AddOutcome.Kind.UNSUPPORTED, null);
        if (status == 404) {
            String code = extractString(body, "error");
            if (!GameFinds.isBlank(code)) {
                return new AddOutcome(AddOutcome.Kind.NOT_FOUND,
                        firstNonEmpty(extractString(body, "message"), "That game is no longer in the list."));
            }
            return new AddOutcome(AddOutcome.Kind.UNSUPPORTED, null);
        }
        if (status == 202 || status == 200) {
            return new AddOutcome(AddOutcome.Kind.ADDING, null);
        }
        if (status == 409) {
            String code = extractString(body, "error");
            String msg = firstNonEmpty(extractString(body, "message"), "The streaming host is not ready on the PC.");
            if ("no_host".equals(code)) return new AddOutcome(AddOutcome.Kind.NO_HOST, msg);
            return new AddOutcome(AddOutcome.Kind.ERROR, msg);
        }
        if (status == 400) {
            return new AddOutcome(AddOutcome.Kind.ERROR,
                    firstNonEmpty(extractString(body, "message"), extractString(body, "error"), "Could not add that game."));
        }
        return null;
    }

    static ScanOutcome parseScanOutcome(int status, String body) {
        if (isUnsupported(status, body)) return new ScanOutcome(ScanOutcome.Kind.UNSUPPORTED, null);
        if (status == 202 || status == 200) {
            return new ScanOutcome(ScanOutcome.Kind.STARTED, firstNonEmpty(extractString(body, "message"), null));
        }
        if (status == 400 || status == 409) {
            return new ScanOutcome(ScanOutcome.Kind.ERROR,
                    firstNonEmpty(extractString(body, "message"), extractString(body, "error"), "Could not check for games."));
        }
        return null;
    }

    static PickerOutcome parsePickerOutcome(int status, String body) {
        if (isUnsupported(status, body)) return new PickerOutcome(PickerOutcome.Kind.UNSUPPORTED, null);
        if (status == 202 || status == 200) {
            return new PickerOutcome(PickerOutcome.Kind.WAITING_ON_PC,
                    firstNonEmpty(extractString(body, "message"), "Pick a folder on the PC."));
        }
        if (status == 400 || status == 409) {
            return new PickerOutcome(PickerOutcome.Kind.ERROR,
                    firstNonEmpty(extractString(body, "message"), extractString(body, "error"), "Could not open the folder picker on the PC."));
        }
        return null;
    }

    static ReinstallOutcome parseReinstallOutcome(int status, String body) {
        if (status == 501) return new ReinstallOutcome(ReinstallOutcome.Kind.UNSUPPORTED, null);
        if (status == 404) {
            String code = extractString(body, "error");
            if (!GameFinds.isBlank(code)) {
                return new ReinstallOutcome(ReinstallOutcome.Kind.ERROR,
                        firstNonEmpty(extractString(body, "message"), "That game was not found."));
            }
            return new ReinstallOutcome(ReinstallOutcome.Kind.UNSUPPORTED, null);
        }
        if (status == 200) {
            return new ReinstallOutcome(ReinstallOutcome.Kind.OK,
                    firstNonEmpty(extractString(body, "message"), "Opening the store on the PC."));
        }
        if (status == 409) {
            String code = extractString(body, "error");
            String msg = firstNonEmpty(extractString(body, "message"), "No store install link for this game.");
            if ("no_store".equals(code)) return new ReinstallOutcome(ReinstallOutcome.Kind.NO_STORE, msg);
            return new ReinstallOutcome(ReinstallOutcome.Kind.ERROR, msg);
        }
        if (status == 400) {
            return new ReinstallOutcome(ReinstallOutcome.Kind.ERROR,
                    firstNonEmpty(extractString(body, "message"), extractString(body, "error"), "Could not start the reinstall."));
        }
        return null;
    }

    // ---------------------------------------------------------------- Helpers

    private static GameFinds.FoundState handleFoundResponse(String pcId, KynthosApi.RawResponse raw) throws IOException {
        if (isUnsupported(raw.status, raw.body)) {
            if (pcId != null) LAST_FOUND.remove(pcId);
            return null;
        }
        if (raw.status < 200 || raw.status >= 300) {
            throw apiError(raw, "Could not load found games.");
        }
        GameFinds.FoundState state = GameFinds.parseFoundState(raw.body);
        if (state == null) {
            throw new IOException("The PC sent an empty found-games answer.");
        }
        rememberFound(pcId, state);
        return state;
    }

    private static GameFinds.GamesSettings handleSettingsResponse(String pcId, KynthosApi.RawResponse raw) throws IOException {
        if (isUnsupported(raw.status, raw.body)) {
            if (pcId != null) LAST_SETTINGS.remove(pcId);
            return null;
        }
        if (raw.status < 200 || raw.status >= 300) {
            throw apiError(raw, "Could not load Games settings.");
        }
        GameFinds.GamesSettings settings = GameFinds.parseGamesSettings(raw.body);
        if (settings == null) {
            throw new IOException("The PC sent an empty Games settings answer.");
        }
        rememberSettings(pcId, settings);
        return settings;
    }

    private static boolean handleOkResponse(KynthosApi.RawResponse raw, String fallback) throws IOException {
        if (isUnsupported(raw.status, raw.body)) return false;
        if (raw.status < 200 || raw.status >= 300) {
            throw apiError(raw, fallback);
        }
        return true;
    }

    private static boolean isUnsupported(int status, String body) {
        if (status == 501) return true;
        return status == 404 && GameFinds.isBlank(extractString(body, "error"));
    }

    private static KynthosApi.ApiException apiError(KynthosApi.RawResponse raw, String fallback) {
        String msg = firstNonEmpty(extractString(raw.body, "message"), extractString(raw.body, "error"), fallback);
        return new KynthosApi.ApiException(raw.status, msg).at(raw.answered);
    }

    static String extractString(String json, String field) {
        if (GameFinds.isBlank(json)) return null;
        try {
            JsonObject obj = GSON.fromJson(json, JsonObject.class);
            if (obj != null && obj.has(field)) {
                JsonElement el = obj.get(field);
                if (el != null && el.isJsonPrimitive()) return el.getAsString().trim();
            }
        } catch (Exception ignored) {
            // Non-JSON body.
        }
        return null;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (!GameFinds.isBlank(v)) return v.trim();
        }
        return null;
    }
}
