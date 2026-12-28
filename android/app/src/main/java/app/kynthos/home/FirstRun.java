package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

/**
 * Decides whether this install still has to be set up. Anything with a saved, finished pairing
 * (every install paired before the family edition) never sees the flow;
 * an install with nothing saved gets "Find your PC" on a phone or the TV's own version of it, and
 * one that paired with the PC but was closed before the last step (connecting to the PC's screen
 * sharing) picks that step up again.
 */
public final class FirstRun {
    private FirstRun() {}

    /** The whole decision: no saved pairing, or one whose last first-run step was never finished. */
    public static boolean needsSetup(KynthosConfig saved) {
        return saved == null || !saved.setupDone;
    }

    /** True when this install has to go through "Find your PC". */
    public static boolean needsSetup(Context c) {
        return needsSetup(KynthosConfig.load(c));
    }

    /** The screen to open instead of the app's home: the last step when paired, else "Find your PC". */
    public static Intent intent(Context c) {
        KynthosConfig saved = KynthosConfig.load(c);
        Class<?> screen = saved == null ? FindPcActivity.class : SetupFinishActivity.class;
        return new Intent(c, screen);
    }

    /** Opens the first-run flow from a home screen that found no finished setup, then closes it. */
    public static void start(Activity from) {
        from.startActivity(intent(from));
        from.finish();
    }

    /**
     * An intent that opens {@code screen} as the only screen of a fresh task, so Back from it leaves
     * the app instead of returning to "Find your PC" (which could pair over the saved PC).
     */
    public static Intent asNewTask(Context c, Class<?> screen) {
        return new Intent(c, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    }
}
