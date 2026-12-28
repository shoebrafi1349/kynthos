package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TouchSliderTest {
    @Test
    public void aFingerMapsOntoTheRangeAndStaysInsideIt() {
        assertEquals(20, TouchSlider.valueAt(0, 10, 110, 20, 100));
        assertEquals(60, TouchSlider.valueAt(60, 10, 110, 20, 100));
        assertEquals(100, TouchSlider.valueAt(500, 10, 110, 20, 100));
        assertEquals(20, TouchSlider.valueAt(5, 10, 10, 20, 100));
    }
}
