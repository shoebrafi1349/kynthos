package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;

/**
 * What the quick panel and the More screen offer, as plain data, so the list can be tested without
 * a device. It also records where every item of the old in-stream game menu went, so none is lost.
 */
public final class PanelItems {
    private PanelItems() {}

    /** What the host (Game) can do right now; the panel hides what it cannot. */
    public static final class Capabilities {
        public final boolean canRotate;
        public final boolean hasTouchscreen;
        public final boolean canChangeMouseMode;
        public final boolean canToggleTouchGamepad;
        /** A phone at home whose display has a 120 Hz mode (StreamFps.isOffered). */
        public final boolean canChooseHighFps;

        public Capabilities(boolean canRotate, boolean hasTouchscreen, boolean canChangeMouseMode,
                            boolean canToggleTouchGamepad) {
            this(canRotate, hasTouchscreen, canChangeMouseMode, canToggleTouchGamepad, false);
        }

        public Capabilities(boolean canRotate, boolean hasTouchscreen, boolean canChangeMouseMode,
                            boolean canToggleTouchGamepad, boolean canChooseHighFps) {
            this.canChooseHighFps = canChooseHighFps;
            this.canRotate = canRotate;
            this.hasTouchscreen = hasTouchscreen;
            this.canChangeMouseMode = canChangeMouseMode;
            this.canToggleTouchGamepad = canToggleTouchGamepad;
        }
    }

    /** The eight tiles of the quick panel, in the mock-up's order. */
    public enum Tile {
        KEYBOARD("Keyboard", "⌨"),
        PC_KEYBOARD("PC keyboard", "▦"),
        CLIPBOARD("Clipboard", "⇅"),
        SERVER_COMMANDS("Server commands", "⌘"),
        PAN_ZOOM("Pan / zoom", "⤢"),
        ROTATE("Rotate", "⟳"),
        TASK_MANAGER("Task Manager", "⚙"),
        STATS_PILL("Stats pill", "◉");

        public final String label;
        public final String glyph;

        Tile(String label, String glyph) {
            this.label = label;
            this.glyph = glyph;
        }
    }

    /** Rows of the More screen above the Send keys chips. Controller options follow, from the host. */
    public enum MoreRow {
        MOUSE_MODE("Mouse mode"),
        TOUCH_SENSITIVITY("Touch sensitivity"),
        TOUCH_GAMEPAD("Touch gamepad"),
        GAMEPAD_SETTINGS("Gamepad look and layout"),
        ON_SCREEN_KEYS("My keys"),
        KEYS_SETTINGS("My keys look and layout"),
        FLOATING_BUTTON("Floating menu button"),
        TEXT_OVERLAY("Text overlay"),
        PILL_DETAIL("Expanded stats pill"),
        AUTO_QUALITY("Auto quality"),
        FRAME_RATE("Frame rate (home)"),
        HOLD_SELECT("Hold Select to open this panel");

        public final String label;

        MoreRow(String label) {
            this.label = label;
        }
    }

    /** A tile is dropped only when it cannot work: Rotate off the main display. */
    public static List<Tile> tiles(Capabilities caps) {
        List<Tile> tiles = new ArrayList<>();
        for (Tile t : Tile.values()) {
            if (t == Tile.ROTATE && !caps.canRotate) continue;
            tiles.add(t);
        }
        return tiles;
    }

    /** The More rows that make sense on this device (no touch rows on a TV without a screen). */
    public static List<MoreRow> moreRows(Capabilities caps) {
        List<MoreRow> rows = new ArrayList<>();
        for (MoreRow r : MoreRow.values()) {
            switch (r) {
                case MOUSE_MODE:
                    if (!caps.canChangeMouseMode) continue;
                    break;
                case TOUCH_SENSITIVITY:
                case ON_SCREEN_KEYS:
                case KEYS_SETTINGS:
                case FLOATING_BUTTON:
                    if (!caps.hasTouchscreen) continue;
                    break;
                case TOUCH_GAMEPAD:
                case GAMEPAD_SETTINGS:
                    if (!caps.hasTouchscreen || !caps.canToggleTouchGamepad) continue;
                    break;
                case FRAME_RATE:
                    if (!caps.canChooseHighFps) continue;
                    break;
                default:
                    break;
            }
            rows.add(r);
        }
        return rows;
    }

    // ---- Where the old game menu's items live now ----

    /** Every item of the old in-stream menu (GameMenu), top menu then Advanced. */
    public enum OldItem {
        DISCONNECT, QUIT_SESSION, UPLOAD_CLIPBOARD, FETCH_CLIPBOARD, SERVER_COMMANDS, SOFT_KEYBOARD,
        PAN_ZOOM, ROTATE_SCREEN, ADVANCED_MENU,
        MOUSE_MODE, PERFORMANCE_OVERLAY, FLOATING_BUTTON, SPECIAL_KEYS_OVERLAY, ONSCREEN_CONTROLLER,
        ONSCREEN_FULL_KEYBOARD, TASK_MANAGER, SEND_SPECIAL_KEYS, TOUCH_SENSITIVITY, CONTROLLER_OPTIONS
    }

    public enum Place { PANEL_TILE, PANEL_BUTTON, MORE_ROW, MORE_KEY_CHIPS, MORE_CONTROLLER_OPTIONS, PANEL_ITSELF }

    public static Place whereIs(OldItem item) {
        switch (item) {
            case DISCONNECT:
            case QUIT_SESSION:
                return Place.PANEL_BUTTON;
            case UPLOAD_CLIPBOARD:
            case FETCH_CLIPBOARD:
            case SERVER_COMMANDS:
            case SOFT_KEYBOARD:
            case PAN_ZOOM:
            case ROTATE_SCREEN:
            case ONSCREEN_FULL_KEYBOARD:
            case TASK_MANAGER:
                return Place.PANEL_TILE;
            case ADVANCED_MENU:
                return Place.PANEL_ITSELF;
            case MOUSE_MODE:
            case PERFORMANCE_OVERLAY:
            case FLOATING_BUTTON:
            case SPECIAL_KEYS_OVERLAY:
            case ONSCREEN_CONTROLLER:
            case TOUCH_SENSITIVITY:
                return Place.MORE_ROW;
            case SEND_SPECIAL_KEYS:
                return Place.MORE_KEY_CHIPS;
            default:
                return Place.MORE_CONTROLLER_OPTIONS;
        }
    }
}
