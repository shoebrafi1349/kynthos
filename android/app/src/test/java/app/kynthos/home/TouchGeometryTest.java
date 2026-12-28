package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class TouchGeometryTest {
    private static TouchElement el(float cx, float cy, float w, float h, TouchElement.Kind kind) {
        return TouchElement.of("e", kind, TouchElement.Layer.KEYS, 65, "A", cx, cy, w, h);
    }

    @Test
    public void aBoxIsPlacedByItsCentreAndSizedByTheShortEdge() {
        TouchGeometry.Box b = TouchGeometry.box(el(0.5f, 0.5f, 0.2f, 0.1f, TouchElement.Kind.KEY), 2000, 1000, 100);
        assertEquals(200, b.width);
        assertEquals(100, b.height);
        assertEquals(900, b.left);
        assertEquals(450, b.top);
    }

    @Test
    public void theSizeSettingScalesAndASquareOnlyControlStaysSquare() {
        TouchGeometry.Box b = TouchGeometry.box(el(0.5f, 0.5f, 0.2f, 0.1f, TouchElement.Kind.STICK), 2000, 1000, 150);
        assertEquals(b.width, b.height);
        assertEquals(150, b.width);
    }

    @Test
    public void aBoxIsKeptOnTheScreen() {
        TouchGeometry.Box b = TouchGeometry.box(el(1f, 1f, 0.2f, 0.2f, TouchElement.Kind.KEY), 2000, 1000, 100);
        assertEquals(2000, b.left + b.width);
        assertEquals(1000, b.top + b.height);
        TouchGeometry.Box c = TouchGeometry.box(el(0f, 0f, 0.2f, 0.2f, TouchElement.Kind.KEY), 2000, 1000, 100);
        assertEquals(0, c.left);
        assertEquals(0, c.top);
    }

    @Test
    public void sizeAndPlaceRoundTripThroughFractions() {
        float[] f = TouchGeometry.fractionOf(500, 250, 2000, 1000);
        assertEquals(0.25f, f[0], 1e-5f);
        assertEquals(0.25f, f[1], 1e-5f);
        assertEquals(0.2f, TouchGeometry.sizeFraction(300, 2000, 1000, 150), 1e-5f);
    }

    @Test
    public void aStickIsDeadAtTheCentreAndFullAtTheRimWithYUp() {
        float[] centre = TouchGeometry.stick(2, 2, 100);
        assertEquals(0f, centre[0], 0f);
        assertEquals(0f, centre[1], 0f);
        float[] right = TouchGeometry.stick(100, 0, 100);
        assertEquals(1f, right[0], 1e-5f);
        float[] up = TouchGeometry.stick(0, -100, 100);
        assertEquals(1f, up[1], 1e-5f);
        float[] past = TouchGeometry.stick(300, 0, 100);
        assertEquals(1f, past[0], 1e-5f);
    }

    @Test
    public void aStickPushGrowsSmoothlyFromTheDeadzone() {
        float[] half = TouchGeometry.stick(50, 0, 100);
        assertTrue(half[0] > 0.4f && half[0] < 0.5f);
        assertEquals(32767, TouchGeometry.toAxis(1f));
        assertEquals(-32767, TouchGeometry.toAxis(-1f));
        assertEquals(32767, TouchGeometry.toAxis(5f));
    }

    @Test
    public void theDpadReadsFourDirectionsAndDiagonals() {
        assertEquals(0, TouchGeometry.dpad(5, 5, 100));
        assertEquals(ControllerPacket.RIGHT_FLAG, TouchGeometry.dpad(80, 0, 100));
        assertEquals(ControllerPacket.LEFT_FLAG, TouchGeometry.dpad(-80, 0, 100));
        assertEquals(ControllerPacket.UP_FLAG, TouchGeometry.dpad(0, -80, 100));
        assertEquals(ControllerPacket.DOWN_FLAG, TouchGeometry.dpad(0, 80, 100));
        assertEquals(ControllerPacket.UP_FLAG | ControllerPacket.RIGHT_FLAG, TouchGeometry.dpad(60, -60, 100));
        assertEquals(ControllerPacket.DOWN_FLAG | ControllerPacket.LEFT_FLAG, TouchGeometry.dpad(-60, 60, 100));
    }

    @Test
    public void aWasdStickPressesTheKeysItIsPushedToward() {
        assertEquals(0, TouchGeometry.wasd(new float[]{0.2f, 0.2f}));
        assertEquals(TouchGeometry.WASD_W, TouchGeometry.wasd(new float[]{0f, 0.9f}));
        assertEquals(TouchGeometry.WASD_S | TouchGeometry.WASD_A, TouchGeometry.wasd(new float[]{-0.7f, -0.7f}));
        assertEquals(TouchGeometry.WASD_D, TouchGeometry.wasd(new float[]{0.9f, 0.1f}));
        assertEquals('W', TouchGeometry.wasdKey(TouchGeometry.WASD_W));
        assertEquals('D', TouchGeometry.wasdKey(TouchGeometry.WASD_D));
    }

    @Test
    public void aHitFindsTheTopmostBoxAndMissesEmptySpace() {
        List<TouchGeometry.Box> boxes = new ArrayList<>(Arrays.asList(
                new TouchGeometry.Box(0, 0, 100, 100), new TouchGeometry.Box(50, 50, 100, 100)));
        assertEquals(1, TouchGeometry.hit(boxes, 75, 75));
        assertEquals(0, TouchGeometry.hit(boxes, 10, 10));
        assertEquals(-1, TouchGeometry.hit(boxes, 500, 500));
        assertFalse(boxes.get(0).contains(101, 50));
    }

    @Test
    public void aPinchFactorFollowsTheFingersAndIsBounded() {
        assertEquals(2f, TouchGeometry.pinchFactor(100, 200), 1e-5f);
        assertEquals(0.3f, TouchGeometry.pinchFactor(100, 1), 1e-5f);
        assertEquals(3f, TouchGeometry.pinchFactor(10, 900), 1e-5f);
        assertEquals(1f, TouchGeometry.pinchFactor(0, 100), 1e-5f);
    }
}
