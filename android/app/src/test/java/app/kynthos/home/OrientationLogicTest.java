package app.kynthos.home;

import android.content.pm.ActivityInfo;
import android.view.Surface;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class OrientationLogicTest {
    @Test
    public void tapInLandscape90_returnsReverseLandscape() {
        int target = OrientationLogic.resolveTap(false, Surface.ROTATION_90);
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, target);
    }

    @Test
    public void tapInLandscape270_returnsStandardLandscape() {
        int target = OrientationLogic.resolveTap(false, Surface.ROTATION_270);
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, target);
    }

    @Test
    public void tapInPortrait_returnsStandardLandscape() {
        int target = OrientationLogic.resolveTap(true, Surface.ROTATION_0);
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, target);
    }

    @Test
    public void holdInLandscape_returnsUserPortrait() {
        int target = OrientationLogic.resolveHold(false);
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT, target);
    }

    @Test
    public void holdInPortrait_returnsUserLandscape() {
        int target = OrientationLogic.resolveHold(true);
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE, target);
    }
}
