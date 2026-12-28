package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Every sketch this phone sent to the TV (round 53: "the phone has all the histories saved and
 * can choose from it"). Each is kept in the app's private files as the drawing's batches (so it can be sent
 * again exactly), its background choice and a small picture for the grid. Newest first; at most {@link #KEEP}.
 * Also remembers which one is on the TV now and the phone's show setting, for the Sketches screen.
 */
final class SketchHistory {
    static final int KEEP = 60;
    private static final String DIR = "sketch-history";
    private static final String PREFS = "kynthos_sketch_phone";
    private static final Gson GSON = new Gson();

    /** One saved sketch. */
    static final class Entry {
        long id;
        String bg;
        String bgTitle;
        List<String> batches = new ArrayList<>();
        /** True for a picture the person chose ("Show a picture"): no strokes, the photo is kept as a .jpg. */
        boolean photo;

        File jpeg(Context c) {
            return new File(dir(c), id + ".jpg");
        }

        File picture(Context c) {
            return new File(dir(c), id + ".png");
        }
    }

    private SketchHistory() {}

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), DIR);
        if (!d.isDirectory() && !d.mkdirs()) return d;
        return d;
    }

    /** Saves a drawing as the newest sketch; returns its id, or 0 when nothing could be written. */
    static long save(Context c, List<String> batches, String bg, String bgTitle, Bitmap thumbnail) {
        if (batches == null || batches.isEmpty()) return 0L;
        Entry e = new Entry();
        e.id = System.currentTimeMillis();
        e.bg = bg;
        e.bgTitle = bgTitle;
        e.batches = new ArrayList<>(batches);
        File d = dir(c);
        try (FileOutputStream out = new FileOutputStream(new File(d, e.id + ".json"))) {
            out.write(GSON.toJson(e).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            return 0L;
        }
        if (thumbnail != null) {
            try (FileOutputStream out = new FileOutputStream(e.picture(c))) {
                thumbnail.compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (IOException ex) {
                // The grid shows a plain card without its picture; the drawing itself is kept.
            }
        }
        prune(d);
        return e.id;
    }

    /** Saves a chosen picture as the newest sketch (its JPEG and a small thumbnail); returns its id, or 0 on failure. */
    static long savePicture(Context c, byte[] jpeg) {
        if (jpeg == null || jpeg.length == 0) return 0L;
        Entry e = new Entry();
        e.id = System.currentTimeMillis();
        e.photo = true;
        File d = dir(c);
        try (FileOutputStream out = new FileOutputStream(e.jpeg(c))) {
            out.write(jpeg);
        } catch (IOException ex) {
            return 0L;
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = 4;
        Bitmap thumb = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
        if (thumb != null) {
            try (FileOutputStream out = new FileOutputStream(e.picture(c))) {
                thumb.compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (IOException ex) {
                // The grid shows a plain card; the picture itself is kept.
            }
            thumb.recycle();
        }
        try (FileOutputStream out = new FileOutputStream(new File(d, e.id + ".json"))) {
            out.write(GSON.toJson(e).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            return 0L;
        }
        prune(d);
        return e.id;
    }

    /** The kept JPEG of a chosen picture, or null when it is gone. */
    static byte[] pictureBytes(Context c, Entry e) {
        File f = e.jpeg(c);
        if (!f.isFile()) return null;
        try {
            return java.nio.file.Files.readAllBytes(f.toPath());
        } catch (IOException ex) {
            return null;
        }
    }

    /** All saved sketches, newest first. Slow (reads files): call it off the main thread. */
    static List<Entry> all(Context c) {
        File[] files = dir(c).listFiles((dir, name) -> name.endsWith(".json"));
        List<Entry> out = new ArrayList<>();
        if (files == null) return out;
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        for (File f : files) {
            try {
                Entry e = GSON.fromJson(read(f), Entry.class);
                if (e != null && (e.photo || (e.batches != null && !e.batches.isEmpty()))) out.add(e);
            } catch (IOException | JsonSyntaxException ex) {
                // A broken file is skipped; the rest still show.
            }
        }
        return out;
    }

    private static String read(File f) throws IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    static Bitmap picture(Context c, Entry e) {
        File f = e.picture(c);
        return f.isFile() ? BitmapFactory.decodeFile(f.getAbsolutePath()) : null;
    }

    static void delete(Context c, Entry e) {
        //noinspection ResultOfMethodCallIgnored
        new File(dir(c), e.id + ".json").delete();
        //noinspection ResultOfMethodCallIgnored
        e.picture(c).delete();
        //noinspection ResultOfMethodCallIgnored
        e.jpeg(c).delete();
    }

    private static void prune(File d) {
        File[] files = d.listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null || files.length <= KEEP) return;
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        for (int i = KEEP; i < files.length; i++) {
            String stem = files[i].getName().replace(".json", "");
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
            //noinspection ResultOfMethodCallIgnored
            new File(d, stem + ".png").delete();
            //noinspection ResultOfMethodCallIgnored
            new File(d, stem + ".jpg").delete();
        }
    }

    // ---- what the TV shows, as this phone last set it ----

    static long onTv(Context c) {
        return prefs(c).getLong("on_tv", 0L);
    }

    static void setOnTv(Context c, long id) {
        prefs(c).edit().putLong("on_tv", id).apply();
    }

    static SketchShow show(Context c) {
        SharedPreferences p = prefs(c);
        return SketchShow.of(p.getString("mode", SketchShow.ALWAYS), p.getLong("from", 0), p.getLong("until", 0));
    }

    static void setShow(Context c, SketchShow s) {
        prefs(c).edit().putString("mode", s.mode).putLong("from", s.from).putLong("until", s.until).apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
