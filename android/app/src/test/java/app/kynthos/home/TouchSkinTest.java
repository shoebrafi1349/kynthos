package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class TouchSkinTest {
    @Test
    public void everyNamedSkinIsFoundAndAnUnknownOneFallsBackToE1() {
        for (TouchSkin s : TouchSkin.values()) assertEquals(s, TouchSkin.fromName(s.name()));
        assertEquals(TouchSkin.E1_GLASS, TouchSkin.fromName("RETRO"));
        assertEquals(TouchSkin.E1_GLASS, TouchSkin.fromName(null));
    }

    @Test
    public void theMockupsFourSkinsExistWithDistinctLabels() {
        assertEquals(4, TouchSkin.values().length);
        Set<String> labels = new HashSet<>();
        for (TouchSkin s : TouchSkin.values()) assertTrue(labels.add(s.label));
        assertTrue(labels.contains("E1 glass") && labels.contains("Minimal")
                && labels.contains("Xbox") && labels.contains("PlayStation"));
    }

    @Test
    public void aSkinWithFaceGlyphsReplacesOnlyTheFourFaceButtons() {
        TouchSkin.Palette ps = new TouchSkin.Palette(0, 0, 0, 0, 0, 0, 0, 0, 0.3f, new String[]{"a", "b", "x", "y"});
        assertEquals("a", ps.faceLabel(ControllerPacket.A_FLAG, "A"));
        assertEquals("y", ps.faceLabel(ControllerPacket.Y_FLAG, "Y"));
        assertEquals("L1", ps.faceLabel(ControllerPacket.LB_FLAG, "L1"));
        TouchSkin.Palette plain = new TouchSkin.Palette(0, 0, 0, 0, 0, 0, 0, 0, 0.3f, null);
        assertEquals("A", plain.faceLabel(ControllerPacket.A_FLAG, "A"));
    }
}
