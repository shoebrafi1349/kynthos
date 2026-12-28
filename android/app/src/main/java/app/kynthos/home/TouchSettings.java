package app.kynthos.home;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * A game's touch-control settings: whether each layer shows, how each looks, and the behaviour
 * switches of the editor panel. Immutable; every change returns a copy.
 */
final class TouchSettings {
    static final int MIN_OPACITY = 20;
    static final int MAX_OPACITY = 100;
    static final int DEFAULT_OPACITY = 70;
    static final int MIN_SCALE = 50;
    static final int MAX_SCALE = 150;
    static final int DEFAULT_SCALE = 100;

    /** How one layer looks: its skin, how solid it is (percent) and its size (percent). */
    static final class Style {
        final TouchSkin skin;
        final int opacity;
        final int scale;

        Style(TouchSkin skin, int opacity, int scale) {
            this.skin = skin == null ? TouchSkin.E1_GLASS : skin;
            this.opacity = clamp(opacity, MIN_OPACITY, MAX_OPACITY);
            this.scale = clamp(scale, MIN_SCALE, MAX_SCALE);
        }

        static Style defaults() {
            return new Style(TouchSkin.E1_GLASS, DEFAULT_OPACITY, DEFAULT_SCALE);
        }

        Style withSkin(TouchSkin s) {
            return new Style(s, opacity, scale);
        }

        Style withOpacity(int v) {
            return new Style(skin, v, scale);
        }

        Style withScale(int v) {
            return new Style(skin, opacity, v);
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("skin", skin.name()).put("opacity", opacity).put("scale", scale);
        }

        static Style fromJson(JSONObject o) {
            if (o == null) return defaults();
            return new Style(TouchSkin.fromName(o.optString("skin", "")), o.optInt("opacity", DEFAULT_OPACITY),
                    o.optInt("scale", DEFAULT_SCALE));
        }
    }

    final boolean padOn;
    final boolean keysOn;
    /** The gamepad hides while a real controller is connected. */
    final boolean hideWithController;
    final boolean hideWithKeyboardMouse;
    final boolean vibrate;
    /** A double tap on a stick presses it in (L3 or R3), like the original on-screen controller. */
    final boolean stickClick;
    /** The keys have their own switches: with a controller in hand, M for the map must still be there. */
    final boolean hideKeysWithController;
    final boolean hideKeysWithKeyboardMouse;
    final boolean keysVibrate;
    final Style padStyle;
    final Style keysStyle;

    private TouchSettings(Draft d) {
        padOn = d.padOn;
        keysOn = d.keysOn;
        hideWithController = d.hideWithController;
        hideWithKeyboardMouse = d.hideWithKeyboardMouse;
        vibrate = d.vibrate;
        stickClick = d.stickClick;
        hideKeysWithController = d.hideKeysWithController;
        hideKeysWithKeyboardMouse = d.hideKeysWithKeyboardMouse;
        keysVibrate = d.keysVibrate;
        padStyle = d.padStyle;
        keysStyle = d.keysStyle;
    }

    /** The values while a copy is made; starts as the defaults: both layers off until the person turns them on. */
    private static final class Draft {
        boolean padOn;
        boolean keysOn;
        boolean hideWithController = true;
        boolean hideWithKeyboardMouse;
        boolean vibrate = true;
        boolean stickClick = true;
        boolean hideKeysWithController;
        boolean hideKeysWithKeyboardMouse;
        boolean keysVibrate = true;
        Style padStyle = Style.defaults();
        Style keysStyle = Style.defaults();
    }

    private Draft copy() {
        Draft d = new Draft();
        d.padOn = padOn;
        d.keysOn = keysOn;
        d.hideWithController = hideWithController;
        d.hideWithKeyboardMouse = hideWithKeyboardMouse;
        d.vibrate = vibrate;
        d.stickClick = stickClick;
        d.hideKeysWithController = hideKeysWithController;
        d.hideKeysWithKeyboardMouse = hideKeysWithKeyboardMouse;
        d.keysVibrate = keysVibrate;
        d.padStyle = padStyle;
        d.keysStyle = keysStyle;
        return d;
    }

    static TouchSettings defaults() {
        return new TouchSettings(new Draft());
    }

    private static boolean pad(TouchElement.Layer layer) {
        return layer == TouchElement.Layer.GAMEPAD;
    }

    boolean isOn(TouchElement.Layer layer) {
        return pad(layer) ? padOn : keysOn;
    }

    Style style(TouchElement.Layer layer) {
        return pad(layer) ? padStyle : keysStyle;
    }

    boolean hidesWithController(TouchElement.Layer layer) {
        return pad(layer) ? hideWithController : hideKeysWithController;
    }

    boolean hidesWithKeyboardMouse(TouchElement.Layer layer) {
        return pad(layer) ? hideWithKeyboardMouse : hideKeysWithKeyboardMouse;
    }

    boolean vibrates(TouchElement.Layer layer) {
        return pad(layer) ? vibrate : keysVibrate;
    }

    TouchSettings withOn(TouchElement.Layer layer, boolean on) {
        Draft d = copy();
        if (pad(layer)) d.padOn = on;
        else d.keysOn = on;
        return new TouchSettings(d);
    }

    TouchSettings withStyle(TouchElement.Layer layer, Style style) {
        Draft d = copy();
        Style s = style == null ? Style.defaults() : style;
        if (pad(layer)) d.padStyle = s;
        else d.keysStyle = s;
        return new TouchSettings(d);
    }

    TouchSettings withHideWithController(boolean on) {
        return withHideWithController(TouchElement.Layer.GAMEPAD, on);
    }

    TouchSettings withHideWithController(TouchElement.Layer layer, boolean on) {
        Draft d = copy();
        if (pad(layer)) d.hideWithController = on;
        else d.hideKeysWithController = on;
        return new TouchSettings(d);
    }

    TouchSettings withHideWithKeyboardMouse(TouchElement.Layer layer, boolean on) {
        Draft d = copy();
        if (pad(layer)) d.hideWithKeyboardMouse = on;
        else d.hideKeysWithKeyboardMouse = on;
        return new TouchSettings(d);
    }

    TouchSettings withVibrate(TouchElement.Layer layer, boolean on) {
        Draft d = copy();
        if (pad(layer)) d.vibrate = on;
        else d.keysVibrate = on;
        return new TouchSettings(d);
    }

    TouchSettings withStickClick(boolean on) {
        Draft d = copy();
        d.stickClick = on;
        return new TouchSettings(d);
    }

    /** These settings with everything about the keys taken from {@code o}. */
    TouchSettings withKeysFrom(TouchSettings o) {
        Draft d = copy();
        d.keysOn = o.keysOn;
        d.hideKeysWithController = o.hideKeysWithController;
        d.hideKeysWithKeyboardMouse = o.hideKeysWithKeyboardMouse;
        d.keysVibrate = o.keysVibrate;
        d.keysStyle = o.keysStyle;
        return new TouchSettings(d);
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("padOn", padOn).put("keysOn", keysOn).put("hideWithController", hideWithController)
                .put("hideWithKeyboardMouse", hideWithKeyboardMouse).put("vibrate", vibrate).put("stickClick", stickClick)
                .put("hideKeysWithController", hideKeysWithController).put("hideKeysWithKeyboardMouse", hideKeysWithKeyboardMouse)
                .put("keysVibrate", keysVibrate).put("padStyle", padStyle.toJson()).put("keysStyle", keysStyle.toJson());
    }

    /** What an older save does not have gets its default. */
    static TouchSettings fromJson(JSONObject o) {
        Draft d = new Draft();
        if (o == null) return new TouchSettings(d);
        d.padOn = o.optBoolean("padOn", d.padOn);
        d.keysOn = o.optBoolean("keysOn", d.keysOn);
        d.hideWithController = o.optBoolean("hideWithController", d.hideWithController);
        d.hideWithKeyboardMouse = o.optBoolean("hideWithKeyboardMouse", d.hideWithKeyboardMouse);
        d.vibrate = o.optBoolean("vibrate", d.vibrate);
        d.stickClick = o.optBoolean("stickClick", d.stickClick);
        d.hideKeysWithController = o.optBoolean("hideKeysWithController", d.hideKeysWithController);
        d.hideKeysWithKeyboardMouse = o.optBoolean("hideKeysWithKeyboardMouse", d.hideKeysWithKeyboardMouse);
        d.keysVibrate = o.optBoolean("keysVibrate", d.keysVibrate);
        d.padStyle = Style.fromJson(o.optJSONObject("padStyle"));
        d.keysStyle = Style.fromJson(o.optJSONObject("keysStyle"));
        return new TouchSettings(d);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
