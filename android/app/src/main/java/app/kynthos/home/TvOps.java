package app.kynthos.home;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Small jobs a phone asks of the TV's Kynthos ({@code tv.op}, round 65). The TV owns its home layout, so the phone
 * sends the whole new order, never a half edit: {@code rows} (order and visibility), {@code unhide} (an app or a
 * game), {@code backup} and {@code restore} (the layout to and from the PC), {@code update} (the TV runs its own
 * update check) and {@code quality} (one game's stream quality). The hub checks the shape; the TV checks it again
 * here. The ordering rule and the checks are pure and tested; {@link #apply} reaches the stores.
 */
final class TvOps {
    static final String KIND = "tv.op";
    static final int MAX_ROWS = 20;
    static final int REF_MAX = 120;

    private TvOps() {}

    /** Games the PC hides, as the launcher last asked it (empty before it did or when the PC has none). */
    private static volatile Map<String, String> pcHidden = new java.util.LinkedHashMap<>();

    static void setPcHidden(Map<String, String> found) {
        pcHidden = found == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(found);
    }

    /** One home row as the phone sent it. */
    static final class RowSpec {
        final String id;
        final boolean visible;

        RowSpec(String id, boolean visible) {
            this.id = id;
            this.visible = visible;
        }
    }

    /** The rows of a {@code rows} op, in the order sent; bad entries and repeats are skipped. */
    static List<RowSpec> parseRows(JsonObject data) {
        List<RowSpec> out = new ArrayList<>();
        JsonElement arr = data == null ? null : data.get("rows");
        if (arr == null || !arr.isJsonArray()) return out;
        List<String> seen = new ArrayList<>();
        for (JsonElement e : arr.getAsJsonArray()) {
            if (out.size() >= MAX_ROWS || !e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            String id = text(o, "id", REF_MAX);
            JsonElement v = o.get("visible");
            if (id == null || seen.contains(id) || v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isBoolean()) continue;
            seen.add(id);
            out.add(new RowSpec(id, v.getAsBoolean()));
        }
        return out;
    }

    /**
     * Puts the home's app rows in the order {@code spec} names and sets their visibility. Rows of other kinds stay
     * where they are; an app row the spec does not mention keeps its relative place after the mentioned ones; an id
     * that is not a row is ignored. The list is changed in place.
     */
    static void orderRows(List<LauncherStore.Row> rows, List<RowSpec> spec) {
        List<Integer> slots = new ArrayList<>();
        Map<String, LauncherStore.Row> byId = new HashMap<>();
        List<LauncherStore.Row> appRows = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            LauncherStore.Row r = rows.get(i);
            if (!"apps".equals(r.kind)) continue;
            slots.add(i);
            appRows.add(r);
            byId.put(r.id, r);
        }
        List<LauncherStore.Row> ordered = new ArrayList<>();
        for (RowSpec s : spec) {
            LauncherStore.Row r = byId.remove(s.id);
            if (r == null) continue;
            r.visible = s.visible;
            ordered.add(r);
        }
        for (LauncherStore.Row r : appRows) if (byId.containsKey(r.id)) ordered.add(r);
        for (int i = 0; i < slots.size(); i++) rows.set(slots.get(i), ordered.get(i));
    }

    /** A plain short text field, or null. */
    static String text(JsonObject o, String key, int max) {
        JsonElement e = o == null ? null : o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) return null;
        String s = e.getAsString();
        if (s.isEmpty() || s.length() > max) return null;
        for (int i = 0; i < s.length(); i++) if (Character.isISOControl(s.charAt(i))) return null;
        return s;
    }

    /** The bitrates a {@code quality} op may set, in kb/s: 0 (use the default) or one of the three choices. */
    static boolean validKbps(long kbps) {
        return kbps == 0 || kbps == StreamQuality.SMOOTH_KBPS || kbps == StreamQuality.BALANCED_KBPS
                || kbps == GameQuality.SHARP_KBPS;
    }

    /** The op's name, or null when it is not one of ours. */
    static String opOf(JsonObject data) {
        String op = text(data, "op", 20);
        if (op == null) return null;
        switch (op) {
            case "rows": case "unhide": case "backup": case "restore": case "update": case "quality":
                return op;
            default:
                return null;
        }
    }

    // ------------------------------------------------------------ doing it

    /** Runs one job on the TV; false when it was not understood. Fires the settings listeners and shares the result. */
    static boolean apply(Context c, JsonObject data) {
        String op = opOf(data);
        if (op == null) return false;
        boolean changed = false;
        switch (op) {
            case "rows": {
                List<RowSpec> spec = parseRows(data);
                if (spec.isEmpty()) return false;
                LauncherStore store = LauncherStore.load(c, false);
                orderRows(store.rows, spec);
                store.save();
                LauncherBackup.backupAsync(c);
                changed = true;
                break;
            }
            case "unhide": {
                String ref = text(data, "ref", REF_MAX);
                if (ref == null) return false;
                if ("game".equals(text(data, "kind", 10))) {
                    HiddenGames.unhide(c, ref);
                } else {
                    LauncherStore.load(c, false).showAgain(ref);
                }
                LauncherBackup.backupAsync(c);
                changed = true;
                break;
            }
            case "quality": {
                String key = text(data, "key", REF_MAX);
                JsonElement k = data.get("kbps");
                if (key == null || k == null || !k.isJsonPrimitive() || !k.getAsJsonPrimitive().isNumber()
                        || !validKbps(k.getAsLong())) return false;
                GameQuality.set(c, key, (int) k.getAsLong());
                changed = true;
                break;
            }
            case "backup":
                LauncherBackup.backupAsync(c);
                return true;
            case "restore":
                LauncherBackup.restoreAsync(c, ok -> {
                    TvSettings.notifyChanged();
                    WallSync.push(c);
                });
                return true;
            default: // update
                QuickPanelActions.installUpdate(c);
                return true;
        }
        if (changed) {
            TvSettings.notifyChanged();
            WallSync.push(c);
        }
        return true;
    }

    // ------------------------------------------------------------ what the TV shares back

    /** The rows, the hidden things and the games with their own quality, as the phone's page reads them. */
    static JsonObject shared(Context c) {
        JsonObject o = new JsonObject();
        LauncherStore store = LauncherStore.load(c, false);
        JsonArray rows = new JsonArray();
        for (LauncherStore.Row r : store.rows) {
            if (!"apps".equals(r.kind)) continue;
            JsonObject j = new JsonObject();
            j.addProperty("id", r.id);
            j.addProperty("title", LauncherStore.FAVORITES_ID.equals(r.id) ? FamilyRows.APPS_LABEL : r.title);
            j.addProperty("visible", r.visible);
            rows.add(j);
        }
        o.add("rows", rows);
        JsonArray hidden = new JsonArray();
        for (String pkg : new java.util.TreeSet<>(store.hidden)) {
            if (!store.apps.containsKey(pkg)) continue;
            hidden.add(hiddenEntry("app", pkg, store.label(pkg)));
        }
        // Hidden on this TV or on the PC, one line each, the same list the TV's Settings shows.
        for (HiddenGames.Row g : HiddenGames.merge(HiddenGames.all(c), pcHidden)) {
            hidden.add(hiddenEntry("game", g.key, g.title));
        }
        o.add("hidden", hidden);
        JsonArray perGame = new JsonArray();
        for (Map.Entry<String, Integer> g : GameQuality.all(c).entrySet()) {
            JsonObject j = new JsonObject();
            j.addProperty("key", g.getKey());
            j.addProperty("name", GameNames.name(c, g.getKey()));
            j.addProperty("kbps", g.getValue());
            perGame.add(j);
        }
        o.add("pergame", perGame);
        o.addProperty("version", KynthosUpdate.installedVersionName(c));
        return o;
    }

    private static JsonObject hiddenEntry(String kind, String ref, String name) {
        JsonObject j = new JsonObject();
        j.addProperty("kind", kind);
        j.addProperty("ref", ref);
        j.addProperty("name", name == null ? ref : name);
        return j;
    }
}
