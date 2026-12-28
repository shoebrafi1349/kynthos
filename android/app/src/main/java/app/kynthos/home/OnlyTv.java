package app.kynthos.home;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;

import androidx.core.content.pm.ShortcutManagerCompat;

/**
 * "Only TV" on the phone (round-23-phone-only-tv.html): one switch in Settings, no PIN. While it is
 * on, the app shows the TV remote, TV apps and the TV extras, and nothing about the PC, streaming,
 * downloads, library or Discover. Hiding has four layers, so there is no way round it:
 * <ol>
 *   <li>KynthosActivity (the launcher entry) hands over to her home at once.</li>
 *   <li>A guard on every activity of the app closes any screen not on the allowed list
 *       ({@link OnlyTvRules#isAllowedClass}): notification taps, old links, anything forgotten.</li>
 *   <li>The outside doors (share sheet, widgets, shortcuts, the tile, links, pairing) are switched
 *       off in Android while the mode is on, and back on when it is off.</li>
 *   <li>PC notifications and the Stay connected service are held back.</li>
 * </ol>
 */
public final class OnlyTv {
    private static final String PREFS = "kynthos_phone";
    private static final String KEY_ON = "only_tv";
    private static final String KEY_UPDATE_NOTICE = "only_tv_update_notice";

    private OnlyTv() {}

    static boolean isOn(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false);
    }

    /** The "App updates" switch Only TV keeps in Settings; on at first. */
    static boolean wantsUpdateNotice(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_UPDATE_NOTICE, true);
    }

    static void setWantsUpdateNotice(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_UPDATE_NOTICE, on).apply();
    }

    static Intent homeIntent(Context c) {
        return new Intent(c, OnlyTvActivity.class);
    }

    /** Switches the mode on: saves it, closes the doors, and reopens the app on her home. */
    static void enable(Activity a) {
        save(a, true);
        applyDoors(a, true);
        a.startActivity(homeIntent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        a.finish();
    }

    /** Switches the mode off: opens the doors again and reopens the app on the normal Home. */
    static void disable(Activity a) {
        save(a, false);
        applyDoors(a, false);
        a.startActivity(new Intent(a, KynthosActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        a.finish();
    }

    /** Written at once (not later) so the guard and the next screen see the new value. */
    private static void save(Context c, boolean on) {
        SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on);
        e.commit();
    }

    /** Layer 3 and 4: the outside doors, the launcher shortcuts, and the PC alert service. Safe to repeat. */
    static void applyDoors(Context c, boolean on) {
        PackageManager pm = c.getPackageManager();
        int state = on ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        for (String name : OnlyTvRules.OUTSIDE_ENTRIES) {
            try {
                pm.setComponentEnabledSetting(new ComponentName(c, name), state, PackageManager.DONT_KILL_APP);
            } catch (IllegalArgumentException ignored) {
                // A component this build does not have: nothing to switch.
            }
        }
        if (!on) return;
        try {
            ShortcutManagerCompat.removeAllDynamicShortcuts(c);
        } catch (Exception ignored) {
            // Shortcuts are a convenience; the shortcut door is closed above anyway.
        }
        c.stopService(new Intent(c, StayConnected.class));
    }

    // ---------------------------------------------------------------- The guard (layer 2)

    /** Called once from KynthosApplication. */
    public static void install(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity a, Bundle state) {
                guard(a);
            }

            @Override
            public void onActivityResumed(Activity a) {
                guard(a);
            }

            @Override
            public void onActivityStarted(Activity a) {
            }

            @Override
            public void onActivityPaused(Activity a) {
            }

            @Override
            public void onActivityStopped(Activity a) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity a, Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(Activity a) {
            }
        });
    }

    private static void guard(Activity a) {
        if (a.isFinishing() || !isOn(a) || KynthosTv.isTv(a)) return;
        if (OnlyTvRules.isAllowedClass(a.getClass().getName())) return;
        a.startActivity(homeIntent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        a.finish();
    }
}
