package app.kynthos.home;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The pure rules of the Kynthos quick panel (round 48, layout A): the tile list, how the D-pad moves
 * the focus over a two column grid with the gear above it, and the sleep timer's steps.
 * No Android classes, so it is unit tested on the laptop.
 */
final class QuickPanelLogic {
    static final int COLUMNS = 2;
    /** Selection value for the gear in the header. */
    static final int GEAR = -1;

    static final int UP = 0;
    static final int DOWN = 1;
    static final int LEFT = 2;
    static final int RIGHT = 3;

    /** Sleep timer steps in minutes; OK on the tile walks through them and wraps to off. */
    static final int[] SLEEP_STEPS = {0, 15, 30, 60, 90, 120};

    /** PackageManager.COMPONENT_ENABLED_STATE_DISABLED and ..._DISABLED_USER. */
    private static final int STATE_DISABLED = 2;
    private static final int STATE_DISABLED_USER = 3;

    static final String SWITCH_HOME = "switch_home";
    static final String ALL_APPS = "all_apps";
    static final String SLEEP_TIMER = "sleep_timer";
    static final String SCREENSAVER = "screensaver";
    static final String INPUTS = "inputs";
    static final String PICTURE = "picture";
    static final String SOUND = "sound";
    static final String WIFI = "wifi";
    static final String BLUETOOTH = "bluetooth";
    static final String ACCESSIBILITY = "accessibility";
    static final String POWER = "power";
    static final String TV_VOLUME = "tv_volume";
    static final String KYNTHOS_SETTINGS = "kynthos_settings";
    static final String CONTROLLERS = "controllers";
    static final String PC_SLEEP_WAKE = "pc_sleep_wake";
    static final String PC_SHUTDOWN = "pc_shutdown";
    static final String PC_VOLUME = "pc_volume";
    static final String STREAM_BACK = "stream_back";
    static final String STREAM_QUIT = "stream_quit";
    static final String STREAM_QUALITY = "stream_quality";

    /** Round 66: the TV INPUT row at the top, two tiles. */
    static final String INPUT_KYNTHOS = "input_kynthos";
    static final String INPUT_HDMI = "input_hdmi";
    static final String SEC_INPUT = "TV input";
    /** Number of tiles the TV INPUT section adds in front of the others. */
    static final int INPUT_TILES = 2;
    /** Icon names the panel draws as vector drawables (never text glyphs on the TV). */
    static final String ICON_HOME = "home";
    static final String ICON_HDMI = "hdmi";
    static final String ICON_PLAY = "play";

    static final String SEC_STREAM = "Now streaming";
    static final String SEC_KYNTHOS = "Kynthos";
    static final String SEC_PC = "Your PC";
    static final String SEC_TV = "This TV";

    private QuickPanelLogic() {}

    /** One tile: a stable key, its glyph, its label and a small second line (may be empty). */
    static final class Item {
        final String key;
        final String glyph;
        final String label;
        final String sub;
        /** Kynthos's own tiles use the accent colour on their icon. */
        final boolean kynthos;
        /** The section heading this tile sits under. */
        final String section;
        /** A wide tile takes a whole row (round 54: the volume line, Kynthos settings, Stream quality, TV power). */
        final boolean wide;
        /** A vector icon's name ("" draws the text glyph). */
        final String icon;
        /** True for the tile that is the TV's current input: it shows the green dot. */
        final boolean current;

        Item(String key, String glyph, String label, String sub, boolean kynthos) {
            this(key, glyph, label, sub, kynthos, "", false);
        }

        Item(String key, String glyph, String label, String sub, boolean kynthos, String section) {
            this(key, glyph, label, sub, kynthos, section, false);
        }

        Item(String key, String glyph, String label, String sub, boolean kynthos, String section, boolean wide) {
            this(key, glyph, label, sub, kynthos, section, wide, "", false);
        }

        Item(String key, String glyph, String label, String sub, boolean kynthos, String section, boolean wide,
             String icon, boolean current) {
            this.icon = icon;
            this.current = current;
            this.wide = wide;
            this.key = key;
            this.glyph = glyph;
            this.label = label;
            this.sub = sub == null ? "" : sub;
            this.kynthos = kynthos;
            this.section = section;
        }

        Item withSub(String newSub) {
            return new Item(key, glyph, label, newSub, kynthos, section, wide, icon, current);
        }
    }

    /** What the HDMI tile says when the TV lists no HDMI input (the tile is drawn dim). */
    static final String NO_HDMI = "No HDMI input";

    /**
     * Round 67: the HDMI tile as the TV really is. Without any HDMI input it says so (and is dim); while the TV
     * is on another input (HDMI 2, AV) that input is named and the tile is not the "current" one.
     */
    static List<Item> adjustHdmiTile(List<Item> tiles, boolean hasHdmi, boolean onHdmi, boolean onHdmi1,
                                     String currentLabel) {
        List<Item> out = new ArrayList<>();
        for (Item i : tiles) {
            if (!INPUT_HDMI.equals(i.key)) {
                out.add(i);
                continue;
            }
            String sub = !hasHdmi ? NO_HDMI : onHdmi && !onHdmi1 ? "now on " + currentLabel : i.sub;
            boolean current = onHdmi && onHdmi1;
            out.add(new Item(i.key, i.glyph, i.label, sub, i.kynthos, i.section, i.wide, i.icon, current));
        }
        return out;
    }

    /** The two TV INPUT tiles: Kynthos and HDMI 1 (by its name); the green dot marks the current one. */
    static List<Item> inputTiles(boolean onHdmi, String hdmi1Name) {
        List<Item> t = new ArrayList<>();
        t.add(new Item(INPUT_KYNTHOS, "⌂", "Kynthos", onHdmi ? "back to the home" : "showing now", true, SEC_INPUT,
                false, ICON_HOME, !onHdmi));
        t.add(new Item(INPUT_HDMI, "⇥", TvInputLogic.label(hdmi1Name), onHdmi ? "showing now"
                : "HDMI 1".equals(TvInputLogic.label(hdmi1Name)) ? "switch to it" : "HDMI 1", true,
                SEC_INPUT, false, ICON_HDMI, onHdmi));
        return t;
    }

    /**
     * Round 54: the one quick panel. Now streaming (only while a game runs), Kynthos, Your PC, This TV. Google Home,
     * Type on TV and the Screensaver tile are not in it.
     */
    static List<Item> tiles(boolean streaming) {
        return tilesOf(streaming, false, false, "");
    }

    /** The quick panel's tiles with the TV INPUT row on top (round 66). */
    static List<Item> tiles(boolean streaming, boolean onHdmi, String hdmi1Name) {
        return tilesOf(streaming, true, onHdmi, hdmi1Name);
    }

    private static List<Item> tilesOf(boolean streaming, boolean withInput, boolean onHdmi, String hdmi1Name) {
        List<Item> t = new ArrayList<>();
        if (withInput) t.addAll(inputTiles(onHdmi, hdmi1Name));
        if (streaming) {
            t.add(new Item(STREAM_BACK, "▶", "Back to the game", "", true, SEC_STREAM, false, ICON_PLAY, false));
            t.add(new Item(STREAM_QUIT, "✕", "Quit game", "closes it on the PC", true, SEC_STREAM));
            t.add(new Item(STREAM_QUALITY, "◐", "Stream quality", "", true, SEC_STREAM, true));
        }
        t.add(new Item(SWITCH_HOME, "⌂", "Switch home", "", true, SEC_KYNTHOS));
        t.add(new Item(ALL_APPS, "▣", "All apps", "drawer", true, SEC_KYNTHOS));
        t.add(new Item(KYNTHOS_SETTINGS, "✦", "Kynthos settings", "rows, hidden, update", true, SEC_KYNTHOS, true));
        t.add(new Item(PC_SLEEP_WAKE, "☾", "Sleep PC", "", true, SEC_PC));
        t.add(new Item(PC_SHUTDOWN, "⏻", "Shut down PC", "", true, SEC_PC));
        t.add(new Item(PC_VOLUME, "♫", "PC volume", "", true, SEC_PC));
        t.add(new Item(TV_VOLUME, "♪", "Volume", "", false, SEC_TV, true));
        t.add(new Item(INPUTS, "⇥", "Inputs", "", false, SEC_TV));
        t.add(new Item(PICTURE, "▭", "Picture", "", false, SEC_TV));
        t.add(new Item(SOUND, "♬", "Sound", "", false, SEC_TV));
        t.add(new Item(WIFI, "⌁", "Wi-Fi", "", false, SEC_TV));
        t.add(new Item(BLUETOOTH, "ᘒ", "Bluetooth", "", false, SEC_TV));
        t.add(new Item(CONTROLLERS, "✚", "Controllers", "", false, SEC_TV));
        t.add(new Item(SLEEP_TIMER, "☾", "Sleep timer", "off", false, SEC_TV));
        t.add(new Item(ACCESSIBILITY, "♿", "Accessibility", "", false, SEC_TV));
        t.add(new Item(POWER, "⏻", "TV power", "power off, restart", true, SEC_TV, true));
        return Collections.unmodifiableList(t);
    }

    /** The tiles with nothing streaming. */
    static List<Item> tiles() {
        return tiles(false);
    }

    /** Flat tile indexes row by row: two to a row, a wide tile alone, a new row at each section. */
    static List<int[]> rows(List<Item> items) {
        List<int[]> rows = new ArrayList<>();
        int pending = -1;
        for (int k = 0; k < items.size(); k++) {
            Item it = items.get(k);
            boolean newSection = k > 0 && !items.get(k - 1).section.equals(it.section);
            if (pending >= 0 && (newSection || it.wide)) {
                rows.add(new int[]{pending});
                pending = -1;
            }
            if (it.wide) {
                rows.add(new int[]{k});
            } else if (pending < 0) {
                pending = k;
            } else {
                rows.add(new int[]{pending, k});
                pending = -1;
            }
        }
        if (pending >= 0) rows.add(new int[]{pending});
        return rows;
    }

    /** The notices to list; empty means the Notices section stays hidden. */
    static List<String> notices(int sleepMinutesLeft) {
        List<String> out = new ArrayList<>();
        if (sleepMinutesLeft > 0) out.add("Sleep timer is on: the TV sleeps in " + sleepMinutesLeft + " min");
        return out;
    }

    /** TV volume index after Left or Right: about a twentieth of the range per press, kept inside 0..max. */
    static int tvVolumeStep(int current, int max, int direction) {
        int step = Math.max(1, max / 20);
        if (direction == RIGHT) return Math.min(max, current + step);
        if (direction == LEFT) return Math.max(0, current - step);
        return current;
    }

    /** Where the focus goes after a D-pad press over sectioned rows (see {@link #rows}). */
    static int move(int selection, int direction, List<int[]> rows) {
        if (rows.isEmpty()) return GEAR;
        if (selection == GEAR) return direction == DOWN ? 0 : GEAR;
        int r = 0;
        int c = 0;
        for (int i = 0; i < rows.size(); i++) {
            for (int k = 0; k < rows.get(i).length; k++) {
                if (rows.get(i)[k] == selection) {
                    r = i;
                    c = k;
                }
            }
        }
        int[] row = rows.get(r);
        switch (direction) {
            case LEFT:
                return c > 0 ? row[c - 1] : selection;
            case RIGHT:
                return c + 1 < row.length ? row[c + 1] : selection;
            case UP:
                if (r == 0) return GEAR;
                return rows.get(r - 1)[Math.min(c, rows.get(r - 1).length - 1)];
            case DOWN:
                if (r + 1 >= rows.size()) return selection;
                return rows.get(r + 1)[Math.min(c, rows.get(r + 1).length - 1)];
            default:
                return selection;
        }
    }

    /** Where the focus goes after a D-pad press. {@code count} is the number of tiles. */
    static int move(int selection, int direction, int count) {
        if (count <= 0) return GEAR;
        if (selection == GEAR) return direction == DOWN ? 0 : GEAR;
        int sel = Math.max(0, Math.min(count - 1, selection));
        switch (direction) {
            case LEFT:
                return sel % COLUMNS == 1 ? sel - 1 : sel;
            case RIGHT:
                return sel % COLUMNS == 0 && sel + 1 < count ? sel + 1 : sel;
            case UP:
                return sel < COLUMNS ? GEAR : sel - COLUMNS;
            case DOWN:
                if (sel + COLUMNS < count) return sel + COLUMNS;
                // A short last row: step to its last tile instead of getting stuck.
                return lastRowStart(count) > sel - sel % COLUMNS ? count - 1 : sel;
            default:
                return sel;
        }
    }

    private static int lastRowStart(int count) {
        return (count - 1) / COLUMNS * COLUMNS;
    }

    /** The row (0 based) a tile sits in. */
    static int rowOf(int index) {
        return Math.max(0, index) / COLUMNS;
    }

    /** The next sleep timer step after {@code minutesLeft}: the first larger step, else off. */
    static int nextSleepMinutes(int minutesLeft) {
        for (int s : SLEEP_STEPS) {
            if (s > minutesLeft) return s;
        }
        return 0;
    }

    /** The tile's second line for a timer with {@code minutesLeft} minutes to go. */
    static String sleepLabel(int minutesLeft) {
        return minutesLeft <= 0 ? "off" : "in " + minutesLeft + " min";
    }

    /** True when the stock home app's enabled setting means it is switched off. */
    static boolean isStockDisabled(int enabledSetting) {
        return enabledSetting == STATE_DISABLED || enabledSetting == STATE_DISABLED_USER;
    }

    /**
     * Keys the open panel never takes: volume, mute, power and media keys (KeyEvent codes, so this stays free of
     * Android classes). Everything else belongs to the panel while it is open.
     */
    static boolean passesThrough(int keyCode) {
        switch (keyCode) {
            case 24: case 25: case 164:               // VOLUME_UP, VOLUME_DOWN, VOLUME_MUTE
            case 26: case 223: case 224:              // POWER, SLEEP, WAKEUP
            case 85: case 86: case 87: case 88:       // MEDIA_PLAY_PAUSE, STOP, NEXT, PREVIOUS
            case 89: case 90: case 126: case 127:     // MEDIA_REWIND, FAST_FORWARD, PLAY, PAUSE
                return true;
            default:
                return false;
        }
    }

    /** Linux KEY_UNKNOWN: what the Sharp remote's quick settings key (HID usage 0x000c009f) arrives as. */
    static final int SCAN_KEY_UNKNOWN = 240;

    /**
     * True for the keys that open the panel when it is allowed to: the Sharp quick settings key or Settings.
     * Android reports the Linux key code as the scan code, not the HID usage getevent prints, so the Sharp key
     * reaches apps as key code 0 with scan code 240 (found 2026-11-09; the usage check alone never matched).
     * Seen on the TV 2026-11-14 (KeyAll log): the gear key arrives in the accessibility service as
     * KEYCODE_NOTIFICATION (83) with scan 240, a global key the TV hands to the disabled Google TV home.
     */
    static boolean isQuickKey(int keyCode, int scanCode) {
        return keyCode == KEYCODE_NOTIFICATION || (keyCode == 0 && scanCode == SCAN_KEY_UNKNOWN)
                || scanCode == 0x000c009f || keyCode == 176;
    }

    /** KeyEvent.KEYCODE_NOTIFICATION: the Sharp remote's gear key. */
    static final int KEYCODE_NOTIFICATION = 83;

    /** PackageManager.COMPONENT_ENABLED_STATE_ENABLED. */
    private static final int STATE_ENABLED = 1;

    /**
     * True when Kynthos is this TV's home app: its HOME entry is explicitly enabled, or the HOME role holder is this
     * package. A default-state entry that the role holder already points at counts as home too.
     */
    static boolean isKynthosHome(int homeEntrySetting, String homeRoleHolder, String ownPackage) {
        return homeEntrySetting == STATE_ENABLED || (ownPackage != null && ownPackage.equals(homeRoleHolder));
    }

    /**
     * True when the PC's running session is this TV's own live stream: a device is connected, the virtual screen is
     * not lost, and the session's device is this TV (its pairing name, its model, or the plain name "TV").
     */
    static boolean isThisTvStream(String device, Boolean connected, Boolean screenLost, String... myNames) {
        if (connected != null && !connected) return false;
        if (screenLost != null && screenLost) return false;
        if (device == null || device.trim().isEmpty()) return false;
        String d = device.trim();
        if (d.equalsIgnoreCase("TV")) return true;
        for (String n : myNames) {
            if (n != null && !n.trim().isEmpty() && d.equalsIgnoreCase(n.trim())) return true;
        }
        return false;
    }

    /** Date line in the mock-up's style, "Wednesday, 4 November", from Calendar fields. */
    static String dateLine(int dayOfWeek0Sunday, int dayOfMonth, int month0) {
        String[] days = {"Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"};
        String[] months = {"January", "February", "March", "April", "May", "June", "July", "August",
                "September", "October", "November", "December"};
        return days[Math.floorMod(dayOfWeek0Sunday, 7)] + ", " + dayOfMonth + " " + months[Math.floorMod(month0, 12)];
    }

    /** Time in the mock-up's style, "7:20 pm", or "19:20" when the clock is set to 24 hour. */
    static String timeLine(int hour24, int minute, boolean is24) {
        if (is24) return (hour24 < 10 ? "0" : "") + hour24 + ":" + (minute < 10 ? "0" : "") + minute;
        return timeLine(hour24, minute);
    }

    /** Time in the mock-up's style, "7:20 pm". */
    static String timeLine(int hour24, int minute) {
        int h = hour24 % 12 == 0 ? 12 : hour24 % 12;
        return h + ":" + (minute < 10 ? "0" : "") + minute + (hour24 < 12 ? " am" : " pm");
    }

    static List<String> keys(List<Item> items) {
        List<String> out = new ArrayList<>();
        for (Item i : items) out.add(i.key);
        return Arrays.asList(out.toArray(new String[0]));
    }
}
