package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The shared Family wall (round 58): notes, reminders and dates, pinned cards, the photo album and the
 * screensaver settings, as one immutable value. It lives on the TV (WallStore keeps it in a file), and every
 * phone reads and edits that one copy; each card remembers which phone put it there ({@code by}). All changes
 * return a new wall; every text is capped and cleaned the same way the PC's event channel does, so nothing a
 * phone sends can grow the file without limit.
 */
final class KynthosWall {
    static final int MAX_NOTES = 20;
    static final int MAX_REMINDERS = 20;
    static final int MAX_PINS = 12;
    static final int MAX_ALBUM = 30;
    static final int NOTE_MAX = 80;
    static final int TITLE_MAX = 40;
    static final int NAME_MAX = 30;
    static final int REF_MAX = 120;
    static final String DEFAULT_BY = "A phone";
    /** Round 65: a phone changes TV settings; the TV applies them through TvSettings. */
    static final String TV_SETTINGS_SET = "tv.settings.set";
    static final String LAYOUT_SET = "wall.layout.set";
    /** Round 65: a live preview of a layout; never stored, the TV shows it for a short while (LayoutPreview). */
    static final String LAYOUT_PREVIEW = "wall.layout.preview";

    static final class Note {
        final long id;
        final String text;
        final String by;
        final long at;

        Note(long id, String text, String by, long at) {
            this.id = id;
            this.text = text;
            this.by = by;
            this.at = at;
        }
    }

    /** A date to look forward to; {@code month} is 1 to 12. */
    static final class Reminder {
        final long id;
        final String title;
        final int year;
        final int month;
        final int day;
        final String by;

        Reminder(long id, String title, int year, int month, int day, String by) {
            this.id = id;
            this.title = title;
            this.year = year;
            this.month = month;
            this.day = day;
            this.by = by;
        }
    }

    /** A pinned picture card: {@code kind} is "sketch" or "photo", {@code ref} the saved file's name. */
    static final class Pin {
        final long id;
        final String kind;
        final String ref;
        final String by;
        final long at;

        Pin(long id, String kind, String ref, String by, long at) {
            this.id = id;
            this.kind = kind;
            this.ref = ref;
            this.by = by;
            this.at = at;
        }
    }

    /** One album photo (a file name in the TV's album folder), who added it and when (ms; 0 when not known). */
    static final class Photo {
        final String ref;
        final String by;
        final long at;

        Photo(String ref, String by) {
            this(ref, by, 0L);
        }

        Photo(String ref, String by, long at) {
            this.ref = ref;
            this.by = by;
            this.at = at;
        }
    }

    final List<Note> notes;
    final List<Reminder> reminders;
    final List<Pin> pins;
    final List<Photo> album;
    final ScreensaverSettings settings;
    /** Round 65: the free-form screensaver layout (widgets in boxes); old walls get the template of their style. */
    final KynthosLayout layout;
    /** Highest card id handed out, so ids are never reused after a delete. */
    final long lastId;

    private KynthosWall(List<Note> notes, List<Reminder> reminders, List<Pin> pins, List<Photo> album,
                    ScreensaverSettings settings, KynthosLayout layout, long lastId) {
        this.notes = Collections.unmodifiableList(notes);
        this.reminders = Collections.unmodifiableList(reminders);
        this.pins = Collections.unmodifiableList(pins);
        this.album = Collections.unmodifiableList(album);
        this.settings = settings;
        this.layout = layout;
        this.lastId = lastId;
    }

    static KynthosWall empty() {
        ScreensaverSettings d = ScreensaverSettings.defaults();
        return new KynthosWall(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                d, KynthosLayout.migrate(d.style), 0);
    }

    // ------------------------------------------------------------ changes

    /** Adds a note on top; null text (empty or only control characters) changes nothing. The oldest goes past the cap. */
    KynthosWall addNote(String text, String by, long nowMs) {
        String t = TvEventsLogic.capText(text, NOTE_MAX);
        if (t == null) return this;
        long id = lastId + 1;
        List<Note> next = new ArrayList<>(notes);
        next.add(0, new Note(id, t, name(by), nowMs));
        return new KynthosWall(trim(next, MAX_NOTES), reminders, pins, album, settings, layout, id);
    }

    /**
     * Changes the text of the note with this id and keeps its place, author and time (round 67). An unknown id or an
     * empty text changes nothing.
     */
    KynthosWall editNote(long id, String text) {
        String t = TvEventsLogic.capText(text, NOTE_MAX);
        if (t == null) return this;
        List<Note> next = new ArrayList<>();
        boolean hit = false;
        for (Note n : notes) {
            if (n.id == id && !n.text.equals(t)) {
                next.add(new Note(n.id, t, n.by, n.at));
                hit = true;
            } else {
                next.add(n);
            }
        }
        return hit ? new KynthosWall(next, reminders, pins, album, settings, layout, lastId) : this;
    }

    /**
     * Every note, date, pin and album photo whose author is {@code oldBy} (a phone's model code such as "SM-S928B")
     * now says {@code newBy} (the name the PC knows the phone by). Returns this wall when nothing matched.
     */
    KynthosWall renamedBy(String oldBy, String newBy) {
        if (oldBy == null || newBy == null || oldBy.isEmpty() || newBy.trim().isEmpty() || oldBy.equals(newBy.trim())) {
            return this;
        }
        String to = name(newBy);
        boolean[] hit = {false};
        List<Note> n2 = new ArrayList<>();
        for (Note n : notes) n2.add(oldBy.equals(n.by) ? mark(hit, new Note(n.id, n.text, to, n.at)) : n);
        List<Reminder> r2 = new ArrayList<>();
        for (Reminder r : reminders) {
            r2.add(oldBy.equals(r.by) ? mark(hit, new Reminder(r.id, r.title, r.year, r.month, r.day, to)) : r);
        }
        List<Pin> p2 = new ArrayList<>();
        for (Pin p : pins) p2.add(oldBy.equals(p.by) ? mark(hit, new Pin(p.id, p.kind, p.ref, to, p.at)) : p);
        List<Photo> a2 = new ArrayList<>();
        for (Photo p : album) a2.add(oldBy.equals(p.by) ? mark(hit, new Photo(p.ref, to, p.at)) : p);
        return hit[0] ? new KynthosWall(n2, r2, p2, a2, settings, layout, lastId) : this;
    }

    private static <T> T mark(boolean[] hit, T value) {
        hit[0] = true;
        return value;
    }

    /** The note with this id, or null. */
    Note noteById(long id) {
        for (Note n : notes) if (n.id == id) return n;
        return null;
    }

    KynthosWall removeNote(long id) {
        List<Note> next = new ArrayList<>();
        for (Note n : notes) if (n.id != id) next.add(n);
        return next.size() == notes.size() ? this : new KynthosWall(next, reminders, pins, album, settings, layout, lastId);
    }

    /** Adds a date; an impossible date or empty title changes nothing. Kept sorted soonest first. */
    KynthosWall addReminder(String title, int year, int month, int day, String by) {
        String t = TvEventsLogic.capText(title, TITLE_MAX);
        if (t == null || !validDate(year, month, day)) return this;
        long id = lastId + 1;
        List<Reminder> next = new ArrayList<>(reminders);
        next.add(new Reminder(id, t, year, month, day, name(by)));
        Collections.sort(next, (a, b) -> Integer.compare(a.year * 10000 + a.month * 100 + a.day,
                b.year * 10000 + b.month * 100 + b.day));
        if (next.size() > MAX_REMINDERS) {
            // The cap drops the date furthest away, never the one just added unless it is the furthest.
            next = new ArrayList<>(next.subList(0, MAX_REMINDERS));
        }
        return new KynthosWall(notes, next, pins, album, settings, layout, id);
    }

    KynthosWall removeReminder(long id) {
        List<Reminder> next = new ArrayList<>();
        for (Reminder r : reminders) if (r.id != id) next.add(r);
        return next.size() == reminders.size() ? this : new KynthosWall(notes, next, pins, album, settings, layout, lastId);
    }

    /** Pins a sketch or photo card (same card twice is ignored); the newest is first. */
    KynthosWall pin(String kind, String ref, String by, long nowMs) {
        String k = "sketch".equals(kind) || "photo".equals(kind) ? kind : null;
        String r = safeRef(ref);
        if (k == null || r == null) return this;
        for (Pin p : pins) if (p.kind.equals(k) && p.ref.equals(r)) return this;
        long id = lastId + 1;
        List<Pin> next = new ArrayList<>(pins);
        next.add(0, new Pin(id, k, r, name(by), nowMs));
        return new KynthosWall(notes, reminders, trim(next, MAX_PINS), album, settings, layout, id);
    }

    KynthosWall unpin(long id) {
        List<Pin> next = new ArrayList<>();
        for (Pin p : pins) if (p.id != id) next.add(p);
        return next.size() == pins.size() ? this : new KynthosWall(notes, reminders, next, album, settings, layout, lastId);
    }

    KynthosWall addPhoto(String ref, String by) {
        return addPhoto(ref, by, 0L);
    }

    KynthosWall addPhoto(String ref, String by, long nowMs) {
        String r = safeRef(ref);
        if (r == null) return this;
        for (Photo p : album) if (p.ref.equals(r)) return this;
        List<Photo> next = new ArrayList<>(album);
        next.add(new Photo(r, name(by), nowMs));
        while (next.size() > MAX_ALBUM) next.remove(0); // the oldest photo goes, never the one just added
        return new KynthosWall(notes, reminders, pins, next, settings, layout, lastId);
    }

    KynthosWall removePhoto(String ref) {
        List<Photo> next = new ArrayList<>();
        for (Photo p : album) if (!p.ref.equals(ref)) next.add(p);
        return next.size() == album.size() ? this : new KynthosWall(notes, reminders, pins, next, settings, layout, lastId);
    }

    KynthosWall withSettings(JsonObject data) {
        return new KynthosWall(notes, reminders, pins, album, settings.merge(data), layout, lastId);
    }

    /** Saves a layout; null (not a layout) changes nothing. {@code style} names its template, if it came from one. */
    KynthosWall withLayout(KynthosLayout next, String style) {
        if (next == null) return this;
        return new KynthosWall(notes, reminders, pins, album, settings.withStyle(styleFor(next, style)), next, lastId);
    }

    /**
     * What "Start from" says (round 67): the template the layout came from while it still has that template's shape,
     * "Custom" as soon as it does not (or no template is named).
     */
    static String styleFor(KynthosLayout layout, String from) {
        if (from != null && KynthosLayout.TEMPLATES.contains(from) && KynthosLayout.sameShape(layout, KynthosLayout.template(from))) {
            return from;
        }
        return ScreensaverSettings.CUSTOM;
    }

    /** The same wall with another layout and the style that went with it (Undo of "Start from"). */
    KynthosWall withLayoutAndStyle(KynthosLayout next, String style) {
        if (next == null) return this;
        return new KynthosWall(notes, reminders, pins, album, settings.withStyle(style), next, lastId);
    }

    /** The same wall with another layout; the template name and every setting stay as they are. */
    KynthosWall withLayoutKeepingStyle(KynthosLayout next) {
        if (next == null) return this;
        return new KynthosWall(notes, reminders, pins, album, settings, next, lastId);
    }

    /** Photos removed on the phone are also dropped from pins so no card points at a missing file. */
    boolean hasPhoto(String ref) {
        for (Photo p : album) if (p.ref.equals(ref)) return true;
        return false;
    }

    // ------------------------------------------------------------ events

    /**
     * Applies one phone message ({@code wall.*} or {@code screensaver.set}) and returns the new wall; anything
     * unknown or unreadable returns this wall unchanged. Data keys: note.add {text, by}, note.remove {id},
     * reminder.add {title, y, m, d, by}, reminder.remove {id}, pin {kind, ref, by}, unpin {id},
     * album.add {ref, by}, album.remove {ref}; screensaver.set takes the settings keys.
     */
    KynthosWall apply(String kind, JsonObject d, long nowMs) {
        if (kind == null || d == null) return this;
        switch (kind) {
            case "wall.note.add": return addNote(str(d, "text"), str(d, "by"), nowMs);
            case "wall.note.edit": return editNote(num(d, "id"), str(d, "text"));
            case "wall.note.remove": return removeNote(num(d, "id"));
            case "wall.reminder.add":
                return addReminder(str(d, "title"), (int) num(d, "y"), (int) num(d, "m"), (int) num(d, "d"), str(d, "by"));
            case "wall.reminder.remove": return removeReminder(num(d, "id"));
            case "wall.pin": return pin(str(d, "kind"), str(d, "ref"), str(d, "by"), nowMs);
            case "wall.unpin": return unpin(num(d, "id"));
            case "wall.album.add": return addPhoto(str(d, "ref"), str(d, "by"), nowMs);
            case "wall.album.remove": return removePhoto(str(d, "ref"));
            case "screensaver.set": return withSettings(d);
            case "wall.layout.set": {
                JsonElement fromEl = d.get("from");
                String from = fromEl != null && fromEl.isJsonPrimitive() ? fromEl.getAsString() : null;
                return withLayout(KynthosLayout.parse(d), from);
            }
            default: return this;
        }
    }

    /** True for the message kinds {@link #apply} understands. */
    static boolean isWallKind(String kind) {
        return kind != null && (kind.startsWith("wall.") || "screensaver.set".equals(kind) || TV_SETTINGS_SET.equals(kind) || TvOps.KIND.equals(kind));
    }

    // ------------------------------------------------------------ file form

    /** The wall as stored on the TV and as the phone reads it. */
    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("lastId", lastId);
        JsonArray n = new JsonArray();
        for (Note x : notes) {
            JsonObject j = new JsonObject();
            j.addProperty("id", x.id);
            j.addProperty("text", x.text);
            j.addProperty("by", x.by);
            j.addProperty("at", x.at);
            n.add(j);
        }
        o.add("notes", n);
        JsonArray r = new JsonArray();
        for (Reminder x : reminders) {
            JsonObject j = new JsonObject();
            j.addProperty("id", x.id);
            j.addProperty("title", x.title);
            j.addProperty("y", x.year);
            j.addProperty("m", x.month);
            j.addProperty("d", x.day);
            j.addProperty("by", x.by);
            r.add(j);
        }
        o.add("reminders", r);
        JsonArray p = new JsonArray();
        for (Pin x : pins) {
            JsonObject j = new JsonObject();
            j.addProperty("id", x.id);
            j.addProperty("kind", x.kind);
            j.addProperty("ref", x.ref);
            j.addProperty("by", x.by);
            j.addProperty("at", x.at);
            p.add(j);
        }
        o.add("pins", p);
        JsonArray a = new JsonArray();
        for (Photo x : album) {
            JsonObject j = new JsonObject();
            j.addProperty("ref", x.ref);
            j.addProperty("by", x.by);
            j.addProperty("at", x.at);
            a.add(j);
        }
        o.add("album", a);
        o.add("settings", settings.toJson());
        o.add("layout", layout.toJson());
        return o;
    }

    /** Reads a stored wall; an unreadable file gives an empty wall, bad items are skipped (all caps re-applied). */
    static KynthosWall fromJson(String json) {
        KynthosWall w = empty();
        if (json == null) return w;
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) return w;
            JsonObject o = root.getAsJsonObject();
            List<Note> notes = new ArrayList<>();
            List<Reminder> reminders = new ArrayList<>();
            List<Pin> pins = new ArrayList<>();
            List<Photo> album = new ArrayList<>();
            long last = num(o, "lastId");
            for (JsonObject j : items(o, "notes")) {
                String t = TvEventsLogic.capText(str(j, "text"), NOTE_MAX);
                if (t != null && notes.size() < MAX_NOTES) notes.add(new Note(num(j, "id"), t, name(str(j, "by")), num(j, "at")));
            }
            for (JsonObject j : items(o, "reminders")) {
                String t = TvEventsLogic.capText(str(j, "title"), TITLE_MAX);
                int y = (int) num(j, "y");
                int m = (int) num(j, "m");
                int d = (int) num(j, "d");
                if (t != null && validDate(y, m, d) && reminders.size() < MAX_REMINDERS) {
                    reminders.add(new Reminder(num(j, "id"), t, y, m, d, name(str(j, "by"))));
                }
            }
            for (JsonObject j : items(o, "pins")) {
                String k = str(j, "kind");
                String r = safeRef(str(j, "ref"));
                boolean kindOk = "sketch".equals(k) || "photo".equals(k);
                if (kindOk && r != null && pins.size() < MAX_PINS) pins.add(new Pin(num(j, "id"), k, r, name(str(j, "by")), num(j, "at")));
            }
            for (JsonObject j : items(o, "album")) {
                String r = safeRef(str(j, "ref"));
                if (r != null && album.size() < MAX_ALBUM) album.add(new Photo(r, name(str(j, "by")), num(j, "at")));
            }
            for (Note n : notes) last = Math.max(last, n.id);
            for (Reminder x : reminders) last = Math.max(last, x.id);
            for (Pin x : pins) last = Math.max(last, x.id);
            JsonElement s = o.get("settings");
            JsonObject sObj = s != null && s.isJsonObject() ? s.getAsJsonObject() : null;
            // The old musicAuto key becomes the music rule inside merge; dead style keys are ignored there.
            ScreensaverSettings settings = ScreensaverSettings.defaults().merge(sObj);
            KynthosLayout layout = null;
            JsonElement le = o.get("layout");
            if (le != null && le.isJsonObject()) layout = KynthosLayout.parse(le.getAsJsonObject());
            // An old wall has no layout: it gets the template of the style it had.
            if (layout == null) layout = KynthosLayout.migrate(settings.style);
            // A wall saved before round 67 that kept naming a template after the layout was changed says Custom now.
            if (KynthosLayout.TEMPLATES.contains(settings.style)
                    && !KynthosLayout.sameShape(layout, KynthosLayout.template(settings.style))) {
                settings = settings.withStyle(ScreensaverSettings.CUSTOM);
            }
            return new KynthosWall(notes, reminders, pins, album, settings, layout, last);
        } catch (RuntimeException e) {
            return w;
        }
    }

    // ------------------------------------------------------------ helpers

    /**
     * The reminder to show (round 67): the one with id {@code rem} when that is a number, else the next upcoming one
     * (today counts). Past dates are skipped unless {@code hidePast} is false, which falls back to the newest past one
     * when nothing is coming. Null when there is nothing to show. A reminder id that no longer exists acts like "next".
     */
    Reminder pickReminder(String rem, boolean hidePast, int ty, int tm, int td) {
        if (rem != null && !"next".equals(rem)) {
            try {
                long id = Long.parseLong(rem);
                for (Reminder r : reminders) if (r.id == id) return r;
            } catch (NumberFormatException ignored) {
                // falls through to "next"
            }
        }
        Reminder past = null;
        for (Reminder r : reminders) { // sorted soonest first
            int away = daysUntil(r, ty, tm, td);
            if (away >= 0) return r;
            past = r;
        }
        return hidePast ? null : past;
    }

    /** "in 3 days", "tomorrow", "today", or "3 days ago" for the days from {@code todayEpochDay} to the date. */
    static String countdown(int daysAway) {
        if (daysAway == 0) return "today";
        if (daysAway == 1) return "tomorrow";
        if (daysAway == -1) return "yesterday";
        return daysAway > 0 ? "in " + daysAway + " days" : (-daysAway) + " days ago";
    }

    /** Whole days from {@code (ty, tm, td)} to the reminder's date (negative when it has passed). */
    static int daysUntil(Reminder r, int ty, int tm, int td) {
        return (int) (epochDay(r.year, r.month, r.day) - epochDay(ty, tm, td));
    }

    /** Days since 1970-01-01 for a calendar date (civil-from-days algorithm; no time zone involved). */
    static long epochDay(int y, int m, int d) {
        int yy = m <= 2 ? y - 1 : y;
        long era = Math.floorDiv(yy, 400);
        long yoe = yy - era * 400;
        long doy = (153L * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    static boolean validDate(int y, int m, int d) {
        if (y < 2000 || y > 2100 || m < 1 || m > 12 || d < 1) return false;
        int[] days = {31, (y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)) ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
        return d <= days[m - 1];
    }

    /** A phone's name, capped and cleaned; "A phone" when missing. */
    static String name(String by) {
        String n = TvEventsLogic.capText(by, NAME_MAX);
        return n == null ? DEFAULT_BY : n;
    }

    /** A file name inside the TV's own folders: no path parts, no control characters; null when not usable. */
    static String safeRef(String ref) {
        String r = TvEventsLogic.capText(ref, REF_MAX);
        if (r == null || r.contains("/") || r.contains("\\") || r.contains("..")) return null;
        return r;
    }

    private static <T> List<T> trim(List<T> list, int max) {
        return list.size() > max ? new ArrayList<>(list.subList(0, max)) : list;
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static long num(JsonObject o, String k) {
        JsonElement e = o.get(k);
        try {
            return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : 0L;
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static List<JsonObject> items(JsonObject o, String k) {
        List<JsonObject> out = new ArrayList<>();
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonArray()) return out;
        for (JsonElement i : e.getAsJsonArray()) if (i.isJsonObject()) out.add(i.getAsJsonObject());
        return out;
    }
}
