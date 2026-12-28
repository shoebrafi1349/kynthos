package app.kynthos.home;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The rules of "Only TV" (round-23-phone-only-tv.html), kept apart from Android so they can be
 * tested: which places the app may show while the mode is on, and which entries her home holds.
 * Everything about the PC, the library, downloads and streaming is outside the allowed set, so a
 * new screen is hidden until someone adds it here on purpose.
 */
final class OnlyTvRules {
    private OnlyTvRules() {}

    /** A place a person (or a link, widget, shortcut or notification) can ask the app to open. */
    enum Destination {
        HOME, LIBRARY, DOWNLOADS, DISCOVER, GAME_PAGE, PC_MENU, PC_PAGES, PCS_AND_PAIRING, STREAM,
        STREAM_SETTINGS, STREAM_QUALITY, STORAGE, WIDGETS, SHARE_TO_PC, SHORTCUTS, DEEP_LINKS,
        PC_NOTIFICATIONS,
        ONLY_TV_HOME, REMOTE, TV_APPS, DRAW, PHOTOS, MESSAGE, TYPE_ON_TV, WALLPAPER, SETTINGS, THEME, APP_UPDATES
    }

    private static final Set<Destination> ALLOWED = Collections.unmodifiableSet(EnumSet.of(
            Destination.ONLY_TV_HOME, Destination.REMOTE, Destination.TV_APPS, Destination.DRAW,
            Destination.PHOTOS, Destination.MESSAGE, Destination.TYPE_ON_TV, Destination.WALLPAPER, Destination.SETTINGS,
            Destination.THEME, Destination.APP_UPDATES));

    /** True when {@code d} may open. With the mode off everything may; with it on only the TV places and Settings. */
    static boolean isAllowed(Destination d, boolean onlyTv) {
        return !onlyTv || ALLOWED.contains(d);
    }

    private static final String PACKAGE = "app.kynthos.home.";
    private static final String SCREEN_PREFIX = PACKAGE + "OnlyTv";
    private static final Set<String> ALLOWED_CLASSES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            PACKAGE + "SettingsActivity")));

    /** True when an activity of this class may be on screen while the mode is on (the guard in OnlyTv). */
    static boolean isAllowedClass(String className) {
        return className != null && (className.startsWith(SCREEN_PREFIX) || ALLOWED_CLASSES.contains(className));
    }

    /** What her home screen and the entry screens hold, in the order of the mock-up. */
    enum Entry {
        REMOTE("remote", "Remote", "◉"),
        TV_APPS("apps", "TV apps", "▦"),
        DRAW("draw", "Draw", "✎"),
        PHOTOS("photos", "Photos", "▣"),
        MESSAGE("message", "Message on TV", "✉"),
        TYPE_ON_TV("type", "Type on TV", "⌨"),
        WALLPAPER("wallpaper", "Wallpaper", "▥");

        final String key;
        final String title;
        final String glyph;

        Entry(String key, String title, String glyph) {
            this.key = key;
            this.title = title;
            this.glyph = glyph;
        }

        /** The entry for a saved key, or null. */
        static Entry fromKey(String key) {
            for (Entry e : values()) if (e.key.equals(key)) return e;
            return null;
        }

        /** The destination this entry opens, for the gate. */
        Destination destination() {
            switch (this) {
                case REMOTE: return Destination.REMOTE;
                case TV_APPS: return Destination.TV_APPS;
                case DRAW: return Destination.DRAW;
                case PHOTOS: return Destination.PHOTOS;
                case MESSAGE: return Destination.MESSAGE;
                case TYPE_ON_TV: return Destination.TYPE_ON_TV;
                default: return Destination.WALLPAPER;
            }
        }
    }

    /** The home screen's tiles: Remote first (the big one), then the rest in pairs. */
    static List<Entry> homeEntries() {
        return Collections.unmodifiableList(Arrays.asList(Entry.values()));
    }

    /** Components of the app that reach the PC from outside (links, share sheet, widgets, tile); switched off while the mode is on. */
    static final String[] OUTSIDE_ENTRIES = {
            PACKAGE + "ShareActivity", PACKAGE + "WidgetConfigActivity", PACKAGE + "ShortcutActivity",
            PACKAGE + "KynthosTileService", PACKAGE + "DashboardWidget", PACKAGE + "GameWidget",
            PACKAGE + "PosterWidget", PACKAGE + "ShelfWidget", PACKAGE + "PairActivity", PACKAGE + "LinkActivity",
            "app.kynthos.stream.ShortcutTrampoline", "app.kynthos.stream.PcView"
    };
}
