package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SlabMathTest {
    @Test
    public void easeStartsAtZeroEndsAtOneAndIsQuickAtFirst() {
        assertEquals(0f, SlabMath.ease(0f), 0f);
        assertEquals(1f, SlabMath.ease(1f), 0f);
        assertTrue(SlabMath.ease(0.5f) > 0.5f);
        assertEquals(1f, SlabMath.ease(3f), 0f);
        assertEquals(0f, SlabMath.ease(-1f), 0f);
    }

    @Test
    public void progressIsClampedToTheMoveDuration() {
        assertEquals(0f, SlabMath.progress(1000, 1000, 150), 0f);
        assertEquals(0.5f, SlabMath.progress(1000, 1075, 150), 0.001f);
        assertEquals(1f, SlabMath.progress(1000, 5000, 150), 0f);
        assertEquals(1f, SlabMath.progress(1000, 1000, 0), 0f);
    }

    @Test
    public void aMoveInterruptedHalfwayStartsFromWhereTheSlabIs() {
        float[] a = {0, 0, 100, 50};
        float[] b = {200, 0, 300, 50};
        float[] half = SlabMath.between(a, b, 0.5f);
        assertArrayEquals(new float[]{100, 0, 200, 50}, half, 0.001f);
        // Pressing again: the next move leaves from "half", not from "a".
        float[] c = {400, 0, 500, 50};
        assertArrayEquals(new float[]{250, 0, 350, 50}, SlabMath.between(half, c, 0.5f), 0.001f);
    }
}
