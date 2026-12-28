package app.kynthos.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Kynthos updates itself from Kynthos: the PC keeps the newest Kynthos build, Kynthos
 * checks it now and then, and offers it with one tap. Android then shows its own
 * install screen. The PC keeps a phone APK and a TV APK, each per CPU type; a device asks for its own variant.
 */
final class KynthosUpdate {
    private static final String PREFS = "kynthos_update";
    private static final String LAST_CHECK = "last_check";
    private static final String APK_NAME = "kynthos-update.apk";

    private KynthosUpdate() {}

    static long installedVersionCode(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (Exception e) {
            return Long.MAX_VALUE; // unknown: never offer
        }
    }

    /** Which of the two apps this build is: the PC keeps one APK per variant and CPU type. */
    static String variant() {
        return app.kynthos.stream.BuildConfig.IS_TV ? "tv" : "phone";
    }

    /** The CPU type Android prefers on this device, e.g. "arm64-v8a". */
    static String abi() {
        return Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "arm64-v8a";
    }

    /** Checks quietly; shows the offer only when a newer build is waiting. */
    static void checkIfDue(Activity activity, KynthosApi api) {
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!UpdateRule.isCheckDue(now, prefs.getLong(LAST_CHECK, 0))) {
            return;
        }
        prefs.edit().putLong(LAST_CHECK, now).apply();
        new Thread(() -> {
            KynthosApi.KynthosLatest latest;
            try {
                latest = api.kynthosLatest(abi());
            } catch (Exception e) {
                return; // older Kynthos or offline: try again later
            }
            if (latest == null || !UpdateRule.shouldOffer(latest.version_code, installedVersionCode(activity),
                    UpdateRule.postponed())) {
                return;
            }
            activity.runOnUiThread(() -> offer(activity, api, latest));
        }, "kynthos-update-check").start();
    }

    private static void offer(Activity activity, KynthosApi api, KynthosApi.KynthosLatest latest) {
        if (activity.isFinishing()) return;
        if (KynthosTv.isTv(activity)) {
            // The TV's glass card (round-6-tv.html), not Android's grey dialog.
            TvDialog.offer(activity, "Update", "Kynthos " + latest.version_name + " is on the PC",
                    tvOfferBody(latest.size_bytes, latest.notes), "Later", "Update",
                    () -> skip(activity, latest), () -> download(activity, api, latest));
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle("Kynthos update available")
                .setMessage(phoneOfferMessage(latest.version_name, latest.size_bytes, latest.notes))
                .setPositiveButton("Update", (d, w) -> download(activity, api, latest))
                .setNegativeButton("Later", (d, w) -> skip(activity, latest))
                .show();
    }

    /** The TV card's text: "41 MB. notes". */
    static String tvOfferBody(long sizeBytes, String notes) {
        return String.format(Locale.US, "%.0f MB.%s", sizeBytes / 1048576.0, notes == null || notes.isEmpty() ? "" : " " + notes);
    }

    /** The phone dialog's text: "Version 1.2 (41 MB) is on the PC." and the notes after a blank line. */
    static String phoneOfferMessage(String versionName, long sizeBytes, String notes) {
        return String.format(Locale.US, "Version %s (%.0f MB) is on the PC.%s", versionName, sizeBytes / 1048576.0,
                notes == null || notes.isEmpty() ? "" : "\n\n" + notes);
    }

    /** True when the PC's build is newer than the installed one. */
    static boolean isNewerCode(long latestCode, long installedCode) {
        return latestCode > installedCode;
    }

    /** "Later": quiet until the app is started again, then asked once more (nothing is saved as skipped). */
    private static void skip(Context c, KynthosApi.KynthosLatest latest) {
        UpdateRule.postpone(latest.version_code);
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(LAST_CHECK, 0).apply();
    }

    /** What the PC has, for the PC tab's card. Null when the PC has no Kynthos build. */
    static void latest(Activity activity, KynthosApi api, KynthosTasks.Done<KynthosApi.KynthosLatest> done) {
        KynthosTasks.run(activity, () -> {
            try {
                return api.kynthosLatest(abi());
            } catch (KynthosApi.ApiException e) {
                return null;
            }
        }, done);
    }

    static boolean isNewer(Context c, KynthosApi.KynthosLatest latest) {
        return latest != null && isNewerCode(latest.version_code, installedVersionCode(c));
    }

    static String installedVersionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }

    /** "Update now" from the PC tab. */
    static void updateNow(Activity activity, KynthosApi api, KynthosApi.KynthosLatest latest) {
        download(activity, api, latest);
    }

    private static void download(Activity activity, KynthosApi api, KynthosApi.KynthosLatest latest) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            // Android asks once whether Kynthos may install updates.
            KynthosTasks.toast(activity, "Allow Kynthos to install updates, then tap Update again.");
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())));
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(LAST_CHECK, 0).apply();
            return;
        }
        if (running != null) {
            KynthosTasks.toast(activity, "The update is already downloading");
            return;
        }
        KynthosTasks.toast(activity, "Downloading the update...");
        // The app's context: the download and the install prompt outlive the screen that started them.
        Context app = activity.getApplicationContext();
        File apk = new File(app.getCacheDir(), APK_NAME);
        Progress p = new Progress(latest.version_name, latest.size_bytes);
        running = p;
        tell(p);
        new Thread(() -> {
            try {
                api.downloadKynthos(abi(), apk, p::bytes);
                UpdateVerify.verify(apk, latest.sha256);
                MAIN.post(() -> {
                    p.state = Progress.DONE;
                    running = null;
                    tell(p);
                    install(app, apk);
                });
            } catch (Exception e) {
                String why = KynthosText.failureWords(e);
                MAIN.post(() -> {
                    p.state = Progress.FAILED;
                    p.failed = why;
                    running = null;
                    if (!tell(p)) android.widget.Toast.makeText(app, why, android.widget.Toast.LENGTH_LONG).show();
                });
            }
        }, "kynthos-update-download").start();
    }

    private static void install(Context c, File apk) {
        Uri uri = FileProvider.getUriForFile(c, c.getPackageName() + ".fileprovider", apk);
        Intent i = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    // ---------------------------------------------------------------- Progress (round-6-tv.html D and Phone)

    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    /** How often listeners hear about new bytes. */
    private static final long TELL_EVERY_MS = 250;

    /** True when listeners should hear about progress again (at most every TELL_EVERY_MS). */
    static boolean tellDue(long nowMs, long toldAtMs) {
        return nowMs - toldAtMs >= TELL_EVERY_MS;
    }

    /** One download of Kynthos's own update: the TV's corner card and the phone's Downloads show it. */
    static final class Progress {
        static final int RUNNING = 0;
        static final int DONE = 1;
        static final int FAILED = 2;

        final String version;
        final long startedAt = android.os.SystemClock.elapsedRealtime();
        private final long expected;
        volatile long done;
        volatile long total;
        /** Set on the main thread. */
        int state = RUNNING;
        String failed;
        private long toldAt;

        Progress(String version, long expected) {
            this.version = version == null ? "" : version;
            this.expected = Math.max(0, expected);
        }

        /** From the download thread; listeners hear about it a few times a second. */
        void bytes(long soFar, long whole) {
            done = soFar;
            total = whole > 0 ? whole : expected;
            long now = android.os.SystemClock.elapsedRealtime();
            if (!tellDue(now, toldAt)) return;
            toldAt = now;
            MAIN.post(() -> {
                if (state == RUNNING) tell(this);
            });
        }

        /** 0 to 1. */
        double fraction() {
            return UpdateRule.fraction(done, total, expected);
        }

        /** "18 of 41 MB · about 20 s". */
        String line() {
            return UpdateRule.progressLine(done, total, expected, android.os.SystemClock.elapsedRealtime() - startedAt);
        }
    }

    interface Listener {
        /** On the main thread. True when the listener showed it where it can be seen now. */
        boolean onUpdateProgress(Progress p);
    }

    private static Progress running;
    /** Weak: a screen keeps its own listener in a field, and goes away with it. */
    private static final List<WeakReference<Listener>> LISTENERS = new ArrayList<>();

    /** The update downloading now, or null. */
    static Progress current() {
        return running;
    }

    static void listen(Listener l) {
        LISTENERS.add(new WeakReference<>(l));
    }

    private static boolean tell(Progress p) {
        boolean shown = false;
        for (int i = LISTENERS.size() - 1; i >= 0; i--) {
            Listener l = LISTENERS.get(i).get();
            if (l == null) LISTENERS.remove(i);
            else shown |= l.onUpdateProgress(p);
        }
        return shown;
    }
}
