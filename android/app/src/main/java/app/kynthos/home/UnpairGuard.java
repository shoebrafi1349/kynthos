package app.kynthos.home;

import android.content.Context;
import android.util.Log;

import java.io.IOException;

/**
 * Decides what a 401 means. An old PC that shares the Kynthos host id but not this phone's pairing also
 * answers 401, so one 401 from any address is not proof that the paired PC revoked the phone. The
 * pairing is forgotten only when the machine that answered is the paired one: its unauthenticated
 * /hello announces the pinned certificate fingerprint.
 */
final class UnpairGuard {
    private static final String TAG = "UnpairGuard";

    private UnpairGuard() {}

    enum Decision {
        /** The answering machine is the paired PC: the 401 is real. */
        CONFIRM,
        /** Could not tell (the address did not answer /hello): not unpaired, not proven either. */
        KEEP,
        /** Another machine answered: ignore its 401 and stop using that address. */
        IGNORE
    }

    /** Pure rule. {@code helloFp} is the fingerprint the /hello answer announced (null when missing). */
    static Decision decide(String savedFp, String savedLanFp, boolean helloFailed, String helloFp) {
        if (helloFailed) return Decision.KEEP;
        String seen = KynthosPin.normalize(helloFp);
        if (seen.isEmpty()) return Decision.IGNORE;
        if (seen.equals(KynthosPin.normalize(savedFp)) || seen.equals(KynthosPin.normalize(savedLanFp))) {
            return Decision.CONFIRM;
        }
        return Decision.IGNORE;
    }

    /** Runs the unauthenticated hello at the address that answered 401 (a network call: not on the UI thread). */
    static Decision check(Context context, KynthosApi.ApiException e) {
        KynthosConfig config = KynthosConfig.load(context);
        if (config == null || e.host == null || e.host.isEmpty()) {
            Log.i(TAG, "401 with no saved pairing or no answering address: keep");
            return Decision.KEEP;
        }
        String pin = KynthosAddress.plainAllowed(e.host) ? "" : (config.lanFp.isEmpty() ? config.fp : config.lanFp);
        Decision decision;
        try {
            KynthosApi.Hello hello = KynthosApi.hello(e.host, e.port, pin);
            decision = decide(config.fp, config.lanFp, false, hello.fp);
        } catch (IOException | RuntimeException helloError) {
            decision = decide(config.fp, config.lanFp, true, null);
        }
        Log.i(TAG, "401 from " + e.host + ":" + e.port + " -> " + decision);
        return decision;
    }
}
