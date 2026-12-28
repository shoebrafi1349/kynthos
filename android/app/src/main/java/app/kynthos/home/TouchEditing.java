package app.kynthos.home;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import java.util.ArrayList;
import java.util.List;

/**
 * What the layout editor does to a list of controls, as pure functions that return a new list
 * (the originals are never changed), so every edit can be tested without a screen.
 */
final class TouchEditing {
    /** A control added by hand appears here, then each one after is nudged so they do not stack. */
    private static final float ADD_X = 0.5f;
    private static final float ADD_Y = 0.42f;
    private static final float ADD_STEP = 0.045f;
    private static final int ADD_SPREAD = 6;
    /** One tap of the smaller / larger buttons. */
    static final float SIZE_STEP = 1.15f;

    private TouchEditing() {}

    static TouchElement find(List<TouchElement> list, String id) {
        if (id == null) return null;
        for (TouchElement e : list) {
            if (e.id.equals(id)) return e;
        }
        for (TouchElement e : list) {
            if (matchesLegacyId(e.id, id)) return e;
        }
        return null;
    }

    private static boolean matchesLegacyId(String actualId, String queryId) {
        if (actualId.equals(queryId)) return true;
        if (queryId.equals("pad-a") && actualId.equals("pad-1000")) return true;
        if (queryId.equals("pad-b") && actualId.equals("pad-2000")) return true;
        if (queryId.equals("pad-x") && actualId.equals("pad-4000")) return true;
        if (queryId.equals("pad-y") && actualId.equals("pad-8000")) return true;
        if (queryId.equals("pad-lb") && actualId.equals("pad-100")) return true;
        if (queryId.equals("pad-rb") && actualId.equals("pad-200")) return true;
        if (queryId.equals("pad-sel") && actualId.equals("pad-20")) return true;
        if (queryId.equals("pad-start") && actualId.equals("pad-10")) return true;
        if (queryId.equals("pad-l3") && actualId.equals("pad-40")) return true;
        if (queryId.equals("pad-r3") && actualId.equals("pad-80")) return true;
        if (queryId.equals("pad-guide") && actualId.equals("pad-400")) return true;
        return false;
    }

    private static List<TouchElement> replaced(List<TouchElement> list, TouchElement next) {
        List<TouchElement> out = new ArrayList<>(list.size());
        for (TouchElement e : list) out.add(e.id.equals(next.id) ? next : e);
        return out;
    }

    static List<TouchElement> move(List<TouchElement> list, String id, float cx, float cy) {
        TouchElement e = find(list, id);
        if (e == null) return list;
        float halfW = e.w / 2f;
        float halfH = e.h / 2f;
        float clampedCx = Math.max(halfW, Math.min(1f - halfW, cx));
        float clampedCy = Math.max(halfH, Math.min(1f - halfH, cy));
        return replaced(list, e.moved(clampedCx, clampedCy));
    }

    /** Sets a control's size; one that must stay square takes the larger side. */
    static List<TouchElement> resize(List<TouchElement> list, String id, float w, float h) {
        TouchElement e = find(list, id);
        if (e == null) return list;
        if (e.isSquareOnly()) {
            float side = Math.max(w, h);
            return replaced(list, e.sized(side, side));
        }
        return replaced(list, e.sized(w, h));
    }

    /** Grows or shrinks a control by {@code factor}, keeping its shape. */
    static List<TouchElement> scale(List<TouchElement> list, String id, float factor) {
        TouchElement e = find(list, id);
        return e == null ? list : resize(list, id, e.w * factor, e.h * factor);
    }

    /** The width a control has at 100 percent: its default's, or the one its key starts with. */
    static float baseWidth(TouchElement e, TouchLayout.Orientation o) {
        TouchElement def = find(TouchDefaults.all(o), e.id);
        if (def == null && e.id.equals("key-wasd")) def = TouchDefaults.wasd(o);
        if (def != null) return def.w;
        if (e.kind == TouchElement.Kind.MACRO) return TouchKeys.COMBO_WIDTH;
        for (TouchKeys.Choice c : TouchKeys.all()) {
            if (c.kind == e.kind && c.code == e.code) return c.w;
        }
        return e.w;
    }

    /** Absolute scale helper that resizes target element to {@code percent} of its base size. */
    static List<TouchElement> scaleToPercent(List<TouchElement> list, String id, int percent, TouchLayout.Orientation o) {
        TouchElement e = find(list, id);
        if (e == null) return list;
        float baseW = baseWidth(e, o);
        float currentScale = (baseW > 0) ? (e.w / baseW) : 1f;
        if (currentScale <= 0f) currentScale = 1f;
        float factor = (percent / 100f) / currentScale;
        return resize(list, id, e.w * factor, e.h * factor);
    }

    /** Adds missing element at screen center (cx = 0.50f, cy = 0.35f) with default scale. */
    static List<TouchElement> addAtCenter(List<TouchElement> list, TouchElement template) {
        if (template == null) return list;
        TouchElement added = template.moved(0.50f, 0.35f);
        if (find(list, template.id) != null) {
            return replaced(list, added);
        }
        List<TouchElement> out = new ArrayList<>(list);
        out.add(added);
        return out;
    }

    static List<TouchElement> remove(List<TouchElement> list, String id) {
        List<TouchElement> out = new ArrayList<>(list.size());
        for (TouchElement e : list) {
            if (!e.id.equals(id)) out.add(e);
        }
        return out;
    }

    static List<TouchElement> replace(List<TouchElement> list, TouchElement next) {
        return find(list, next.id) == null ? list : replaced(list, next);
    }

    static List<TouchElement> append(List<TouchElement> list, TouchElement e) {
        List<TouchElement> out = new ArrayList<>(list);
        out.add(e);
        return out;
    }

    /** A new key, mouse button or wheel control for {@code layer}, at a free-looking spot and with a fresh id. */
    static TouchElement fromChoice(List<TouchElement> list, TouchElement.Layer layer, TouchKeys.Choice c) {
        int onLayer = 0;
        for (TouchElement e : list) {
            if (e.layer == layer) onLayer++;
        }
        float nudge = (onLayer % ADD_SPREAD) * ADD_STEP;
        String prefix = c.kind == TouchElement.Kind.KEY ? "key" : c.kind == TouchElement.Kind.MOUSE ? "mouse" : "wheel";
        return TouchElement.of(TouchLayout.nextId(list, prefix), c.kind, layer, c.code, c.label,
                ADD_X + nudge, ADD_Y + nudge, c.w, c.h);
    }

    /** A new button that presses {@code keys} together. */
    static TouchElement combo(List<TouchElement> list, List<TouchKeys.Choice> keys) {
        int[] vks = new int[keys.size()];
        for (int i = 0; i < vks.length; i++) vks[i] = keys.get(i).code;
        TouchElement m = newMacro(list, TouchElement.Layer.KEYS, java.util.Collections.singletonList(KynthosMacro.Step.of(vks)));
        return m.labelled(TouchKeys.comboName(keys, "+")).sized(TouchKeys.COMBO_WIDTH, 0.12f);
    }

    /** A new, empty macro button on {@code layer}. */
    static TouchElement newMacro(List<TouchElement> list, TouchElement.Layer layer, List<KynthosMacro.Step> steps) {
        int onLayer = 0;
        for (TouchElement e : list) {
            if (e.layer == layer) onLayer++;
        }
        float nudge = (onLayer % ADD_SPREAD) * ADD_STEP;
        return new TouchElement(TouchLayout.nextId(list, "macro"), TouchElement.Kind.MACRO, layer, 0,
                "Macro", ADD_X + nudge, ADD_Y + nudge, 0.14f, 0.14f, steps);
    }

    /**
     * The default controls of {@code layer} that are not in {@code list} and can be put back: a
     * deleted gamepad button, trigger, stick or d-pad, or the W A S D stick. Keys are not offered
     * here, they come from the key picker.
     */
    static List<TouchElement> missing(List<TouchElement> list, TouchElement.Layer layer, TouchLayout.Orientation o) {
        List<TouchElement> out = new ArrayList<>();
        for (TouchElement d : TouchDefaults.all(o)) {
            if (d.layer != layer || find(list, d.id) != null) continue;
            if (layer == TouchElement.Layer.KEYS) continue;
            out.add(d);
        }
        if (layer == TouchElement.Layer.KEYS && find(list, "key-wasd") == null) out.add(TouchDefaults.wasd(o));
        return out;
    }

    /** A name for a control in the editor ("Left stick", "A", "LB", "Start"). */
    static String describe(TouchElement e) {
        boolean button = e.kind == TouchElement.Kind.BUTTON; // a key's code can equal a button's flag (Space is 32)
        if (e.id.equals("pad-start") || button && e.code == ControllerPacket.PLAY_FLAG) return "Start";
        if (e.id.equals("pad-sel") || button && e.code == ControllerPacket.BACK_FLAG) return "Select";
        if (e.id.equals("pad-guide") || button && e.code == ControllerPacket.SPECIAL_BUTTON_FLAG) return "Guide";
        if (e.id.equals("pad-lb")) return "LB";
        if (e.id.equals("pad-rb")) return "RB";
        if (e.id.equals("pad-lt")) return "LT";
        if (e.id.equals("pad-rt")) return "RT";
        switch (e.kind) {
            case STICK:
                if (e.layer == TouchElement.Layer.KEYS) return "WASD stick";
                return e.code == TouchElement.LEFT ? "Left stick" : "Right stick";
            case DPAD:
                return "D-pad";
            case TRIGGER:
                return e.label;
            case MACRO:
                return e.steps.size() == 1 ? e.label : "Macro " + e.label;
            default:
                return e.label.isEmpty() ? e.kind.name() : e.label;
        }
    }
}
