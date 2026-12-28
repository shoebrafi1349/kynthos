package app.kynthos.home;

import app.kynthos.stream.binding.input.KeyboardTranslator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The PC keys of the in-stream tools, as plain data: the key strip above the phone keyboard
 * (round-9-stream-tools.html, frame 4) and the one-tap Send keys chips on the More screen (frame 3b,
 * today's "Send special keys" list). Codes are Windows virtual keys, as the host expects.
 */
public final class StreamKeys {
    private StreamKeys() {}

    /** A key on the strip. A modifier latches (lights up) until the next key, which it joins. */
    public static final class StripKey {
        public final String label;
        public final short vk;
        public final boolean isModifier;

        StripKey(String label, int vk, boolean isModifier) {
            this.label = label;
            this.vk = (short) vk;
            this.isModifier = isModifier;
        }
    }

    /** A named key combination sent with one tap. */
    public static final class Combo {
        public final String label;
        public final short[] keys;

        public Combo(String label, short[] keys) {
            this.label = label;
            this.keys = keys.clone();
        }

        Combo(String label, int... vks) {
            this.label = label;
            this.keys = new short[vks.length];
            for (int i = 0; i < vks.length; i++) keys[i] = (short) vks[i];
        }
    }

    private static final StripKey[] STRIP = {
            new StripKey("Esc", KeyboardTranslator.VK_ESCAPE, false),
            new StripKey("Tab", KeyboardTranslator.VK_TAB, false),
            new StripKey("Ctrl", KeyboardTranslator.VK_LCONTROL, true),
            new StripKey("Alt", KeyboardTranslator.VK_LMENU, true),
            new StripKey("Shift", KeyboardTranslator.VK_LSHIFT, true),
            new StripKey("⊞ Win", KeyboardTranslator.VK_LWIN, true),
            new StripKey("F1", KeyboardTranslator.VK_F1, false),
            new StripKey("F2", KeyboardTranslator.VK_F1 + 1, false),
            new StripKey("F3", KeyboardTranslator.VK_F1 + 2, false),
            new StripKey("F5", KeyboardTranslator.VK_F1 + 4, false),
            new StripKey("F9", KeyboardTranslator.VK_F1 + 8, false),
            new StripKey("F11", KeyboardTranslator.VK_F11, false),
    };

    public static List<StripKey> strip() {
        List<StripKey> keys = new ArrayList<>();
        Collections.addAll(keys, STRIP);
        return keys;
    }

    /**
     * The keys to send for a tap on {@code key} while {@code latched} modifiers are lit: the
     * modifiers first, in the order they were lit, then the key. A modifier tapped on its own
     * (long press) goes alone.
     */
    public static short[] resolve(List<StripKey> latched, StripKey key) {
        List<Short> out = new ArrayList<>();
        for (StripKey m : latched) {
            if (m.vk != key.vk) out.add(m.vk);
        }
        out.add(key.vk);
        short[] keys = new short[out.size()];
        for (int i = 0; i < keys.length; i++) keys[i] = out.get(i);
        return keys;
    }

    private static final Combo[] DEFAULT_COMBOS = {
            new Combo("Esc", KeyboardTranslator.VK_ESCAPE),
            new Combo("F11", KeyboardTranslator.VK_F11),
            new Combo("Alt+F4", KeyboardTranslator.VK_LMENU, KeyboardTranslator.VK_F4),
            new Combo("Alt+Enter", KeyboardTranslator.VK_LMENU, KeyboardTranslator.VK_RETURN),
            new Combo("Ctrl+V", KeyboardTranslator.VK_LCONTROL, KeyboardTranslator.VK_V),
            new Combo("Win", KeyboardTranslator.VK_LWIN),
            new Combo("Win+D", KeyboardTranslator.VK_LWIN, KeyboardTranslator.VK_D),
            new Combo("Win+G", KeyboardTranslator.VK_LWIN, KeyboardTranslator.VK_G),
            new Combo("Ctrl+Alt+Tab", KeyboardTranslator.VK_LCONTROL, KeyboardTranslator.VK_LMENU, KeyboardTranslator.VK_TAB),
            new Combo("Shift+Tab", KeyboardTranslator.VK_LSHIFT, KeyboardTranslator.VK_TAB),
            new Combo("Win+Shift+←", KeyboardTranslator.VK_LWIN, KeyboardTranslator.VK_LSHIFT, KeyboardTranslator.VK_LEFT),
            new Combo("Ctrl+Alt+Shift+F1", KeyboardTranslator.VK_LCONTROL, KeyboardTranslator.VK_LMENU, KeyboardTranslator.VK_LSHIFT, KeyboardTranslator.VK_F1),
            new Combo("Ctrl+Alt+Shift+F12", KeyboardTranslator.VK_LCONTROL, KeyboardTranslator.VK_LMENU, KeyboardTranslator.VK_LSHIFT, KeyboardTranslator.VK_F12),
            // Today's menu sends Win+Alt+B under the label "ALT + B"; the keys are kept as they were.
            new Combo("Win+Alt+B", KeyboardTranslator.VK_LWIN, KeyboardTranslator.VK_LMENU, KeyboardTranslator.VK_B),
    };

    /** Today's built-in Send special keys list, in its order. */
    public static List<Combo> defaultCombos() {
        List<Combo> combos = new ArrayList<>();
        Collections.addAll(combos, DEFAULT_COMBOS);
        return combos;
    }

    /** Ctrl+Shift+Esc, which the tile "Task Manager" sends. */
    public static short[] taskManager() {
        return new short[]{(short) KeyboardTranslator.VK_LCONTROL, (short) KeyboardTranslator.VK_LSHIFT, (short) KeyboardTranslator.VK_ESCAPE};
    }
}
