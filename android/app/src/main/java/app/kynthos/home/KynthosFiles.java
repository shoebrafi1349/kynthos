package app.kynthos.home;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import androidx.core.app.NotificationCompat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * File sharing with the PC's shared folder (its location comes from the PC): sending phone files
 * and text there, and saving the PC's files into the phone's Downloads. A
 * notification shows progress, so big files can move while Kynthos is closed.
 */
final class KynthosFiles {
    private static final String CHANNEL = "kynthos_files";
    private static final long PROGRESS_STEP = 4L * 1024 * 1024;

    private KynthosFiles() {}

    interface Done {
        void finished(int ok, int failed, String lastError);
    }

    /** A file's name and size as the app that shared it reports them. */
    static String[] nameAndSize(Context c, Uri uri) {
        String name = null;
        long size = -1;
        try (Cursor cur = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                name = cur.getString(0);
                if (!cur.isNull(1)) size = cur.getLong(1);
            }
        } catch (Exception ignored) {
            // Some apps share without a name; one is made up below.
        }
        if (name == null || name.trim().isEmpty()) {
            String last = uri.getLastPathSegment();
            name = last != null && !last.contains("/") ? last : "Shared " + stamp();
        }
        return new String[]{clean(name), String.valueOf(size)};
    }

    /** Windows refuses some characters; they become spaces. */
    static String clean(String name) {
        String n = name.replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", " ").trim();
        while (n.startsWith(".")) n = n.substring(1);
        return n.isEmpty() ? "Shared " + stamp() : n;
    }

    static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US).format(new Date());
    }

    /** Sends files (and shared text, as a .txt) to the PC on a worker thread. */
    static void send(Activity a, KynthosApi api, List<Uri> uris, String text, Done done) {
        Context app = a.getApplicationContext();
        int id = (int) (System.currentTimeMillis() & 0xFFFFFF);
        new Thread(() -> {
            int ok = 0;
            int failed = 0;
            String error = null;
            int total = uris.size() + (text == null ? 0 : 1);
            int index = 0;
            for (Uri uri : uris) {
                index++;
                String[] ns = nameAndSize(app, uri);
                String name = ns[0];
                long size = Long.parseLong(ns[1]);
                String label = total > 1 ? index + " of " + total + ": " + name : name;
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("Could not read " + name);
                    long[] last = {0};
                    notify(app, id, "Sending to the PC", label, 0, size);
                    api.sendFile(name, in, size, done1 -> {
                        if (done1 - last[0] >= PROGRESS_STEP) {
                            last[0] = done1;
                            notify(app, id, "Sending to the PC", label, done1, size);
                        }
                    });
                    ok++;
                } catch (Exception e) {
                    failed++;
                    error = KynthosText.failureWords(e);
                }
            }
            if (text != null) {
                try {
                    byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    api.sendFile("Shared text " + stamp() + ".txt", new java.io.ByteArrayInputStream(bytes), bytes.length, null);
                    ok++;
                } catch (Exception e) {
                    failed++;
                    error = KynthosText.failureWords(e);
                }
            }
            String summary = failed == 0 ? (ok == 1 ? "1 item is in the shared folder on the PC" : ok + " items are in the shared folder on the PC")
                    : ok + " sent, " + failed + " failed";
            notifyDone(app, id, failed == 0 ? "Sent to the PC" : "Sending finished with errors", summary);
            int okFinal = ok;
            int failedFinal = failed;
            String errorFinal = error;
            a.runOnUiThread(() -> done.finished(okFinal, failedFinal, errorFinal));
        }, "kynthos-send").start();
    }

    /** Saves a PC file into the phone's Downloads folder. */
    static void receive(Activity a, KynthosApi api, KynthosApi.SharedFile file, Done done) {
        Context app = a.getApplicationContext();
        int id = (int) (System.currentTimeMillis() & 0xFFFFFF);
        new Thread(() -> {
            String error = null;
            Uri saved = null;
            try {
                notify(app, id, "Saving from the PC", file.name, 0, file.size_bytes);
                long[] last = {0};
                KynthosApi.Progress progress = d -> {
                    if (d - last[0] >= PROGRESS_STEP) {
                        last[0] = d;
                        notify(app, id, "Saving from the PC", file.name, d, file.size_bytes);
                    }
                };
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, file.name);
                    v.put(MediaStore.Downloads.IS_PENDING, 1);
                    saved = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (saved == null) throw new java.io.IOException("Downloads is not writable");
                    try (OutputStream out = app.getContentResolver().openOutputStream(saved)) {
                        api.receiveFile(file.name, out, progress);
                    }
                    ContentValues done1 = new ContentValues();
                    done1.put(MediaStore.Downloads.IS_PENDING, 0);
                    app.getContentResolver().update(saved, done1, null, null);
                } else {
                    File dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    File target = new File(dir, file.name);
                    try (OutputStream out = new FileOutputStream(target)) {
                        api.receiveFile(file.name, out, progress);
                    }
                }
            } catch (Exception e) {
                error = KynthosText.failureWords(e);
                if (saved != null) {
                    try { app.getContentResolver().delete(saved, null, null); } catch (Exception ignored) { }
                }
            }
            notifyDone(app, id, error == null ? "Saved to Downloads" : "Could not save", error == null ? file.name : error);
            String errorFinal = error;
            a.runOnUiThread(() -> done.finished(errorFinal == null ? 1 : 0, errorFinal == null ? 0 : 1, errorFinal));
        }, "kynthos-receive").start();
    }

    // ---------------------------------------------------------------- Notifications

    private static NotificationManager channel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "File sharing", NotificationManager.IMPORTANCE_LOW));
        }
        return nm;
    }

    private static void notify(Context c, int id, String title, String text, long done, long total) {
        NotificationManager nm = channel(c);
        if (nm == null) return;
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (total > 0) {
            b.setProgress(1000, (int) (done * 1000 / total), false);
        } else {
            b.setProgress(0, 0, true);
        }
        nm.notify(id, b.build());
    }

    private static void notifyDone(Context c, int id, String title, String text) {
        NotificationManager nm = channel(c);
        if (nm == null) return;
        nm.notify(id, new NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .build());
    }
}
