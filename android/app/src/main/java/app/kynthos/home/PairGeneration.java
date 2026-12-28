package app.kynthos.home;

/**
 * Counts successful pairings (new or "Pair again") in this app process. A screen that built its
 * {@link KynthosApi} from the old pairing (it pins the old certificate) remembers the number it saw and
 * builds a fresh client when the number moves, so a new pairing works at once, without a force stop.
 * No Android in here, so it is unit tested.
 */
final class PairGeneration {
    private PairGeneration() {}

    private static int current;

    static synchronized int current() {
        return current;
    }

    static synchronized int bump() {
        return ++current;
    }

    /** True when a pairing finished after {@code seen} was read. */
    static boolean changedSince(int seen) {
        return current() != seen;
    }
}
