package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Blocking client for Kynthos's remote API. Call from a background thread.
 */
public final class KynthosApi {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Gson GSON = new Gson();

    private final KynthosConfig config;
    private final OkHttpClient http;
    /** No read timeout: the event stream stays open. */
    private final OkHttpClient streamHttp;

    public KynthosApi(KynthosConfig config) {
        this(config, 8_000, 180);
    }

    /** The installed build (e.g. 20.2.6-kynthos.261009.0025), sent to the PC on every call; set by KynthosConfig. */
    private static volatile String appVersion = "";

    static void setAppVersion(String version) {
        appVersion = version == null ? "" : version;
    }

    /** The home-network certificate this client pins the PC's home address to (learned, see LanRoute). */
    private volatile String lanFp;
    /** Keeps a learned home certificate for the pairing (config) it was learned for. */
    private static volatile java.util.function.BiConsumer<KynthosConfig, String> lanFpSink;
    /** The tunnel network's socket factory, or null when the tunnel is not up (installed by KynthosConfig). */
    private static volatile java.util.function.Supplier<javax.net.SocketFactory> tunnelSockets = () -> null;
    private static final int LAN_CONNECT_SECONDS = 3;
    /** The pinned socket factory for one fingerprint, rebuilt only when that value changes. */
    private volatile LanTls lanTls;

    /** This PC's route picker, or null for an unpaired (anonymous) client that talks to one address only. */
    private final KynthosRoute route;

    private static final class LanTls {
        final String fp;
        final javax.net.ssl.SSLSocketFactory factory;
        final javax.net.ssl.X509TrustManager trust;

        LanTls(String fp, javax.net.ssl.SSLSocketFactory factory, javax.net.ssl.X509TrustManager trust) {
            this.fp = fp;
            this.factory = factory;
            this.trust = trust;
        }
    }

    /** Installed by KynthosConfig: where a learned home certificate is kept. */
    static void setLanFpSink(java.util.function.BiConsumer<KynthosConfig, String> sink) {
        lanFpSink = sink;
    }

    static java.util.function.Supplier<javax.net.SocketFactory> tunnelSocketSupplier() {
        return tunnelSockets;
    }

    static void setTunnelSocketFactory(java.util.function.Supplier<javax.net.SocketFactory> sockets) {
        tunnelSockets = sockets == null ? () -> null : sockets;
    }

    /**
     * Plain HTTP to an away-network address leaves through the tunnel's own network only, so it can
     * never go out over Wi-Fi to whoever answers at that number. Refused when the tunnel is gone.
     */
    private static OkHttpClient tunnelBound(OkHttpClient base, Request req) throws IOException {
        if (!KynthosAddress.needsTunnelBinding(req.url().host(), req.isHttps())) return base;
        javax.net.SocketFactory sockets = tunnelSockets.get();
        if (sockets == null) throw new IOException("The away-from-home connection to your PC is not on. Turn it on first.");
        return base.newBuilder().socketFactory(sockets).build();
    }

    /** The home-first probe: a short connect time so a phone that is away falls back to the relay quickly. */
    static KynthosApi withConnectMillis(KynthosConfig config, int connectMillis) {
        return new KynthosApi(config, connectMillis, 20);
    }

    private final int connectMillis;
    private final int readSeconds;

    /**
     * One connection pool for every KynthosApi in the app (2026-12-11). Each KynthosApi used to build its own pool, and every
     * pool kept idle sockets for five minutes: with the per-PC route making many short-lived KynthosApi objects the phone
     * held more than the PC's 16 connections per device, and the PC then closed every new one at once (seen on the
     * Note 20 as "handshake closed" and "connection reset"). Idle sockets now close after 30 s.
     */
    private static final okhttp3.ConnectionPool SHARED_POOL = new okhttp3.ConnectionPool(4, 30, TimeUnit.SECONDS);

    private KynthosApi(KynthosConfig config, int connectMillis, int readSeconds) {
        this.config = config;
        this.connectMillis = connectMillis;
        this.readSeconds = readSeconds;
        this.lanFp = config.lanFp;
        // Every client with a pairing gets the route of ITS OWN PC (from its config), never the in-use one.
        this.route = config.token == null || config.token.isEmpty() ? null : KynthosRoute.forPc(KynthosPcs.localIdFor(config));
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectionPool(SHARED_POOL)
                .connectTimeout(connectMillis, TimeUnit.MILLISECONDS)
                .readTimeout(readSeconds, TimeUnit.SECONDS)
                // The cleartext guard below is an application interceptor and does not see redirect
                // follow-ups, so a redirect could carry a token to another host or to plain HTTP.
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor(chain -> {
                    Request r = chain.request();
                    refuseCleartext(config, r);
                    String v = appVersion;
                    return chain.proceed(v.isEmpty() ? r : r.newBuilder().header("X-Kynthos-Version", v).build());
                });
        if (config.usesTls()) {
            // Home network: only the certificate pinned at pairing is accepted. The name check is
            // skipped on purpose, because the pin already names exactly one certificate.
            javax.net.ssl.X509TrustManager pinned = KynthosPin.trustManager(config.fp);
            builder.sslSocketFactory(KynthosPin.socketFactory(pinned), pinned).hostnameVerifier((h, s) -> true);
        }
        this.http = builder.build();
        this.streamHttp = http.newBuilder().readTimeout(0, TimeUnit.SECONDS).build();
    }

    /**
     * Nothing that carries a token or a pairing code goes out as plain text on the home network:
     * a request to this PC over HTTP is refused unless the address is one where plain HTTP is
     * allowed (the away-from-home network, this device, the emulator). {@code GET /hello} holds
     * nothing secret and may always be plain.
     */
    private static void refuseCleartext(KynthosConfig config, Request r) throws IOException {
        if (r.isHttps()) return;
        String host = r.url().host();
        // A token never goes out as plain text to a home-network address, whoever asked for it.
        if (r.header("Authorization") != null && KynthosAddress.isHomeNetwork(host)) {
            throw new IOException("A secure connection to your PC is needed. Pair this device with your PC again.");
        }
        boolean ownHost = host.equals(config.host) || host.equals(config.altHost);
        if (!ownHost || KynthosAddress.plainAllowed(host)) return;
        if (r.url().encodedPath().endsWith("/hello")) return;
        throw new IOException("A secure connection to your PC is needed. Pair this device with your PC again.");
    }

    /**
     * The one place a call picks its route: this PC's {@link KynthosRoute} chooses among the PC's saved
     * addresses (the one on this phone's own network first, then the tunnel), probing them at once when
     * nothing is known for this network. A client with no pairing (pairing and /hello calls) goes to its one
     * address as it always did.
     */
    private Response exec(Request req, OkHttpClient base) throws IOException {
        return exec(req, base, null);
    }

    private Response exec(Request req, OkHttpClient base, Endpoint[] used) throws IOException {
        if (route == null || !KynthosRoute.hasHost() || !req.url().host().equals(config.host)) {
            return tunnelBound(base, req).newCall(req).execute();
        }
        return route.execute(req, fallbackEndpoint(), !pin().isEmpty(), config.hostId, this::probe,
                (r, ep) -> clientFor(base, ep, r).newCall(r).execute(), used);
    }

    /** The paired address as an endpoint (used when no saved address works). */
    private Endpoint fallbackEndpoint() {
        Endpoint e = Endpoint.of(config.host, config.port, null, 0, config.usesTls());
        return e != null ? e : Endpoint.of("127.0.0.1", config.port, null, 0, false);
    }

    /** The certificate every TLS endpoint of this PC is pinned to: the paired one, else the learned one. */
    private String pin() {
        return !config.fp.isEmpty() ? config.fp : lanFp;
    }

    /** {@code GET /hello} on one endpoint with the short probe timeout; returns the pc_id it answered with. */
    private String probe(Endpoint ep) throws IOException {
        Request r = new Request.Builder()
                .url((ep.tls ? "https://" : "http://") + ep.ip + ":" + ep.port + "/api/v1/hello")
                .get().build();
        OkHttpClient probeBase = http.newBuilder()
                .connectTimeout(KynthosRoute.PROBE_MS, TimeUnit.MILLISECONDS)
                .readTimeout(KynthosRoute.PROBE_MS, TimeUnit.MILLISECONDS)
                .callTimeout(KynthosRoute.PROBE_MS, TimeUnit.MILLISECONDS).build();
        OkHttpClient c = clientFor(probeBase, ep, r, KynthosRoute.PROBE_MS);
        try (Response res = c.newCall(r).execute()) {
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) throw new IOException("HTTP " + res.code());
            Hello h = GSON.fromJson(body.string(), Hello.class);
            if (h == null || !"Kynthos".equals(h.product)) throw new IOException("Not a Kynthos PC");
            String id = KynthosPcInfo.cleanId(h.hostId);
            return id == null ? "" : id;
        }
    }

    private OkHttpClient clientFor(OkHttpClient base, Endpoint ep, Request req) throws IOException {
        return clientFor(base, ep, req, LAN_CONNECT_SECONDS * 1000);
    }

    /** The client for one endpoint: pinned TLS for a TLS endpoint, the tunnel's own network for a tailscale one. */
    private OkHttpClient clientFor(OkHttpClient base, Endpoint ep, Request req, int connectMs) throws IOException {
        if (ep.tls) return pinnedClient(base, pin(), connectMs);
        return tunnelBound(base, req);
    }

    /** {@code base} with every connection pinned to {@code fp} and a short connect timeout. */
    private OkHttpClient pinnedClient(OkHttpClient base, String fp, int connectMs) {
        LanTls tls = lanTls;
        if (tls == null || !fp.equals(tls.fp)) {
            javax.net.ssl.X509TrustManager tm = KynthosPin.trustManager(fp);
            tls = new LanTls(fp, KynthosPin.socketFactory(tm), tm);
            lanTls = tls;
        }
        return base.newBuilder()
                .connectTimeout(Math.min(connectMs, Math.max(connectMillis, 1)), TimeUnit.MILLISECONDS)
                .sslSocketFactory(tls.factory, tls.trust)
                .hostnameVerifier((h, s) -> true)
                .build();
    }

    /** The shared client (for tests). */
    OkHttpClient sharedClient() {
        return http;
    }

    /** Short timeouts, for widgets and the Quick Settings tile (Android gives them ~10 s). */
    public static KynthosApi quick(KynthosConfig config) {
        return new KynthosApi(config, 3_000, 4);
    }

    /** Short timeouts for one specific paired PC (its route comes from {@code config}, not from the in-use PC). */
    public static KynthosApi quickForPc(android.content.Context context, String pcId, KynthosConfig config) {
        return new KynthosApi(config, 3_000, 4);
    }

    /** The endpoint a long-lived stream should open on, or null to use the paired address as it is. */
    Endpoint streamEndpoint() {
        if (route == null || !KynthosRoute.hasHost()) return null;
        KynthosRoute.Host h = KynthosRoute.currentHost();
        KynthosRoute.Net net = h.net();
        Endpoint ep = route.current(net, h.endpoints(route.pcId), !pin().isEmpty());
        return ep;
    }

    /** One bare connection to the address in use: the network's own round trip, without the PC's work on an answer. */
    void touch(int timeoutMs) throws IOException {
        Endpoint ep = streamEndpoint();
        java.net.InetSocketAddress at = ep != null ? new java.net.InetSocketAddress(ep.ip, ep.port)
                : new java.net.InetSocketAddress(config.host, config.port);
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(at, timeoutMs);
        }
    }

    KynthosConfig config() {
        return config;
    }

    /**
     * The same PC with a short read time (8 s), for calls the screen can do without: the app list, the running
     * session and the play history. They ask the PC app, which asks the streaming host; a wedged host held each
     * for the full 180 s, one after another, behind the game list (2026-11-28).
     */
    public KynthosApi optional() {
        return new KynthosApi(config, 8_000, 8);
    }

    public static class ApiException extends IOException {
        public final int status;
        /** The PC's machine-readable reason ("wrong", "expired", "rateLimited", ...), or empty. */
        public final String reason;
        /** Seconds to wait before trying again, from a 429; 0 otherwise. */
        public final int retryAfterSeconds;
        /** The address that answered ("" and 0 when not known), so a 401 can be tied to one machine. */
        public String host = "";
        public int port;

        ApiException(int status, String message) {
            this(status, message, "", 0);
        }

        ApiException(int status, String message, String reason, int retryAfterSeconds) {
            super(message);
            this.status = status;
            this.reason = reason == null ? "" : reason;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        /** Records which address answered; returns this for {@code throw new ApiException(...).at(url)}. */
        ApiException at(HttpUrl answered) {
            if (answered != null) {
                this.host = answered.host();
                this.port = answered.port();
            }
            return this;
        }
    }

    // ---- Response shapes (mirrors of kynthos-remote/src/routes.rs) ----

    public static class Status {
        public String app_version;
        public boolean apollo_reachable;
        public String host_name;
        public String host_uuid;
        /** The PC's home-network IPv4 addresses (StreamProfile). */
        public java.util.List<String> lan_ips;
        /** SHA-256 of the certificate the PC's home address serves; absent when its LAN mode is off. */
        public String lan_fp;
        /**
         * Set by {@link KynthosApi#status} when this answer came over a path that proves who sent it (the
         * tunnel, or pinned TLS). Transient: never read from or written to JSON, so a PC cannot vouch
         * for itself. {@code lan_ips} is persisted only when this is true.
         */
        public transient boolean lanAuthenticated;

        /** The PC's home addresses, or null unless this answer was authenticated (safe to persist). */
        public java.util.List<String> trustedLanIps() {
            return lanAuthenticated ? lan_ips : null;
        }
        /** The PC's Tailscale address (newer PC apps, 2026-12-11); absent when Tailscale is down. */
        public String tailscale_ip;

        /** The PC's Tailscale address, or null unless this answer was authenticated (safe to persist). */
        public String trustedTailscaleIp() {
            return lanAuthenticated ? tailscale_ip : null;
        }
        /** What this phone may do on the PC: "full" or "player"; absent on an older PC app and for a TV. */
        public String access;
        /** The PC's identity (connection core spec); absent on an older PC app. */
        public String pc_id;
        public String kind;
        /** Every address the PC can be reached at; absent on an older PC app. */
        public java.util.List<Endpoint.Raw> endpoints;

        /** The PC's endpoints, or null unless this answer was authenticated (safe to persist). */
        java.util.List<Endpoint> trustedEndpoints() {
            return lanAuthenticated ? Endpoint.fromRaw(endpoints) : null;
        }
    }

    public static class LibraryEntry {
        public String game_key;
        public String title;
        public String apollo_uuid;
        /** Whether this is the Windows desktop; null on an older PC app (then the name decides). */
        public Boolean is_desktop;
        /** The name picked on the PC, shown in place of title; never used to launch or match. May be null. */
        public String display_name;
        public String orientation;
        public boolean exe_exists;
        /** User chose Keep while files are missing (stays greyed, no prompt). */
        public boolean kept;
        /** True when a store install link exists (steam, epic, gog). */
        public boolean can_reinstall;
        /** Store id ("steam", "epic", "gog", "hoyoplay", "xbox", "ea", "folder"), or null. */
        public String store;
        public String cover;
        /** "v1.16 available" when a newer version is available. */
        public String update;
        /** Round 96: the colour the lights take while this game streams (from its art), "#rrggbb" or null. */
        public String light_color;
        /** Round 96: whether this game may change the lights at all. */
        public boolean lights_enabled;
        /** Lights Plus: "auto", "custom", "profile", or "off" (nullable on older PCs). */
        public String light_mode;
        /** Lights Plus: chosen profile id when light_mode is "profile" (nullable). */
        public String light_profile_id;
        /** Collection ids this game belongs to (nullable on older PCs). */
        public List<String> collections;
        /** Per-game stream profile ("very_good", "good", "ok", "poor", "very_poor", or null when Phone decides). */
        public String stream_profile;
        /** Normalized focal point [x, y] in 0..1 for cropped hero/banner art (nullable). */
        public float[] focus;
        /** Logo drop-shadow preset ("shadow", "glow", or null for original). */
        public String logo_style;
        /** Set only on a merged "All PCs" entry: the local ids of every PC that has this game (never saved). */
        public transient java.util.List<String> pc_ids;
        /** On a merged entry: each of those PCs' own game key for this game (PC id to key). */
        public transient java.util.Map<String, String> pc_keys;
    }

    public static class Job {
        public String id;
        public String title;
        public String image;
        public String source;
        public String state;
        public long queue_position;
        public double progress;
        public long download_speed;
        public long total_bytes;
        public long completed_bytes;
        public int parts_total;
        public int parts_done;
        public int retry_attempts;
        public int retry_max;
        public String last_error;
        public String next_retry_at;
    }

    /** The newest Kynthos build Kynthos holds for one CPU type. */
    public static class KynthosLatest {
        public long version_code;
        public String version_name;
        public long size_bytes;
        public String notes;
        /** SHA-256 of the APK (hex); absent from an older PC. */
        public String sha256;
    }

    /** What is streaming now (kynthos-apollo CurrentSession). */
    public static class CurrentSession {
        public String app_uuid;
        public String app_name;
        public String device;
        public String orientation;
        public String started_at;
        public long seconds;
        /**
         * False while the game runs on the PC with no device connected (it can
         * still be resumed). Null from older PCs, which means connected.
         */
        public Boolean connected;
        /** True while the game is paused on the PC. Absent from older PCs. */
        public Boolean paused;
        /** True when the paused game's virtual screen is gone (it cannot be resumed). Absent from older PCs. */
        public Boolean screen_lost;
    }

    public static class SessionResponse {
        public CurrentSession session;
    }

    /** Merged live stream state from GET /stream/live (or {} when idle). */
    public static class LiveView {
        public String device;
        public String game_key;
        public String game_title;
        public String cover;
        public String started_at;
        public long seconds;
        public String route;
        public Double fps;
        public Double bitrate_kbps;
        public Integer width;
        public Integer height;

        public boolean isActive() {
            return (device != null && !device.isEmpty()) || (game_title != null && !game_title.isEmpty());
        }
    }

    public static class PlayedGame {
        public String app_uuid;
        public String app_name;
        public int plays;
        public long total_seconds;
        public String last_played;
        public String last_device;
    }

    public static class History {
        public List<PlayedGame> games;
    }

    public static class Drive {
        public String root;
        public long free_bytes;
        public long total_bytes;
        public long floor_bytes;
        public boolean below_floor;
    }

    public static class Health {
        public List<Drive> drives;
        public int downloading;
        public int queued;
        public int installing;
        public Long idle_seconds;
        /** The PC's system drive, "C:" (additive; absent on an older PC, see Drives). */
        public String systemDrive;
    }

    public static class Power {
        public boolean has_battery;
        public boolean charging;
        public boolean on_battery;
        public Integer battery_percent;
        public Integer minutes_left;
    }

    public static class DisplayInfo {
        public int width;
        public int height;
        public int scale;
        public int recommended;
    }

    public static class DisplayState {
        public List<DisplayInfo> displays;
        public boolean taskbar_autohide;
    }

    public static class Volume {
        public int level;
        public boolean muted;
    }

    public static class PowerResponse {
        public boolean done;
        public String confirm;
        public String warning;
    }

    public static class GameOptions {
        public String game_key;
        public String default_shape;
        public long resolution_boost;
        public boolean quit_on_disconnect;
        public String save_backup_folder;
        /** When the PC last copied this game's saves (an ISO time); null when it never did or the PC does not say. */
        public String last_backup;
        /** The program the game starts, from the PC's catalog; null when the game has none or the PC is older. */
        public String program_path;
    }

    /** One kept copy of a game's saves; {@code at} is the PC's local time, {@code yyyy-MM-ddTHH:mm:ss}. */
    public static class SaveCopy {
        public String file;
        public String at;
        public long bytes;
        /** "before_play", "after_play" or "before_bring_back". */
        public String reason;
        public boolean on_pc;
        public boolean on_server;
        public boolean waiting;
    }

    /** Save keeper for one game (round 124): what {@code /library/saves} and its actions answer. */
    public static class SavesView {
        public boolean on;
        public String folder;
        public boolean folder_found;
        public boolean running;
        public boolean cloud;
        /** "ok", "offline", or null when no home server is set up. */
        public String server;
        /** The copy that undoes the last bring back, or null. */
        public String undo;
        /** Newest first, at most 10. */
        public List<SaveCopy> copies;
    }

    public static class AppOptions {
        public long resolution_boost;
        public boolean quit_on_disconnect;
    }

    public static class UninstallPlan {
        public String game_key;
        public String title;
        public String folder;
        public long size_bytes;
        public String drive;
        public long free_after_bytes;
        public String refused;
        public String save_backup_folder;
    }

    public static class ArtCandidate {
        public String url;
        public String thumb;
        public int width;
        public int height;
    }

    public static class VerifyRules {
        public boolean notify;
        public boolean auto_torrent;
        public boolean quiet_hours;
    }

    /** CPU and GPU temperature and the battery; any part may be null. */
    public static class Sensors {
        public Float cpu_celsius;
        public Float gpu_celsius;
        public Integer battery_percent;
        public Boolean plugged_in;
        public Boolean charging;
    }

    /** `/pc/ready`: what the Ready check sheet shows (round 86). */
    public static class PcReady {
        public boolean host_answering;
        public Float cpu_celsius;
        public Float gpu_celsius;
        public Integer gpu_memory_used_mb;
        public Integer gpu_memory_total_mb;
        public Integer battery_percent;
        public Boolean plugged_in;
        /** Local time of the newest saves backup, `YYYY-MM-DDTHH:MM:SS`, or null. */
        public String last_backup;
    }

    /** `/pc/audio`: whether the laptop's own speakers stay silent while a stream plays. */
    public static class PcAudio {
        public boolean mute_while_streaming;
    }

    // ---- Calls ----

    /** The TV launcher's layout backed up on the PC, or null when there is none yet. */
    public JsonObject launcherLayout() throws IOException {
        try {
            return send("GET", "/launcher/layout", null, JsonObject.class);
        } catch (ApiException e) {
            if (e.status == 404) return null;
            throw e;
        }
    }

    /** Backs up the TV launcher's layout (a JSON document) on the PC. */
    public void saveLauncherLayout(String json) throws IOException {
        Request.Builder b = new Request.Builder().url(config.baseUrl() + "/launcher/layout")
                .post(RequestBody.create(json, JSON));
        execute(b, JsonObject.class);
    }

    public PcReady ready() throws IOException {
        return execute(new Request.Builder().url(config.baseUrl() + "/pc/ready").get(), PcReady.class);
    }

    /**
     * `/pc/ready/speed` (Ready check): reads a capped sample from the PC for at most {@code maxMs} and returns
     * the measured speed in kb/s, or -1 when nothing arrived or {@code stop} said to give up.
     */
    public int speedSampleKbps(int megabytes, long maxMs, java.util.function.BooleanSupplier stop) throws IOException {
        HttpUrl url = HttpUrl.get(config.baseUrl() + "/pc/ready/speed").newBuilder()
                .addQueryParameter("mb", String.valueOf(megabytes)).build();
        OkHttpClient client = http.newBuilder().readTimeout(maxMs, TimeUnit.MILLISECONDS).build();
        Request request = authed(new Request.Builder().url(url).header("Accept-Encoding", "identity").get()).build();
        try (Response res = exec(request, client)) {
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) throw new ApiException(res.code(), "Speed test not available");
            java.io.InputStream in = body.byteStream();
            byte[] buf = new byte[64 * 1024];
            // The first piece carries the wait for the answer, so the clock starts after it.
            if (in.read(buf) < 0) return -1;
            long start = System.nanoTime();
            long bytes = 0;
            long millis = 0;
            try {
                int n;
                while (millis < maxMs && !stop.getAsBoolean() && (n = in.read(buf)) > 0) {
                    bytes += n;
                    millis = (System.nanoTime() - start) / 1_000_000L;
                }
            } catch (java.io.InterruptedIOException stalled) {
                millis = (System.nanoTime() - start) / 1_000_000L; // a stalled link is measured, not dropped
            }
            return stop.getAsBoolean() ? -1 : ReadyLogic.kbps(bytes, millis);
        }
    }

    public PcAudio audio() throws IOException {
        return execute(new Request.Builder().url(config.baseUrl() + "/pc/audio").get(), PcAudio.class);
    }

    public PcAudio setAudio(boolean muteWhileStreaming) throws IOException {
        String body = "{\"mute_while_streaming\":" + muteWhileStreaming + "}";
        return execute(new Request.Builder().url(config.baseUrl() + "/pc/audio")
                .post(RequestBody.create(body, JSON)), PcAudio.class);
    }

    public Sensors sensors() throws IOException {
        return execute(new Request.Builder().url(config.baseUrl() + "/pc/sensors").get(), Sensors.class);
    }

    /**
     * A JPEG of the PC's main screen, `width` pixels wide. Throws an
     * ApiException with the PC's reason (locked, secure screen) when it
     * cannot be read.
     */
    public byte[] pcScreen(int width) throws IOException {
        HttpUrl url = HttpUrl.get(config.baseUrl() + "/pc/screen").newBuilder()
                .addQueryParameter("width", String.valueOf(width)).build();
        try (Response res = exec(authed(new Request.Builder().url(url).get()).build(), http)) {
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) {
                String reason = body == null ? "" : body.string();
                throw new ApiException(res.code(), reason.contains("locked") ? "The PC is locked" : "The PC screen is not available");
            }
            return body.bytes();
        }
    }

    /** The newest build: the hub's when it has one, else the PC's (a hub without a build answers 404). */
    public KynthosLatest kynthosLatest(String abi) throws IOException {
        return kynthosLatestFor(abi, KynthosUpdate.variant());
    }

    /** The newest build of one variant ("tv" or "phone") for one CPU type; the phone asks for the TV's. */
    public KynthosLatest kynthosLatestFor(String abi, String variant) throws IOException {
        return updateFeed().latest(abi, variant);
    }

    /** The PC's own update routes, as an update feed (private builds). */
    private final UpdateFeed pcFeed = new UpdateFeed() {
        @Override
        public KynthosLatest latest(String abi, String variant) throws IOException {
            return kynthosLatestDirect(abi, variant);
        }

        @Override
        public void download(String abi, java.io.File dest, ByteProgress progress) throws IOException {
            downloadKynthosDirect(abi, dest, progress);
        }
    };

    private UpdateFeed updateFeed() {
        return UpdateFeed.choose(pcFeed);
    }

    private KynthosLatest kynthosLatestDirect(String abi, String variant) throws IOException {
        HttpUrl url = HttpUrl.get(config.baseUrl() + "/kynthos/latest").newBuilder().addQueryParameter("abi", abi)
                .addQueryParameter("variant", variant).build();
        return execute(new Request.Builder().url(url).get(), KynthosLatest.class);
    }

    /** Streams the newest Kynthos APK for `abi` into `dest`. */
    /** Bytes so far and the whole size (0 when the PC does not say), as the update downloads. */
    public interface ByteProgress {
        void at(long done, long total);
    }

    public void downloadKynthos(String abi, java.io.File dest) throws IOException {
        downloadKynthos(abi, dest, null);
    }

    /** Downloads the newest build from this build's update feed (the PC, or GitHub Releases in a public build). */
    public void downloadKynthos(String abi, java.io.File dest, ByteProgress progress) throws IOException {
        updateFeed().download(abi, dest, progress);
    }

    private void downloadKynthosDirect(String abi, java.io.File dest, ByteProgress progress) throws IOException {
        HttpUrl url = HttpUrl.get(config.baseUrl() + "/kynthos/apk").newBuilder().addQueryParameter("abi", abi)
                .addQueryParameter("variant", KynthosUpdate.variant()).build();
        try (Response res = exec(authed(new Request.Builder().url(url).get()).build(), http)) {
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) {
                throw new ApiException(res.code(), "Update download failed (HTTP " + res.code() + ")");
            }
            java.io.File tmp = new java.io.File(dest.getPath() + ".part");
            try (java.io.InputStream in = body.byteStream(); java.io.OutputStream out = new java.io.FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                long total = Math.max(0, body.contentLength());
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (progress != null) progress.at(done, total);
                }
            }
            UpdateVerify.verify(tmp, res.header("X-Kynthos-Sha256"));
            if (dest.exists() && !dest.delete() || !tmp.renameTo(dest)) {
                throw new IOException("Could not save the update");
            }
        }
    }

    // ---- Files shared with the PC (its shared folder; the PC decides where) ----

    public static class SharedFile {
        public String name;
        public long size_bytes;
        public String modified;
    }

    public interface Progress {
        void bytes(long done);
    }

    /** No timeouts while a big file moves; the connection itself still has to open. */
    private OkHttpClient transferHttp() {
        return http.newBuilder().readTimeout(0, TimeUnit.SECONDS).writeTimeout(0, TimeUnit.SECONDS).build();
    }

    public List<SharedFile> sharedFiles() throws IOException {
        return send("GET", "/files", null, new TypeToken<List<SharedFile>>() {}.getType());
    }

    /** Sends `in` to the PC as `name`; returns the name the PC saved it under. */
    public String sendFile(String name, java.io.InputStream in, long length, Progress progress) throws IOException {
        RequestBody body = new RequestBody() {
            @Override
            public MediaType contentType() {
                return MediaType.get("application/octet-stream");
            }

            @Override
            public long contentLength() {
                return length >= 0 ? length : -1;
            }

            @Override
            public void writeTo(okio.BufferedSink sink) throws IOException {
                byte[] buf = new byte[256 * 1024];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    sink.write(buf, 0, n);
                    done += n;
                    if (progress != null) progress.bytes(done);
                }
            }
        };
        HttpUrl url = HttpUrl.get(config.baseUrl() + "/files").newBuilder().addQueryParameter("name", name).build();
        try (Response res = exec(authed(new Request.Builder().url(url).post(body)).build(), transferHttp())) {
            String text = res.body() == null ? "" : res.body().string();
            if (!res.isSuccessful()) {
                throw new ApiException(res.code(), "The PC did not take " + name + " (HTTP " + res.code() + ")");
            }
            JsonObject o = GSON.fromJson(text, JsonObject.class);
            return o != null && o.has("name") ? o.get("name").getAsString() : name;
        }
    }

    /** Streams a shared file from the PC into `out`. */
    public void receiveFile(String name, java.io.OutputStream out, Progress progress) throws IOException {
        HttpUrl url = HttpUrl.get(config.baseUrl() + "/files").newBuilder().addPathSegment(name).build();
        try (Response res = exec(authed(new Request.Builder().url(url).get()).build(), transferHttp())) {
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) {
                throw new ApiException(res.code(), name + " could not be fetched (HTTP " + res.code() + ")");
            }
            try (java.io.InputStream in = body.byteStream()) {
                byte[] buf = new byte[256 * 1024];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (progress != null) progress.bytes(done);
                }
            }
        }
    }

    public void deleteSharedFile(String name) throws IOException {
        HttpUrl url = HttpUrl.get(config.baseUrl() + "/files").newBuilder().addPathSegment(name).addPathSegment("delete").build();
        execute(new Request.Builder().url(url).post(RequestBody.create("{}", JSON)), JsonObject.class);
    }

    /** An app in Apollo (Desktop, Steam Big Picture, or a game). */
    public static class ApolloApp {
        public String uuid;
        public String name;
        /** Kynthos manages it as a library game. */
        public boolean linked;
        /** Relative URL of Apollo's picture for it, or null. */
        public String image;
        /** As on {@link LibraryEntry}; both absent on an older PC app. */
        public Boolean is_desktop;
        public String display_name;
    }

    public List<ApolloApp> apolloApps() throws IOException {
        return send("GET", "/apollo/apps", null, new TypeToken<List<ApolloApp>>() {}.getType());
    }

    /**
     * Image bytes. Relative URLs are Kynthos's own covers (sent with the token).
     * Web images come through the PC, shrunk to `width` pixels and cached there
     * (a few dozen KB instead of a 1 MB original); if the PC cannot serve one,
     * it is fetched from its host directly, without the token.
     */
    public byte[] image(String url, int width) throws IOException {
        if (url.startsWith("/")) {
            return cover(url);
        }
        HttpUrl viaPc = HttpUrl.get(config.baseUrl() + "/img").newBuilder()
                .addQueryParameter("url", url)
                .addQueryParameter("w", String.valueOf(width))
                .build();
        try (Response res = exec(authed(new Request.Builder().url(viaPc).get()).build(), http)) {
            ResponseBody body = res.body();
            if (res.isSuccessful() && body != null) {
                return body.bytes();
            }
            if (res.code() == 401) {
                throw new ApiException(401, "Not paired").at(res.request().url());
            }
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            // Fall through to the direct fetch.
        }
        // Pictures from the web are not the PC: they use the normal certificate check, not the PC's pin.
        OkHttpClient web = new OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build();
        try (Response res = web.newCall(new Request.Builder().url(url).get().build()).execute()) {
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) {
                throw new ApiException(res.code(), "Image unavailable");
            }
            return body.bytes();
        }
    }

    // ---- Sessions and the PC ----

    public CurrentSession session() throws IOException {
        SessionResponse res = send("GET", "/session", null, SessionResponse.class);
        return res.session;
    }

    public void endSession() throws IOException {
        send("POST", "/session/end", null, JsonObject.class);
    }

    public History history(int limit) throws IOException {
        return send("GET", "/history?limit=" + limit, null, History.class);
    }

    /** One stream's health, as the PC logged it (Kynthos streams.rs). */
    public static class StreamReport {
        public String ended_at;
        public String device;
        public String app;
        public String orientation;
        public long seconds;
        public double avg_fps;
        public double dropped_pct;
        public Long rtt_ms;
        /** "you", "pc" or "lost". */
        public String reason;
        public String detail;
        /** "healthy", "choppy", "ended" or "dropped". */
        public String verdict;
    }

    public void reportStream(Map<String, Object> report) throws IOException {
        send("POST", "/streams/report", report, JsonObject.class);
    }

    public void liveReport(Map<String, Object> report) throws IOException {
        send("POST", "/stream/live", report, JsonObject.class);
    }

    public LiveView liveView() throws IOException {
        LiveView view = send("GET", "/stream/live", null, LiveView.class);
        return view != null && view.isActive() ? view : null;
    }

    /** Recent streams, newest first. */
    public List<StreamReport> streamReports(int limit) throws IOException {
        return send("GET", "/streams/reports?limit=" + limit, null, new TypeToken<List<StreamReport>>() {}.getType());
    }


    /** A notable PC event kept for phones that were not listening (Kynthos events.rs). */
    public static class FeedItem {
        public long id;
        public String event;
        public String data;
    }

    /** Notable events after the given id (0 for everything kept). */
    public List<FeedItem> notifications(long after) throws IOException {
        return send("GET", "/notifications?after=" + after, null, new TypeToken<List<FeedItem>>() {}.getType());
    }

    public Health health() throws IOException {
        return send("GET", "/pc/health", null, Health.class);
    }

    /** The PC's power (a PC app without it answers 404: callers treat that as "no power info"). */
    public Power power() throws IOException {
        return send("GET", "/pc/power", null, Power.class);
    }

    /**
     * One call of the PC hardware API (docs/pc-hardware-api.md): GET /pc/hardware or a POST that changes something.
     * The answer is the raw JSON object; {@link HardwareClient} turns it into {@link KynthosHardware.Hardware}.
     */
    public com.google.gson.JsonObject hardwareCall(String method, String path, Map<String, Object> body) throws IOException {
        return send(method, path, body, JsonObject.class);
    }

    public DisplayState display() throws IOException {
        return send("GET", "/pc/display", null, DisplayState.class);
    }

    /** scale: 0 = recommended, null = leave; taskbarVisible: null = leave. */
    public DisplayState setDisplay(Integer scale, Boolean taskbarVisible) throws IOException {
        Map<String, Object> body = new HashMap<>();
        if (scale != null) body.put("scale", scale);
        if (taskbarVisible != null) body.put("taskbar_always_visible", taskbarVisible);
        return send("POST", "/pc/display", body, DisplayState.class);
    }

    public Volume volume() throws IOException {
        return send("GET", "/pc/volume", null, Volume.class);
    }

    public Volume setVolume(Integer level, Boolean muted) throws IOException {
        Map<String, Object> body = new HashMap<>();
        if (level != null) body.put("level", level);
        if (muted != null) body.put("muted", muted);
        return send("POST", "/pc/volume", body, Volume.class);
    }

    /** GET /pc/laptop: the built-in screen and keyboard (round 49). A PC app without it answers 404. */
    public static class Laptop {
        public boolean screen_on;
        public boolean keyboard_on;
        public boolean bluetooth_keyboard;
        /** True after a keyboard change until the PC has restarted. */
        public boolean restart_needed;
        /** True until the one-time admin setup (tools\laptop-setup.ps1) has been run on the PC. */
        public boolean setup_needed;
        /** Set by the PC when it refused a change (it re-checks the safety rules). */
        public String refused;
    }

    public Laptop laptop() throws IOException {
        return send("GET", "/pc/laptop", null, Laptop.class);
    }

    /** screen / keyboard: null = leave. The PC refuses a change that would leave no screen and no keyboard. */
    public Laptop setLaptop(Boolean screen, Boolean keyboard) throws IOException {
        Map<String, Object> body = new HashMap<>();
        if (screen != null) body.put("screen_on", screen);
        if (keyboard != null) body.put("keyboard_on", keyboard);
        return send("POST", "/pc/laptop", body, Laptop.class);
    }

    /** GET /pc/info: what Wake-on-LAN needs, so it is known while the PC sleeps. Fields may be missing on an older PC app. */
    public static class PcInfo {
        public List<String> macAddresses;
        public List<String> broadcast;
        public boolean awake;
        /** Whether the PC can be woken by a magic packet: true, false, or null when it does not know. */
        public Boolean canWake;
        /** ok, no_adapter, adapter_unsupported, wol_disabled, modern_standby, modern_standby_connected, wifi_only, sleep_unknown. */
        public String canWakeReason;
        /** Whether the PC has a battery (laptop), if reported on /pc/info. */
        public Boolean has_battery;
        public Boolean hasBattery;
        public JsonElement battery;
        /** Connection core fields (absent on an older PC app). */
        public String pc_id;
        public String kind;
        public List<Endpoint.Raw> endpoints;
        public List<EndpointStore.Adapter> adapters;
        /** Wake relay settings the PC hands to a paired phone (camelCase on the wire; absent on an older PC app). */
        public JsonElement wakeRelay;
        public JsonElement wake_relay;
    }

    public PcInfo pcInfo() throws IOException {
        return send("GET", "/pc/info", null, PcInfo.class);
    }

    /** action: lock, sleep, restart, shutdown. Restart and shutdown answer with a confirm token first. */
    public PowerResponse power(String action, String confirm) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("action", action);
        if (confirm != null) body.put("confirm", confirm);
        return send("POST", "/pc/power", body, PowerResponse.class);
    }

    public void pauseAll() throws IOException {
        send("POST", "/downloads/pause-all", null, JsonObject.class);
    }

    public void resumeAll() throws IOException {
        send("POST", "/downloads/resume-all", null, JsonObject.class);
    }

    // ---- One game ----

    private HttpUrl.Builder keyed(String path, String gameKey) {
        return HttpUrl.get(config.baseUrl() + path).newBuilder().addQueryParameter("key", gameKey);
    }

    public GameOptions gameOptions(String gameKey) throws IOException {
        return execute(new Request.Builder().url(keyed("/library/options", gameKey).build()).get(), GameOptions.class);
    }

    /** Any argument may be null to leave it unchanged. */
    public GameOptions setGameOptions(String gameKey, String shape, Long boost, Boolean quitOnDisconnect) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("key", gameKey);
        if (shape != null) body.put("default_shape", shape);
        if (boost != null) body.put("resolution_boost", boost);
        if (quitOnDisconnect != null) body.put("quit_on_disconnect", quitOnDisconnect);
        return send("POST", "/library/options", body, GameOptions.class);
    }

    public AppOptions appOptions(String uuid) throws IOException {
        return send("GET", "/apollo/apps/" + uuid + "/options", null, AppOptions.class);
    }

    public AppOptions setAppOptions(String uuid, Long boost, Boolean quit) throws IOException {
        Map<String, Object> body = new HashMap<>();
        if (boost != null) body.put("resolution_boost", boost);
        if (quit != null) body.put("quit_on_disconnect", quit);
        return send("POST", "/apollo/apps/" + uuid + "/options", body, AppOptions.class);
    }

    /** Empty source turns save backup off. */
    public GameOptions setSaveBackup(String gameKey, String source, String dest) throws IOException {
        Map<String, Object> backup = new HashMap<>();
        backup.put("source", source);
        backup.put("dest", dest);
        Map<String, Object> body = new HashMap<>();
        body.put("key", gameKey);
        body.put("save_backup", backup);
        return send("POST", "/library/options", body, GameOptions.class);
    }

    public UninstallPlan uninstallPlan(String gameKey) throws IOException {
        return execute(new Request.Builder().url(keyed("/library/uninstall-plan", gameKey).build()).get(), UninstallPlan.class);
    }

    /** The storage planner (Kynthos storage.rs). */
    public static class StoragePlan {
        public List<PlanDrive> drives;
        public List<PlanGame> games;
    }

    public static class PlanDrive {
        public String root;
        public long free_bytes;
        public long total_bytes;
        public long floor_bytes;
        public long picked_bytes;
    }

    public static class PlanGame {
        public String game_key;
        public String title;
        public String folder;
        public String drive;
        public long size_bytes;
        public String last_played;
        public String refused;
        public boolean picked;
    }

    public StoragePlan storagePlan() throws IOException {
        return send("GET", "/library/storage-plan", null, StoragePlan.class);
    }

    /** `folder` must be the plan's folder: the PC refuses if it changed. */
    public UninstallPlan uninstall(String gameKey, String folder, boolean deleteSaves) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("key", gameKey);
        body.put("folder", folder);
        body.put("delete_saves", deleteSaves);
        return send("POST", "/library/uninstall", body, UninstallPlan.class);
    }

    /** shape: portrait, square, landscape, hero, logo */
    public List<ArtCandidate> artCandidates(String gameKey, String shape) throws IOException {
        HttpUrl url = keyed("/art/candidates", gameKey).addQueryParameter("shape", shape).build();
        return execute(new Request.Builder().url(url).get(), new TypeToken<List<ArtCandidate>>() {}.getType());
    }

    public void setArt(String gameKey, String shape, String url) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("key", gameKey);
        body.put("shape", shape);
        body.put("url", url);
        send("POST", "/art", body, JsonObject.class);
    }

    /** The relative URL of a game's art in a shape; KynthosImages loads it with the token. */
    public static String artPath(String gameKey, String shape, int width) {
        return "/api/v1/art?key=" + android.net.Uri.encode(gameKey) + "&shape=" + shape + "&w=" + width;
    }

    /** What the PC answers to a pairing: the token, the role and which PC this was. */
    public static final class Paired {
        public String token;
        public String role;
        public String deviceId;
        public String hostId;
        public String hostName;
        public String pc_id;
        public String kind;
        public List<Endpoint.Raw> endpoints;
    }

    /** An unauthenticated client for one PC: HTTPS pinned to {@code fp} on the home network, else plain. */
    private static KynthosApi anonymous(String host, int port, String fp) {
        return quick(new KynthosConfig(host, port, "", "", "", "", fp, true));
    }

    /** Closes this client's idle sockets; an anonymous client is built per call and must not leave them open. */
    private void release() {
        http.connectionPool().evictAll();
    }

    /**
     * {@code POST /pair}: the PC checks the code and then waits for the person to compare the number
     * and click Allow; the token comes from the poll. Needs the secret nonce.
     */
    public static PairRequest pairWithCode(String host, int port, String code, String deviceName, String nonce,
                                                String fp) throws IOException {
        Map<String, String> body = pairCodeBody(code, deviceName, nonce, app.kynthos.stream.BuildConfig.IS_TV);
        KynthosApi anon = anonymous(host, port, fp);
        try {
            return anon.send("POST", "/pair", body, PairRequest.class);
        } finally {
            anon.release();
        }
    }

    /** GET /hello: who is at this address. Needs no token. */
    public static final class Hello {
        public String product;
        public String version;
        public String hostName;
        public String hostId;
        public int apiPort;
        public String apiPath;
        /** SHA-256 of the home-network certificate, when the PC serves one (not trusted from plain HTTP). */
        public String fp;
        public Pairing pairing;

        public static final class Pairing {
            public boolean open;
            public int expiresInSeconds;
        }

        public boolean pairOpen() {
            return pairing != null && pairing.open;
        }

        /** The PC behind a {@code /hello} answer (or a beacon reply), or null when it is not Kynthos. */
        public static KynthosPcInfo parse(String json, String ip) {
            try {
                Hello h = GSON.fromJson(json, Hello.class);
                if (h == null || !"Kynthos".equals(h.product)) return null;
                int port = h.apiPort > 0 ? h.apiPort : PairLink.DEFAULT_PORT;
                String id = KynthosPcInfo.cleanId(h.hostId);
                if (id == null || !KynthosPcInfo.acceptableAddress(ip, port)) return null;
                String fpText = h.fp == null || h.fp.length() > 128 ? "" : h.fp;
                return new KynthosPcInfo(id, KynthosPcInfo.cleanName(h.hostName), ip, port, h.pairOpen(), fpText);
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    public static Hello hello(String host, int port) throws IOException {
        return hello(host, port, "");
    }

    /** With {@code fp}, on the home network the answer comes over HTTPS from that certificate only. */
    public static Hello hello(String host, int port, String fp) throws IOException {
        KynthosApi anon = anonymous(host, port, fp);
        try {
            Hello h = anon.send("GET", "/hello", null, Hello.class);
            if (h == null || !"Kynthos".equals(h.product)) {
                throw new IOException("That is not a Kynthos PC.");
            }
            return h;
        } finally {
            anon.release();
        }
    }

    /**
     * The PC at an address typed by hand. On the away network, this device or a MagicDNS name this is
     * the plain {@code /hello}. On a home address the PC only speaks TLS and no fingerprint is known
     * yet, so one {@code GET /hello} is made with {@link KynthosPin.RecordingTrust}: the answer counts
     * only when its {@code fp} equals the certificate that was shown and its id is a 16-hex id
     * ({@link KynthosPin#verifiedProbeFp}). The returned {@code fp} is then the pin; the matching number
     * stays the check against a look-alike PC. Nothing else ever goes over this connection.
     *
     * <p>This is trust on first use protected by the matching number: whatever certificate answers is
     * pinned, so the pairing that follows must never send a code or a code-derived secret
     * ({@link PairFlow#planFor}). It uses the request flow, and nothing secret leaves this device
     * until the person has compared the number with the PC's and pressed Allow there.
     */
    public static Hello helloTyped(String host, int port) throws IOException {
        if (KynthosAddress.plainAllowed(host)) return hello(host, port);
        KynthosPin.RecordingTrust trust = new KynthosPin.RecordingTrust();
        OkHttpClient probe = probeClient(trust);
        Request req = new Request.Builder().url("https://" + host + ":" + port + "/api/v1/hello").get().build();
        try (Response res = probe.newCall(req).execute()) {
            if (!probeAnswerIsFrom(host, res.request().url())) throw new IOException("That is not a Kynthos PC.");
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) throw new IOException("That is not a Kynthos PC.");
            // A /hello answer is tiny; never read more than 16 KB from a PC we do not know yet.
            byte[] buf = new byte[16 * 1024];
            int n = 0;
            java.io.InputStream in = body.byteStream();
            for (int r; n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0; ) n += r;
            String text = new String(buf, 0, n, StandardCharsets.UTF_8);
            Hello h = GSON.fromJson(text, Hello.class);
            if (h == null || !"Kynthos".equals(h.product)) throw new IOException("That is not a Kynthos PC.");
            String pin = KynthosPin.verifiedProbeFp(trust.seenFp(), h.fp, h.hostId);
            if (pin == null) throw new IOException(SetupText.NEEDS_PICKED_PC);
            h.fp = pin;
            return h;
        } catch (com.google.gson.JsonParseException e) {
            throw new IOException("That is not a Kynthos PC.");
        } finally {
            probe.connectionPool().evictAll();
        }
    }

    static final int PROBE_CALL_TIMEOUT_SECONDS = 8;

    /** The one-time probe client: no redirects, a total time limit, https only, own connection pool. */
    static OkHttpClient probeClient(KynthosPin.RecordingTrust trust) {
        return new OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .callTimeout(PROBE_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .addInterceptor(chain -> {
                    if (!chain.request().isHttps()) throw new IOException("Not a secure address.");
                    return chain.proceed(chain.request());
                })
                .sslSocketFactory(KynthosPin.socketFactory(trust), trust)
                .hostnameVerifier((h, s) -> true)
                .build();
    }

    /** True when the answer came from the host that was typed (never from a redirect elsewhere). */
    static boolean probeAnswerIsFrom(String typedHost, okhttp3.HttpUrl answeredUrl) {
        return typedHost != null && answeredUrl != null && answeredUrl.isHttps()
                && typedHost.equalsIgnoreCase(answeredUrl.host());
    }

    /** The PC's answer to "may this device connect?" (POST /pair/request). */
    public static final class PairRequest {
        public String requestId;
        public String state;
        public int expiresInSeconds;
        /** v2 request flow: the PC's 32 lowercase hex random, null from an old PC. */
        public String pcRandom;
        /** 2 when the number of the code flow also has this device's nonce in it. */
        public int numberVersion;
        /** Only from an old PC app, which answered a code over Tailscale with the pairing itself. */
        public String token;
        public String role;
        public String deviceId;
        public String hostId;
        public String hostName;
        public String pc_id;
        public String kind;
        public List<Endpoint.Raw> endpoints;

        Paired asPaired() {
            Paired p = new Paired();
            p.token = token;
            p.role = role;
            p.deviceId = deviceId;
            p.hostId = hostId;
            p.hostName = hostName;
            p.pc_id = pc_id;
            p.kind = kind;
            p.endpoints = endpoints;
            return p;
        }
    }

    /**
     * v2.1 request flow (docs/pairing-v2-spec.md). deviceKind is "phone" or "tv". Sends only the commit
     * and never a code; the secret nonce is revealed later by {@link #revealPairRequest}.
     */
    public static PairRequest pairRequest(String host, int port, String deviceName, String deviceKind, String commit,
                                          String fp) throws IOException {
        Map<String, String> body = pairRequestBody(deviceName, deviceKind, commit, app.kynthos.stream.BuildConfig.IS_TV);
        KynthosApi anon = anonymous(host, port, fp);
        try {
            return anon.send("POST", "/pair/request", body, PairRequest.class);
        } finally {
            anon.release();
        }
    }

    /** The app variant the PC reads to pick the relay role: "tv" only for the TV app, else "phone". */
    static String variantOf(boolean isTvApp) {
        return isTvApp ? "tv" : "phone";
    }

    /** Body of {@code POST /pair/request}; {@code variant} is the app build, not the screen being shown. */
    static Map<String, String> pairRequestBody(String deviceName, String deviceKind, String commit, boolean isTvApp) {
        Map<String, String> body = new HashMap<>();
        body.put("deviceName", deviceName);
        body.put("deviceKind", deviceKind);
        body.put("variant", variantOf(isTvApp));
        body.put("commit", commit);
        return body;
    }

    /** Body of the code forms of {@code POST /pair}; {@code nonce} is null for the plain form. */
    static Map<String, String> pairCodeBody(String code, String deviceName, String nonce, boolean isTvApp) {
        Map<String, String> body = new HashMap<>();
        body.put("code", code);
        body.put("deviceName", deviceName);
        body.put("variant", variantOf(isTvApp));
        body.put("numberVersion", "2");
        if (nonce != null) body.put("nonce", nonce);
        return body;
    }

    /** The PC makes 12 random bytes as hex; anything else from a peer never becomes part of a URL. */
    static boolean isRequestId(String s) {
        return s != null && s.matches("[0-9a-f]{24}");
    }

    static void requireRequestId(String requestId) throws ApiException {
        if (!isRequestId(requestId)) throw new ApiException(400, "updateRequired", "updateRequired", 0);
    }

    /** v2 step 2: reveal the nonce, only after the PC's pcRandom has arrived. */
    public static PairRequest revealPairRequest(String host, int port, String requestId, String nonce, String fp)
            throws IOException {
        requireRequestId(requestId);
        Map<String, String> body = new HashMap<>();
        body.put("nonce", nonce);
        KynthosApi anon = anonymous(host, port, fp);
        try {
            return anon.send("POST", "/pair/request/" + requestId + "/reveal", body, PairRequest.class);
        } finally {
            anon.release();
        }
    }

    /** One poll of a pairing request: pending, approved (with the token, once), denied or expired. */
    public static final class PairPoll {
        public String state;
        public int expiresInSeconds;
        public String token;
        public String role;
        public String deviceId;
        public String hostId;
        public String hostName;
        public String pc_id;
        public String kind;
        public List<Endpoint.Raw> endpoints;
    }

    public static PairPoll pollPairRequest(String host, int port, String requestId, String nonce) throws IOException {
        return pollPairRequest(host, port, requestId, nonce, "");
    }

    public static PairPoll pollPairRequest(String host, int port, String requestId, String nonce, String fp)
            throws IOException {
        requireRequestId(requestId);
        KynthosApi anon = anonymous(host, port, fp);
        HttpUrl url = HttpUrl.get(anon.config.baseUrl() + "/pair/request/" + requestId)
                .newBuilder().addQueryParameter("nonce", nonce).build();
        try {
            return anon.execute(new Request.Builder().url(url).get(), PairPoll.class);
        } finally {
            anon.release();
        }
    }

    /** What the PC answers to "get the streaming host to accept this device". */
    public static final class HostPair {
        public String method;
        public String otp;
        public String passphrase;
        public int expiresInSeconds;
        public boolean submitted;
    }

    /** method "otp" (default, null) or "pin" (with the 4 digits the device is showing). */
    public HostPair hostPair(String deviceName, String method, String pin) throws IOException {
        Map<String, String> body = new HashMap<>();
        body.put("deviceName", deviceName);
        if (method != null) body.put("method", method);
        if (pin != null) body.put("pin", pin);
        return send("POST", "/host/pair", body, HostPair.class);
    }

    /** The address this client was paired with (the one {@link #status} proves when it answers). */
    String pairedHost() {
        return config.host;
    }

    public Status status() throws IOException {
        Endpoint[] answeredBy = {null};
        Status s = execute(new Request.Builder().url(config.baseUrl() + "/status").get(), Status.class, answeredBy,
                http);
        if (s == null) return null;
        boolean authenticated = LanRoute.authenticatedAnswer(answeredBy[0], config.host, config.hostId, s.pc_id,
                config.usesTls(), KynthosAddress.vpnUpNow());
        s.lanAuthenticated = authenticated;
        learnLanFp(s, authenticated);
        return s;
    }

    /** Keeps the home certificate a /status answer names, only when it came over a path that proves the sender. */
    private void learnLanFp(Status s, boolean authenticated) {
        String current = lanFp;
        String next = LanRoute.learn(current, s.lan_fp, authenticated);
        if (next.equals(current)) return;
        lanFp = next;
        java.util.function.BiConsumer<KynthosConfig, String> sink = lanFpSink;
        if (sink != null) sink.accept(config, next);
    }

    /** How long the game list may stay silent before the PC counts as not answering (the client default is 180 s). */
    static final int LIBRARY_READ_SECONDS = 20;

    /** One game collection returned by GET /library/collections. */
    public static class LibraryCollection {
        public String id;
        public String name;
        public String color;
        public boolean show_on_phone;
        public int count;
    }

    static List<LibraryEntry> parseLibrary(String json) {
        LibraryEntry[] all = GSON.fromJson(json, LibraryEntry[].class);
        return all == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(java.util.Arrays.asList(all));
    }

    static List<LibraryCollection> parseCollections(String json) {
        LibraryCollection[] all = GSON.fromJson(json, LibraryCollection[].class);
        return all == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(java.util.Arrays.asList(all));
    }

    public List<LibraryEntry> library() throws IOException {
        // A host that accepts the connection but never answers (wedged, 2026-11-28) held the Play screen on
        // "Loading your games..." for the full 180 s; a timeout shows the "PC is not answering" page with Try again.
        Request.Builder b = new Request.Builder().url(config.baseUrl() + "/library").get();
        // An array type, not TypeToken<List<X>>: R8 strips generic signatures in the APK.
        LibraryEntry[] all = execute(b, LibraryEntry[].class, null,
                http.newBuilder().readTimeout(LIBRARY_READ_SECONDS, TimeUnit.SECONDS)
                        .callTimeout(LIBRARY_READ_SECONDS, TimeUnit.SECONDS).build());
        return all == null ? new java.util.ArrayList<LibraryEntry>() : new java.util.ArrayList<>(java.util.Arrays.asList(all));
    }

    /** Game collections from GET /library/collections; returns an empty list on older PCs (404). */
    public List<LibraryCollection> collections() throws IOException {
        try {
            Request.Builder b = new Request.Builder().url(config.baseUrl() + "/library/collections").get();
            LibraryCollection[] all = execute(b, LibraryCollection[].class, null,
                    http.newBuilder().readTimeout(LIBRARY_READ_SECONDS, TimeUnit.SECONDS)
                            .callTimeout(LIBRARY_READ_SECONDS, TimeUnit.SECONDS).build());
            return all == null ? new java.util.ArrayList<LibraryCollection>() : new java.util.ArrayList<>(java.util.Arrays.asList(all));
        } catch (ApiException e) {
            if (e.status == 404) return new java.util.ArrayList<>();
            throw e;
        }
    }

    /** One game hidden on the PC (GET /library/hidden). */
    public static class HiddenGame {
        public String gameKey;
        public String title;
    }

    /** The PC's hidden games (additive route: an older PC answers 404). */
    public static class HiddenList {
        public List<HiddenGame> games;
    }

    private static class UnhideAnswer {
        boolean done;
    }

    /** Games hidden on the PC. An older PC has no such route and answers 404 (an {@link ApiException}). */
    public HiddenList hiddenGames() throws IOException {
        return send("GET", "/library/hidden", null, HiddenList.class);
    }

    /** Shows a game hidden on the PC again; true when the PC says it is done. */
    public boolean unhideGame(String gameKey) throws IOException {
        Map<String, String> body = new HashMap<>();
        body.put("gameKey", gameKey);
        UnhideAnswer a = send("POST", "/library/unhide", body, UnhideAnswer.class);
        return a != null && a.done;
    }

    public List<Job> downloads() throws IOException {
        return send("GET", "/downloads", null, new TypeToken<List<Job>>() {}.getType());
    }

    private void keyed(String path, Map<String, Object> body) throws IOException {
        send("POST", path, body, JsonObject.class);
    }

    public void setCover(String gameKey, String url) throws IOException {
        Map<String, Object> b = new HashMap<>();
        b.put("key", gameKey);
        b.put("url", url);
        keyed("/library/cover", b);
    }

    public void setExe(String gameKey, String exe) throws IOException {
        Map<String, Object> b = new HashMap<>();
        b.put("key", gameKey);
        b.put("exe", exe);
        keyed("/library/exe", b);
    }

    /** Copies the game's saves now, to the folder chosen for "Back up saves first". An older PC answers 404. */
    public GameOptions backupSavesNow(String gameKey) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("key", gameKey);
        return send("POST", "/library/backup-now", body, GameOptions.class);
    }

    /** Save keeper for this game. An older PC answers 404, a play-only phone 403. */
    public SavesView saves(String gameKey) throws IOException {
        return execute(new Request.Builder().url(keyed("/library/saves", gameKey).build()).get(), SavesView.class);
    }

    public SavesView copySaves(String gameKey) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("key", gameKey);
        return send("POST", "/library/saves/copy", body, SavesView.class);
    }

    /** Puts one copy back; the PC copies the present saves first and names that copy in {@code undo}. */
    public SavesView bringBackSaves(String gameKey, String file) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("key", gameKey);
        body.put("file", file);
        return send("POST", "/library/saves/bring-back", body, SavesView.class);
    }

    public SavesView setSavesOn(String gameKey, boolean on) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("key", gameKey);
        body.put("on", on);
        return send("POST", "/library/saves/on", body, SavesView.class);
    }

    public String makeShortcut(String gameKey) throws IOException {
        Map<String, Object> b = new HashMap<>();
        b.put("key", gameKey);
        JsonObject res = send("POST", "/library/shortcut", b, JsonObject.class);
        return res.has("path") ? res.get("path").getAsString() : "";
    }

    public void hideGame(String gameKey) throws IOException {
        Map<String, Object> b = new HashMap<>();
        b.put("key", gameKey);
        keyed("/library/hide", b);
    }

    public void setOrientation(String gameKey, String orientation) throws IOException {
        Map<String, String> body = new HashMap<>();
        body.put("game_key", gameKey);
        body.put("orientation", orientation);
        send("POST", "/library/orientation", body, JsonObject.class);
    }

    /** A "Keep your changes?" the PC is still waiting on: the game's settings changed during a play. */
    public static final class SettingsQuestion {
        public String game_id;
        public String game_key;
        public String title;
        public String screen;
    }

    /** Phones only. An older PC app has no such route (404): callers ask quietly and show nothing. */
    public java.util.List<SettingsQuestion> settingsQuestions() throws IOException {
        return send("GET", "/settings-questions", null,
                new com.google.gson.reflect.TypeToken<java.util.List<SettingsQuestion>>() { }.getType());
    }

    public void answerSettingsQuestion(String gameId, boolean keep) throws IOException {
        Map<String, Object> b = new HashMap<>();
        b.put("game_id", gameId);
        b.put("keep", keep);
        send("POST", "/settings-questions/answer", b, JsonObject.class);
    }

    /** Sets Apollo up for a one-off portrait or landscape launch. */
    public void launchOrientation(String apolloUuid, String orientation) throws IOException {
        Map<String, String> body = new HashMap<>();
        body.put("apollo_uuid", apolloUuid);
        body.put("orientation", orientation);
        send("POST", "/launch-orientation", body, JsonObject.class);
    }

    /**
     * POSTs a JSON body to a path under the PC's origin (like {@link #cover}: the token and the route
     * rules) and returns the answer text. For the TV's Tonight call.
     */
    public String postJson(String relativeUrl, String json) throws IOException {
        Request req = authed(new Request.Builder().url(config.origin() + relativeUrl)
                .post(RequestBody.create(json, JSON))).build();
        try (Response res = exec(req, http)) {
            ResponseBody body = res.body();
            String text = body == null ? "" : body.string();
            if (!res.isSuccessful()) throw new ApiException(res.code(), "HTTP " + res.code()).at(res.request().url());
            return text;
        }
    }

    /** A GET by path on the PC (covers, event photos). */
    public byte[] cover(String relativeUrl) throws IOException {
        return coverDirect(relativeUrl);
    }

    /** One long poll of the TV event channel on the PC, from the PC's own cursor. */
    List<TvEventsLogic.Event> tvEvents(TvCursors cursors) throws IOException {
        return cursors.poll(after -> TvEventsLogic.parseEvents(
                new String(coverDirect("/api/v1/tv/events?after=" + Math.max(0, after)),
                        java.nio.charset.StandardCharsets.UTF_8)));
    }

    private byte[] coverDirect(String relativeUrl) throws IOException {
        Request req = authed(new Request.Builder().url(config.origin() + relativeUrl)).build();
        try (Response res = exec(req, http)) {
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) {
                throw new ApiException(res.code(), "Cover unavailable");
            }
            return body.bytes();
        }
    }

    /** A poster and its version (the PC's ETag); bytes is null when the copy held is still current. */
    public static final class Art {
        public final byte[] bytes;
        public final String tag;

        Art(byte[] bytes, String tag) {
            this.bytes = bytes;
            this.tag = tag;
        }
    }

    /**
     * Asks for a PC art path, sending the version already held: the PC answers
     * 304 (bytes null) while the art is unchanged, so a saved poster stays put.
     */
    public Art artIfChanged(String relativeUrl, String heldTag) throws IOException {
        Request.Builder b = new Request.Builder().url(config.origin() + relativeUrl);
        if (heldTag != null && !heldTag.isEmpty()) b.header("If-None-Match", heldTag);
        try (Response res = exec(authed(b).build(), http)) {
            if (res.code() == 304) return new Art(null, heldTag);
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) {
                throw new ApiException(res.code(), "Art unavailable");
            }
            return new Art(body.bytes(), res.header("ETag"));
        }
    }

    public interface EventListener {
        void onEvent(String event, String data);
    }

    /** Streams server-sent events until the call is cancelled or the connection drops. */
    public Call openEvents(EventListener listener) {
        return openEvents(listener, null, 0);
    }

    /**
     * As above, then runs {@code onClosed} once the stream ends for any reason.
     * With a read timeout (seconds; the PC sends a keep-alive every 15 s), a
     * connection that died silently, e.g. on a network change, ends too.
     */
    public Call openEvents(EventListener listener, Runnable onClosed, int readTimeoutSeconds) {
        OkHttpClient client = readTimeoutSeconds > 0
                ? streamHttp.newBuilder().readTimeout(readTimeoutSeconds, TimeUnit.SECONDS).build()
                : streamHttp;
        Request req = authed(new Request.Builder().url(config.baseUrl() + "/events")).build();
        // The stream is cancelled through one Call, so it does not fall back mid-call: it opens on this PC's
        // current best address (route.current, or its paired address when none is known), and a failed open
        // ends it so the caller's reconnect re-picks.
        Endpoint ep = streamEndpoint();
        Call call;
        try {
            Request aimed = ep == null ? req : KynthosRoute.retarget(req, ep);
            call = ep == null ? tunnelBound(client, aimed).newCall(aimed) : clientFor(client, ep, aimed).newCall(aimed);
        } catch (IOException e) {
            // The tunnel is gone: nothing may go out another way. End the stream like a dropped one.
            call = client.newCall(req);
            call.cancel();
        }
        final Endpoint opened = ep;
        final Call events = call;
        new Thread(() -> {
            try {
                readEvents(events, listener, route, opened);
            } finally {
                if (onClosed != null) onClosed.run();
            }
        }, "kynthos-events").start();
        return events;
    }

    private static void readEvents(Call call, EventListener listener, KynthosRoute route, Endpoint opened) {
        try (Response res = call.execute()) {
            ResponseBody body = res.body();
            if (!res.isSuccessful() || body == null) {
                return;
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(body.byteStream(), StandardCharsets.UTF_8));
            String event = null;
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring(5).trim());
                } else if (line.isEmpty() && event != null) {
                    listener.onEvent(event, data.toString());
                    event = null;
                    data.setLength(0);
                }
            }
        } catch (IOException e) {
            // Cancelled or disconnected; the caller reconnects (on resume, or the service's retry).
            if (route != null && opened != null && LanRoute.isConnectFailure(e)) route.noteFailed(opened);
        }
    }

    // ---- The TV event channel (kynthos-remote tv_channel.rs) ----

    /** POST /tv/event. {@code dataJson} is the event's data as JSON text (see TvEvent); null sends none. */
    public void tvEvent(String kind, String dataJson) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("kind", kind);
        if (dataJson != null) body.put("data", GSON.fromJson(dataJson, com.google.gson.JsonElement.class));
        send("POST", "/tv/event", body, JsonObject.class);
    }

    /** POST /tv/edge: the TV says its D-pad hit the end of a row ("up", "down", "left" or "right"). TV only. */
    public void tvEdge(String dir) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("dir", dir);
        send("POST", "/tv/edge", body, JsonObject.class);
    }

    /** GET /tv/edge?after=n: held up to 15 s; {kind: "remote.edge", seq, dir}, or {kind: null, seq} when nothing came. Phone only. */
    public JsonObject tvEdgeRead(long after) throws IOException {
        return send("GET", "/tv/edge?after=" + Math.max(0, after), null, JsonObject.class);
    }

    /** PUT /tv/wall: the TV shares its Family wall (JSON from KynthosWall.toJson) so phones can read it. TV only. */
    public void tvWallPut(JsonObject wall) throws IOException {
        send("PUT", "/tv/wall", wall, JsonObject.class);
    }

    /** GET /tv/wall: {wall, at}; {@code wall} is null until the TV has shared it. */
    public JsonObject tvWall() throws IOException {
        return send("GET", "/tv/wall", null, JsonObject.class);
    }

    /** PUT /tv/alarms: the TV shares its alarm list and backup snapshot with the hub/PC. TV only. */
    public void tvAlarmsPut(JsonObject alarms) throws IOException {
        send("PUT", "/tv/alarms", alarms, JsonObject.class);
    }

    /** GET /tv/alarms: reads backup alarms snapshot from the hub/PC. */
    public JsonObject tvAlarms() throws IOException {
        return send("GET", "/tv/alarms", null, JsonObject.class);
    }

    /** PUT /tv/state: the TV shares its live state (volume, now playing, screen) so phones at home can read it. TV only. */
    public void tvStatePut(JsonObject state) throws IOException {
        send("PUT", "/tv/state", state, JsonObject.class);
    }

    /** PUT /tv/thumb/{kind}/{ref}: a JPEG thumbnail (up to 40 KB) of an album photo ("album") or a saved sketch ("sketch"). TV only. */
    public void tvThumbPut(String kind, String ref, byte[] jpeg) throws IOException {
        thumbDirect(kind, ref, jpeg);
    }

    private JsonObject thumbDirect(String kind, String ref, byte[] jpeg) throws IOException {
        Request.Builder b = new Request.Builder().url(config.baseUrl() + "/tv/thumb/" + kind + "/" + ref)
                .put(RequestBody.create(jpeg, MediaType.get("image/jpeg")));
        return execute(b, JsonObject.class);
    }

    /** DELETE /tv/thumb/{kind}/{ref}. TV only. */
    public void tvThumbDelete(String kind, String ref) throws IOException {
        execute(new Request.Builder().url(config.baseUrl() + "/tv/thumb/" + kind + "/" + ref)
                .delete(RequestBody.create(new byte[0], null)), JsonObject.class);
    }

    /** True when the hub still holds this thumbnail (it forgets them when it restarts). */
    public boolean tvThumbExists(String kind, String ref) throws IOException {
        try {
            return coverDirect("/api/v1/tv/thumb/" + kind + "/" + ref).length > 0;
        } catch (ApiException e) {
            if (e.status == 404) return false;
            throw e;
        }
    }

    /** GET /tv/state: {state, at}; {@code state} is null until the TV has shared it (the PC keeps it in memory). */
    public JsonObject tvState() throws IOException {
        return send("GET", "/tv/state", null, JsonObject.class);
    }

    /** POST /tv/photo: a JPEG or PNG up to 2 MB; returns the id to name in a photos.show event. */
    public long tvPhoto(byte[] image, String contentType) throws IOException {
        return tvPhotoDirect(image, contentType);
    }

    private long tvPhotoDirect(byte[] image, String contentType) throws IOException {
        Request.Builder b = new Request.Builder().url(config.baseUrl() + "/tv/photo")
                .post(RequestBody.create(image, MediaType.get(contentType)));
        JsonObject o = execute(b, JsonObject.class);
        if (o == null || !o.has("id")) throw new ApiException(502, "The PC did not take the photo");
        return o.get("id").getAsLong();
    }

    // ---- Plumbing ----

    private Request.Builder authed(Request.Builder b) {
        if (config.token != null && !config.token.isEmpty()) {
            b.header("Authorization", "Bearer " + config.token);
        }
        return b;
    }

    /** Raw HTTP answer (status code plus body text) for endpoints that distinguish 200, 202, 400, 404 and 409. */
    static final class RawResponse {
        final int status;
        final String body;
        final HttpUrl answered;

        RawResponse(int status, String body, HttpUrl answered) {
            this.status = status;
            this.body = body;
            this.answered = answered;
        }
    }

    /**
     * Calls a path under {@code /api/v1} with the same auth, route and pinned TLS as {@link #hardwareCall}.
     * Throws {@link ApiException} immediately on 401 so {@link KynthosTasks} handles unpairing.
     */
    RawResponse callRaw(String method, String path, Object body) throws IOException {
        Request.Builder b = new Request.Builder().url(config.baseUrl() + path);
        if ("GET".equals(method)) {
            b.get();
        } else {
            b.method(method, RequestBody.create(GSON.toJson(body == null ? new HashMap<>() : body), JSON));
        }
        try (Response res = exec(authed(b).build(), http, null)) {
            HttpUrl answered = res.request().url();
            ResponseBody rb = res.body();
            String text = rb == null ? "" : rb.string();
            if (res.code() == 401) {
                throw parseApiException(401, text).at(answered);
            }
            return new RawResponse(res.code(), text, answered);
        }
    }

    static ApiException errorFrom(RawResponse raw) {
        return parseApiException(raw.status, raw.body).at(raw.answered);
    }

    private <T> T send(String method, String path, Object body, Type type) throws IOException {
        Request.Builder b = new Request.Builder().url(config.baseUrl() + path);
        if ("GET".equals(method)) {
            b.get();
        } else {
            b.method(method, RequestBody.create(GSON.toJson(body == null ? new HashMap<>() : body), JSON));
        }
        return execute(b, type);
    }

    private <T> T execute(Request.Builder b, Type type) throws IOException {
        return execute(b, type, null, http);
    }

    /** {@code answeredBy[0]} is set to the endpoint that answered (null when the route picker was not used). */
    private <T> T execute(Request.Builder b, Type type, Endpoint[] answeredBy, OkHttpClient base)
            throws IOException {
        try (Response res = exec(authed(b).build(), base, answeredBy)) {
            HttpUrl answered = res.request().url();
            ResponseBody body = res.body();
            String text = body == null ? "" : body.string();
            if (!res.isSuccessful()) {
                throw parseApiException(res.code(), text).at(answered);
            }
            return GSON.fromJson(text, type);
        }
    }

    private static ApiException parseApiException(int code, String text) {
        String message = "HTTP " + code;
        String reason = "";
        int retryAfter = 0;
        try {
            JsonObject err = GSON.fromJson(text, JsonObject.class);
            if (err != null && err.has("error")) {
                message = err.get("error").getAsString();
            }
            if (err != null && err.has("reason")) {
                reason = err.get("reason").getAsString();
            }
            if (err != null && err.has("retryAfterSeconds")) {
                retryAfter = err.get("retryAfterSeconds").getAsInt();
            }
        } catch (Exception ignored) {
            // Not JSON; keep the status line.
        }
        return new ApiException(code, message, reason, retryAfter);
    }
}
