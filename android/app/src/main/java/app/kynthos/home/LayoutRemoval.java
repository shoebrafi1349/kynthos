package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;

/**
 * What a layout does when something it points at is deleted (round 68). One rule, used by the TV when a
 * {@code wall.*.remove} arrives and by the phone's Wall Studio when it deletes: a note widget moves to the newest
 * remaining note, a photo widget to the first remaining album photo, a reminder to "next upcoming"; a widget with
 * nothing left to show is removed; slideshow picks and the background photo drop a deleted photo. Pure, so it is
 * tested on the laptop.
 */
final class LayoutRemoval {
    static final String NOTE_REMOVE = "wall.note.remove";
    static final String REMINDER_REMOVE = "wall.reminder.remove";
    static final String ALBUM_REMOVE = "wall.album.remove";
    private static final String[] POINTER_KEYS = {"noteId", "rem", "ref", "img", "pick", "note"};

    /** The layout after a removal and how many widgets moved on to something else or left the wall. */
    static final class Result {
        final KynthosLayout layout;
        final int moved;
        final int gone;

        Result(KynthosLayout layout, int moved, int gone) {
            this.layout = layout;
            this.moved = moved;
            this.gone = gone;
        }
    }

    private LayoutRemoval() {}

    /** True for the three events that delete something a layout can point at. */
    static boolean isRemoval(String kind) {
        return NOTE_REMOVE.equals(kind) || REMINDER_REMOVE.equals(kind) || ALBUM_REMOVE.equals(kind);
    }

    /**
     * The layout the TV keeps when {@code kind} arrives: {@code before} is the wall as it was before the event (its
     * notes and album give the old positions), {@code layout} the layout to fix.
     */
    static Result afterEvent(String kind, JsonObject data, KynthosWall before, KynthosLayout layout) {
        if (kind == null || data == null || layout == null) return new Result(layout, 0, 0);
        if (NOTE_REMOVE.equals(kind)) {
            List<Long> ids = new ArrayList<>();
            for (KynthosWall.Note n : before.notes) ids.add(n.id);
            return noteRemoved(layout, number(data, "id"), ids);
        }
        if (REMINDER_REMOVE.equals(kind)) {
            int left = 0;
            long id = number(data, "id");
            for (KynthosWall.Reminder r : before.reminders) if (r.id != id) left++;
            return reminderRemoved(layout, id, left);
        }
        if (ALBUM_REMOVE.equals(kind)) {
            JsonElement ref = data.get("ref");
            List<String> refs = new ArrayList<>();
            for (KynthosWall.Photo p : before.album) refs.add(p.ref);
            return photoRemoved(layout, ref != null && ref.isJsonPrimitive() ? ref.getAsString() : "", refs);
        }
        return new Result(layout, 0, 0);
    }

    private static long number(JsonObject d, String key) {
        JsonElement e = d.get(key);
        try {
            return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : -1;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    // ------------------------------------------------------------ notes

    /** {@code notesBefore}: the ids of the notes before the delete, in their list order (legacy widgets use it). */
    static Result noteRemoved(KynthosLayout layout, long id, List<Long> notesBefore) {
        long newest = -1;
        for (long n : notesBefore) if (n != id && n > newest) newest = n;
        List<KynthosLayout.Widget> out = new ArrayList<>();
        int moved = 0, gone = 0;
        boolean changed = false;
        for (KynthosLayout.Widget w : layout.widgets) {
            if (!"note".equals(w.type) || shownNote(w, notesBefore) != id) {
                out.add(w);
                continue;
            }
            changed = true;
            if (newest < 0) {
                gone++;
            } else {
                moved++;
                out.add(w.with("noteId", new JsonPrimitive(newest)));
            }
        }
        return changed ? new Result(layout.withWidgets(out), moved, gone) : new Result(layout, 0, 0);
    }

    /** The id of the note a Note widget shows: its {@code noteId}, else the note at the old {@code note} position. */
    private static long shownNote(KynthosLayout.Widget w, List<Long> notesBefore) {
        JsonElement e = w.extra.get("noteId");
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) return e.getAsLong();
        if (notesBefore.isEmpty()) return -1;
        return notesBefore.get(Math.floorMod(w.num("note", 0), notesBefore.size()));
    }

    // ------------------------------------------------------------ dates

    /** {@code remindersLeft}: how many dates are still on the wall after the delete. */
    static Result reminderRemoved(KynthosLayout layout, long id, int remindersLeft) {
        List<KynthosLayout.Widget> out = new ArrayList<>();
        int moved = 0, gone = 0;
        boolean changed = false;
        for (KynthosLayout.Widget w : layout.widgets) {
            JsonElement rem = w.extra.get("rem");
            boolean shows = "reminder".equals(w.type) && rem != null && rem.isJsonPrimitive()
                    && rem.getAsJsonPrimitive().isNumber() && rem.getAsLong() == id;
            if (!shows) {
                out.add(w);
                continue;
            }
            changed = true;
            if (remindersLeft <= 0) {
                gone++;
            } else {
                moved++;
                out.add(w.with("rem", new JsonPrimitive("next")));
            }
        }
        return changed ? new Result(layout.withWidgets(out), moved, gone) : new Result(layout, 0, 0);
    }

    // ------------------------------------------------------------ photos

    /** {@code albumBefore}: the album's refs before the delete, in order (the first one left is the next photo). */
    static Result photoRemoved(KynthosLayout layout, String ref, List<String> albumBefore) {
        String next = null;
        for (String r : albumBefore) {
            if (!r.equals(ref)) {
                next = r;
                break;
            }
        }
        List<KynthosLayout.Widget> out = new ArrayList<>();
        int moved = 0, gone = 0;
        for (KynthosLayout.Widget w : layout.widgets) {
            if ("photo".equals(w.type) && ref.equals(StudioLogic.photoRef(w, albumBefore))) {
                if (next == null) {
                    gone++;
                } else {
                    moved++;
                    out.add(w.with("ref", new JsonPrimitive(next)));
                }
            } else if ("slides".equals(w.type)) {
                out.add(dropPick(w, ref));
            } else {
                out.add(w);
            }
        }
        KynthosLayout fixed = layout.withWidgets(out);
        if (ref.equals(layout.bgPhoto)) fixed = fixed.withBgPhoto(next);
        boolean same = moved == 0 && gone == 0 && fixed.bgPhoto == layout.bgPhoto && sameWidgets(layout.widgets, out);
        return same ? new Result(layout, 0, 0) : new Result(fixed, moved, gone);
    }

    private static KynthosLayout.Widget dropPick(KynthosLayout.Widget w, String ref) {
        JsonElement pick = w.extra.get("pick");
        if (pick == null || !pick.isJsonArray()) return w;
        JsonArray kept = new JsonArray();
        boolean hit = false;
        for (JsonElement e : pick.getAsJsonArray()) {
            if (e.isJsonPrimitive() && ref.equals(e.getAsString())) hit = true;
            else kept.add(e);
        }
        return hit ? w.with("pick", kept) : w;
    }

    private static boolean sameWidgets(List<KynthosLayout.Widget> a, List<KynthosLayout.Widget> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (a.get(i) != b.get(i)) return false;
        return true;
    }

    // ------------------------------------------------------------ undo

    /**
     * The layout after Undo of a delete: {@code before} when nothing changed since ({@code current == after}); else
     * today's layout with each widget the delete dropped put back and each widget it moved pointed at its old item.
     */
    static KynthosLayout undo(KynthosLayout current, KynthosLayout before, KynthosLayout after) {
        if (current == after) return before;
        KynthosLayout out = current;
        for (KynthosLayout.Widget old : before.widgets) {
            KynthosLayout.Widget now = out.find(old.id);
            KynthosLayout.Widget kept = after.find(old.id);
            if (now == null) {
                if (kept == null) out = out.add(old);
            } else if (kept != null && kept != old) {
                out = out.replace(pointedLike(now, old));
            }
        }
        boolean deleteChangedBg = !java.util.Objects.equals(before.bgPhoto, after.bgPhoto);
        if (deleteChangedBg && java.util.Objects.equals(out.bgPhoto, after.bgPhoto)) out = out.withBgPhoto(before.bgPhoto);
        return out;
    }

    private static KynthosLayout.Widget pointedLike(KynthosLayout.Widget now, KynthosLayout.Widget old) {
        JsonObject extra = now.extra.deepCopy();
        for (String key : POINTER_KEYS) {
            if (old.extra.has(key)) extra.add(key, old.extra.get(key));
            else extra.remove(key);
        }
        return new KynthosLayout.Widget(now.id, now.type, now.x, now.y, now.w, now.h, now.font, now.color, now.op,
                now.shadow, now.tilt, extra);
    }

    // ------------------------------------------------------------ words

    /** Longest title shown inside the quotes of the notice, so the rest of the sentence is never cut off. */
    private static final int LABEL_MAX = 34;

    /**
     * The notice after a delete: {@code Deleted "Dinner at 8". 1 widget now shows the next one.} or
     * {@code ... 1 widget left the wall (nothing else to show).}. {@code label} is the title in quotes, or null for
     * a photo ("the photo").
     */
    static String noticeText(String label, int moved, int gone) {
        String what = label == null ? "the photo" : "\"" + shorten(label) + "\"";
        StringBuilder s = new StringBuilder("Deleted ").append(what).append('.');
        if (moved > 0) s.append(' ').append(moved).append(moved > 1 ? " widgets now show" : " widget now shows").append(" the next one.");
        if (gone > 0) s.append(' ').append(gone).append(gone > 1 ? " widgets left" : " widget left").append(" the wall (nothing else to show).");
        return s.toString();
    }

    private static String shorten(String label) {
        String t = label.replace('\n', ' ').trim();
        return t.length() > LABEL_MAX ? t.substring(0, LABEL_MAX - 1).trim() + "…" : t;
    }
}
