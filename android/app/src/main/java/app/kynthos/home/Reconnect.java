package app.kynthos.home;

/**
 * "Reconnect automatically" (round 16, 2e) as a small state machine with no Android in it, so the
 * rules are unit tested. The stream activity feeds it what happened and does what it says.
 * <ul>
 * <li>It never restarts a game: a rejoin only happens when the PC answered and still runs the app.</li>
 * <li>At most {@link #MAX_ATTEMPTS} tries, about {@link #DELAY_MS} apart (the first after {@link #FIRST_DELAY_MS}). A stream that then stays up
 * for {@link #GOOD_MS} starts the count again.</li>
 * <li>A drop the person asked for (Back, Quit, the game ending itself), a drop that is not a network
 * one, or the setting being off never reconnects.</li>
 * <li>A first start whose answer got lost on the way ({@link #isLostAnswer(int)}) is tried once more, quietly.
 * When that is not possible or fails too, the normal message shows.</li>
 * <li>When the PC does not answer on the last try it gives up and says it is asleep or off.</li>
 * </ul>
 * The rejoin goes through the normal start path with the same intent; {@link LiveBitrate} lowers its rate.
 */
public final class Reconnect {
    public static final int MAX_ATTEMPTS = 6;
    public static final long DELAY_MS = 3_000;
    /** The first try comes sooner: most drops are a moment of bad signal. */
    public static final long FIRST_DELAY_MS = 1_000;
    public static final long GOOD_MS = 60_000;
    /**
     * Before a first start is tried again. The start gives up after 15 s, but the host keeps that session for
     * 20 s; a second try while it is still there gets no answer either (seen 2026-12-25).
     */
    public static final long FIRST_START_DELAY_MS = 7_000;

    public static final String MSG_ASLEEP = "Your PC is asleep or off, so Kynthos stopped trying to reconnect.";
    public static final String MSG_NOT_RUNNING = "The game is no longer running on your PC.";
    /** Tries over a whole session, even when streams stay up for a good minute in between. */
    public static final int MAX_TOTAL_ATTEMPTS = 15;

    public static final String MSG_LIMIT = "Could not reconnect after " + MAX_ATTEMPTS
            + " tries. Check your connection and start it again.";
    public static final String MSG_SESSION_LIMIT = "The connection keeps dropping, so Kynthos stopped reconnecting. Check your connection and start it again.";
    public static final String TITLE = "Connection lost";
    /** The banner's line while a retry is coming (round 84). */
    public static final String BANNER_RETRY = "Reconnecting in a moment. Your game keeps running on the PC.";
    public static final String RECONNECT_NOW = "Reconnect now";
    public static final String END = "End";

    /** What the PC said when asked whether it still runs the app. */
    public enum Probe { RUNNING, NOT_RUNNING, NO_ANSWER }

    public enum Step {
        /** Not ours: show the normal message and end. */
        NONE,
        /** Wait {@link Decision#delayMs}, then ask the PC. */
        RETRY,
        /** The PC runs the app: start the stream again. */
        REJOIN,
        /** Stop and tell the person {@link Decision#message}. */
        GIVE_UP
    }

    public static final class Decision {
        public final Step step;
        /** 1 to {@link #MAX_ATTEMPTS} for a retry. */
        public final int attempt;
        public final long delayMs;
        public final String message;

        private Decision(Step step, int attempt, long delayMs, String message) {
            this.step = step;
            this.attempt = attempt;
            this.delayMs = delayMs;
            this.message = message;
        }

        public static final Decision NONE = new Decision(Step.NONE, 0, 0, null);
    }

    private int attempts;
    private int totalAttempts;
    private long connectedAt;
    /** True from "the activity asked for a rejoin" until the stream is up again. */
    private boolean rejoining;
    private boolean rejoinRequested;
    /** True from a fresh start until its stream is up or its one extra try is used. */
    private boolean firstStart;
    /** True while the one extra try of a first start is under way. */
    private boolean firstRetry;

    /** "Reconnecting (1 of 6)". */
    public static String bannerText(int attempt) {
        return "Reconnecting (" + attempt + " of " + MAX_ATTEMPTS + ")";
    }

    /**
     * The activity is starting a stream. Returns true when this start is the rejoin that was asked for
     * (the count carries on); any other start is a fresh one and clears everything.
     */
    public boolean onStreamStart() {
        boolean wasRejoin = rejoinRequested;
        rejoinRequested = false;
        if (wasRejoin) {
            rejoining = true;
        } else {
            reset();
            firstStart = true;
        }
        return wasRejoin;
    }

    /** True while a first start is being tried again: nothing dropped, so no "Reconnecting" message. */
    public boolean isFirstRetry() {
        return firstRetry;
    }

    /**
     * A first start failed before the stream came up. One more try when the PC's answer got lost, else
     * the normal message.
     */
    public Decision onFirstStartFailed(boolean enabled, boolean endedByPerson, boolean lostAnswer) {
        if (!firstStart || !enabled || endedByPerson || !lostAnswer) return Decision.NONE;
        firstStart = false;
        firstRetry = true;
        return new Decision(Step.RETRY, 1, FIRST_START_DELAY_MS, null);
    }

    /** The activity is about to start itself again for a rejoin. */
    public void markRejoin() {
        rejoinRequested = true;
    }

    /** True once the activity asked for a rejoin and has not started yet (its old screen must stay open). */
    public boolean isRejoinPending() {
        return rejoinRequested;
    }

    /** The stream is up. */
    public void onConnected(long nowMs) {
        connectedAt = nowMs;
        rejoining = false;
        firstStart = false;
        firstRetry = false;
    }

    public int attempts() {
        return attempts;
    }

    /** The "Reconnect automatically" switch (Stream quality, "When the connection drops"). */
    public static boolean enabled(android.content.Context c) {
        return StreamPrefs.reconnect(c);
    }

    /** The "Show a message while reconnecting" switch. */
    public static boolean messageEnabled(android.content.Context c) {
        return StreamPrefs.reconnectMessage(c);
    }

    /**
     * The stream ended on its own.
     *
     * @param enabled        the "Reconnect automatically" setting
     * @param endedByPerson  Back, Quit, or the game or host ending the stream normally
     * @param networkStyle   see {@link #isNetworkStyle(int)}
     */
    public Decision onDropped(long nowMs, boolean enabled, boolean endedByPerson, boolean networkStyle) {
        if (!enabled || endedByPerson || !networkStyle) {
            reset();
            return Decision.NONE;
        }
        if (connectedAt > 0 && nowMs - connectedAt >= GOOD_MS) attempts = 0;
        connectedAt = 0;
        rejoining = false;
        return nextTry(MSG_LIMIT);
    }

    /**
     * The start of a rejoin failed before the stream came up. Only counts while a rejoin is under way;
     * a first start that fails is not ours.
     */
    public Decision onStartFailed(boolean enabled, boolean endedByPerson, boolean networkStyle) {
        if (!rejoining) return Decision.NONE;
        if (firstRetry || !enabled || endedByPerson || !networkStyle) {
            reset();
            return Decision.NONE;
        }
        rejoining = false;
        return nextTry(MSG_LIMIT);
    }

    /** The PC's answer after the wait. */
    public Decision onProbe(Probe probe) {
        if (firstRetry && probe != Probe.RUNNING) {
            reset();
            return Decision.NONE;
        }
        switch (probe) {
            case RUNNING:
                return new Decision(Step.REJOIN, attempts, 0, null);
            case NOT_RUNNING:
                return giveUp(MSG_NOT_RUNNING);
            default:
                return nextTry(MSG_ASLEEP);
        }
    }

    /** A person pressed Back or Quit while waiting: forget it all. */
    public void cancel() {
        reset();
    }

    private Decision nextTry(String messageWhenOut) {
        if (totalAttempts >= MAX_TOTAL_ATTEMPTS) return giveUp(MSG_SESSION_LIMIT);
        if (attempts >= MAX_ATTEMPTS) return giveUp(messageWhenOut);
        attempts++;
        totalAttempts++;
        return new Decision(Step.RETRY, attempts, attempts == 1 ? FIRST_DELAY_MS : DELAY_MS, null);
    }

    private Decision giveUp(String message) {
        reset();
        return new Decision(Step.GIVE_UP, 0, 0, message);
    }

    private void reset() {
        attempts = 0;
        totalAttempts = 0;
        connectedAt = 0;
        rejoining = false;
        rejoinRequested = false;
        firstStart = false;
        firstRetry = false;
    }

    /** ETIMEDOUT: the PC took the start, but its answer never came back. */
    private static final int TIMED_OUT = 110;

    public static boolean isLostAnswer(int errorCode) {
        return errorCode == TIMED_OUT;
    }

    /** MoonBridge's own codes, spelled out here so this class needs no Android. */
    private static final int GRACEFUL = 0;
    private static final int EARLY_TERMINATION = -102;
    private static final int PROTECTED_CONTENT = -103;
    private static final int FRAME_CONVERSION = -104;
    private static final int PERMISSION_DENIED = 403;

    /**
     * A failure a better connection can fix: no video traffic or frames, or any socket style error.
     * A graceful end, an unexpected early end, protected content, a frame conversion failure and a
     * permission refusal are not.
     */
    public static boolean isNetworkStyle(int errorCode) {
        return errorCode != GRACEFUL && errorCode != EARLY_TERMINATION && errorCode != PROTECTED_CONTENT
                && errorCode != FRAME_CONVERSION && errorCode != PERMISSION_DENIED;
    }
}
