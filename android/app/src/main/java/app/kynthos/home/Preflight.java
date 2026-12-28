package app.kynthos.home;

/**
 * The pre-flight before a game starts, as pure logic (round-14 screens 4a to 4c).
 * The three steps are Waking your PC (the PC does not answer yet), Starting the
 * host (the PC answers, the streaming host does not), Connecting (both are up,
 * the stream starts). After {@link #TIMEOUT_MS} without success it fails; the
 * person can cancel at any step. The caller feeds in each poll's result.
 */
final class Preflight {
    enum Phase { WAKING, STARTING_HOST, CONNECTING, FAILED, CANCELLED }

    static final long TIMEOUT_MS = 30_000;
    static final long FIRST_DELAY_MS = 1_000;
    static final long MAX_DELAY_MS = 4_000;

    private final long startMs;
    private final long timeoutMs;
    private Phase phase = Phase.WAKING;
    private int polls;

    Preflight(long startMs) {
        this(startMs, TIMEOUT_MS);
    }

    Preflight(long startMs, long timeoutMs) {
        this.startMs = startMs;
        this.timeoutMs = timeoutMs;
    }

    Phase phase() {
        return phase;
    }

    /** True once nothing more will happen: connecting (go), failed or cancelled. */
    boolean isFinished() {
        return phase == Phase.CONNECTING || phase == Phase.FAILED || phase == Phase.CANCELLED;
    }

    /** True while the person is still waiting: the pill keeps showing. */
    boolean isWaiting() {
        return phase == Phase.WAKING || phase == Phase.STARTING_HOST;
    }

    /** 0 Waking your PC, 1 Starting the host, 2 Connecting; -1 once failed or cancelled. */
    int step() {
        switch (phase) {
            case WAKING: return 0;
            case STARTING_HOST: return 1;
            case CONNECTING: return 2;
            default: return -1;
        }
    }

    /** Back pressed. Ignored once the stream is starting or the run has already ended. */
    void cancel() {
        if (isWaiting()) phase = Phase.CANCELLED;
    }

    /**
     * One poll of the PC. {@code apiAnswered}: the remote API replied.
     * {@code hostUp}: the streaming host is reachable too. Steps never go back,
     * so a flickering answer cannot undo a finished step.
     */
    Phase onPoll(long nowMs, boolean apiAnswered, boolean hostUp) {
        if (!isWaiting()) return phase;
        polls++;
        if (apiAnswered && hostUp) {
            phase = Phase.CONNECTING;
        } else if (nowMs - startMs >= timeoutMs) {
            phase = Phase.FAILED;
        } else if (apiAnswered) {
            phase = Phase.STARTING_HOST;
        }
        return phase;
    }

    /** When to ask the PC again: 1 s, then a little longer each time, never more than 4 s. */
    long nextDelayMs() {
        long d = FIRST_DELAY_MS + (long) Math.max(0, polls - 1) * 500;
        return Math.min(MAX_DELAY_MS, d);
    }

    /** Time left before the failure screen. */
    long remainingMs(long nowMs) {
        return Math.max(0, timeoutMs - (nowMs - startMs));
    }

    /** The words for each step, in order. */
    static final String[] STEPS = {"Waking your PC", "Starting the host", "Connecting"};
}
