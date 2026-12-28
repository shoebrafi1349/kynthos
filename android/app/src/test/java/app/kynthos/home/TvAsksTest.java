package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.graphics.Rect;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Rounds 57 and 58: what the TV does for a phone's tool, picture and preview. */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class TvAsksTest {
    @Test
    public void toolEventsCarryOnlyTheToolName() {
        assertEquals("{\"tool\":\"devopts\"}", TvEvent.toolData(TvEvent.TOOL_DEV_OPTIONS));
        assertEquals("{\"id\":12}", TvEvent.pictureData(12));
    }

    @Test
    public void onlyTheTwoScreenToolsOpenAScreen() {
        assertEquals("android.settings.SETTINGS", TvTools.screenFor(TvEvent.TOOL_SETTINGS));
        assertEquals("android.settings.APPLICATION_DEVELOPMENT_SETTINGS", TvTools.screenFor(TvEvent.TOOL_DEV_OPTIONS));
        assertNull(TvTools.screenFor(TvEvent.TOOL_ADB_ON));
        assertNull(TvTools.screenFor("reboot"));
    }

    @Test
    public void aPictureIsKeptWholeAndCentred() {
        Rect wide = SketchPicture.fit(2000, 500, 1280, 720);
        assertEquals(1280, wide.width());
        assertEquals(320, wide.height());
        assertEquals(200, wide.top);
        Rect tall = SketchPicture.fit(500, 2000, 1280, 720);
        assertEquals(720, tall.height());
        assertEquals(180, tall.width());
        assertEquals(550, tall.left);
    }

    @Test
    public void thePreviewNeedsTheSaverSwitchedOn() {
        ScreensaverSettings on = ScreensaverSettings.defaults();
        assertEquals(on.on, ScreensaverPreview.allowed(on));
        assertEquals(false, ScreensaverPreview.allowed(null));
    }

    @Test
    public void stayAwakeAnyNonZeroValueBlocksTheSaver() {
        assertEquals(true, ScreensaverSetup.staysAwake(3));
        assertEquals(true, ScreensaverSetup.staysAwake(1));
        assertEquals(false, ScreensaverSetup.staysAwake(0));
    }
}
