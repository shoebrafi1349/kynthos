package app.kynthos.home;

import java.io.IOException;

/**
 * One go of Wake and unlock, step by step, on a background thread. Everything it touches is behind {@link Pc}, so the
 * order of things is tested without a phone or a PC. It never says a step is done before the PC said so.
 */
final class WakeRun {
    enum Step { WAKING, AWAKE, SIGNING_IN, READY }

    enum End {
        /** Unlocked (or it already was). */
        READY,
        /** Awake, and left at the lock screen as asked. */
        LOCKED,
        /** The person closed the fingerprint question. */
        CANCELLED,
        NO_WAKE, NOT_SET_UP, NEW_PASSWORD, NOT_ALLOWED, NEW_KEY, STOPPED, EXPIRED, NO_FINGERPRINT, NO_BIOMETRICS, FAILED
    }

    static final class Result {
        final End end;
        /** What to tell the person; may be empty. */
        final String message;

        Result(End end, String message) {
            this.end = end;
            this.message = message == null ? "" : message;
        }
    }

    /** What the fingerprint question ended with. */
    enum Finger { OK, CANCELLED, FAILED }

    interface Pc {
        boolean answers();

        void sendWake();

        /** Whether the streaming host is up, so a game can start. */
        boolean hostReady();

        UnlockClient.View view() throws IOException;

        UnlockKey.Can canProve();

        /** Opens the phone's key and tells the PC its public half. */
        UnlockClient.View register() throws Exception;

        /** True when this phone was allowed the last time the PC answered. */
        boolean wasAllowed();

        /** True when the last {@link #register} had to make a new key because the fingerprints changed. */
        boolean keyReplaced();

        /** Opens the key and asks for the fingerprint; waits for the person. */
        Finger askFinger() throws Exception;

        UnlockClient.Challenge challenge(String purpose) throws IOException;

        UnlockClient.Attempt unlock(UnlockClient.Challenge challenge, String purpose) throws Exception;

        void woke() throws IOException;

        long now();

        void sleep(long ms) throws InterruptedException;
    }

    interface Watcher {
        void on(Step step, String hint);
    }

    static final long WAKE_TIMEOUT_MS = 60_000;
    static final long RESEND_MS = 8_000;
    private static final long POLL_MS = 1_000;
    /** A little longer than the PC watches itself. */
    static final long SIGN_IN_TIMEOUT_MS = 135_000;
    private static final long HOST_TIMEOUT_MS = 20_000;

    private final Pc pc;
    private final Watcher watcher;

    WakeRun(Pc pc, Watcher watcher) {
        this.pc = pc;
        this.watcher = watcher;
    }

    /** @param unlock false for Wake only */
    Result run(boolean unlock) throws InterruptedException {
        try {
            return unlock ? wakeAndUnlock() : wakeOnly();
        } catch (InterruptedException e) {
            throw e;
        } catch (UnlockClient.RefusedException e) {
            return refused(e);
        } catch (Exception e) {
            return new Result(End.FAILED, KynthosTasks.failureText(e));
        }
    }

    private Result wakeOnly() throws Exception {
        boolean slept = !pc.answers();
        if (slept && !wake()) return new Result(End.NO_WAKE, "");
        watcher.on(Step.AWAKE, "");
        if (slept) {
            try {
                pc.woke();
            } catch (IOException e) {
                // Only the PC's log misses a line; the PC is awake, which is what was asked for.
                android.util.Log.w("WakeRun", "the PC did not note the wake", e);
            }
        }
        return new Result(End.LOCKED, "");
    }

    private Result wakeAndUnlock() throws Exception {
        boolean slept = !pc.answers();
        boolean fingerDone = false;
        if (slept) {
            // Ask first when it is likely to be needed: then the phone can be put away while the PC wakes.
            if (pc.canProve() == UnlockKey.Can.YES && pc.wasAllowed()) {
                Finger f = pc.askFinger();
                if (f != Finger.OK) return finger(f);
                fingerDone = true;
            }
            if (!wake()) return new Result(End.NO_WAKE, "");
        }
        watcher.on(Step.AWAKE, "");

        UnlockClient.View v = pc.view();
        if (!v.setUp) return new Result(End.NOT_SET_UP, "");
        if (Boolean.FALSE.equals(v.locked)) return ready();
        if (v.needsNewPassword) return new Result(End.NEW_PASSWORD, "");
        if (v.stopped) return new Result(End.STOPPED, "");
        UnlockKey.Can can = pc.canProve();
        if (can == UnlockKey.Can.NO_FINGERPRINT) return new Result(End.NO_FINGERPRINT, "");
        if (can != UnlockKey.Can.YES) return new Result(End.NO_BIOMETRICS, "");
        // Always: the PC answers for the key this phone has now, not for an older one.
        if (!pc.register().allowed) return notAllowed();
        if (!fingerDone) {
            Finger f = pc.askFinger();
            if (f != Finger.OK) return finger(f);
        }

        watcher.on(Step.SIGNING_IN, "");
        String purpose = slept ? UnlockProof.WAKE : UnlockProof.PRESS;
        UnlockClient.Attempt a = pc.unlock(pc.challenge(purpose), purpose);
        return watch(a);
    }

    private Result notAllowed() {
        return new Result(pc.keyReplaced() ? End.NEW_KEY : End.NOT_ALLOWED, "");
    }

    private static Result finger(Finger f) {
        return f == Finger.CANCELLED ? new Result(End.CANCELLED, "")
                : new Result(End.FAILED, "Your fingerprint was not recognised. Try again.");
    }

    private boolean wake() throws InterruptedException {
        long start = pc.now();
        long sent = 0;
        boolean first = true;
        watcher.on(Step.WAKING, "");
        while (pc.now() - start < WAKE_TIMEOUT_MS) {
            if (first || pc.now() - sent >= RESEND_MS) {
                first = false;
                sent = pc.now();
                pc.sendWake();
            }
            if (pc.answers()) return true;
            pc.sleep(POLL_MS);
        }
        return false;
    }

    /** Waits for what the PC saw happen, not for what should happen. */
    private Result watch(UnlockClient.Attempt a) throws Exception {
        long start = pc.now();
        IOException last = null;
        while (true) {
            if (a != null) {
                if (UnlockClient.Attempt.UNLOCKED.equals(a.state)) return ready();
                if (UnlockClient.Attempt.EXPIRED.equals(a.state)) return new Result(End.EXPIRED, a.message);
                if (!UnlockClient.Attempt.SIGNING_IN.equals(a.state)) return new Result(End.FAILED, a.message);
                watcher.on(Step.SIGNING_IN, a.message == null ? "" : a.message);
            }
            if (pc.now() - start >= SIGN_IN_TIMEOUT_MS) {
                return new Result(End.FAILED, last == null ? "The PC did not say whether it unlocked. Look at its screen."
                        : KynthosTasks.failureText(last));
            }
            pc.sleep(POLL_MS);
            try {
                UnlockClient.View v = pc.view();
                a = v.attempt;
                last = null;
                // After the first sign-in Kynthos itself answers. It knows nothing of this try, but it sees the open PC.
                if (a == null && Boolean.FALSE.equals(v.locked)) return ready();
            } catch (UnlockClient.RefusedException e) {
                throw e;
            } catch (IOException e) {
                last = e; // a short gap in the network: the next look may work
                a = null;
            }
        }
    }

    private Result ready() throws InterruptedException {
        long start = pc.now();
        while (!pc.hostReady() && pc.now() - start < HOST_TIMEOUT_MS) {
            watcher.on(Step.SIGNING_IN, "Unlocked. Starting the streaming host.");
            pc.sleep(POLL_MS);
        }
        watcher.on(Step.READY, "");
        return new Result(End.READY, "");
    }

    static Result refused(UnlockClient.RefusedException e) {
        switch (e.code) {
            case "not_set_up": return new Result(End.NOT_SET_UP, "");
            case "needs_new_password": return new Result(End.NEW_PASSWORD, "");
            case "not_allowed": return new Result(End.NOT_ALLOWED, "");
            case "stopped": return new Result(End.STOPPED, "");
            case "too_late":
            case "challenge_expired": return new Result(End.EXPIRED, e.getMessage());
            default: return new Result(End.FAILED, e.getMessage());
        }
    }
}
