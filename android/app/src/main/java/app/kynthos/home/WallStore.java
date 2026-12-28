package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Keeps the Family wall on the TV (round 58): one JSON file in the app's private files folder, plus the
 * album's pictures in a folder beside it. Changes are written to a {@code .new} sibling first and swapped in,
 * so a power cut never leaves half a wall. One process, so a lock and a static listener are enough (as
 * SketchVisibility). The File-based methods take no Context so they run in plain unit tests.
 */
final class WallStore {
    private static final String FILE = "family-wall.json";
    private static final String ALBUM_DIR = "wall-album";
    private static final Object LOCK = new Object();
    private static volatile Runnable listener;

    private WallStore() {}

    static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    static File albumDir(Context c) {
        File d = new File(c.getFilesDir(), ALBUM_DIR);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    static KynthosWall load(Context c) {
        return load(file(c));
    }

    /** The stored wall, or an empty one when the file is missing or unreadable. */
    static KynthosWall load(File f) {
        synchronized (LOCK) {
            try {
                if (!f.isFile()) return KynthosWall.empty();
                return KynthosWall.fromJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException e) {
                return KynthosWall.empty();
            }
        }
    }

    /** Applies one phone message and saves the result; returns the new wall (the old one if nothing changed). */
    static KynthosWall apply(Context c, String kind, com.google.gson.JsonObject data, long nowMs) {
        if (KynthosWall.LAYOUT_PREVIEW.equals(kind)) {
            // A live preview from the Wall Studio: held in memory, the saved wall is not touched.
            boolean wasShowing = LayoutPreview.current(nowMs) != null;
            LayoutPreview.set(KynthosLayout.parse(data), nowMs);
            notifyListener();
            // Phones see "previewing" start at once, and "Preview ended" when it runs out (round 67).
            if (!wasShowing) WallSync.push(c);
            LayoutPreview.scheduleEnd(c);
            return load(file(c));
        }
        if (TvOps.KIND.equals(kind)) {
            TvOps.apply(c, data);
            notifyListener();
            return load(file(c));
        }
        if (KynthosWall.TV_SETTINGS_SET.equals(kind)) {
            TvSettings.apply(c, data);
            WallSync.push(c); // phones read the new values back through the shared wall
            notifyListener();
            return load(file(c));
        }
        if (LayoutUndo.KIND.equals(kind)) return undoLayout(c, nowMs);
        if (KynthosWall.LAYOUT_SET.equals(kind)) LayoutPreview.clear();
        KynthosWall before = load(file(c));
        KynthosWall next = apply(file(c), kind, data, nowMs);
        if (next != before && LayoutRemoval.isRemoval(kind)) next = tidyAfterRemoval(c, kind, data, before, next);
        if (KynthosWall.LAYOUT_SET.equals(kind)) {
            // A template carries index references; give them the photos, notes, sketches and games they point at now.
            if (LayoutMigrate.run(c)) next = load(file(c));
        }
        // Every change goes out, also a preview that just ended with this save (the phone's "Saved" waits for it).
        if (next != before || KynthosWall.LAYOUT_SET.equals(kind)) WallSync.push(c);
        notifyListener();
        return next;
    }

    /**
     * After a note, date or photo was removed (round 68): the layout is fixed the same way the phone's Studio does
     * ({@link LayoutRemoval}), so a phone that sends only the remove still leaves a sane wall; a removed photo's
     * picture file leaves the album folder when no album entry or pinned card still uses it.
     */
    private static KynthosWall tidyAfterRemoval(Context c, String kind, com.google.gson.JsonObject data, KynthosWall before,
                                            KynthosWall next) {
        if (LayoutRemoval.ALBUM_REMOVE.equals(kind)) deleteUnusedPicture(albumDir(c), next, data);
        LayoutRemoval.Result fixed = LayoutRemoval.afterEvent(kind, data, before, next.layout);
        if (fixed.layout == next.layout) return next;
        synchronized (LOCK) {
            KynthosWall now = load(file(c));
            KynthosWall upd = now.withLayout(fixed.layout, now.settings.style);
            if (upd != now) save(file(c), upd);
            return upd;
        }
    }

    /** Deletes the picture of a removed album photo; the names are checked so nothing outside the folder can go. */
    static boolean deleteUnusedPicture(File dir, KynthosWall wall, com.google.gson.JsonObject data) {
        com.google.gson.JsonElement e = data.get("ref");
        String ref = e != null && e.isJsonPrimitive() ? KynthosWall.safeRef(e.getAsString()) : null;
        if (ref == null || ref.charAt(0) == '.' || wall.hasPhoto(ref)) return false;
        for (KynthosWall.Pin p : wall.pins) if ("photo".equals(p.kind) && p.ref.equals(ref)) return false;
        File f = new File(dir, ref);
        return f.isFile() && f.delete();
    }

    /** Puts back the layout "Start from" replaced, when that was less than ten minutes ago; otherwise nothing. */
    private static KynthosWall undoLayout(Context c, long nowMs) {
        LayoutUndo.Saved s = LayoutUndo.take(c, nowMs);
        LayoutPreview.clear();
        KynthosWall before = load(file(c));
        if (s == null) {
            WallSync.push(c); // the phone's Undo reads "nothing to undo" from the snapshot
            return before;
        }
        KynthosWall next;
        synchronized (LOCK) {
            next = before.withLayoutAndStyle(s.layout, s.style);
            if (next != before) save(file(c), next);
        }
        WallSync.push(c);
        notifyListener();
        return next;
    }

    /** Saves {@code layout} as the wall's layout without touching the template name or anything else. */
    static void saveLayoutOnly(Context c, KynthosLayout layout) {
        synchronized (LOCK) {
            KynthosWall now = load(file(c));
            KynthosWall next = now.withLayoutKeepingStyle(layout);
            if (next != now) save(file(c), next);
        }
        WallSync.push(c);
        notifyListener();
    }

    /**
     * Writes the snapped, cleaned wall back once after an update (round 67): dim values that were 15 or 11 become
     * their 10 percent steps and the dead saver keys disappear from the file. Safe to call at every start.
     */
    static void tidyOnce(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("kynthos_tv", Context.MODE_PRIVATE);
        if (p.getBoolean("wall_tidied_r67", false)) return;
        synchronized (LOCK) {
            File f = file(c);
            if (f.isFile()) save(f, load(f));
        }
        p.edit().putBoolean("wall_tidied_r67", true).apply();
    }

    /** The model code and name last relabelled, so each new event from the same phone does not reread the file. */
    private static String lastRenamed = "";

    /**
     * When an event carries both the phone's model code ({@code by}, "SM-S928B") and the name the PC knows it by
     * ({@code from}), relabels older notes and photos that still show the code (round 69). Once per pair.
     */
    static void learnName(Context c, com.google.gson.JsonObject data, String from) {
        if (data == null || from == null || from.trim().isEmpty() || !data.has("by") || !data.get("by").isJsonPrimitive()) {
            return;
        }
        String code = data.get("by").getAsString();
        String pair = code + "\n" + from.trim();
        if (code.isEmpty() || code.equals(from.trim()) || pair.equals(lastRenamed)) return;
        lastRenamed = pair;
        boolean changed;
        synchronized (LOCK) {
            File f = file(c);
            KynthosWall now = load(f);
            KynthosWall next = now.renamedBy(code, from);
            changed = next != now && save(f, next);
        }
        if (changed) {
            WallSync.push(c);
            notifyListener();
        }
    }

    private static void notifyListener() {
        Runnable l = listener;
        if (l != null) new Handler(Looper.getMainLooper()).post(l);
    }

    /**
     * What phones read: the wall as stored plus the TV's settings as they are now (under {@code tv}), so the
     * phone's TV settings page shows the same values the TV does.
     */
    static com.google.gson.JsonObject sharedJson(Context c) {
        com.google.gson.JsonObject o = load(file(c)).toJson();
        o.add("tv", TvSettings.snapshot(c));
        WallSnapshot.addTo(c, o);
        return o;
    }

    static KynthosWall apply(File f, String kind, com.google.gson.JsonObject data, long nowMs) {
        synchronized (LOCK) {
            KynthosWall now = load(f);
            KynthosWall next = now.apply(kind, data, nowMs);
            if (next != now) save(f, next);
            return next;
        }
    }

    /** Writes the wall through a {@code .new} file; false when it could not be written (the old file stays). */
    static boolean save(File f, KynthosWall wall) {
        synchronized (LOCK) {
            File tmp = new File(f.getPath() + ".new");
            try (FileOutputStream os = new FileOutputStream(tmp)) {
                os.write(wall.toJson().toString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return false;
            }
            try {
                Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return true;
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return false;
            }
        }
    }

    static void setListener(Runnable l) {
        listener = l;
    }

    static void clearListener(Runnable l) {
        if (listener == l) listener = null;
    }
}
