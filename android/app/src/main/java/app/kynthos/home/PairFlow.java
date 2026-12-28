package app.kynthos.home;

import java.io.IOException;
import java.security.SecureRandom;

/**
 * Asks a PC to allow this device and waits for the person to click Allow on the PC, with the
 * matching-number check in between. One code path for every way in: the 6 numbers typed on this
 * device, the QR code, and the request flow (a typed address or a picked PC, no code). On the home
 * network the PC's code only opens a request ({@code POST /pair} with a nonce); on the away-from-home
 * network the code is the permission (the original one-step exchange) and no number is shown.
 * <ol>
 *   <li>The PC answering at the address must be the one that was picked: its id is read from
 *       {@code GET /hello} (over the pinned HTTPS connection on the home network) and must equal the
 *       expected id. A different or missing id means a look-alike: nothing is sent to it.</li>
 *   <li>{@code POST /pair} (the PC's code) or {@code POST /pair/request} (commit only, never a code)
 *       sends the device name and a commit or secret nonce of at least 22 characters.</li>
 *   <li>The device works out the number (6 digits for the request flow, 4 for the code flow) and tells
 *       the screen ({@link Events#onNumber}). The person checks that the PC shows the same one and
 *       clicks Allow on the PC.</li>
 *   <li>The poll returns the token once the PC allows.</li>
 * </ol>
 * Blocking: call from a background thread.
 */
final class PairFlow {
    private PairFlow() {}

    interface Events {
        /** The number to show (worker thread). */
        void onNumber(String number);

        boolean isCancelled();
    }

    /** What the PC answered when the person allowed this device, and where it was reached. */
    static final class Outcome {
        final KynthosApi.PairPoll poll;
        final String host;
        /** The pinned fingerprint of the connection that was used, "" for the away network. */
        final String fp;
        /** The port that was used at {@link #host}. */
        final int port;

        Outcome(KynthosApi.PairPoll poll, String host, int port, String fp) {
            this.poll = poll;
            this.host = host;
            this.port = port;
            this.fp = fp;
        }
    }

    /** The person (or the clock) ended the request: nothing was paired. */
    static final class Declined extends IOException {
        final boolean denied;

        Declined(boolean denied, String message) {
            super(message);
            this.denied = denied;
        }
    }

    private static final int POLL_MS = 2000;
    /** The longest this device waits for Allow, whatever the peer says (v2.1). */
    static final int MAX_WAIT_SECONDS = 120;
    /** The shortest nonce this device will use (v2.1). */
    static final int MIN_NONCE_LENGTH = 22;
    private static final String NONCE_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-";
    private static final int NONCE_LENGTH = 24;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Which flow to use and which code (if any) may leave this device. */
    static final class Plan {
        final boolean byRequest;
        /** Null when nothing code-derived may be sent. */
        final String code;

        Plan(boolean byRequest, String code) {
            this.byRequest = byRequest;
            this.code = code;
        }
    }

    /**
     * An address typed by hand has no trusted certificate yet (trust on first use, protected by the
     * matching number), so it never sends the PC's code or anything made from it: it always asks
     * with a fresh nonce and the person confirms the number on the PC. Any code typed on that path
     * is dropped. Every other way keeps the flow and code it was given.
     */
    static Plan planFor(boolean typedAddress, boolean byRequest, String code) {
        if (typedAddress) return new Plan(true, null);
        return new Plan(byRequest, code);
    }

    /** Where nonces come from; replaced only by tests. */
    static volatile java.util.function.Supplier<String> nonceSource = PairFlow::randomNonce;

    /** The wait for Allow in seconds: a missing, zero or larger-than-two-minutes value from the peer means 120. */
    static int waitSeconds(int fromPeer) {
        return fromPeer <= 0 || fromPeer > MAX_WAIT_SECONDS ? MAX_WAIT_SECONDS : fromPeer;
    }

    private static String checkedNonce() throws IOException {
        String nonce = nonceSource.get();
        if (nonce == null || nonce.length() < MIN_NONCE_LENGTH) {
            throw new IOException("The pairing secret was too short, so nothing was sent.");
        }
        return nonce;
    }

    static String randomNonce() {
        StringBuilder sb = new StringBuilder(NONCE_LENGTH);
        for (int i = 0; i < NONCE_LENGTH; i++) sb.append(NONCE_CHARS.charAt(RANDOM.nextInt(NONCE_CHARS.length())));
        return sb.toString();
    }

    /**
     * Tries each address in order. {@code expectedId} may be empty only when nothing is known (the
     * check then rests on the matching number alone); {@code pinFp} is the certificate fingerprint
     * from the QR code or the PC's announcement. Throws {@link KynthosApi.ApiException} when the PC
     * answered with a problem (wrong code and so on), {@link Declined} when it was refused or ran
     * out, and another IOException when no address could be used.
     */
    static Outcome run(String[] hosts, int port, String expectedId, String pinFp, String code, boolean byRequest,
                       String deviceName, String deviceKind, Events events) throws IOException {
        int[] ports = new int[hosts.length];
        java.util.Arrays.fill(ports, port);
        return run(hosts, ports, expectedId, pinFp, code, byRequest, deviceName, deviceKind, events);
    }

    /** As above with one port per address (a QR link can name a different port for the second address). */
    static Outcome run(String[] hosts, int[] ports, String expectedId, String pinFp, String code, boolean byRequest,
                       String deviceName, String deviceKind, Events events) throws IOException {
        IOException last = null;
        for (int i = 0; i < hosts.length; i++) {
            String host = hosts[i];
            int port = ports[Math.min(i, ports.length - 1)];
            if (events.isCancelled()) throw new Declined(false, "Cancelled");
            try {
                return runAt(host, port, expectedId, pinFp, code, byRequest, deviceName, deviceKind, events);
            } catch (KynthosApi.ApiException | Declined e) {
                throw e;
            } catch (IOException e) {
                last = e;
            } catch (RuntimeException e) {
                // A garbled answer from the peer (bad JSON, bad URL piece): the same plain "could not pair".
                last = new IOException(SetupText.UNREACHABLE, e);
            }
        }
        throw last == null ? new IOException(SetupText.UNREACHABLE) : last;
    }

    private static Outcome runAt(String host, int port, String expectedId, String pinFp, String code,
                                 boolean byRequest, String deviceName, String deviceKind, Events events)
            throws IOException {
        boolean home = !KynthosAddress.plainAllowed(host);
        String fp = home ? KynthosPin.normalize(pinFp) : "";
        if (home && fp.isEmpty()) {
            throw new IOException(SetupText.NEEDS_PICKED_PC);
        }
        KynthosApi.Hello hello = KynthosApi.hello(host, port, fp);
        String found = KynthosPcInfo.cleanId(hello.hostId);
        boolean wrongPc = !expectedId.isEmpty() && (found == null || !expectedId.equalsIgnoreCase(found));
        if (wrongPc || fingerprintDiffers(fp, hello.fp)) {
            throw new IOException(SetupText.NOT_THAT_PC);
        }
        String nonce = checkedNonce();
        if (byRequest) {
            return requestV2(host, port, fp, nonce, deviceName, deviceKind, events);
        }
        // The same on every network: the code opens a request, the person presses Allow on the PC.
        KynthosApi.PairRequest request = KynthosApi.pairWithCode(host, port, code, deviceName, nonce, fp);
        if (!home && request != null && request.token != null && !request.token.isEmpty()) {
            // A PC app from before 2026-12-24 still answers with the token at once over Tailscale.
            return new Outcome(approved(request.asPaired()), host, port, "");
        }
        if (request == null || request.requestId == null) {
            throw new IOException(SetupText.UNREACHABLE);
        }
        KynthosApi.requireRequestId(request.requestId);
        // With the PC's code (QR or typed on this device) the number is made from that code and this
        // device's own secret; a PC app from before 2026-12-25 used the code alone.
        events.onNumber(request.numberVersion >= 2
                ? PairNumber.computeV2(fp, nonce, code) : PairNumber.compute(fp, code));
        return waitForAllow(host, port, fp, request, nonce, events);
    }

    /**
     * The request flow, v2 (docs/pairing-v2-spec.md): send only the commit, wait for the PC's random,
     * only then reveal the nonce, and show the number made from what this device received.
     */
    private static Outcome requestV2(String host, int port, String fp, String nonce,
                                     String deviceName, String deviceKind, Events events) throws IOException {
        KynthosApi.PairRequest request = KynthosApi.pairRequest(host, port, deviceName, deviceKind,
                PairNumber.commit(nonce), fp);
        if (request == null || request.requestId == null) {
            throw new IOException(SetupText.UNREACHABLE);
        }
        KynthosApi.requireRequestId(request.requestId);
        if (!isPcRandom(request.pcRandom)) {
            // An old PC that does not know commit and reveal: nothing secret has been sent to it.
            throw new KynthosApi.ApiException(400, "updateRequired", "updateRequired", 0);
        }
        String pcRandom = request.pcRandom;
        KynthosApi.PairRequest revealed;
        try {
            revealed = KynthosApi.revealPairRequest(host, port, request.requestId, nonce, fp);
        } catch (KynthosApi.ApiException e) {
            if (e.status == 404) throw new Declined(false, "The request ran out of time.");
            throw e;
        }
        events.onNumber(PairNumber.computeV2(fp, nonce, pcRandom));
        KynthosApi.PairRequest waiting = new KynthosApi.PairRequest();
        waiting.requestId = request.requestId;
        waiting.expiresInSeconds = waitSeconds(revealed != null && revealed.expiresInSeconds > 0
                ? revealed.expiresInSeconds : request.expiresInSeconds);
        return waitForAllow(host, port, fp, waiting, nonce, events);
    }

    /** 32 lowercase hex characters, as the spec requires of pcRandom. */
    static boolean isPcRandom(String s) {
        return s != null && s.matches("[0-9a-f]{32}");
    }

    /** True when both fingerprints are known and they are not the same certificate. */
    static boolean fingerprintDiffers(String pinned, String announced) {
        String a = KynthosPin.normalize(announced);
        return !pinned.isEmpty() && !a.isEmpty() && !pinned.equals(a);
    }

    static KynthosApi.PairPoll approved(KynthosApi.Paired paired) {
        KynthosApi.PairPoll poll = new KynthosApi.PairPoll();
        poll.state = "approved";
        poll.token = paired.token;
        poll.role = paired.role;
        poll.deviceId = paired.deviceId;
        poll.hostId = paired.hostId;
        poll.hostName = paired.hostName;
        return poll;
    }

    private static Outcome waitForAllow(String host, int port, String fp, KynthosApi.PairRequest request, String nonce,
                                        Events events) throws IOException {
        long deadline = System.currentTimeMillis() + waitSeconds(request.expiresInSeconds) * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (events.isCancelled()) throw new Declined(false, "Cancelled");
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Declined(false, "Cancelled");
            }
            KynthosApi.PairPoll poll;
            try {
                poll = KynthosApi.pollPairRequest(host, port, request.requestId, nonce, fp);
            } catch (KynthosApi.ApiException e) {
                if (e.status == 404) throw new Declined(false, "The request ran out of time.");
                continue; // a busy PC (429) or a hiccup: ask again on the next round
            } catch (IOException e) {
                continue; // a missed poll is fine; the next one tries again until the request runs out
            }
            if (poll == null || poll.state == null) continue;
            switch (poll.state) {
                case "approved":
                    if (poll.token == null || poll.token.isEmpty()) {
                        throw new IOException(SetupText.ANSWER_LOST);
                    }
                    return new Outcome(poll, host, port, fp);
                case "denied":
                    throw new Declined(true, "Your PC said no.");
                case "expired":
                    throw new Declined(false, "The request ran out of time.");
                default:
                    break; // still pending
            }
        }
        throw new Declined(false, "The request ran out of time.");
    }
}
