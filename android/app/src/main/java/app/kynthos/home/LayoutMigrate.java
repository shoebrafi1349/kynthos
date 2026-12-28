package app.kynthos.home;

import android.content.Context;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;

/**
 * Round 67: widgets name their content (an album photo, a sketch, a sticky note, a game) by file name or id, never
 * by position, so adding a note or a photo no longer changes another widget. Layouts saved before that point at
 * content by index ({@code img}, {@code sk} as a number, {@code note}, {@code g}). {@link #migrate} rewrites those to
 * the item at that index <i>at the moment of migration</i> and drops the old key. A list that is still empty (no
 * album yet, no games known) leaves the old key alone, so the painter's index fallback keeps working and the next
 * run picks it up. Pure and idempotent; {@link #run} feeds it the TV's real lists.
 */
final class LayoutMigrate {
    private LayoutMigrate() {}

    /** What the indexes pointed into, each list in the order the old painter used (sketches newest first). */
    static final class Lookups {
        final List<String> album;
        final List<Long> noteIds;
        final List<String> sketchIds;
        final List<String> gameKeys;

        Lookups(List<String> album, List<Long> noteIds, List<String> sketchIds, List<String> gameKeys) {
            this.album = album;
            this.noteIds = noteIds;
            this.sketchIds = sketchIds;
            this.gameKeys = gameKeys;
        }
    }

    /** True when any widget still names content by index. */
    static boolean needs(KynthosLayout l) {
        for (KynthosLayout.Widget w : l.widgets) if (hasLegacy(w)) return true;
        return false;
    }

    private static boolean hasLegacy(KynthosLayout.Widget w) {
        switch (w.type) {
            case "photo": return w.extra.has("img");
            case "note": return w.extra.has("note");
            case "spot": return w.extra.has("g");
            case "sketch": {
                com.google.gson.JsonElement e = w.extra.get("sk");
                return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber();
            }
            default: return false;
        }
    }

    /** The layout with every index it can resolve rewritten as a ref or id; the same instance when nothing changed. */
    static KynthosLayout migrate(KynthosLayout l, Lookups lk) {
        List<KynthosLayout.Widget> out = new ArrayList<>();
        boolean changed = false;
        for (KynthosLayout.Widget w : l.widgets) {
            KynthosLayout.Widget n = migrateWidget(w, lk);
            if (n != w) changed = true;
            out.add(n);
        }
        return changed ? l.withWidgets(out) : l;
    }

    private static KynthosLayout.Widget migrateWidget(KynthosLayout.Widget w, Lookups lk) {
        JsonObject e = w.extra.deepCopy();
        boolean changed = false;
        switch (w.type) {
            case "photo": {
                if (!e.has("img") || lk.album.isEmpty()) break;
                if (!e.has("ref")) e.addProperty("ref", lk.album.get(Math.floorMod(w.num("img", 0), lk.album.size())));
                e.remove("img");
                changed = true;
                break;
            }
            case "note": {
                if (!e.has("note") || lk.noteIds.isEmpty()) break;
                if (!e.has("noteId")) e.addProperty("noteId", lk.noteIds.get(Math.floorMod(w.num("note", 0), lk.noteIds.size())));
                e.remove("note");
                changed = true;
                break;
            }
            case "sketch": {
                if (!hasLegacy(w) || lk.sketchIds.isEmpty()) break;
                e.add("sk", new JsonPrimitive(lk.sketchIds.get(Math.floorMod(w.num("sk", 0), lk.sketchIds.size()))));
                changed = true;
                break;
            }
            case "spot": {
                if (!e.has("g") || lk.gameKeys.isEmpty()) break;
                if (!e.has("game")) e.addProperty("game", lk.gameKeys.get(Math.floorMod(w.num("g", 0), lk.gameKeys.size())));
                e.remove("g");
                changed = true;
                break;
            }
            default:
                break;
        }
        if (!changed) return w;
        return new KynthosLayout.Widget(w.id, w.type, w.x, w.y, w.w, w.h, w.font, w.color, w.op, w.shadow, w.tilt, e);
    }

    // ------------------------------------------------------------ on the TV

    /**
     * Rewrites the saved wall's layout once the lists it points into are known. Safe to call often: it does nothing
     * when no widget uses an index (or the lists are still empty). Returns true when the wall was changed.
     */
    static boolean run(Context c) {
        KynthosWall wall = WallStore.load(c);
        if (!needs(wall.layout)) return false;
        List<String> album = new ArrayList<>();
        for (KynthosWall.Photo p : wall.album) album.add(p.ref);
        List<Long> noteIds = new ArrayList<>();
        for (KynthosWall.Note n : wall.notes) noteIds.add(n.id);
        Lookups lk = new Lookups(album, noteIds, SketchStore.ids(c), GameList.keys(c));
        KynthosLayout next = migrate(wall.layout, lk);
        if (next == wall.layout) return false;
        WallStore.saveLayoutOnly(c, next);
        return true;
    }
}
