package app.kynthos.home;

import android.content.Context;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Backs the TV's home layout up to the PC and restores it (Settings, Apps and rows). The layout and the hidden-games
 * list travel together. The launcher and the phone's jobs (tv.op backup and restore) both use this, so there is one
 * way it is done.
 */
final class LauncherBackup {
    private static final String TAG = "LauncherBackup";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-launcher-backup");
        t.setDaemon(true);
        return t;
    });

    private LauncherBackup() {}

    /** The layout as saved on the PC: the store's JSON plus the hidden games (key to title). */
    static JSONObject build(Context c, LauncherStore store) {
        JSONObject layout = store.toJson();
        try {
            layout.put("hiddenGames", new JSONObject(HiddenGames.all(c)));
        } catch (JSONException ignored) {
            // The layout is still backed up without it.
        }
        return layout;
    }

    /** Saves the layout kept on this TV to the PC, in the background. */
    static void backupAsync(Context context) {
        Context c = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                KynthosConfig config = KynthosConfig.load(c);
                if (config == null) return;
                String json = build(c, LauncherStore.load(c, false)).toString();
                new KynthosApi(config).saveLauncherLayout(json);
            } catch (Exception e) {
                Log.w(TAG, "backup failed: " + e.getClass().getSimpleName());
            }
        });
    }

    /** Puts the PC's saved layout back, in the background; {@code done} runs on a worker thread with true when it did. */
    static void restoreAsync(Context context, java.util.function.Consumer<Boolean> done) {
        Context c = context.getApplicationContext();
        WORKER.execute(() -> {
            boolean ok = false;
            try {
                KynthosConfig config = KynthosConfig.load(c);
                com.google.gson.JsonObject saved = config == null ? null : new KynthosApi(config).launcherLayout();
                if (saved != null) ok = applyBackup(c, new JSONObject(saved.toString()));
            } catch (Exception e) {
                Log.w(TAG, "restore failed: " + e.getClass().getSimpleName());
            }
            if (done != null) done.accept(ok);
        });
    }

    /** Applies a backup to the layout and the hidden games. */
    static boolean applyBackup(Context c, JSONObject backup) throws JSONException {
        LauncherStore.load(c, false).restore(backup);
        JSONObject hiddenGames = backup.optJSONObject("hiddenGames");
        if (hiddenGames != null) {
            for (Iterator<String> it = hiddenGames.keys(); it.hasNext(); ) {
                String key = it.next();
                HiddenGames.hide(c, key, hiddenGames.optString(key, key));
            }
        }
        return true;
    }
}
