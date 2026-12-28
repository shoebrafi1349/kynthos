package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;

/**
 * Memory rules of the TV home (round 19 "free memory when Home stops"; design system section 7). The TV
 * has a 192 MB heap and shares about 680 MB with a running stream, so the launcher holds only the current
 * and the next hero and lets go of pictures when Android asks or when Home stops. Pure, unit tested.
 */
final class MemoryTrim {
    /** How much to let go of. */
    enum Level { NONE, SOME, ALL }

    // The values of ComponentCallbacks2.TRIM_MEMORY_*, written out so this class needs no Android classes.
    static final int RUNNING_LOW = 10;
    static final int UI_HIDDEN = 20;

    private MemoryTrim() {}

    /**
     * What to release for an onTrimMemory level: nothing while the app runs comfortably, the cached
     * pictures that are not on screen when memory runs low, everything once the screen is hidden or worse.
     */
    static Level forTrimLevel(int level) {
        if (level >= UI_HIDDEN) return Level.ALL;
        if (level >= RUNNING_LOW) return Level.SOME;
        return Level.NONE;
    }

    /**
     * The hero pictures to drop after {@code key} was just wanted. {@code held} is the keys kept so far,
     * oldest first; {@code keep} is how many may stay (TvTokens.HERO_KEEP: the current and the next).
     * Returns the keys beyond that, oldest first, and updates nothing: the caller removes them.
     */
    static List<String> evictions(List<String> held, String key, int keep) {
        List<String> order = new ArrayList<>(held);
        order.remove(key);
        order.add(key);
        List<String> drop = new ArrayList<>();
        while (order.size() > Math.max(1, keep)) drop.add(order.remove(0));
        return drop;
    }

    /** The held keys after wanting {@code key}: the same list with it newest and the evicted ones gone. */
    static List<String> after(List<String> held, String key, int keep) {
        List<String> order = new ArrayList<>(held);
        order.remove(key);
        order.add(key);
        while (order.size() > Math.max(1, keep)) order.remove(0);
        return order;
    }
}
