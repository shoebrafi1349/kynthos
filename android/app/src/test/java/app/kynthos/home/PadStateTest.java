package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class PadStateTest {
    private final List<int[]> reports = new ArrayList<>();
    private final PadState pad = new PadState((buttons, lx, ly, rx, ry, lt, rt) ->
            reports.add(new int[]{buttons, lx, ly, rx, ry, lt & 0xFF, rt & 0xFF}));

    @Test
    public void aButtonHeldByTwoControlsStaysDownUntilBothLetGo() {
        pad.press(ControllerPacket.A_FLAG);
        pad.press(ControllerPacket.A_FLAG);
        pad.release(ControllerPacket.A_FLAG);
        assertEquals(ControllerPacket.A_FLAG, pad.buttons());
        pad.release(ControllerPacket.A_FLAG);
        assertEquals(0, pad.buttons());
    }

    @Test
    public void releasingAButtonThatIsNotDownSendsNothing() {
        pad.release(ControllerPacket.B_FLAG);
        assertEquals(0, reports.size());
    }

    @Test
    public void theDpadAndButtonsShareOneMap() {
        pad.press(ControllerPacket.X_FLAG);
        pad.setDpad(ControllerPacket.UP_FLAG | ControllerPacket.LEFT_FLAG);
        assertEquals(ControllerPacket.X_FLAG | ControllerPacket.UP_FLAG | ControllerPacket.LEFT_FLAG, pad.buttons());
        pad.setDpad(0);
        assertEquals(ControllerPacket.X_FLAG, pad.buttons());
    }

    @Test
    public void unchangedSticksAndTriggersAreNotReportedAgain() {
        pad.setStick(TouchElement.LEFT, 0.5f, 0f);
        pad.setStick(TouchElement.LEFT, 0.5f, 0f);
        pad.setTrigger(TouchElement.RIGHT, true);
        pad.setTrigger(TouchElement.RIGHT, true);
        assertEquals(2, reports.size());
        assertEquals(255, reports.get(1)[6]);
    }

    @Test
    public void releaseAllCentresEverythingOnceAndStaysQuietWhenIdle() {
        pad.press(ControllerPacket.A_FLAG);
        pad.setStick(TouchElement.RIGHT, 1f, -1f);
        pad.setTrigger(TouchElement.LEFT, true);
        reports.clear();
        pad.releaseAll();
        assertEquals(1, reports.size());
        int[] last = reports.get(0);
        for (int v : last) assertEquals(0, v);
        pad.releaseAll();
        assertEquals(1, reports.size());
    }
}
