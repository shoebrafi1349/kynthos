package app.kynthos.home;

import android.content.pm.ActivityInfo;
import android.view.Surface;

/**
 * Orientation calculations for the in-stream Rotate button.
 */
public final class OrientationLogic {
    private OrientationLogic() {}

    /**
     * Resolves target orientation when tapping Rotate.
     * In portrait: returns standard landscape.
     * In landscape: flips between standard landscape and reverse landscape.
     */
    public static int resolveTap(boolean isPortrait, int displayRotation) {
        if (isPortrait) {
            return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
        }
        if (displayRotation == Surface.ROTATION_270) {
            return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
        }
        return ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
    }

    /**
     * Resolves target orientation when holding Rotate.
     * In portrait: returns user landscape.
     * In landscape: returns user portrait.
     */
    public static int resolveHold(boolean isPortrait) {
        if (isPortrait) {
            return ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE;
        }
        return ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT;
    }
}
