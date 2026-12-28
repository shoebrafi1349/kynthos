package app.kynthos.home;

import android.content.Context;
import android.util.AtomicFile;

import app.kynthos.stream.LimeLog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Saves each game's touch controls as one JSON file in app-private storage
 * (files/kynthos_touch/&lt;game&gt;.json). A missing or corrupt file gives the defaults, never a crash;
 * a save goes through AtomicFile, so a failed write cannot damage the old one.
 */
final class TouchStore {
    private static final String DIR = "kynthos_touch";
    private static final int MAX_NAME = 80;
    private static final long MAX_BYTES = 256 * 1024;

    private TouchStore() {}

    /** A file-safe name for a game key (the app's id on the host, or its name). */
    static String fileName(String gameKey) {
        String key = gameKey == null || gameKey.trim().isEmpty() ? "default" : gameKey.trim();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < key.length() && b.length() < MAX_NAME; i++) {
            char c = key.charAt(i);
            b.append(Character.isLetterOrDigit(c) && c < 128 || c == '-' || c == '_' ? c : '_');
        }
        // Keys that differ only in characters swapped for '_' must not share a file.
        return b + "-" + Integer.toHexString(key.hashCode()) + ".json";
    }

    private static File file(Context c, String gameKey) {
        return new File(new File(c.getFilesDir(), DIR), fileName(gameKey));
    }

    /** The keys of every game, when the person keeps one set for all of them. */
    private static final String EVERY_GAME = "every-game-keys";

    static boolean keysEverywhere(Context c) {
        return c.getSharedPreferences(DIR, Context.MODE_PRIVATE).getBoolean("keys_everywhere", false);
    }

    /** Turned on, {@code now}'s keys become everyone's; turned off, each game has its own again. */
    static void setKeysEverywhere(Context c, boolean on, TouchLayout now) {
        if (on) write(c, EVERY_GAME, TouchLayout.defaults().withKeysFrom(now));
        c.getSharedPreferences(DIR, Context.MODE_PRIVATE).edit().putBoolean("keys_everywhere", on).apply();
    }

    static TouchLayout load(Context c, String gameKey) {
        TouchLayout own = read(c, gameKey);
        return keysEverywhere(c) ? own.withKeysFrom(read(c, EVERY_GAME)) : own;
    }

    /** Returns false when the layout could not be written (the screen keeps the unsaved one). */
    static boolean save(Context c, String gameKey, TouchLayout layout) {
        if (!keysEverywhere(c)) return write(c, gameKey, layout);
        // The game's own keys stay as they were, for when one set for every game is turned off again.
        boolean shared = write(c, EVERY_GAME, TouchLayout.defaults().withKeysFrom(layout));
        return write(c, gameKey, layout.withKeysFrom(read(c, gameKey))) && shared;
    }

    private static TouchLayout read(Context c, String gameKey) {
        File f = file(c, gameKey);
        try {
            if (!f.isFile() || f.length() > MAX_BYTES) return TouchLayout.defaults();
            return TouchLayout.fromJson(new String(new AtomicFile(f).readFully(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            LimeLog.warning("Touch layout could not be read, using the defaults: " + e);
            return TouchLayout.defaults();
        }
    }

    private static boolean write(Context c, String gameKey, TouchLayout layout) {
        File f = file(c, gameKey);
        if (!f.getParentFile().isDirectory() && !f.getParentFile().mkdirs()) return false;
        AtomicFile atomic = new AtomicFile(f);
        FileOutputStream out = null;
        try {
            out = atomic.startWrite();
            out.write(layout.toJson().getBytes(StandardCharsets.UTF_8));
            atomic.finishWrite(out);
            return true;
        } catch (IOException | RuntimeException e) {
            LimeLog.warning("Touch layout could not be saved: " + e);
            if (out != null) atomic.failWrite(out);
            return false;
        }
    }
}
