package app.kynthos.home;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;


/**
 * The rules for reaching the PC over its home-network address when this device is on the same Wi-Fi,
 * even with the tunnel off. A device paired through the tunnel only knows the PC's away address; the
 * PC's /status answer (read over the tunnel) tells it the certificate its home address serves
 * ({@code lan_fp}), and from then on calls go to https://home-address pinned to that certificate,
 * with the tunnel as the fallback. Plain Java (OkHttp types only) so it can be unit tested.
 *
 * <p>Two invariants: the token is never sent over plain HTTP to a home address, and a call is only
 * repeated on the tunnel when the home attempt failed before the PC could have acted on it.
 */
final class LanRoute {
    private LanRoute() {}

    /** What the person reads when the home address answers with a certificate that is not the pinned one. */
    static final String LAN_NOT_VERIFIED =
            "Your PC could not be verified on this network. Pair again if you changed PCs.";

    /** The {@code reason} of the ApiException that stands for a refused certificate (see KynthosRoute). */
    static final String REASON_PIN = "pinFailed";

    // ---- Learning the home certificate ----

    /**
     * The home-certificate fingerprint to keep after a /status answer. It changes only when the answer
     * arrived over a path that proves who sent it (the tunnel, or a connection already pinned); an
     * answer from the home path, or an absent or malformed value, leaves {@code current} as it was.
     */
    static String learn(String current, String answerFp, boolean authenticatedPath) {
        String keep = KynthosPin.normalize(current);
        if (!authenticatedPath) return keep;
        String got = KynthosPin.normalize(answerFp);
        return got.isEmpty() ? keep : got;
    }

    /**
     * True when an answer from {@code host} is trustworthy enough to learn from: it came from the
     * paired address itself and over the tunnel (plain HTTP, only while a VPN is up) or pinned TLS.
     */
    static boolean authenticatedPath(boolean answeredByPairedHost, boolean pinnedTls, String host, boolean vpnUp) {
        if (!answeredByPairedHost) return false;
        if (pinnedTls) return true;
        return KynthosAddress.isAwayNetwork(host) && KynthosAddress.plainAllowed(host, vpnUp);
    }

    /**
     * True when a /status answer proves who sent it: it came over pinned TLS or over the tunnel (plain HTTP
     * only while a VPN is up), and its pc_id is the one this pairing was made with (an answer with no pc_id,
     * from an older PC app, passes on the path alone). Whichever of the PC's addresses answered counts.
     */
    static boolean authenticatedAnswer(Endpoint answeredBy, String pairedHost, String expectedPcId,
                                       String answeredPcId, boolean pairedIsTls, boolean vpnUp) {
        if (!KynthosRoute.idMatches(expectedPcId, answeredPcId)) return false;
        if (answeredBy == null) return authenticatedPath(true, pairedIsTls, pairedHost, vpnUp);
        if (answeredBy.tls) return true;
        return answeredBy.isTailscale() && KynthosAddress.plainAllowed(answeredBy.ip, vpnUp);
    }

    /**
     * True when the failure happened before the PC could have received the request: a connect-phase
     * or pin failure. Never a read timeout, even for a GET: the PC may already have answered, and the
     * repeat would double the wait and could run its work twice.
     */
    static boolean retrySafe(IOException e) {
        return isConnectFailure(e);
    }

    static boolean isConnectFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof NoRouteToHostException
                    || t instanceof UnknownHostException || isPinFailure(t)) {
                return true;
            }
            if (t instanceof SocketTimeoutException && isConnectTimeout(t.getMessage())) return true;
        }
        return false;
    }

    /**
     * OkHttp 4.12 has no typed connect-timeout signal: it surfaces the socket's SocketTimeoutException
     * ("connect timed out" / "failed to connect to ... after Nms"), so the type plus the wording is
     * the best available test; a read timeout never says "connect".
     */
    private static boolean isConnectTimeout(String message) {
        if (message == null) return false;
        String m = message.toLowerCase(Locale.US);
        return m.contains("connect") && !m.contains("read");
    }

    /** True when the pin itself refused the certificate (a different PC, or a rotated certificate). */
    static boolean isPinFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof KynthosPin.PinException) return true;
        }
        return false;
    }
}
