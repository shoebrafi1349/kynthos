package app.kynthos.home;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One control of the touch gamepad or the on-screen keys, as plain data. Immutable: the editor
 * makes a changed copy. The place is the centre as a fraction of the screen's width and height,
 * and the size as a fraction of the screen's short edge, so a layout survives another screen.
 */
final class TouchElement {
    enum Kind { BUTTON, TRIGGER, STICK, DPAD, KEY, MOUSE, WHEEL, MACRO }

    /** The two layers of the editor: the gamepad, and the PC keys. */
    enum Layer { GAMEPAD, KEYS }

    /** Trigger and stick sides, for {@code code}. */
    static final int LEFT = 0;
    static final int RIGHT = 1;
    /** Wheel directions, for {@code code}. */
    static final int WHEEL_UP = 1;
    static final int WHEEL_DOWN = -1;

    static final float MIN_SIZE = 0.05f;
    static final float MAX_SIZE = 0.6f;

    final String id;
    final Kind kind;
    final Layer layer;
    /** BUTTON: a ControllerPacket flag. TRIGGER and STICK: LEFT or RIGHT. KEY: a Windows virtual key. MOUSE: a MouseButtonPacket button. WHEEL: WHEEL_UP or WHEEL_DOWN. */
    final int code;
    final String label;
    final float cx;
    final float cy;
    final float w;
    final float h;
    final List<KynthosMacro.Step> steps;
    /** KEY and MOUSE: one tap holds it down, the next lets go (for sprint or crouch). */
    final boolean stay;

    TouchElement(String id, Kind kind, Layer layer, int code, String label, float cx, float cy, float w, float h,
                    List<KynthosMacro.Step> steps) {
        this(id, kind, layer, code, label, cx, cy, w, h, steps, false);
    }

    private TouchElement(String id, Kind kind, Layer layer, int code, String label, float cx, float cy, float w, float h,
                         List<KynthosMacro.Step> steps, boolean stay) {
        this.id = id;
        this.kind = kind;
        this.layer = layer;
        this.code = code;
        this.label = label == null ? "" : label;
        this.cx = clamp(cx, 0f, 1f);
        this.cy = clamp(cy, 0f, 1f);
        this.w = clamp(w, MIN_SIZE, MAX_SIZE);
        this.h = clamp(h, MIN_SIZE, MAX_SIZE);
        this.steps = steps == null ? Collections.<KynthosMacro.Step>emptyList() : Collections.unmodifiableList(new ArrayList<>(steps));
        this.stay = stay && (kind == Kind.KEY || kind == Kind.MOUSE);
    }

    static TouchElement of(String id, Kind kind, Layer layer, int code, String label, float cx, float cy, float w, float h) {
        return new TouchElement(id, kind, layer, code, label, cx, cy, w, h, null);
    }

    TouchElement moved(float newCx, float newCy) {
        return new TouchElement(id, kind, layer, code, label, newCx, newCy, w, h, steps, stay);
    }

    TouchElement sized(float newW, float newH) {
        return new TouchElement(id, kind, layer, code, label, cx, cy, newW, newH, steps, stay);
    }

    TouchElement withSteps(List<KynthosMacro.Step> newSteps) {
        return new TouchElement(id, kind, layer, code, label, cx, cy, w, h, newSteps, stay);
    }

    TouchElement labelled(String newLabel) {
        return new TouchElement(id, kind, layer, code, newLabel, cx, cy, w, h, steps, stay);
    }

    TouchElement staying(boolean on) {
        return new TouchElement(id, kind, layer, code, label, cx, cy, w, h, steps, on);
    }

    /** A round control (a stick, a pad button or a round key) keeps one width and height. */
    boolean isSquareOnly() {
        return kind == Kind.STICK || kind == Kind.DPAD;
    }

    /** Whether the element sends gamepad input. A stick on the keys layer sends W, A, S, D instead. */
    boolean isPad() {
        return layer == Layer.GAMEPAD
                && (kind == Kind.BUTTON || kind == Kind.TRIGGER || kind == Kind.STICK || kind == Kind.DPAD);
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id).put("kind", kind.name()).put("layer", layer.name()).put("code", code).put("label", label);
        o.put("cx", cx).put("cy", cy).put("w", w).put("h", h);
        if (!steps.isEmpty()) o.put("steps", KynthosMacro.toJson(steps));
        if (stay) o.put("stay", true);
        return o;
    }

    /** The element in {@code o}, or null when it is unreadable (the loader then skips it). */
    static TouchElement fromJson(JSONObject o) {
        try {
            Kind kind = Kind.valueOf(o.getString("kind"));
            Layer layer = Layer.valueOf(o.getString("layer"));
            String id = o.getString("id");
            if (id.isEmpty()) return null;
            return new TouchElement(id, kind, layer, o.optInt("code", 0), o.optString("label", ""),
                    (float) o.getDouble("cx"), (float) o.getDouble("cy"), (float) o.getDouble("w"),
                    (float) o.getDouble("h"), KynthosMacro.fromJson(o.optJSONArray("steps")),
                    o.optBoolean("stay", false));
        } catch (JSONException | IllegalArgumentException e) {
            return null;
        }
    }

    /** The gamepad button flags the editor can add or restore. */
    static int[] padFlags() {
        return new int[]{ControllerPacket.A_FLAG, ControllerPacket.B_FLAG, ControllerPacket.X_FLAG,
                ControllerPacket.Y_FLAG, ControllerPacket.LB_FLAG, ControllerPacket.RB_FLAG,
                ControllerPacket.LS_CLK_FLAG, ControllerPacket.RS_CLK_FLAG, ControllerPacket.BACK_FLAG,
                ControllerPacket.PLAY_FLAG, ControllerPacket.SPECIAL_BUTTON_FLAG};
    }

    static String padLabel(int flag) {
        switch (flag) {
            case ControllerPacket.A_FLAG: return "A";
            case ControllerPacket.B_FLAG: return "B";
            case ControllerPacket.X_FLAG: return "X";
            case ControllerPacket.Y_FLAG: return "Y";
            case ControllerPacket.LB_FLAG: return "L1";
            case ControllerPacket.RB_FLAG: return "R1";
            case ControllerPacket.LS_CLK_FLAG: return "L3";
            case ControllerPacket.RS_CLK_FLAG: return "R3";
            case ControllerPacket.BACK_FLAG: return "⧉";
            case ControllerPacket.PLAY_FLAG: return "☰";
            case ControllerPacket.SPECIAL_BUTTON_FLAG: return "⌂";
            default: return "?";
        }
    }

    private static float clamp(float v, float lo, float hi) {
        if (Float.isNaN(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }
}
