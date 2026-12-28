package app.kynthos.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Pure sorting logic for the TV App Drawer (round 30, frame D):
 * Lists every visible app in a 7-column grid with favourites first,
 * followed by the rest alphabetically by display label.
 */
final class AppDrawerLogic {
    private AppDrawerLogic() {}

    /**
     * Returns the ordered list of package names to display in the app drawer:
     * 1. Favourites first (in their existing order, excluding hidden ones).
     * 2. Remaining apps sorted alphabetically by their display label.
     */
    static List<String> sortApps(List<String> allApps, List<String> favorites,
                                 Set<String> hidden, Map<String, String> labels) {
        if (allApps == null) return Collections.emptyList();
        Set<String> hideSet = hidden != null ? hidden : Collections.emptySet();
        Set<String> seen = new HashSet<>();
        List<String> result = new ArrayList<>();

        if (favorites != null) {
            for (String fav : favorites) {
                if (fav != null && !fav.isEmpty() && !hideSet.contains(fav) && allApps.contains(fav)) {
                    if (seen.add(fav)) {
                        result.add(fav);
                    }
                }
            }
        }

        List<String> remaining = new ArrayList<>();
        for (String pkg : allApps) {
            if (pkg != null && !pkg.isEmpty() && !hideSet.contains(pkg) && !seen.contains(pkg)) {
                remaining.add(pkg);
            }
        }

        Collections.sort(remaining, (a, b) -> {
            String labelA = labels != null && labels.containsKey(a) ? labels.get(a) : a;
            String labelB = labels != null && labels.containsKey(b) ? labels.get(b) : b;
            return labelA.compareToIgnoreCase(labelB);
        });

        result.addAll(remaining);
        return result;
    }

    /** Helper apps a TV lists but nobody opens by hand (N6). */
    private static final Set<String> HELPER_LABELS = new HashSet<>(java.util.Arrays.asList(
            "systemupdater", "bluetooth audio"));

    /**
     * Drops disabled apps, helper apps and a second app with a label already shown (two "Files"), keeping order.
     */
    static List<String> dropHelpers(List<String> sorted, Map<String, String> labels, Predicate<String> disabled) {
        List<String> out = new ArrayList<>();
        Set<String> shown = new HashSet<>();
        for (String pkg : sorted) {
            if (disabled != null && disabled.test(pkg)) continue;
            String label = labels != null && labels.containsKey(pkg) ? labels.get(pkg) : pkg;
            String key = label.trim().toLowerCase(java.util.Locale.ROOT);
            if (HELPER_LABELS.contains(key) || !shown.add(key)) continue;
            out.add(pkg);
        }
        return out;
    }

    /** Formats the subtitle text: e.g. "21 apps · favorites first" or "1 app · favorites first". */
    static String subtitle(int count) {
        String appWord = count == 1 ? "app" : "apps";
        return count + " " + appWord + " · favorites first";
    }
}
