package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Calls the PC's Setup and health routes over HTTPS with the same client and auth as {@link HardwareClient},
 * and keeps the last report per PC so the PC tab, per-PC sheet and detail page can paint at once.
 */
final class SetupHealthClient {
    private static final Gson GSON = new Gson();
    private static final Map<String, SetupHealth.Report> LAST = new ConcurrentHashMap<>();

    private SetupHealthClient() {}

    static final class FixOutcome {
        enum Kind { REPORT, WAITING_ON_PC, ERROR, UNSUPPORTED }

        final Kind kind;
        final SetupHealth.Report report;
        final String message;

        FixOutcome(Kind kind, SetupHealth.Report report, String message) {
            this.kind = kind;
            this.report = report;
            this.message = message;
        }
    }

    /** The last report seen for a PC (or null), for painting before the next call returns. */
    static SetupHealth.Report last(String pcId) {
        return pcId == null ? null : LAST.get(pcId);
    }

    /** GET /pc/setup-health; null when an older PC answers 404 (or 501). */
    static SetupHealth.Report get(KynthosApi api, String pcId) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw("GET", "/pc/setup-health", null);
        return handleReportResponse(pcId, raw);
    }

    /** POST /pc/setup-health/check; pass null id to check everything. Null when an older PC answers 404. */
    static SetupHealth.Report check(KynthosApi api, String pcId, String id) throws IOException {
        Map<String, Object> body = new HashMap<>();
        if (id != null && !id.isEmpty()) body.put("id", id);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/pc/setup-health/check", body);
        return handleReportResponse(pcId, raw);
    }

    /** POST /pc/setup-health/fix for one item id. */
    static FixOutcome fix(KynthosApi api, String pcId, String id) throws IOException {
        Map<String, Object> body = new HashMap<>();
        if (id != null && !id.isEmpty()) body.put("id", id);
        KynthosApi.RawResponse raw = api.callRaw("POST", "/pc/setup-health/fix", body);
        FixOutcome parsed = parseFixOutcome(raw.status, raw.body);
        if (parsed == null) {
            throw KynthosApi.errorFrom(raw);
        }
        if (parsed.kind == FixOutcome.Kind.REPORT && parsed.report != null) {
            remember(pcId, parsed.report);
        } else if (parsed.kind == FixOutcome.Kind.UNSUPPORTED && pcId != null) {
            LAST.remove(pcId);
        }
        return parsed;
    }

    private static SetupHealth.Report handleReportResponse(String pcId, KynthosApi.RawResponse raw) throws IOException {
        if (raw.status == 404 || raw.status == 501) {
            if (pcId != null) LAST.remove(pcId);
            return null;
        }
        if (raw.status < 200 || raw.status >= 300) {
            throw KynthosApi.errorFrom(raw);
        }
        SetupHealth.Report report = SetupHealth.fromJson(raw.body);
        if (report == null) {
            throw new IOException("The PC sent an empty Setup and health answer.");
        }
        remember(pcId, report);
        return report;
    }

    /** Parses a fix HTTP status and JSON body; returns null for unexpected statuses (e.g. 5xx). */
    static FixOutcome parseFixOutcome(int status, String body) {
        if (status == 404 || status == 501) {
            return new FixOutcome(FixOutcome.Kind.UNSUPPORTED, null, null);
        }
        if (status == 200) {
            SetupHealth.Report r = SetupHealth.fromJson(body);
            return r == null ? null : new FixOutcome(FixOutcome.Kind.REPORT, r, null);
        }
        if (status == 202) {
            String msg = extractString(body, "message");
            if (msg == null || msg.isEmpty()) msg = "Finish on the PC.";
            return new FixOutcome(FixOutcome.Kind.WAITING_ON_PC, null, msg);
        }
        if (status == 400 || status == 409) {
            String msg = extractString(body, "message");
            if (msg == null || msg.isEmpty()) msg = extractString(body, "error");
            if (msg == null || msg.isEmpty()) msg = "Could not finish that fix.";
            return new FixOutcome(FixOutcome.Kind.ERROR, null, msg);
        }
        return null;
    }

    private static String extractString(String json, String field) {
        if (json == null || json.trim().isEmpty()) return null;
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

    private static void remember(String pcId, SetupHealth.Report report) {
        if (pcId != null && report != null) LAST.put(pcId, report);
    }
}
