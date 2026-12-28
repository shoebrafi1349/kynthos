package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;

/**
 * The drawings kept on the TV (round 29, frames F and G): the newest few pictures from the phone's
 * Draw screen, as PNG files in the app's private files folder. The Sketchpad card on the home, the
 * board and the screensaver all read from here, so a drawing outlives the board, the phone leaving
 * and a restart. Newest first. At most {@link #KEEP} pictures; older ones are deleted on save.
 */
final class SketchStore {
    /** Pictures kept (the Wall Studio's sketch picker lists them). */
    static final int KEEP = 12;
    /** Size a picture is stored at: a 16:9 board, small enough for the TV's memory budget (about 2 MB decoded). */
    static final int WIDTH = 960;
    static final int HEIGHT = 540;

    private static final String DIR = "sketches";
    private static final String EXT = ".png";

    private SketchStore() {}

    /**
     * Who wants to see strokes as they arrive (the Sketchpad card, the in-app board, the screensaver).
     * The receiver publishes the picture so far; a listener runs on the thread that published, so a
     * view must post to its own UI thread. {@code drawing} is false once the phone has stopped.
     */
    interface Live {
        void onLive(Bitmap pictureSoFar, boolean drawing);
    }

    private static volatile Live live;
    private static volatile String drawer = "";

    /** The phone that is drawing now (its name from the hub), for the screensaver's pill; "" when not known. */
    static void noteDrawer(String name) {
        if (name != null && !name.isEmpty()) drawer = name;
    }

    /** The pill's words: "Diana is drawing", or "A phone is drawing" when the name is not known. */
    static String drawingText() {
        String d = drawer;
        return (d.isEmpty() ? "A phone" : d) + " is drawing";
    }

    /** One listener at a time is enough (the visible surface); pass null to stop listening. */
    static void setLive(Live listener) {
        live = listener;
    }

    /** Stops listening only if {@code listener} is still the one registered (a newer surface keeps its own). */
    static synchronized void clearLive(Live listener) {
        if (live == listener) live = null;
    }

    /** Called by the receiver as strokes arrive (throttled by the caller) and once more with {@code drawing} false. */
    static void publishLive(Bitmap pictureSoFar, boolean drawing) {
        Live l = live;
        if (l != null) l.onLive(pictureSoFar, drawing);
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), DIR);
        if (!d.isDirectory() && !d.mkdirs()) return d;
        return d;
    }

    /** Stores {@code picture} as the newest drawing and drops the oldest beyond {@link #KEEP}. Returns the file, or null on failure. */
    static File save(Context c, Bitmap picture, long nowMillis) {
        File d = dir(c);
        File out = new File(d, nowMillis + EXT);
        try (FileOutputStream os = new FileOutputStream(out)) {
            if (!picture.compress(Bitmap.CompressFormat.PNG, 100, os)) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                return null;
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete(); // a partial file would sort newest and hide the good pictures
            return null;
        }
        prune(d);
        WallSync.push(c); // phones see the new sketch (and its thumbnail goes up with the push)
        return out;
    }

    /** The id a layout's Sketch widget uses for a drawing: its file name without a path. */
    static String idOf(File f) {
        return f.getName();
    }

    /** The ids of the kept drawings, newest first. */
    static java.util.List<String> ids(Context c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (File f : list(c)) out.add(idOf(f));
        return out;
    }

    /** The drawing with this id, or null when it is gone (or the id is not a plain file name). */
    static File byId(Context c, String id) {
        if (id == null || id.contains("/") || id.contains("\\") || id.contains("..")) return null;
        File f = new File(dir(c), id);
        return f.isFile() ? f : null;
    }

    /** The kept drawings, newest first. */
    static File[] list(Context c) {
        File[] files = dir(c).listFiles((dir, name) -> name.endsWith(EXT));
        if (files == null) return new File[0];
        Arrays.sort(files, NEWEST_FIRST);
        return files.length > KEEP ? Arrays.copyOf(files, KEEP) : files;
    }

    /** The kept drawings without empty files and without copies of the same picture (the newest copy stays). */
    static File[] distinctList(Context c) {
        return distinct(list(c));
    }

    private static final java.util.Map<String, String> HASHES = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * {@code files} (newest first) without empty files and without a file whose bytes equal an earlier one's: the same
     * drawing sent twice would show as two identical thumbnails. Hashes are remembered per name, size and time.
     */
    static File[] distinct(File[] files) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.List<File> out = new java.util.ArrayList<>();
        for (File f : files) {
            if (f.length() <= 0) continue;
            String h = hashOf(f);
            if (h == null || seen.add(h)) out.add(f);
        }
        return out.toArray(new File[0]);
    }

    private static String hashOf(File f) {
        String k = f.getName() + "|" + f.length() + "|" + f.lastModified();
        String known = HASHES.get(k);
        if (known != null) return known;
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] buf = new byte[16 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            HASHES.put(k, sb.toString());
            return sb.toString();
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            return null;
        }
    }

    /** The newest drawing, or null when there is none. */
    static Bitmap last(Context c) {
        File[] files = list(c);
        return files.length == 0 ? null : load(files[0]);
    }

    /** Decodes one stored drawing, or null if the file is unreadable. */
    static Bitmap load(File f) {
        return BitmapFactory.decodeFile(f.getAbsolutePath());
    }

    /** When a stored drawing was saved (its file name is the save time in epoch milliseconds), or 0. */
    static long savedAt(File f) {
        String n = f.getName();
        if (!n.endsWith(EXT)) return 0L;
        try {
            return Long.parseLong(n.substring(0, n.length() - EXT.length()));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static void prune(File d) {
        File[] files = d.listFiles((dir, name) -> name.endsWith(EXT));
        if (files == null || files.length <= KEEP) return;
        Arrays.sort(files, NEWEST_FIRST);
        for (int i = KEEP; i < files.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    private static final Comparator<File> NEWEST_FIRST = (a, b) -> Long.compare(savedAt(b), savedAt(a));
}
