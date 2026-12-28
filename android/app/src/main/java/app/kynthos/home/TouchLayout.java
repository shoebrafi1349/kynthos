package app.kynthos.home;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Everything saved for one game's touch controls: the settings, and the controls of each screen
 * orientation (a portrait stream and a landscape one need different places). An orientation
 * nobody edited has no list of its own and shows the defaults. Immutable.
 */
final class TouchLayout {
    static final int VERSION = 1;

    enum Orientation {
        LAND, PORT;

        static Orientation of(int widthPx, int heightPx) {
            return widthPx >= heightPx ? LAND : PORT;
        }
    }

    final TouchSettings settings;
    /** Each layer of each orientation on its own, so arranging the gamepad never touches the keys. Null: the defaults. */
    private final List<TouchElement> landPad;
    private final List<TouchElement> landKeys;
    private final List<TouchElement> portPad;
    private final List<TouchElement> portKeys;

    private TouchLayout(TouchSettings settings, List<TouchElement> landPad, List<TouchElement> landKeys,
                        List<TouchElement> portPad, List<TouchElement> portKeys) {
        this.settings = settings;
        this.landPad = frozen(landPad);
        this.landKeys = frozen(landKeys);
        this.portPad = frozen(portPad);
        this.portKeys = frozen(portKeys);
    }

    private static List<TouchElement> frozen(List<TouchElement> l) {
        return l == null ? null : Collections.unmodifiableList(new ArrayList<>(l));
    }

    static TouchLayout defaults() {
        return new TouchLayout(TouchSettings.defaults(), null, null, null, null);
    }

    /** All controls of both layers for {@code o}: the saved ones, or the defaults. */
    List<TouchElement> elements(Orientation o) {
        List<TouchElement> list = new ArrayList<>(elements(o, TouchElement.Layer.GAMEPAD));
        list.addAll(elements(o, TouchElement.Layer.KEYS));
        return list;
    }

    List<TouchElement> elements(Orientation o, TouchElement.Layer layer) {
        boolean land = o == Orientation.LAND;
        if (layer == TouchElement.Layer.GAMEPAD) {
            List<TouchElement> saved = land ? landPad : portPad;
            return new ArrayList<>(saved != null ? saved : TouchDefaults.gamepad(o));
        }
        List<TouchElement> saved = land ? landKeys : portKeys;
        return new ArrayList<>(saved != null ? saved : TouchDefaults.keys(o, settings.padOn));
    }

    boolean hasPadControls(Orientation o) {
        for (TouchElement e : elements(o)) {
            if (e.isPad()) return true;
        }
        return false;
    }

    TouchLayout withSettings(TouchSettings s) {
        return new TouchLayout(s, landPad, landKeys, portPad, portKeys);
    }

    TouchLayout withElements(Orientation o, List<TouchElement> list) {
        return withLayer(o, TouchElement.Layer.GAMEPAD, list).withLayer(o, TouchElement.Layer.KEYS, list);
    }

    /** One layer's controls, taken from {@code list} (which may hold both layers); null puts its defaults back. */
    TouchLayout withLayer(Orientation o, TouchElement.Layer layer, List<TouchElement> list) {
        List<TouchElement> own = list == null ? null : only(list, layer);
        boolean land = o == Orientation.LAND;
        boolean pad = layer == TouchElement.Layer.GAMEPAD;
        return new TouchLayout(settings, land && pad ? own : landPad, land && !pad ? own : landKeys,
                !land && pad ? own : portPad, !land && !pad ? own : portKeys);
    }

    private static List<TouchElement> only(List<TouchElement> list, TouchElement.Layer layer) {
        List<TouchElement> out = new ArrayList<>();
        for (TouchElement e : list) {
            if (e.layer == layer) out.add(e);
        }
        return out;
    }

    /** One layer of one orientation back to the defaults; the other layer keeps the person's edits. */
    TouchLayout resetLayer(Orientation o, TouchElement.Layer layer) {
        return withLayer(o, layer, null);
    }

    /** This layout with the keys (their places and their settings) of {@code other}. */
    TouchLayout withKeysFrom(TouchLayout other) {
        return new TouchLayout(settings.withKeysFrom(other.settings), landPad, other.landKeys, portPad, other.portKeys);
    }

    /** An id no control of {@code list} uses yet, such as "key-3". */
    static String nextId(List<TouchElement> list, String prefix) {
        int n = list.size() + 1;
        while (true) {
            String id = prefix + "-" + n;
            boolean taken = false;
            for (TouchElement e : list) {
                if (e.id.equals(id)) {
                    taken = true;
                    break;
                }
            }
            if (!taken) return id;
            n++;
        }
    }

    // ------------------------------------------------------------------ JSON

    String toJson() {
        try {
            JSONObject o = new JSONObject().put("version", VERSION).put("settings", settings.toJson());
            if (landPad != null) o.put("landPad", elementsJson(landPad));
            if (landKeys != null) o.put("landKeys", elementsJson(landKeys));
            if (portPad != null) o.put("portPad", elementsJson(portPad));
            if (portKeys != null) o.put("portKeys", elementsJson(portKeys));
            return o.toString();
        } catch (JSONException e) {
            return "{\"version\":" + VERSION + "}";
        }
    }

    private static JSONArray elementsJson(List<TouchElement> list) throws JSONException {
        JSONArray a = new JSONArray();
        for (TouchElement e : list) a.put(e.toJson());
        return a;
    }

    /** The layout in {@code json}; anything missing, unreadable or from a newer version gives the defaults. */
    static TouchLayout fromJson(String json) {
        if (json == null || json.isEmpty()) return defaults();
        try {
            JSONObject o = new JSONObject(json);
            if (o.optInt("version", 0) != VERSION) return defaults();
            TouchLayout l = new TouchLayout(TouchSettings.fromJson(o.optJSONObject("settings")),
                    readElements(o.optJSONArray("landPad")), readElements(o.optJSONArray("landKeys")),
                    readElements(o.optJSONArray("portPad")), readElements(o.optJSONArray("portKeys")));
            return l.withOldList(Orientation.LAND, readElements(o.optJSONArray("land")))
                    .withOldList(Orientation.PORT, readElements(o.optJSONArray("port")));
        } catch (JSONException e) {
            return defaults();
        }
    }

    /** A save from before 2026-12-27 has both layers in one list; its untouched old keys give way to the new ones. */
    private TouchLayout withOldList(Orientation o, List<TouchElement> old) {
        if (old == null) return this;
        TouchLayout l = withLayer(o, TouchElement.Layer.GAMEPAD, old);
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (TouchElement e : only(old, TouchElement.Layer.KEYS)) ids.add(e.id);
        return ids.equals(TouchDefaults.OLD_KEY_IDS) ? l : l.withLayer(o, TouchElement.Layer.KEYS, old);
    }

    /** The saved controls, or null (use the defaults) when the list is absent or none of it can be read. */
    private static List<TouchElement> readElements(JSONArray a) {
        if (a == null) return null;
        List<TouchElement> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            TouchElement e = o == null ? null : TouchElement.fromJson(o);
            if (e != null) out.add(e);
        }
        return out.isEmpty() && a.length() > 0 ? null : out;
    }
}
