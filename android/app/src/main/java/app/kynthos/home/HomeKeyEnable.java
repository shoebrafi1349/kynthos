package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;

/**
 * Keeps Kynthos's Home-button accessibility service switched on. Other apps
 * (Key Mapper) can rewrite the enabled-services list at boot and drop ours,
 * and the service cannot start itself, so Kynthos appends its own entry again
 * on boot, on app update and when the TV launcher opens. Needs
 * WRITE_SECURE_SETTINGS (granted once over adb); without it nothing happens.
 */
final class HomeKeyEnable {
    private static final String PROJECTIVY_PREFIX = "com.spocky.projengmenu/";
    private static final String PREFS = "kynthos_home_key";
    private static final String KEY_LAST_VERSION = "last_version_code";

    private HomeKeyEnable() {}

    /** Pure rule: whether this launch is after an app update. */
    static boolean isUpdate(long lastVersion, long currentVersion) {
        return lastVersion > 0 && currentVersion > lastVersion;
    }

    /**
     * The colon-separated enabled-services list with {@code component} added at
     * the end. Existing entries (other apps' services) are kept as they are;
     * if the component is already listed the list comes back unchanged.
     */
    static String withService(String current, String component) {
        if (current == null || current.isEmpty()) return component;
        for (String s : current.split(":")) {
            if (s.equals(component)) return current;
        }
        return current + ":" + component;
    }

    /** True when the list holds a Projectivy service: the user gave Home to it. */
    static boolean projectivyOwnsHome(String current) {
        return current != null && current.contains(PROJECTIVY_PREFIX);
    }

    /** Gap between blanking the list and writing it back, so the two writes are not merged. */
    static final long REBIND_GAP_MS = 500;

    /** True when the list holds {@code component} as a whole entry. */
    static boolean isListed(String current, String component) {
        if (current == null || current.isEmpty()) return false;
        for (String s : current.split(":")) {
            if (s.equals(component)) return true;
        }
        return false;
    }

    /**
     * Whether the enabled-services list must be written again: our entry is missing, or it is
     * listed but the service is not running (an update or a crash left it flagged dead).
     */
    static boolean needsRewrite(String current, String component, boolean serviceRunning) {
        return !isListed(current, component) || !serviceRunning;
    }

    /** The launcher checks on every return to Home; one check per minute is plenty (each waits 15 s, then may rebind). */
    static final long CHECK_EVERY_MS = 60_000;
    private static long lastScheduledMs = -CHECK_EVERY_MS;

    /** Whether a new check should be queued: none ran in the last {@link #CHECK_EVERY_MS}. */
    static boolean shouldSchedule(long lastMs, long nowMs) {
        return nowMs - lastMs >= CHECK_EVERY_MS;
    }

    /** How long the launcher waits for the service to start before it is treated as stuck. */
    static final long STUCK_AFTER_MS = 15000;

    /**
     * Whether the blank-and-rewrite rebind is justified: the entry is listed, the service is still
     * not running after {@link #STUCK_AFTER_MS}, and the user has not given Home to Projectivy.
     * A missing entry is not a rebind case (ensureEnabled adds it without blanking anything).
     */
    static boolean shouldRebind(String current, String component, boolean serviceRunning, long waitedMs) {
        // Not listed counts too: an app update can drop the service from the list (seen 2026-11-13).
        return !serviceRunning && waitedMs >= STUCK_AFTER_MS && !projectivyOwnsHome(current);
    }

    /**
     * Checks if this launch is the first launch after an app update, and if so,
     * re-enables or rejoins the Home-key service.
     */
    static void checkUpdateAndRejoin(Activity a) {
        if (!KynthosTv.isTv(a)) return;
        SharedPreferences p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long last = p.getLong(KEY_LAST_VERSION, -1);
        long current = KynthosUpdate.installedVersionCode(a);
        boolean updated = isUpdate(last, current);
        p.edit().putLong(KEY_LAST_VERSION, current).apply();

        if (updated || !HomeKeyService.isRunning()) {
            if (!HomeKeyGuide.restrictedSettingsAllowed(a)) {
                HomeKeyGuide.maybeShow(a);
            } else {
                AlertsJob.rebindHomeButton(a, () -> ensureEnabledWithRetry(a));
            }
        }
    }

    /**
     * Called once when the TV launcher starts: after {@link #STUCK_AFTER_MS} re-reads the setting and
     * the running flag, and only then rebinds if the service is still not running.
     */
    static void checkLaterAndRebind(Context c) {
        if (!KynthosTv.isTv(c)) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (!shouldSchedule(lastScheduledMs, now)) return;
        lastScheduledMs = now;
        final Context app = c.getApplicationContext();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try {
                String on = Settings.Secure.getString(app.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                String mine = app.getPackageName() + "/" + HomeKeyService.class.getName();
                if (shouldRebind(on, mine, HomeKeyService.isRunning(), STUCK_AFTER_MS)) {
                    // The repair waits between taking the service out and putting it back: not on the UI thread.
                    new Thread(() -> HomeKeyRepair.repairIfStuck(app, null), "HomeKeyRepair").start();
                }
            } catch (SecurityException ignored) {
                // Not granted on this device.
            }
        }, STUCK_AFTER_MS);
    }

    private static final long[] RETRY_DELAYS_MS = {1500, 5000, 15000};

    /**
     * Enables the service now and keeps trying a few times: right after the permission is allowed
     * Android can still undo the write for a moment.
     */
    static void ensureEnabledWithRetry(Context c) {
        Context app = c.getApplicationContext();
        ensureEnabled(app);
        android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        for (long delay : RETRY_DELAYS_MS) {
            h.postDelayed(() -> {
                if (!HomeKeyGuide.serviceEnabled(app)) ensureEnabled(app);
            }, delay);
        }
    }

    /** Re-enables the service on a TV when it is missing from the list. */
    static void ensureEnabled(Context c) {
        if (!KynthosTv.isTv(c)) return;
        if (c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                != PackageManager.PERMISSION_GRANTED) return;
        String key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
        String mine = c.getPackageName() + "/" + HomeKeyService.class.getName();
        try {
            String on = Settings.Secure.getString(c.getContentResolver(), key);
            if (projectivyOwnsHome(on)) return;
            String next = withService(on, mine);
            if (!next.equals(on)) {
                Settings.Secure.putString(c.getContentResolver(), key, next);
            }
            if (Settings.Secure.getInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            }
        } catch (SecurityException ignored) {
            // Permission revoked: the Home button stays with Google TV.
        }
    }
}
