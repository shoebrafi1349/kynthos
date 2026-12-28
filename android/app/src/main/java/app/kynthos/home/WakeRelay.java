package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Wake through the home server (the Japan Note20 relay, docs/wake-relay.md): the phone asks the relay and the relay
 * sends the magic packet down a cable to the PC. It works at home and away (over Tailscale), where a broadcast from
 * the phone cannot reach the PC. The phone knows the relay's addresses and shared token from a setup code
 * ("host:port,host:port;token"), kept in {@code kynthos_wake_relay}. Nothing here is known until that code is saved.
 */
final class WakeRelay {
    static final String PREFS = "kynthos_wake_relay";
    private static final String KEY_HOSTS = "hosts";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_PC_PREFIX = "pc_";
    private static final String TAG = "WakeRelay";
    private static final int CONNECT_MS = 2_500;
    private static final int READ_MS = 5_000;

    private WakeRelay() {}

    /** Which ways to wake exist right now. */
    static final class Plan {
        final boolean direct;
        final boolean relay;

        Plan(boolean direct, boolean relay) {
            this.direct = direct;
            this.relay = relay;
        }

        /** The "This PC can't be woken from the phone" message belongs to the case where this is false. */
        boolean any() {
            return direct || relay;
        }
    }

    /**
     * The path choice. Direct needs a known MAC (the PC did not say it cannot be woken) AND the home network;
     * the relay needs only its saved setup, at home or away. At home both are tried, so a relay outage or a
     * missing cable never takes the direct wake away.
     */
    static Plan plan(boolean macKnown, boolean pcSaysCannot, boolean onHomeNetwork, boolean relayConfigured) {
        return new Plan(macKnown && !pcSaysCannot && onHomeNetwork, relayConfigured);
    }

    /** True when a wake can be attempted at all, from wherever the phone is. */
    static boolean canTry(boolean macKnown, boolean pcSaysCannot, boolean relayConfigured) {
        return relayConfigured || (macKnown && !pcSaysCannot);
    }

    /** The relay's name for a PC: its name in lower case with dashes ("MY-PC" is "my-pc"). */
    static String relayId(String pcName) {
        if (pcName == null) return "";
        String s = pcName.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        return s.replaceAll("^-+|-+$", "");
    }

    /** True when the relay's answer means a packet went out (a repeat within a few seconds answers 429). */
    static boolean sentStatus(int httpCode) {
        return httpCode == 200 || httpCode == 429;
    }

    /** Parses "host:port,host:port;token" to {hosts joined by comma, token}, or null when it is not a setup code. */
    static String[] parseCode(String code) {
        if (code == null) return null;
        String[] parts = code.trim().split(";", -1);
        if (parts.length != 2) return null;
        String token = parts[1].trim();
        if (token.length() < 16 || !token.matches("[A-Za-z0-9_\\-]+")) return null;
        List<String> hosts = new ArrayList<>();
        for (String h : parts[0].split(",")) {
            String t = h.trim();
            if (t.matches("[A-Za-z0-9.\\-]+(:[0-9]{1,5})?")) hosts.add(t);
        }
        if (hosts.isEmpty()) return null;
        return new String[] {String.join(",", hosts), token};
    }

    /** What the PC hands out: relay addresses (comma joined), its token and this PC's name at the relay. */
    static final class Settings {
        final String hosts;
        final String token;
        final String pc;

        Settings(String hosts, String token, String pc) {
            this.hosts = hosts;
            this.token = token;
            this.pc = pc;
        }
    }

    /**
     * Reads the {@code wakeRelay} (or {@code wake_relay}) object a paired PC sends on /pc/info and /status:
     * {@code {urls:[...], pc:"...", token:"..."}}. Null when it is absent, null or not usable (an older PC app).
     */
    static Settings parseFromPc(JsonObject root) {
        if (root == null) return null;
        JsonElement el = root.has("wakeRelay") ? root.get("wakeRelay") : root.get("wake_relay");
        if (el == null || !el.isJsonObject()) return null;
        return parseSettings(el.getAsJsonObject());
    }

    static Settings parseSettings(JsonObject o) {
        if (o == null || !o.has("urls") || !o.get("urls").isJsonArray() || !o.has("token") || !o.get("token").isJsonPrimitive()) {
            return null;
        }
        List<String> hosts = new ArrayList<>();
        JsonArray urls = o.getAsJsonArray("urls");
        for (JsonElement u : urls) {
            if (!u.isJsonPrimitive()) continue;
            String t = u.getAsString().trim();
            if (t.startsWith("http://")) t = t.substring(7);
            while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
            if (t.matches("[A-Za-z0-9.\\-]+(:[0-9]{1,5})?")) hosts.add(t);
        }
        String token = o.get("token").getAsString().trim();
        if (hosts.isEmpty() || token.length() < 16 || !token.matches("[A-Za-z0-9_\\-]+")) return null;
        String pc = o.has("pc") && o.get("pc").isJsonPrimitive() ? o.get("pc").getAsString().trim() : "";
        if (!pc.isEmpty() && !pc.matches("[A-Za-z0-9][A-Za-z0-9\\-]*")) pc = "";
        return new Settings(String.join(",", hosts), token, pc);
    }

    /** Keeps what a PC sent (the token is never logged). Returns true when something was saved. */
    static boolean saveFromPc(Context c, String pcId, JsonObject root) {
        Settings st = parseFromPc(root);
        if (st == null) {
            Log.i(TAG, "no usable relay settings from the PC (" + (root != null && root.size() > 0 ? "present" : "absent") + ")");
            return false;
        }
        SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_HOSTS, st.hosts).putString(KEY_TOKEN, st.token);
        if (pcId != null && !st.pc.isEmpty()) e.putString(KEY_PC_PREFIX + pcId, st.pc);
        e.apply();
        Log.i(TAG, "relay settings received from the PC (" + st.hosts + ")");
        return true;
    }

    /** The name the relay uses for this PC: what the PC told us, else the PC's name made into one. */
    static String relayNameFor(Context c, String pcId, String pcName) {
        String saved = pcId == null ? "" : c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PC_PREFIX + pcId, "");
        return saved.isEmpty() ? relayId(pcName) : saved;
    }

    /** Saves a setup code; false (nothing saved) when it is not one. */
    static boolean configure(Context c, String code) {
        String[] parsed = parseCode(code);
        if (parsed == null) return false;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_HOSTS, parsed[0]).putString(KEY_TOKEN, parsed[1]).apply();
        return true;
    }

    static void clear(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
    }

    static boolean configured(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return !p.getString(KEY_HOSTS, "").isEmpty() && !p.getString(KEY_TOKEN, "").isEmpty();
    }

    /** Asks the relay to wake the named PC, trying each saved address in order. Blocks: call off the UI thread. */
    static boolean wake(Context c, String pcName) {
        return wake(c, null, pcName);
    }

    static boolean wake(Context c, String pcId, String pcName) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String hosts = p.getString(KEY_HOSTS, "");
        String token = p.getString(KEY_TOKEN, "");
        String id = relayNameFor(c, pcId, pcName);
        if (hosts.isEmpty() || token.isEmpty() || id.isEmpty()) {
            Log.w(TAG, "not sent: hosts/token/id missing (id='" + id + "')");
            return false;
        }
        for (String host : hosts.split(",")) {
            Log.i(TAG, "POST http://" + host + "/wake/" + id);
            if (post("http://" + host + "/wake/" + id, token)) return true;
        }
        Log.w(TAG, "no relay address answered for " + id);
        return false;
    }

    private static boolean post(String url, String token) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_MS);
            conn.setReadTimeout(READ_MS);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(0);
            try (OutputStream out = conn.getOutputStream()) {
                out.flush();
            }
            int code = conn.getResponseCode();
            Log.i(TAG, "relay answered " + code);
            return sentStatus(code);
        } catch (Exception e) {
            Log.w(TAG, "relay call failed: " + e);
            return false; // this address is not reachable from here: the next one gets a go
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
