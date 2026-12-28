package app.kynthos.home;

import com.google.gson.Gson;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * What the two TV homes ask the PC (round 25 and 26): a game's look (GET /art/look) and Tonight's picks
 * (POST /tonight). Built on KynthosApi's public {@code cover} (a GET with the token and the route rules);
 * the POST goes through the same client with the same token until KynthosApi offers a JSON post helper
 * (see {@link #over}). Parsing is pure and unit tested. Every failure is an IOException the caller treats
 * as "stay quiet": 429, 502 and 503 included.
 */
final class TvPcCalls {
    /** The two calls over some transport (the real one, or a fake in tests). */
    interface Transport {
        /** The body of a GET to a path under the PC's origin (starts with /api/v1). */
        String get(String path) throws IOException;

        /** The body of a POST of {@code json} to a path under the PC's origin. */
        String post(String path, String json) throws IOException;
    }

    /** Tonight's answer. */
    static final class Tonight {
        final TonightState.Mode mode;
        final List<TonightState.Pick> picks;
        final boolean cached;
        final long ageSeconds;

        Tonight(TonightState.Mode mode, List<TonightState.Pick> picks, boolean cached, long ageSeconds) {
            this.mode = mode;
            this.picks = picks;
            this.cached = cached;
            this.ageSeconds = ageSeconds;
        }
    }

    private final Transport transport;

    TvPcCalls(Transport transport) {
        this.transport = transport;
    }

    /**
     * The real transport. GET uses KynthosApi.cover (token, home-network pin, tunnel rules). POST is sent
     * with KynthosApi's shared client and the paired token to the paired address; if KynthosApi gets a public
     * JSON post helper, point {@code post} at it so POST takes the same route rules as GET.
     */
    static TvPcCalls over(KynthosApi api, KynthosConfig config) {
        return new TvPcCalls(new Transport() {
            @Override
            public String get(String path) throws IOException {
                return new String(api.cover(path), StandardCharsets.UTF_8);
            }

            @Override
            public String post(String path, String json) throws IOException {
                return api.postJson(path, json);
            }
        });
    }

    // ---------------------------------------------------------------- Calls

    static String lookPath(String gameKey) {
        return "/api/v1/art/look?key=" + encode(gameKey);
    }

    /** A game's accent and extra scrim; {@link HeroLook#NONE} when the PC cannot say. Blocking: call off the main thread. */
    HeroLook look(String gameKey) throws IOException {
        return HeroLook.parse(transport.get(lookPath(gameKey)));
    }

    /** Tonight's picks. Blocking: call off the main thread. */
    Tonight tonight(TonightState.Mode mode, int freeMinutes, List<String> tvApps) throws IOException {
        return tonight(mode, freeMinutes, tvApps, null);
    }

    /** As above, skipping the PC's cache and the titles in {@code exclude} (the person does not want those). */
    Tonight tonight(TonightState.Mode mode, int freeMinutes, List<String> tvApps, List<String> exclude) throws IOException {
        String answer = transport.post("/api/v1/tonight", tonightBody(mode, freeMinutes, tvApps, exclude));
        Tonight t = parseTonight(answer, mode);
        if (t == null) throw new IOException("Tonight answer not readable");
        return t;
    }

    // ---------------------------------------------------------------- Pure parts

    private static final class Body {
        String mode;
        int free_minutes;
        String[] apps;
        /** Left out of the body (null) unless there are titles to skip, so a plain ask is unchanged. */
        String[] exclude;
    }

    static String tonightBody(TonightState.Mode mode, int freeMinutes, List<String> tvApps) {
        return tonightBody(mode, freeMinutes, tvApps, null);
    }

    /** The POST body; {@code exclude} (blank titles dropped) is added only when it has something in it. */
    static String tonightBody(TonightState.Mode mode, int freeMinutes, List<String> tvApps, List<String> exclude) {
        Body b = new Body();
        b.mode = mode.wire;
        b.free_minutes = Math.max(0, freeMinutes);
        b.apps = tvApps == null ? new String[0] : tvApps.toArray(new String[0]);
        List<String> skip = new ArrayList<>();
        if (exclude != null) {
            for (String t : exclude) {
                if (t != null && !t.trim().isEmpty()) skip.add(t.trim());
            }
        }
        b.exclude = skip.isEmpty() ? null : skip.toArray(new String[0]);
        return new Gson().toJson(b);
    }

    private static final class PickDto {
        String title;
        String why;
        int minutes;
    }

    private static final class Reply {
        String mode;
        PickDto[] picks;
        boolean cached;
        long age_seconds;
    }

    /** The PC's reply as picks (blank titles dropped), or null when it is not readable. */
    static Tonight parseTonight(String json, TonightState.Mode asked) {
        if (json == null || json.isEmpty()) return null;
        try {
            Reply r = new Gson().fromJson(json, Reply.class);
            if (r == null || r.picks == null) return null;
            List<TonightState.Pick> picks = new ArrayList<>();
            for (PickDto p : r.picks) {
                if (p == null || p.title == null || p.title.trim().isEmpty()) continue;
                picks.add(new TonightState.Pick(p.title.trim(), p.why, p.minutes));
            }
            TonightState.Mode m = r.mode == null ? asked : TonightState.Mode.fromWire(r.mode);
            return new Tonight(m, picks, r.cached, Math.max(0L, r.age_seconds));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The status a failed call carries (429, 502, 503...), or 0 when it never reached the PC. */
    static int statusOf(IOException e) {
        return e instanceof KynthosApi.ApiException ? ((KynthosApi.ApiException) e).status : 0;
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
