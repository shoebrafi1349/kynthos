package app.kynthos.home;

import android.content.Context;
import android.net.Uri;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * Widgets keep working without the PC or the internet: the last game list,
 * history and PC status are saved after every good fetch, and each poster is
 * kept on the phone with the PC's version of it (ETag). While the PC answers,
 * a poster is only downloaded again when its art changed (the PC replies 304
 * otherwise); while it does not, widgets draw from what is saved. A game's
 * posters are deleted once it leaves the library.
 */
final class WidgetCache {
    private static final Gson GSON = new Gson();
    private static final Type LIBRARY = new TypeToken<List<KynthosApi.LibraryEntry>>() {}.getType();

    /** Set once per widget refresh: does the PC answer right now? */
    static volatile boolean pcReachable = true;

    private WidgetCache() {}

    /** Asks the PC once; when it does not answer, every widget draws from what is saved. */
    static void probe(KynthosApi api) {
        try {
            api.status();
            pcReachable = true;
        } catch (Exception e) {
            pcReachable = false;
        }
    }

    static List<KynthosApi.LibraryEntry> library(Context c, KynthosApi api) throws Exception {
        List<KynthosApi.LibraryEntry> fresh = null;
        if (pcReachable) {
            try {
                fresh = api.library();
            } catch (Exception ignored) {
                // Fall back to the saved list below.
            }
        }
        if (fresh != null) {
            save(c, "library", fresh);
            prunePosters(c, fresh);
            return fresh;
        }
        return load(c, "library", LIBRARY);
    }

    static KynthosApi.History history(Context c, KynthosApi api, int limit) throws Exception {
        return cached(c, "history-" + limit, () -> api.history(limit), KynthosApi.History.class);
    }

    static KynthosApi.Status status(Context c, KynthosApi api) throws Exception {
        KynthosApi.Status s = cached(c, "status", api::status, KynthosApi.Status.class);
        StreamProfile.remember(c, api.config(), s);
        return s;
    }

    private static <T> T cached(Context c, String name, Callable<T> call, Type type) throws Exception {
        if (pcReachable) {
            try {
                T v = call.call();
                save(c, name, v);
                return v;
            } catch (Exception e) {
                if (!file(c, name).exists()) throw e;
            }
        }
        return load(c, name, type);
    }

    // ---------------------------------------------------------------- Saved JSON

    /** Keeps the last good answer under `name`, for when the PC does not answer. */
    static void keep(Context c, String name, Object value) {
        save(c, name, value);
    }

    /** What was last kept under `name`, or null; never asks the PC. */
    static <T> T saved(Context c, String name, Type type) {
        try {
            return load(c, name, type);
        } catch (Exception e) {
            return null;
        }
    }

    static List<KynthosApi.LibraryEntry> savedLibrary(Context c) {
        return saved(c, "library", LIBRARY);
    }

    /** A poster's saved bytes, or null; never asks the PC. */
    static byte[] savedPoster(Context c, String url) {
        try {
            File f = posterFile(c, url);
            return f.exists() ? read(f) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "widget-cache");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static File file(Context c, String name) {
        return new File(dir(c), name + ".json");
    }

    private static void save(Context c, String name, Object value) {
        try {
            write(file(c, name), GSON.toJson(value).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // Only the offline copy is lost; the widget already has fresh data.
        }
    }

    private static <T> T load(Context c, String name, Type type) throws IOException {
        File f = file(c, name);
        if (!f.exists()) throw new IOException("Nothing saved yet");
        T v = GSON.fromJson(new String(read(f), StandardCharsets.UTF_8), type);
        if (v == null) throw new IOException("Saved copy unreadable");
        return v;
    }

    // ---------------------------------------------------------------- Posters

    private static File posterDir(Context c) {
        File d = new File(c.getFilesDir(), "widget-posters");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** "g<key hash>_<url hash>.img" for a game's art, so a game's posters can be found and removed. */
    private static File posterFile(Context c, String url) {
        String key = url.startsWith("/") ? Uri.parse(url).getQueryParameter("key") : null;
        String prefix = key == null ? "u" : "g" + hash(key);
        return new File(posterDir(c), prefix + "_" + hash(url) + ".img");
    }

    /**
     * The poster's bytes: the saved copy, refreshed from the PC only when the
     * PC is reachable and its art has changed.
     */
    static byte[] poster(Context c, KynthosApi api, String url, int widthPx) throws IOException {
        File f = posterFile(c, url);
        File tag = new File(f.getPath() + ".tag");
        if (pcReachable) {
            try {
                if (url.startsWith("/")) {
                    String held = f.exists() && tag.exists() ? new String(read(tag), StandardCharsets.UTF_8) : null;
                    KynthosApi.Art art = api.artIfChanged(url, held);
                    if (art.bytes != null) {
                        write(f, art.bytes);
                        if (art.tag != null) write(tag, art.tag.getBytes(StandardCharsets.UTF_8));
                        else //noinspection ResultOfMethodCallIgnored
                            tag.delete();
                    }
                } else {
                    write(f, api.image(url, widthPx));
                }
            } catch (IOException e) {
                if (!f.exists()) throw e;
                // Keep drawing the saved copy.
            }
        }
        if (!f.exists()) throw new IOException("No saved poster");
        return read(f);
    }

    /** Deletes the posters of games that are no longer in the library. */
    private static void prunePosters(Context c, List<KynthosApi.LibraryEntry> library) {
        Set<String> keep = new HashSet<>();
        for (KynthosApi.LibraryEntry g : library) {
            if (g.game_key != null) keep.add("g" + hash(g.game_key));
        }
        File[] files = posterDir(c).listFiles();
        if (files == null) return;
        for (File f : files) {
            String name = f.getName();
            if (!name.startsWith("g")) continue;
            int cut = name.indexOf('_');
            if (cut > 0 && !keep.contains(name.substring(0, cut))) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    // ---------------------------------------------------------------- Files

    /** FNV-1a, as hex: short, stable file names. */
    static String hash(String s) {
        long h = 0xcbf29ce484222325L;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x100000001b3L;
        }
        return String.format(Locale.US, "%016x", h);
    }

    /** Written to a sibling first, so a failed write never leaves a broken file behind. */
    private static void write(File f, byte[] data) throws IOException {
        File tmp = new File(f.getPath() + ".new");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            if (!tmp.renameTo(f)) throw new IOException("Could not save " + f.getName());
        }
    }

    private static byte[] read(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] out = new byte[(int) f.length()];
            int off = 0;
            for (int n; off < out.length && (n = in.read(out, off, out.length - off)) > 0; ) off += n;
            return out;
        }
    }
}
