package app.kynthos.home;

import android.content.Context;
import android.util.Log;

/**
 * What the TV tidies once after an update to round 67, and keeps tidy afterwards: the wall file without the dead
 * saver keys and with its dim on a step, a wallpaper dim and blur on their steps, and every widget that still names a
 * photo, note, sketch or game by index rewritten to name it. Each part is idempotent and cheap, so it runs at every
 * start of the Home key service and of the launcher.
 */
final class TvMigrations {
    private static final String TAG = "TvMigrations";

    private TvMigrations() {}

    static void runOnce(Context c) {
        try {
            WallStore.tidyOnce(c);
            TvSettings.snapWallpaperOnce(c);
            LayoutMigrate.run(c);
        } catch (RuntimeException e) {
            Log.w(TAG, "tidy-up skipped: " + e.getClass().getSimpleName());
        }
    }
}
