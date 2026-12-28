package app.kynthos.home;

import app.kynthos.stream.binding.input.KeyboardTranslator;
import app.kynthos.stream.nvstream.input.ControllerPacket;

import java.util.ArrayList;
import java.util.List;

import static app.kynthos.home.TouchElement.Kind;
import static app.kynthos.home.TouchElement.Layer;

/**
 * The starting controls of both layers, for each screen orientation (round-9-stream-tools.html,
 * frames 7 and 7b). Places are fractions of the screen, sizes fractions of its short edge.
 */
final class TouchDefaults {
    private TouchDefaults() {}

    static List<TouchElement> all(TouchLayout.Orientation o) {
        List<TouchElement> list = new ArrayList<>(gamepad(o));
        if (o == TouchLayout.Orientation.LAND) {
            list.add(button(ControllerPacket.LS_CLK_FLAG, 0.25f, 0.53f, 0.09f));
            list.add(button(ControllerPacket.RS_CLK_FLAG, 0.70f, 0.56f, 0.09f));
            list.add(button(ControllerPacket.SPECIAL_BUTTON_FLAG, 0.50f, 0.35f, 0.09f));
        } else {
            list.add(button(ControllerPacket.LS_CLK_FLAG, 0.42f, 0.79f, 0.12f));
            list.add(button(ControllerPacket.RS_CLK_FLAG, 0.58f, 0.50f, 0.12f));
            list.add(button(ControllerPacket.SPECIAL_BUTTON_FLAG, 0.50f, 0.35f, 0.12f));
        }
        list.addAll(keys(o));
        return list;
    }

    private static TouchElement pad(String id, Kind kind, int code, String label, float cx, float cy, float w, float h) {
        return TouchElement.of(id, kind, Layer.GAMEPAD, code, label, cx, cy, w, h);
    }

    static String buttonId(int flag) {
        switch (flag) {
            case ControllerPacket.A_FLAG: return "pad-a";
            case ControllerPacket.B_FLAG: return "pad-b";
            case ControllerPacket.X_FLAG: return "pad-x";
            case ControllerPacket.Y_FLAG: return "pad-y";
            case ControllerPacket.LB_FLAG: return "pad-lb";
            case ControllerPacket.RB_FLAG: return "pad-rb";
            case ControllerPacket.BACK_FLAG: return "pad-sel";
            case ControllerPacket.PLAY_FLAG: return "pad-start";
            case ControllerPacket.LS_CLK_FLAG: return "pad-l3";
            case ControllerPacket.RS_CLK_FLAG: return "pad-r3";
            case ControllerPacket.SPECIAL_BUTTON_FLAG: return "pad-guide";
            default: return "pad-" + Integer.toHexString(flag);
        }
    }

    private static TouchElement button(int flag, float cx, float cy, float size) {
        String label = TouchElement.padLabel(flag);
        return pad(buttonId(flag), Kind.BUTTON, flag, label, cx, cy, size, size);
    }

    static List<TouchElement> gamepad(TouchLayout.Orientation o) {
        List<TouchElement> l = new ArrayList<>();
        if (o == TouchLayout.Orientation.LAND) {
            l.add(pad("pad-lt", Kind.TRIGGER, TouchElement.LEFT, "L2", 0.07f, 0.10f, 0.17f, 0.09f));
            l.add(button(ControllerPacket.LB_FLAG, 0.07f, 0.21f, 0.12f));
            l.add(pad("pad-rt", Kind.TRIGGER, TouchElement.RIGHT, "R2", 0.93f, 0.10f, 0.17f, 0.09f));
            l.add(button(ControllerPacket.RB_FLAG, 0.93f, 0.21f, 0.12f));
            l.add(pad("pad-ls", Kind.STICK, TouchElement.LEFT, "", 0.13f, 0.74f, 0.36f, 0.36f));
            l.add(pad("pad-dpad", Kind.DPAD, 0, "", 0.31f, 0.84f, 0.26f, 0.26f));
            l.add(pad("pad-rs", Kind.STICK, TouchElement.RIGHT, "", 0.62f, 0.78f, 0.30f, 0.30f));
            l.add(button(ControllerPacket.Y_FLAG, 0.88f, 0.55f, 0.14f));
            l.add(button(ControllerPacket.X_FLAG, 0.815f, 0.70f, 0.14f));
            l.add(button(ControllerPacket.B_FLAG, 0.945f, 0.70f, 0.14f));
            l.add(button(ControllerPacket.A_FLAG, 0.88f, 0.85f, 0.14f));
            l.add(button(ControllerPacket.BACK_FLAG, 0.45f, 0.93f, 0.09f));
            l.add(button(ControllerPacket.PLAY_FLAG, 0.55f, 0.93f, 0.09f));
        } else {
            l.add(pad("pad-lt", Kind.TRIGGER, TouchElement.LEFT, "L2", 0.14f, 0.42f, 0.22f, 0.10f));
            l.add(button(ControllerPacket.LB_FLAG, 0.14f, 0.49f, 0.15f));
            l.add(pad("pad-rt", Kind.TRIGGER, TouchElement.RIGHT, "R2", 0.86f, 0.42f, 0.22f, 0.10f));
            l.add(button(ControllerPacket.RB_FLAG, 0.86f, 0.49f, 0.15f));
            l.add(pad("pad-ls", Kind.STICK, TouchElement.LEFT, "", 0.22f, 0.88f, 0.38f, 0.38f));
            l.add(pad("pad-dpad", Kind.DPAD, 0, "", 0.20f, 0.69f, 0.28f, 0.28f));
            l.add(pad("pad-rs", Kind.STICK, TouchElement.RIGHT, "", 0.76f, 0.60f, 0.28f, 0.28f));
            l.add(button(ControllerPacket.Y_FLAG, 0.80f, 0.72f, 0.15f));
            l.add(button(ControllerPacket.X_FLAG, 0.68f, 0.80f, 0.15f));
            l.add(button(ControllerPacket.B_FLAG, 0.92f, 0.80f, 0.15f));
            l.add(button(ControllerPacket.A_FLAG, 0.80f, 0.88f, 0.15f));
            l.add(button(ControllerPacket.BACK_FLAG, 0.47f, 0.97f, 0.12f));
            l.add(button(ControllerPacket.PLAY_FLAG, 0.60f, 0.97f, 0.12f));
        }
        return l;
    }

    private static TouchElement key(int vk, String label, float cx, float cy, float w, float h) {
        return TouchElement.of("key-" + label.toLowerCase(java.util.Locale.US), Kind.KEY, Layer.KEYS, vk, label, cx, cy, w, h);
    }

    static List<TouchElement> keys(TouchLayout.Orientation o) {
        return keys(o, false);
    }

    /**
     * The first keys: map, bag, crouch, inventory, Esc and Alt+Tab, down the edges so the middle stays free. With the
     * touch gamepad on too ({@code besidePad}) they sit in a row above it, so nothing overlaps.
     */
    static List<TouchElement> keys(TouchLayout.Orientation o, boolean besidePad) {
        boolean land = o == TouchLayout.Orientation.LAND;
        float[][] at = land
                ? besidePad ? new float[][]{{0.66f, 0.11f}, {0.73f, 0.11f}, {0.80f, 0.11f}, {0.20f, 0.11f}, {0.27f, 0.11f}, {0.36f, 0.11f}}
                        : new float[][]{{0.955f, 0.36f}, {0.955f, 0.53f}, {0.955f, 0.70f}, {0.045f, 0.36f}, {0.045f, 0.53f}, {0.052f, 0.70f}}
                : besidePad ? new float[][]{{0.58f, 0.34f}, {0.72f, 0.34f}, {0.86f, 0.34f}, {0.08f, 0.34f}, {0.22f, 0.34f}, {0.39f, 0.34f}}
                        : new float[][]{{0.92f, 0.40f}, {0.92f, 0.48f}, {0.92f, 0.56f}, {0.08f, 0.40f}, {0.08f, 0.48f}, {0.105f, 0.56f}};
        List<TouchElement> l = new ArrayList<>();
        l.add(key('M', "M", at[0][0], at[0][1], KEY, KEY));
        l.add(key('B', "B", at[1][0], at[1][1], KEY, KEY));
        l.add(key('C', "C", at[2][0], at[2][1], KEY, KEY));
        l.add(key('I', "I", at[3][0], at[3][1], KEY, KEY));
        l.add(key(KeyboardTranslator.VK_ESCAPE, "Esc", at[4][0], at[4][1], KEY, KEY));
        l.add(new TouchElement("combo-alttab", Kind.MACRO, Layer.KEYS, 0, "Alt+Tab", at[5][0], at[5][1], TouchKeys.COMBO_WIDTH, KEY,
                java.util.Collections.singletonList(KynthosMacro.Step.of(KeyboardTranslator.VK_LMENU, KeyboardTranslator.VK_TAB))));
        return l;
    }

    private static final float KEY = 0.12f;

    /** The W A S D stick, offered in the list of keys to add. */
    static TouchElement wasd(TouchLayout.Orientation o) {
        boolean land = o == TouchLayout.Orientation.LAND;
        return TouchElement.of("key-wasd", Kind.STICK, Layer.KEYS, TouchElement.LEFT, "WASD",
                land ? 0.13f : 0.22f, land ? 0.74f : 0.86f, land ? 0.36f : 0.38f, land ? 0.36f : 0.38f);
    }

    /** The keys every layout got before 2026-12-27, when they had no editor: such a list was never the person's own choice. */
    static final java.util.Set<String> OLD_KEY_IDS = new java.util.HashSet<>(java.util.Arrays.asList(
            "key-wasd", "key-q", "key-e", "key-r", "key-f", "mouse-left", "key-space", "key-shift", "key-tab"));
}
