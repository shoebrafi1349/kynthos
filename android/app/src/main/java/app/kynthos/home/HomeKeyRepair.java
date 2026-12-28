package app.kynthos.home;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityManager;

import java.util.ArrayList;
import java.util.List;

/**
 * After an app update Android can kill the Home-key accessibility service mid-start and list it under
 * "Crashed services". It stays in enabled_accessibility_services but never runs. This switches only our
 * entry off and on again (other services stay as they are). Needs WRITE_SECURE_SETTINGS; without it
 * nothing happens and that is logged once. TV flavor only.
 */
final class HomeKeyRepair {
    private static final String TAG = "HomeKeyRepair";
    /** Time for the system to finish (and fail) its own start attempt after an update. */
    static final long SETTLE_MS = 8000;
    private static boolean loggedNoPermission;

    private HomeKeyRepair() {}

    /** The colon-separated list without our component; other entries untouched, null/empty give "". */
    static String withoutService(String current, String component) {
        if (current == null || current.isEmpty()) return "";
        List<String> keep = new ArrayList<>();
        for (String s : current.split(":")) {
            if (!s.isEmpty() && !s.equals(component)) keep.add(s);
        }
        return String.join(":", keep);
    }

    /** Fires after an update on a TV, waits for the system to finish its own attempt, then repairs. */
    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (!KynthosTv.isTv(c)) return;
            final Context app = c.getApplicationContext();
            final PendingResult pending = goAsync();
            // One background thread does the wait and the whole repair, and the receiver stays alive until the
            // service is back in the list. (2026-11-13: the re-add was posted for later, the receiver finished
            // first, the process was stopped and the TV was left with no Home-key service at all.)
            new Thread(() -> {
                try {
                    Thread.sleep(SETTLE_MS);
                    repairIfStuck(app, null);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    pending.finish();
                }
            }, "HomeKeyRepair").start();
        }
    }

    private static boolean isServiceRunning(Context c, String mine) {
        if (HomeKeyService.isRunning()) return true;
        AccessibilityManager am = (AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
        if (am == null) return false;
        for (AccessibilityServiceInfo i : am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (mine.equals(i.getId())) return true;
        }
        return false;
    }

    /** Switches our entry off and on when it is listed but not running. {@code onDone} may be null. */
    static void repairIfStuck(Context c, Runnable onDone) {
        final Context app = c.getApplicationContext();
        if (!KynthosTv.isTv(app)) return;
        if (app.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                != PackageManager.PERMISSION_GRANTED) {
            if (!loggedNoPermission) {
                loggedNoPermission = true;
                Log.i(TAG, "WRITE_SECURE_SETTINGS not granted: Home-key service not repaired");
            }
            return;
        }
        final String key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
        final String mine = app.getPackageName() + "/" + HomeKeyService.class.getName();
        try {
            final String on = Settings.Secure.getString(app.getContentResolver(), key);
            if (HomeKeyEnable.projectivyOwnsHome(on) || isServiceRunning(app, mine)) return;
            if (!HomeKeyEnable.isListed(on, mine)) {
                // Seen on the TV 2026-11-13: an app update removes the service from the list outright. Kynthos is the
                // TV's home and always needs it, so simply add it back.
                Settings.Secure.putString(app.getContentResolver(), key, HomeKeyEnable.withService(on, mine));
                Settings.Secure.putInt(app.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                Log.i(TAG, "Home-key service was off after an update: turned back on");
                if (onDone != null) onDone.run();
                return;
            }
            Settings.Secure.putString(app.getContentResolver(), key, withoutService(on, mine));
            try {
                Thread.sleep(HomeKeyEnable.REBIND_GAP_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                // Always put it back, even if the wait was cut short: never leave the TV without the service.
                String now = Settings.Secure.getString(app.getContentResolver(), key);
                Settings.Secure.putString(app.getContentResolver(), key, HomeKeyEnable.withService(now, mine));
                Settings.Secure.putInt(app.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                Log.i(TAG, "Home-key service re-enabled after it was found stopped");
                if (onDone != null) onDone.run();
            }
        } catch (SecurityException e) {
            Log.w(TAG, "permission revoked during repair");
        }
    }
}
