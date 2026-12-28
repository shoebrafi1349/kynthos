package app.kynthos.home;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The streaming host lists its own tools next to the games ("Close All Games", "Restart PC",
 * "Remote Input"). They are not things to play, so every list of playable apps filters them out.
 * "Desktop" is deliberately not a utility: it is a real entry. Since the desktop merge of 2026-11-08 the
 * built-in "Desktop" stays on the host but is hidden from Kynthos lists; "Windows Desktop" is the one entry
 * shown ({@link #isHidden}).
 */
public final class HostApps {
    private HostApps() {}

    private static final Pattern UTILITY = Pattern.compile(
            "^(close all( games)?|restart apollo|restart (the )?pc|shut ?down( pc)?|sleep( pc)?|lock( pc)?"
                    + "|remote input|remote monitor|mobile)$");

    /** True for entries Kynthos does not list: the utilities and the built-in "Desktop" (merged into Windows Desktop). */
    public static boolean isHidden(String name) {
        return isUtility(name) || (name != null && name.trim().equalsIgnoreCase("Desktop"));
    }

    /** True when {@code name} is one of the host's utility entries. Null safe, case-insensitive, trims. */
    public static boolean isUtility(String name) {
        if (name == null) return false;
        String n = name.trim().toLowerCase(Locale.ROOT);
        return !n.isEmpty() && UTILITY.matcher(n).matches();
    }
}
