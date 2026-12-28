package app.kynthos.home;

import app.kynthos.stream.binding.input.KeyboardTranslator;
import app.kynthos.stream.nvstream.input.MouseButtonPacket;

import java.util.ArrayList;
import java.util.List;

/**
 * The keys the editor can add to the on-screen keys layer (round-9-stream-tools.html, frame 8:
 * "Add a key"), and the names used to show a macro's keys. Codes are Windows virtual keys.
 */
final class TouchKeys {
    private static final float KEY_SIZE = 0.12f;
    private static final float WIDE = 0.2f;
    private static final float WIDE_HEIGHT = 0.09f;
    private static final float MOUSE_SIZE = 0.15f;
    private static final float WHEEL_SIZE = 0.09f;
    /** A key combo is a little wider, for its longer name. */
    static final float COMBO_WIDTH = 0.175f;
    static final int MAX_COMBO_KEYS = KynthosMacro.MAX_KEYS_PER_STEP;

    private TouchKeys() {}

    /** Something the editor can add: a key, a mouse button or a wheel direction, with its first size. */
    static final class Choice {
        final String label;
        final TouchElement.Kind kind;
        final int code;
        final float w;
        final float h;

        Choice(String label, TouchElement.Kind kind, int code, float w, float h) {
            this.label = label;
            this.kind = kind;
            this.code = code;
            this.w = w;
            this.h = h;
        }
    }

    private static Choice key(String label, int vk) {
        return new Choice(label, TouchElement.Kind.KEY, vk, KEY_SIZE, KEY_SIZE);
    }

    private static Choice wide(String label, int vk) {
        return new Choice(label, TouchElement.Kind.KEY, vk, WIDE, WIDE_HEIGHT);
    }

    static List<Choice> letters() {
        List<Choice> l = new ArrayList<>();
        for (char c = 'A'; c <= 'Z'; c++) l.add(key(String.valueOf(c), c));
        return l;
    }

    static List<Choice> digits() {
        List<Choice> l = new ArrayList<>();
        for (char c = '0'; c <= '9'; c++) l.add(key(String.valueOf(c), c));
        return l;
    }

    static List<Choice> functionKeys() {
        List<Choice> l = new ArrayList<>();
        for (int i = 0; i < 12; i++) l.add(key("F" + (i + 1), KeyboardTranslator.VK_F1 + i));
        return l;
    }

    /** The one-tap choices after the groups: modifiers, Space, Esc, the mouse and the wheel. */
    static List<Choice> singles() {
        List<Choice> l = new ArrayList<>();
        l.add(wide("Space", KeyboardTranslator.VK_SPACE));
        l.add(wide("Shift", KeyboardTranslator.VK_LSHIFT));
        l.add(wide("Ctrl", KeyboardTranslator.VK_LCONTROL));
        l.add(wide("Alt", KeyboardTranslator.VK_LMENU));
        l.add(wide("Tab", KeyboardTranslator.VK_TAB));
        l.add(wide("Enter", KeyboardTranslator.VK_RETURN));
        l.add(wide("Win", KeyboardTranslator.VK_LWIN));
        l.add(key("Esc", KeyboardTranslator.VK_ESCAPE));
        l.add(key("←", KeyboardTranslator.VK_LEFT));
        l.add(key("↑", KeyboardTranslator.VK_UP));
        l.add(key("→", KeyboardTranslator.VK_RIGHT));
        l.add(key("↓", KeyboardTranslator.VK_DOWN));
        l.add(wide("Backspace", 8));
        l.add(wide("Caps", 20));
        l.add(key("Del", 46));
        l.add(key("Ins", 45));
        l.add(key("Home", 36));
        l.add(key("End", 35));
        l.add(key("PgUp", 33));
        l.add(key("PgDn", 34));
        l.add(new Choice("LMB", TouchElement.Kind.MOUSE, MouseButtonPacket.BUTTON_LEFT, MOUSE_SIZE, MOUSE_SIZE));
        l.add(new Choice("RMB", TouchElement.Kind.MOUSE, MouseButtonPacket.BUTTON_RIGHT, MOUSE_SIZE, MOUSE_SIZE));
        l.add(new Choice("MMB", TouchElement.Kind.MOUSE, MouseButtonPacket.BUTTON_MIDDLE, MOUSE_SIZE, MOUSE_SIZE));
        l.add(new Choice("Wheel ▲", TouchElement.Kind.WHEEL, TouchElement.WHEEL_UP, WHEEL_SIZE, WHEEL_SIZE));
        l.add(new Choice("Wheel ▼", TouchElement.Kind.WHEEL, TouchElement.WHEEL_DOWN, WHEEL_SIZE, WHEEL_SIZE));
        return l;
    }

    /** The key list's tabs. */
    enum Group {
        LETTERS("Letters"), NUMBERS("Numbers"), F_KEYS("F keys"), SPECIAL("Special"), MOUSE("Mouse");

        final String label;

        Group(String label) {
            this.label = label;
        }

        List<Choice> choices() {
            switch (this) {
                case LETTERS: return letters();
                case NUMBERS: return digits();
                case F_KEYS: return functionKeys();
                default:
                    List<Choice> out = new ArrayList<>();
                    for (Choice c : singles()) {
                        if ((c.kind == TouchElement.Kind.KEY) == (this == SPECIAL)) out.add(c);
                    }
                    return out;
            }
        }
    }

    /** "Ctrl + Shift + M", or "" for nothing picked. */
    static String comboName(List<Choice> keys, String joiner) {
        StringBuilder b = new StringBuilder();
        for (Choice c : keys) b.append(b.length() == 0 ? "" : joiner).append(c.label);
        return b.toString();
    }

    /** The picked keys with {@code c} added, or taken out when it is there already. A combo has at most four, keys only. */
    static List<Choice> toggle(List<Choice> picked, Choice c) {
        List<Choice> out = new ArrayList<>();
        boolean had = false;
        for (Choice p : picked) {
            if (p.kind == c.kind && p.code == c.code) had = true;
            else out.add(p);
        }
        if (!had && c.kind == TouchElement.Kind.KEY && out.size() < MAX_COMBO_KEYS) out.add(c);
        return out;
    }

    /** Every choice, for macros and lookups. */
    static List<Choice> all() {
        List<Choice> l = new ArrayList<>(letters());
        l.addAll(digits());
        l.addAll(functionKeys());
        l.addAll(singles());
        return l;
    }

    /** The name of a virtual key, as shown on a macro button's list of steps. */
    static String nameOf(short vk) {
        for (Choice c : all()) {
            if (c.kind == TouchElement.Kind.KEY && c.code == vk) return c.label;
        }
        switch (vk) {
            case 16: return "Shift";
            case 17: return "Ctrl";
            case 18: return "Alt";
            case 161: return "RShift";
            case 163: return "RCtrl";
            case 165: return "RAlt";
            default: return "#" + vk;
        }
    }
}
