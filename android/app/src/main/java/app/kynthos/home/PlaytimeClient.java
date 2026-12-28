package app.kynthos.home;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * HTTP client for phone-only playtime reads ({@code /pc/playtime/summary} and
 * {@code /pc/playtime/game}). Uses {@link KynthosApi#callRaw} (same route, signing
 * and pinned TLS as other PC clients), caches successful answers in memory for
 * 60 seconds per request, and returns a {@link Result} without throwing to UI.
 */
final class PlaytimeClient {
    static final String RANGE_WEEK = "week";
    static final String RANGE_MONTH = "month";
    static final String RANGE_LAST_MONTH = "last_month";
    static final long CACHE_TTL_MS = 60_000L;

    private static final String MSG_UNSUPPORTED = "Update Kynthos on the PC to see Playtime.";
    private static final String MSG_UNPAIRED = "Pair this phone with your PC again.";
    private static final String MSG_BAD_REPLY = "The PC sent an unreadable playtime answer.";
    private static final String MSG_FALLBACK = "Could not load playtime.";

    private static final Map<String, CacheEntry<PlaytimeModels.Summary>> SUMMARY_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, CacheEntry<PlaytimeModels.GameInfo>> GAME_CACHE = new ConcurrentHashMap<>();

    private PlaytimeClient() {}

    enum Status { OK, UNSUPPORTED, ERROR }

    static final class Result<T> {
        final Status status;
        final T value;
        final String message;

        private Result(Status status, T value, String message) {
            this.status = status;
            this.value = value;
            this.message = message;
        }

        static <T> Result<T> ok(T value) {
            return new Result<>(Status.OK, value, null);
        }

        static <T> Result<T> unsupported(String message) {
            return new Result<>(Status.UNSUPPORTED, null, message);
        }

        static <T> Result<T> error(String message) {
            return new Result<>(Status.ERROR, null, message);
        }

        boolean isOk() {
            return status == Status.OK && value != null;
        }
    }

    interface Transport {
        KynthosApi.RawResponse get(String path) throws IOException;
    }

    private static final class CacheEntry<T> {
        final T value;
        final long expiresAtMs;

        CacheEntry(T value, long expiresAtMs) {
            this.value = value;
            this.expiresAtMs = expiresAtMs;
        }
    }

    /** Clears all cached playtime responses (for tests or pairing changes). */
    static void clearCache() {
        SUMMARY_CACHE.clear();
        GAME_CACHE.clear();
    }

    /** Returns a fresh cached summary for {@code pcId} and {@code range}, or null. */
    static PlaytimeModels.Summary peekSummary(String pcId, String range) {
        return peekSummary(pcId, range, System.currentTimeMillis());
    }

    static PlaytimeModels.Summary peekSummary(String pcId, String range, long nowMs) {
        String key = summaryCacheKey(pcId, normalizeRange(range));
        CacheEntry<PlaytimeModels.Summary> entry = SUMMARY_CACHE.get(key);
        if (entry != null && entry.expiresAtMs > nowMs) {
            return entry.value;
        }
        return null;
    }

    /** GET /pc/playtime/summary?range=week|month|last_month. Never throws. */
    static Result<PlaytimeModels.Summary> getSummary(KynthosApi api, String pcId, String range) {
        Transport t = api == null ? null : path -> api.callRaw("GET", path, null);
        return getSummary(t, pcId, range, System.currentTimeMillis());
    }

    static Result<PlaytimeModels.Summary> getSummary(Transport transport, String pcId, String range, long nowMs) {
        String normRange = normalizeRange(range);
        String key = summaryCacheKey(pcId, normRange);
        CacheEntry<PlaytimeModels.Summary> cached = SUMMARY_CACHE.get(key);
        if (cached != null && cached.expiresAtMs > nowMs) {
            return Result.ok(cached.value);
        }
        if (transport == null) {
            return Result.error(MSG_FALLBACK);
        }
        try {
            KynthosApi.RawResponse raw = transport.get(summaryPath(normRange));
            Result<PlaytimeModels.Summary> res = parseRawSummary(raw);
            if (res.isOk()) {
                SUMMARY_CACHE.put(key, new CacheEntry<>(res.value, nowMs + CACHE_TTL_MS));
            }
            return res;
        } catch (Exception e) {
            return errorFromException(e);
        }
    }

    /** GET /pc/playtime/game?key=<game_key>. Never throws. */
    static Result<PlaytimeModels.GameInfo> getGame(KynthosApi api, String pcId, String gameKey) {
        Transport t = api == null ? null : path -> api.callRaw("GET", path, null);
        return getGame(t, pcId, gameKey, System.currentTimeMillis());
    }

    static Result<PlaytimeModels.GameInfo> getGame(Transport transport, String pcId, String gameKey, long nowMs) {
        if (gameKey == null || gameKey.trim().isEmpty()) {
            return Result.error(MSG_FALLBACK);
        }
        String trimmedKey = gameKey.trim();
        String cacheKey = gameCacheKey(pcId, trimmedKey);
        CacheEntry<PlaytimeModels.GameInfo> cached = GAME_CACHE.get(cacheKey);
        if (cached != null && cached.expiresAtMs > nowMs) {
            return Result.ok(cached.value);
        }
        if (transport == null) {
            return Result.error(MSG_FALLBACK);
        }
        try {
            KynthosApi.RawResponse raw = transport.get(gamePath(trimmedKey));
            Result<PlaytimeModels.GameInfo> res = parseRawGame(raw);
            if (res.isOk()) {
                GAME_CACHE.put(cacheKey, new CacheEntry<>(res.value, nowMs + CACHE_TTL_MS));
            }
            return res;
        } catch (Exception e) {
            return errorFromException(e);
        }
    }

    static String normalizeRange(String range) {
        if (RANGE_WEEK.equals(range) || RANGE_MONTH.equals(range) || RANGE_LAST_MONTH.equals(range)) {
            return range;
        }
        return RANGE_MONTH;
    }

    static String summaryPath(String range) {
        return "/pc/playtime/summary?range=" + encodeQuery(normalizeRange(range));
    }

    static String gamePath(String gameKey) {
        return "/pc/playtime/game?key=" + encodeQuery(gameKey == null ? "" : gameKey.trim());
    }

    private static Result<PlaytimeModels.Summary> parseRawSummary(KynthosApi.RawResponse raw) {
        Result<PlaytimeModels.Summary> fail = checkRawError(raw);
        if (fail != null) return fail;
        PlaytimeModels.Summary parsed = PlaytimeModels.parseSummary(raw.body);
        if (parsed == null) return Result.error(MSG_BAD_REPLY);
        return Result.ok(parsed);
    }

    private static Result<PlaytimeModels.GameInfo> parseRawGame(KynthosApi.RawResponse raw) {
        Result<PlaytimeModels.GameInfo> fail = checkRawError(raw);
        if (fail != null) return fail;
        PlaytimeModels.GameInfo parsed = PlaytimeModels.parseGameInfo(raw.body);
        if (parsed == null) return Result.error(MSG_BAD_REPLY);
        return Result.ok(parsed);
    }

    private static <T> Result<T> checkRawError(KynthosApi.RawResponse raw) {
        if (raw == null) return Result.error(MSG_FALLBACK);
        if (isUnsupported(raw.status, raw.body)) {
            return Result.unsupported(MSG_UNSUPPORTED);
        }
        if (raw.status == 401) {
            return Result.error(MSG_UNPAIRED);
        }
        if (raw.status < 200 || raw.status >= 300) {
            return Result.error(parseErrorMessage(raw.status, raw.body));
        }
        return null;
    }

    private static <T> Result<T> errorFromException(Exception e) {
        if (e instanceof KynthosApi.ApiException && ((KynthosApi.ApiException) e).status == 401) {
            return Result.error(MSG_UNPAIRED);
        }
        return Result.error(KynthosText.failureWords(e));
    }

    static boolean isUnsupported(int status, String body) {
        if (status == 501) return true;
        if (status != 404) return false;
        String err = PlaytimeModels.extractJsonString(body, "error");
        return err == null || err.isEmpty();
    }

    private static String parseErrorMessage(int status, String body) {
        String msg = PlaytimeModels.extractJsonString(body, "message");
        if (msg != null && !msg.isEmpty()) return msg;
        String err = PlaytimeModels.extractJsonString(body, "error");
        if (err != null && !err.isEmpty() && !err.startsWith("HTTP ")) return err;
        return status >= 500 ? MSG_FALLBACK : "Could not load playtime (HTTP " + status + ").";
    }

    private static String summaryCacheKey(String pcId, String range) {
        return (pcId == null ? "" : pcId) + "|" + range;
    }

    private static String gameCacheKey(String pcId, String gameKey) {
        return (pcId == null ? "" : pcId) + "|" + gameKey;
    }

    private static String encodeQuery(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return value;
        }
    }
}
