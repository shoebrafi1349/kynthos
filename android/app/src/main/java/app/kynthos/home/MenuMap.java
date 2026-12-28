package app.kynthos.home;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Where every entry of the retired 3 dot menu lives now. Pure data, so a test can prove the rule set on
 * 2026-11-08: no setting is removed from the phone, each stays reachable some way. The menu itself is gone (round 57
 * redesign): the four tabs and the gear's Settings hold everything.
 */
final class MenuMap {
    /** Every entry the menu ever had (18 before round 49, plus the ones added since). */
    enum Entry {
        LIVE, HEALTH, DISPLAY, STORAGE, FILES, POWER, STREAMING,
        TV_REMOTE, TYPE_ON_TV, WALLPAPER, PCS, STREAM_SETTINGS, STREAM_QUALITY,
        SETTINGS, DRAW, UPDATES,
        DESKTOP,
        /** Which sketch the TV's Family home shows, and when. */
        SKETCHES,
        /** The controllers page: pads and the on-screen controller. */
        CONTROLLERS,
        /** The list of games hidden from the library. */
        HIDDEN_GAMES
    }

    /** Where an entry is reached from. */
    enum Place { TV_TAB, PC_TAB, GEAR, SETTINGS, QUALITY_PAGE }

    /** The gear on every tab opens Settings itself. */
    private static final List<Entry> GEAR = Collections.singletonList(Entry.SETTINGS);
    /** The rows of Settings (and the pages it opens): Streaming, More and the sheets beside them. */
    private static final List<Entry> SETTINGS_ROWS = Collections.unmodifiableList(Arrays.asList(
            Entry.STREAM_QUALITY, Entry.PCS, Entry.CONTROLLERS, Entry.STREAMING,
            Entry.HIDDEN_GAMES,
            Entry.UPDATES));
    /** Stream quality's "Advanced (all stream settings)" row. */
    private static final List<Entry> QUALITY_PAGE = Collections.singletonList(Entry.STREAM_SETTINGS);
    /** The TV tab's rows. */
    private static final List<Entry> TV_TAB = Collections.unmodifiableList(Arrays.asList(
            Entry.TV_REMOTE, Entry.TYPE_ON_TV, Entry.WALLPAPER, Entry.DRAW, Entry.SKETCHES));
    /** The PC tab: Power and Laptop on the card, a row for each page below (see PcTab). */
    private static final List<Entry> PC_TAB = Collections.unmodifiableList(Arrays.asList(
            Entry.DESKTOP, Entry.POWER, Entry.LIVE, Entry.HEALTH, Entry.DISPLAY, Entry.STORAGE, Entry.FILES,
            Entry.STREAMING, Entry.UPDATES));

    private MenuMap() {}

    static List<Entry> tvTab() {
        return TV_TAB;
    }

    static List<Entry> pcTab() {
        return PC_TAB;
    }

    /** What Settings lists (rows that open a page or a sheet). */
    static List<Entry> settingsRows() {
        return SETTINGS_ROWS;
    }

    /** Every place an entry can be reached from; never empty for any entry. */
    static List<Place> placesOf(Entry e) {
        java.util.ArrayList<Place> out = new java.util.ArrayList<>();
        if (GEAR.contains(e)) out.add(Place.GEAR);
        if (SETTINGS_ROWS.contains(e)) out.add(Place.SETTINGS);
        if (QUALITY_PAGE.contains(e)) out.add(Place.QUALITY_PAGE);
        if (TV_TAB.contains(e)) out.add(Place.TV_TAB);
        if (PC_TAB.contains(e)) out.add(Place.PC_TAB);
        return out;
    }

    /** True for entries that need the PC to answer (they dim and say "needs the PC" when it does not). */
    static boolean needsPc(Entry e) {
        switch (e) {
            case LIVE: case HEALTH: case DISPLAY: case STORAGE: case FILES: case POWER: case DESKTOP:
                return true;
            default:
                return false;
        }
    }

    /** The label an entry has in the menu. */
    static String label(Entry e) {
        switch (e) {
            case LIVE: return "Live and sensors";
            case HEALTH: return "Stream health";
            case DISPLAY: return "Display and sound";
            case STORAGE: return "Storage";
            case FILES: return "Files";
            case POWER: return "Power";
            case STREAMING: return "Streaming and pairing";
            case TV_REMOTE: return "TV remote";
            case TYPE_ON_TV: return "Type on TV";
            case WALLPAPER: return "Wallpaper";
            case PCS: return "PCs and pairing";
            case STREAM_SETTINGS: return "Stream settings";
            case STREAM_QUALITY: return "Stream quality";
            case SETTINGS: return "Settings";
            case DRAW: return "Draw on TV";
            case UPDATES: return "Updates";
            case DESKTOP: return "Desktop";
            case SKETCHES: return "Sketches";
            case CONTROLLERS: return "Controllers";
            case HIDDEN_GAMES: return "Hidden games";
            default: return e.name();
        }
    }
}
