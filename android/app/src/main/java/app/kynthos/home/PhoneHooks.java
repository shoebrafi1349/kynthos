package app.kynthos.home;

import android.app.Activity;
import android.content.Context;

/**
 * HOOK: phone screens that live on another branch (work/tv-b) and are reached by class name, so this branch
 * builds without them. Once both branches are merged the links work; until then a toast says it is not here.
 */
final class PhoneHooks {
    /** Round 65: the Wall Studio and the one-page TV settings replace the old Screensaver settings screen. */
    static final String WALL_STUDIO = "app.kynthos.home.WallStudioActivity";
    static final String TV_SETTINGS = "app.kynthos.home.TvSettingsActivity";

    private PhoneHooks() {}

    /** Calls {@code className.open(Context)}; toasts when the class is missing. */
    static void open(Activity a, String className, String label) {
        try {
            Class.forName(className).getMethod("open", Context.class).invoke(null, a);
        } catch (ReflectiveOperationException e) {
            KynthosTasks.toast(a, label + " is not in this build yet");
        }
    }
}
