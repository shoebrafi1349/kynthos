package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * What the phone remembers about the PC for when it does not answer (round 16, 2b and 2c): the time it
 * last answered, and the last game lists, so the Library and Home can show saved games dimmed. The
 * library copy is the same file the widgets keep, so both always agree.
 */
final class PcMemory {
    private static final Gson GSON = new Gson();
    private static final String PREFS = "kynthos_pc_seen";
    private static final String KEY_SEEN = "seen_ms";
    private static final String LIBRARY_FILE = "library";
    private static final String CONTINUE_FILE = "phone-continue";

    private PcMemory() {}

    /** The last play history, for "Pick for me" while the PC sleeps. */
    static void saveHistory(Context c, KynthosApi.History history) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("history", GSON.toJson(history)).apply();
    }

    /** The saved play history, or null when there is none. */
    static KynthosApi.History savedHistory(Context c) {
        try {
            return GSON.fromJson(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("history", null),
                    KynthosApi.History.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The PC just answered. */
    static void markSeen(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SEEN, System.currentTimeMillis()).apply();
    }

    /** When the PC last answered, in epoch milliseconds, or 0 when never. */
    static long seenMs(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.getLong(KEY_SEEN, 0);
    }

    /** "last seen 6:12 PM" in the device's own time zone, or empty. */
    static String lastSeenLine(Context c) {
        return KynthosPcState.lastSeen(seenMs(c), System.currentTimeMillis(), java.util.TimeZone.getDefault());
    }

    static void saveLibrary(Context c, List<KynthosApi.LibraryEntry> list) {
        save(c, LIBRARY_FILE, list);
    }

    /** The saved games, or an empty list. */
    static List<KynthosApi.LibraryEntry> savedLibrary(Context c) {
        return load(c, LIBRARY_FILE);
    }

    static void saveContinue(Context c, List<KynthosApi.LibraryEntry> list) {
        save(c, CONTINUE_FILE, list);
    }

    static List<KynthosApi.LibraryEntry> savedContinue(Context c) {
        return load(c, CONTINUE_FILE);
    }

    private static File file(Context c, String name) {
        File d = new File(c.getFilesDir(), "widget-cache");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return new File(d, name + ".json");
    }

    /** Written to a sibling first, so a failed write never leaves a broken file behind. */
    private static void save(Context c, String name, List<KynthosApi.LibraryEntry> list) {
        File f = file(c, name);
        File tmp = new File(f.getPath() + ".new");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(GSON.toJson(list).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            return; // only the offline copy is lost
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(f);
        }
    }

    private static List<KynthosApi.LibraryEntry> load(Context c, String name) {
        File f = file(c, name);
        if (!f.exists()) return new ArrayList<>();
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] out = new byte[(int) f.length()];
            int off = 0;
            for (int n; off < out.length && (n = in.read(out, off, out.length - off)) > 0; ) off += n;
            // Array type: R8 strips the generic signature a TypeToken<List<...>> needs.
            KynthosApi.LibraryEntry[] v = GSON.fromJson(new String(out, StandardCharsets.UTF_8), KynthosApi.LibraryEntry[].class);
            return v == null ? new ArrayList<>() : new ArrayList<>(java.util.Arrays.asList(v));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }
}
