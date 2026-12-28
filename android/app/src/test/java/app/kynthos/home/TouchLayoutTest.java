package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The layout model's JSON uses Android's org.json, so these run under Robolectric. */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class TouchLayoutTest {
    private static final TouchLayout.Orientation LAND = TouchLayout.Orientation.LAND;
    private static final TouchLayout.Orientation PORT = TouchLayout.Orientation.PORT;

    private static boolean hasPadButton(TouchLayout l, TouchLayout.Orientation o, int flag) {
        for (TouchElement e : l.elements(o, TouchElement.Layer.GAMEPAD)) {
            if (e.kind == TouchElement.Kind.BUTTON && e.code == flag) return true;
        }
        return false;
    }

    @Test
    public void l3R3AndGuideStartOffButTheAddTrayOffersThem() {
        TouchLayout l = TouchLayout.defaults();
        int[] extras = {ControllerPacket.LS_CLK_FLAG, ControllerPacket.RS_CLK_FLAG, ControllerPacket.SPECIAL_BUTTON_FLAG};
        for (TouchLayout.Orientation o : new TouchLayout.Orientation[]{LAND, PORT}) {
            List<TouchElement> missing = TouchEditing.missing(l.elements(o), TouchElement.Layer.GAMEPAD, o);
            for (int flag : extras) {
                assertFalse(hasPadButton(l, o, flag));
                boolean offered = false;
                for (TouchElement m : missing) offered |= m.code == flag;
                assertTrue(offered);
            }
        }
    }

    @Test
    public void theStickDoubleTapIsOnByDefaultAndSurvivesSaving() {
        assertTrue(TouchLayout.defaults().settings.stickClick);
        TouchLayout off = TouchLayout.defaults()
                .withSettings(TouchSettings.defaults().withStickClick(false));
        assertFalse(TouchLayout.fromJson(off.toJson()).settings.stickClick);
    }

    @Test
    public void settingsSavedBeforeTheDoubleTapGetItSwitchedOn() {
        TouchLayout old = TouchLayout.fromJson("{\"version\":1,\"settings\":{\"padOn\":true,\"vibrate\":false}}");
        assertTrue(old.settings.padOn);
        assertTrue(old.settings.stickClick);
    }

    @Test
    public void aNewGameHasBothLayersOffAndTheDefaultControls() {
        TouchLayout l = TouchLayout.defaults();
        assertFalse(l.settings.padOn);
        assertFalse(l.settings.keysOn);
        assertTrue(l.settings.hideWithController);
        assertFalse(l.elements(LAND, TouchElement.Layer.GAMEPAD).isEmpty());
        assertFalse(l.elements(PORT, TouchElement.Layer.KEYS).isEmpty());
        assertTrue(l.hasPadControls(LAND));
    }

    @Test
    public void defaultElementIdsAreUniqueAndInsideTheScreen() {
        for (TouchLayout.Orientation o : TouchLayout.Orientation.values()) {
            Set<String> ids = new HashSet<>();
            for (TouchElement e : TouchDefaults.all(o)) {
                assertTrue("duplicate id " + e.id, ids.add(e.id));
                assertTrue(e.cx >= 0f && e.cx <= 1f && e.cy >= 0f && e.cy <= 1f);
            }
        }
    }

    @Test
    public void aLayoutSurvivesSerialisation() {
        TouchElement macro = TouchElement.of("macro-1", TouchElement.Kind.MACRO, TouchElement.Layer.KEYS, 0,
                "Dodge", 0.5f, 0.5f, 0.12f, 0.12f)
                .withSteps(java.util.Arrays.asList(KynthosMacro.Step.of(81), KynthosMacro.Step.of(162, 69)));
        List<TouchElement> list = new ArrayList<>(TouchDefaults.all(LAND));
        list.add(macro);
        TouchLayout original = TouchLayout.defaults()
                .withSettings(TouchSettings.defaults().withOn(TouchElement.Layer.KEYS, true)
                        .withHideWithController(false)
                        .withStyle(TouchElement.Layer.GAMEPAD, new TouchSettings.Style(TouchSkin.E1_GLASS, 55, 120)))
                .withElements(LAND, list);

        TouchLayout back = TouchLayout.fromJson(original.toJson());

        assertTrue(back.settings.keysOn);
        assertFalse(back.settings.padOn);
        assertFalse(back.settings.hideWithController);
        assertEquals(55, back.settings.padStyle.opacity);
        assertEquals(120, back.settings.padStyle.scale);
        assertEquals(list.size(), back.elements(LAND).size());
        TouchElement m = back.elements(LAND).get(list.size() - 1);
        assertEquals("macro-1", m.id);
        assertEquals(2, m.steps.size());
        assertEquals(69, m.steps.get(1).keys[1]);
        assertEquals(TouchLayout.defaults().elements(PORT).size(), back.elements(PORT).size());
    }

    @Test
    public void garbageOrANewerVersionFallsBackToTheDefaults() {
        assertFalse(TouchLayout.fromJson("not json {{").settings.padOn);
        assertFalse(TouchLayout.fromJson("").settings.keysOn);
        assertFalse(TouchLayout.fromJson(null).settings.keysOn);
        assertEquals(TouchLayout.defaults().elements(LAND).size(),
                TouchLayout.fromJson("{\"version\":99,\"settings\":{\"padOn\":true}}").elements(LAND).size());
        assertFalse(TouchLayout.fromJson("{\"version\":99,\"settings\":{\"padOn\":true}}").settings.padOn);
    }

    @Test
    public void unreadableElementsAreSkippedAndAllUnreadableMeansDefaults() {
        String oneBad = "{\"version\":1,\"land\":[{\"id\":\"a\",\"kind\":\"NOPE\"},"
                + "{\"id\":\"k\",\"kind\":\"KEY\",\"layer\":\"KEYS\",\"code\":81,\"label\":\"Q\",\"cx\":0.5,\"cy\":0.5,\"w\":0.1,\"h\":0.1}]}";
        TouchLayout l = TouchLayout.fromJson(oneBad);
        assertEquals(1, l.elements(LAND).size());
        assertEquals("k", l.elements(LAND).get(0).id);

        String allBad = "{\"version\":1,\"land\":[{\"id\":\"a\"},5]}";
        assertEquals(TouchLayout.defaults().elements(LAND).size(), TouchLayout.fromJson(allBad).elements(LAND).size());
    }

    @Test
    public void outOfRangeNumbersAreClamped() {
        TouchElement e = TouchElement.of("x", TouchElement.Kind.KEY, TouchElement.Layer.KEYS, 65, "A", 3f, -2f, 9f, 0f);
        assertEquals(1f, e.cx, 0f);
        assertEquals(0f, e.cy, 0f);
        assertEquals(TouchElement.MAX_SIZE, e.w, 0f);
        assertEquals(TouchElement.MIN_SIZE, e.h, 0f);
        TouchSettings.Style s = new TouchSettings.Style(null, 500, -4);
        assertEquals(TouchSettings.MAX_OPACITY, s.opacity);
        assertEquals(TouchSettings.MIN_SCALE, s.scale);
        assertEquals(TouchSkin.E1_GLASS, s.skin);
    }

    @Test
    public void resettingOneLayerKeepsTheOther() {
        List<TouchElement> edited = new ArrayList<>();
        edited.add(TouchElement.of("only-key", TouchElement.Kind.KEY, TouchElement.Layer.KEYS, 65, "A", 0.5f, 0.5f, 0.1f, 0.1f));
        edited.add(TouchElement.of("only-pad", TouchElement.Kind.BUTTON, TouchElement.Layer.GAMEPAD,
                ControllerPacket.A_FLAG, "A", 0.5f, 0.5f, 0.1f, 0.1f));
        TouchLayout l = TouchLayout.defaults().withElements(LAND, edited).resetLayer(LAND, TouchElement.Layer.GAMEPAD);

        assertEquals(1, l.elements(LAND, TouchElement.Layer.KEYS).size());
        assertEquals("only-key", l.elements(LAND, TouchElement.Layer.KEYS).get(0).id);
        assertEquals(TouchDefaults.gamepad(LAND).size(), l.elements(LAND, TouchElement.Layer.GAMEPAD).size());
    }

    @Test
    public void nextIdSkipsTakenOnes() {
        List<TouchElement> list = new ArrayList<>();
        list.add(TouchElement.of("key-2", TouchElement.Kind.KEY, TouchElement.Layer.KEYS, 65, "A", 0.5f, 0.5f, 0.1f, 0.1f));
        assertFalse(TouchLayout.nextId(list, "key").equals("key-2"));
    }

    @Test
    public void aStrayStickOnTheKeysLayerIsNotAPadControl() {
        assertFalse(TouchLayout.defaults().elements(LAND, TouchElement.Layer.KEYS).get(0).isPad());
        assertTrue(TouchLayout.defaults().elements(LAND, TouchElement.Layer.GAMEPAD).get(0).isPad());
    }

    @Test
    public void fileNamesAreSafeAndDistinct() {
        String a = TouchStore.fileName("Genshin Impact/../x");
        String b = TouchStore.fileName("Genshin_Impact_.._x");
        assertFalse(a.contains("/") || a.contains(" "));
        assertTrue(a.endsWith(".json"));
        assertFalse(a.equals(b));
        assertNotNull(TouchStore.fileName(null));
    }

    @Test
    public void theStoreSavesLoadsAndSurvivesACorruptFile() throws Exception {
        Context c = ApplicationProvider.getApplicationContext();
        String key = "game-store-test";
        assertFalse(TouchStore.load(c, key).settings.padOn);

        TouchLayout on = TouchLayout.defaults().withSettings(
                TouchSettings.defaults().withOn(TouchElement.Layer.GAMEPAD, true));
        assertTrue(TouchStore.save(c, key, on));
        assertTrue(TouchStore.load(c, key).settings.padOn);
        assertFalse(TouchStore.load(c, "another-game").settings.padOn);

        File f = new File(new File(c.getFilesDir(), "kynthos_touch"), TouchStore.fileName(key));
        try (FileWriter w = new FileWriter(f)) {
            w.write("{\"version\":1,\"settings\":");
        }
        TouchLayout recovered = TouchStore.load(c, key);
        assertFalse(recovered.settings.padOn);
        assertEquals(TouchLayout.defaults().elements(LAND).size(), recovered.elements(LAND).size());
    }
}
