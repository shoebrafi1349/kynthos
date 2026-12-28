package app.kynthos.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * On the TV: "Preview on the TV" from the phone's screensaver settings (round 58). The saver belongs to the
 * system and an app cannot start it without privileges (and the idle wait never fires while Stay awake is on),
 * so the preview opens {@code SaverPreviewActivity}, which draws the same scene for {@link #PREVIEW_MS} and
 * closes on any key. Needs the saver switched on in the phone's settings; false and nothing shown otherwise.
 */
final class ScreensaverPreview {
    static final long PREVIEW_MS = 60_000;
    private static final String ACTIVITY = "app.kynthos.home.SaverPreviewActivity";

    private ScreensaverPreview() {}

    /** Pure: whether a preview may start for these settings. */
    static boolean allowed(ScreensaverSettings s) {
        return s != null && s.on;
    }

    static boolean start(Context c) {
        Context app = c.getApplicationContext();
        if (!allowed(WallStore.load(app).settings)) return false;
        try {
            app.startActivity(new Intent().setComponent(new ComponentName(app.getPackageName(), ACTIVITY))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
