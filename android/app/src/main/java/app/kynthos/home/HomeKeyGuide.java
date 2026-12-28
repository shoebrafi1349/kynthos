package app.kynthos.home;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/**
 * round-13 screen 8: after an update Android may switch "restricted settings" back on for Kynthos,
 * which turns the Home button service off. When the service is not enabled and that app op is not
 * allowed, the TV launcher shows three plain steps, once per app start.
 */
final class HomeKeyGuide {
    private static final String OP_RESTRICTED = "android:access_restricted_settings";
    private static final int FIRST_API_WITH_OP = 33;

    private static boolean shownThisStart;

    private HomeKeyGuide() {}

    /** Pure rule: the guide is needed only when the service is off and restricted settings block it. */
    static boolean needed(boolean serviceEnabled, boolean restrictedSettingsAllowed) {
        return !serviceEnabled && !restrictedSettingsAllowed;
    }

    /** True when the app op is allowed, or cannot be asked (before Android 13 there is none). */
    static boolean restrictedSettingsAllowed(Context c) {
        if (Build.VERSION.SDK_INT < FIRST_API_WITH_OP) return true;
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return true;
            return ops.unsafeCheckOpNoThrow(OP_RESTRICTED, c.getApplicationInfo().uid, c.getPackageName())
                    == AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException e) {
            return true; // cannot tell: do not nag
        }
    }

    static boolean serviceEnabled(Context c) {
        String mine = c.getPackageName() + "/" + HomeKeyService.class.getName();
        String on = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return on != null && on.contains(mine);
    }

    /** Shows the guide on a TV when it is needed, at most once per app start. */
    static void maybeShow(Activity a) {
        if (shownThisStart || !KynthosTv.isTv(a)) return;
        if (!needed(serviceEnabled(a), restrictedSettingsAllowed(a))) return;
        shownThisStart = true;
        TvDialog.guide(a, "Home button",
                "The Home button needs one permission",
                "After an update, Android asks again before Kynthos can use your Home button. It takes about 20 seconds.",
                new String[][]{
                        {"Open Kynthos in the TV's app settings", "Press the button below; Android opens Kynthos's app page."},
                        {"On that page, choose \"Allow restricted settings\"", "If you can't see it, press OK on the app name first, then look again."},
                        {"Come back and choose \"Check again\"", "The Home button and the power-on screen then work."}},
                new String[]{"Open app settings", "Check again", "Later"},
                () -> openAppSettings(a),
                () -> {
                    if (!restrictedSettingsAllowed(a)) {
                        KynthosTasks.toast(a, "Still waiting for that permission");
                        return false;
                    }
                    HomeKeyEnable.ensureEnabledWithRetry(a);
                    return true;
                },
                () -> { });
    }

    private static void openAppSettings(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", a.getPackageName(), null)));
        } catch (RuntimeException e) {
            KynthosTasks.toast(a, "Could not open the app settings");
        }
    }
}
