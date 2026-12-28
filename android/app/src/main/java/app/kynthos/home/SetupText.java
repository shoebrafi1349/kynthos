package app.kynthos.home;

import java.io.IOException;

/**
 * The words of the first-run screens that depend on what went wrong. Plain language only:
 * never a protocol, product or network term, and always a next step.
 */
final class SetupText {
    private SetupText() {}

    static final String UNREACHABLE =
            "Could not reach your PC. Check that it is on and awake, and that this device is on the same Wi-Fi.";

    static final String NEEDS_PICKED_PC =
            "A typed address cannot be checked safely on your home Wi-Fi. Pick your PC in the list, or scan the QR code that Kynthos shows on your PC.";

    static final String WAITING_FOR_PC_SESSION = "Waiting for you to open the Kynthos app on your PC and choose Connect a device";

    /** Under the 6 digit number on the TV (v2.1): compare it, or type it on the PC. */
    static final String TV_NUMBER_CHECK =
            "Check that your PC shows the same number, then press Allow on the PC."
                    + " Or type this number into Connect a device in the Kynthos app on the PC.";

    /** Added after a refusal or time-out on the TV: a request is never repeated by itself. */
    static final String TV_REFUSED_HINT = "Press Back to return to the list and pick your PC again.";

    /** How often, and for how long, the TV asks again while the PC is not on Connect a device. */
    static final long SESSION_RETRY_MS = 3000;
    static final long SESSION_RETRY_WINDOW_MS = 120_000;

    /** The PC counts a replaced request as a strike, so a new request waits at least this long. */
    static final long MIN_REQUEST_GAP_MS = 5000;

    /** Milliseconds still to wait before a new request may be made, {@code sinceLastRequestMs} after the last. */
    static long msUntilNewRequestAllowed(long sinceLastRequestMs) {
        return Math.max(0, MIN_REQUEST_GAP_MS - Math.max(0, sinceLastRequestMs));
    }

    /** The delay before an automatic retry: the usual retry pause, never shorter than the request gap. */
    static long retryDelayMs(long sinceLastRequestMs) {
        return Math.max(SESSION_RETRY_MS, msUntilNewRequestAllowed(sinceLastRequestMs));
    }

    /** True when the PC answered "open Connect a device first": worth asking again politely. */
    static boolean isWaitingForPcSession(IOException e) {
        return e instanceof KynthosApi.ApiException && "noSession".equals(((KynthosApi.ApiException) e).reason);
    }

    /** True while another polite retry fits in the window that started {@code elapsedMs} ago. */
    static boolean mayRetrySession(long elapsedMs) {
        return elapsedMs + SESSION_RETRY_MS <= SESSION_RETRY_WINDOW_MS;
    }

    /**
     * What to tell the person when the PC refused the screen sharing step, or null when the answer only
     * means "the one-time code is not on offer" and the PIN way should be tried.
     */
    static String explainHostPairError(KynthosApi.ApiException e) {
        if (e.status == 404) {
            return "Kynthos on your PC is not finished setting up. Finish the setup on the PC, then try again.";
        }
        switch (e.reason) {
            case "alreadyIssued":
                return "This device already used its screen sharing code. On your PC, remove this device in Connect a device (in the Kynthos app), then connect it again.";
            case "notAllowed":
                return "Your PC does not let this device share its screen. On your PC, check what this device may do, then try again.";
            case "rateLimited":
                return "Too many tries. Wait " + Math.max(5, e.retryAfterSeconds) + " seconds and try again.";
            case "notSetUp":
                return "Kynthos on your PC is not finished setting up. Finish the setup on the PC, then try again.";
            case "hostLoginFailed":
                return "Kynthos on your PC could not sign in to the streaming host. On your PC, open Kynthos settings and check the streaming host sign-in, then try again.";
            case "hostUnreachable":
                return "Kynthos on your PC could not reach the streaming host. Check that the streaming host is running on your PC, then try again.";
            case "hostFailed":
                return null;
            default:
                return e.status >= 500 ? null : "Your PC did not accept that. Try again.";
        }
    }

    static final String NOT_THAT_PC =
            "This does not look like the PC you picked, so nothing was sent to it. Pick your PC again, or check that you are on your own Wi-Fi.";

    static final String UPDATE_PC = "Your PC needs a newer Kynthos to pair this way. Update Kynthos on the PC.";

    static final String ANSWER_LOST =
            "Your PC allowed this device, but its answer did not arrive. On your PC, remove this device in Connect a device (in the Kynthos app), then try again.";

    /** What to tell the person when connecting to the PC failed. */
    static String explainPairError(IOException e) {
        if (e instanceof PairFlow.Declined) {
            return ((PairFlow.Declined) e).denied
                    ? "Your PC said no. If that was a mistake, start again."
                    : "That took too long. Start again and click Allow on your PC.";
        }
        if (e instanceof javax.net.ssl.SSLException) {
            return NOT_THAT_PC;
        }
        if (!(e instanceof KynthosApi.ApiException)) {
            String m = e.getMessage();
            if (NEEDS_PICKED_PC.equals(m) || NOT_THAT_PC.equals(m) || ANSWER_LOST.equals(m)) {
                return m;
            }
            return UNREACHABLE;
        }
        KynthosApi.ApiException api = (KynthosApi.ApiException) e;
        if (api.status == 429) {
            int wait = Math.max(5, api.retryAfterSeconds);
            return "Too many tries. Wait " + wait + " seconds and try again.";
        }
        switch (api.reason) {
            case "updateRequired":
                return UPDATE_PC;
            case "badReveal":
                return "Your PC could not confirm this request, so nothing was paired. Start again.";
            case "wrong":
                return "That code is not right. Check the numbers on your PC and try again.";
            case "expired":
                return "That code ran out of time. Look for a new one on your PC.";
            case "tooManyAttempts":
                return "Too many wrong tries. On your PC, open the Kynthos app and choose Connect a device again to get a new code.";
            case "noSession":
                return "Your PC is not showing Connect a device. On your PC, open the Kynthos app and choose Connect a device, then try again.";
            case "noCode":
                return "Your PC is not showing a code. On your PC, open the Kynthos app and choose Connect a device.";
            default:
                return "Your PC did not accept that. Try again.";
        }
    }

    /** True when the answer means "this PC, but the code is no good" (do not try another address). */
    static boolean isCodeProblem(IOException e) {
        return e instanceof KynthosApi.ApiException;
    }

    /** The line on the typed-address number screen: which address was typed, then what to check. */
    static String typedCheckText(String host, int port) {
        String where = port == PairLink.DEFAULT_PORT ? host : host + ":" + port;
        return "Pairing with " + where + ". Check that your PC shows the same number, then press Allow on the PC.";
    }

    /** Accepts "192.168.1.20" or "192.168.1.20:47110"; returns {host, port} or null. */
    static String[] splitAddress(String typed) {
        if (typed == null) return null;
        String t = typed.trim();
        if (t.startsWith("http://")) t = t.substring(7);
        int slash = t.indexOf('/');
        if (slash >= 0) t = t.substring(0, slash);
        if (t.isEmpty() || t.contains(" ")) return null;
        int colon = t.lastIndexOf(':');
        if (colon < 0) return new String[]{t, String.valueOf(PairLink.DEFAULT_PORT)};
        String host = t.substring(0, colon);
        try {
            int port = Integer.parseInt(t.substring(colon + 1));
            if (host.isEmpty() || port <= 0 || port > 65535) return null;
            return new String[]{host, String.valueOf(port)};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
