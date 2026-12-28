package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** The PC's Wake and unlock routes ({@code /pc/unlock...}, wake_unlock/routes.rs). */
final class UnlockClient {
    private static final Gson GSON = new Gson();
    private static final String BASE = "/pc/unlock";

    private final KynthosApi api;

    UnlockClient(KynthosApi api) {
        this.api = api;
    }

    /** How things stand on the PC for this phone. */
    static final class View {
        boolean setUp;
        boolean needsNewPassword;
        boolean allowed;
        boolean stopped;
        boolean hasKey;
        /** Null when Windows does not say. */
        Boolean locked;
        Attempt attempt;
        /** Nobody signed in since the PC was switched on (its power-on service answers). */
        boolean poweredOn;
    }

    static final class Attempt {
        static final String SIGNING_IN = "signingIn";
        static final String UNLOCKED = "unlocked";
        static final String EXPIRED = "expired";
        long id;
        String state;
        String message;
    }

    static final class Challenge {
        String challenge;
        String phoneId;
    }

    static final class LogEntry {
        String at;
        String device;
        String text;
        String kind;
        String detail;
    }

    private static final class Refused {
        String error;
        String code;
    }

    /** The PC said no: a short code, and a sentence for the person. */
    static final class RefusedException extends IOException {
        final String code;

        RefusedException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    View view() throws IOException {
        return ask("GET", BASE, null, View.class);
    }

    View register(String publicKeyHex) throws IOException {
        return ask("POST", BASE + "/key", Collections.singletonMap("publicKey", publicKeyHex), View.class);
    }

    Challenge challenge(String purpose) throws IOException {
        return ask("POST", BASE + "/challenge", Collections.singletonMap("purpose", purpose), Challenge.class);
    }

    Attempt unlock(String challenge, String signatureHex) throws IOException {
        Map<String, String> body = new HashMap<>();
        body.put("challenge", challenge);
        body.put("signature", signatureHex);
        return ask("POST", BASE, body, Attempt.class);
    }

    /** This phone woke the PC and leaves it locked: only for the PC's log. */
    void woke(boolean gotHome) throws IOException {
        ask("POST", BASE + "/woke", Collections.singletonMap("gotHome", gotHome), Object.class);
    }

    View lock() throws IOException {
        return ask("POST", BASE + "/lock", null, View.class);
    }

    LogEntry[] log() throws IOException {
        return ask("GET", BASE + "/log", null, LogEntry[].class);
    }

    private <T> T ask(String method, String path, Object body, Class<T> type) throws IOException {
        KynthosApi.RawResponse raw = api.callRaw(method, path, body);
        return parse(raw.status, raw.body, type);
    }

    static <T> T parse(int status, String body, Class<T> type) throws IOException {
        if (status == 404) throw new RefusedException("old_pc", "Update Kynthos on the PC first. This version does not know Wake and unlock.");
        try {
            if (status >= 200 && status < 300) {
                T value = GSON.fromJson(body, type);
                if (value != null) return value;
            } else {
                Refused r = GSON.fromJson(body, Refused.class);
                if (r != null && r.error != null) throw new RefusedException(r.code == null ? "" : r.code, r.error);
            }
        } catch (JsonParseException e) {
            throw new IOException("The PC sent an answer Kynthos could not read.", e);
        }
        throw new IOException("The PC sent an answer Kynthos could not read.");
    }
}
