package app.kynthos.home;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** Knows whether any Kynthos screen shows, and puts a newly chosen app icon on once none does. */
public final class AppVisible implements Application.ActivityLifecycleCallbacks {
    /** Long enough for the next screen of our own to start, so moving between screens never counts as leaving. */
    private static final long LEFT_AFTER_MS = 1500;
    private static int started;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable left;

    private AppVisible(Application app) {
        left = () -> {
            if (started == 0) KynthosLook.syncIcon(app);
        };
    }

    public static void install(Application app) {
        if (!KynthosTv.isTv(app)) app.registerActivityLifecycleCallbacks(new AppVisible(app));
    }

    static boolean now() {
        return started > 0;
    }

    @Override public void onActivityStarted(Activity a) {
        started++;
        main.removeCallbacks(left);
    }

    @Override public void onActivityStopped(Activity a) {
        started = Math.max(0, started - 1);
        if (started == 0) main.postDelayed(left, LEFT_AFTER_MS);
    }

    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityResumed(Activity a) {}
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {}
}
