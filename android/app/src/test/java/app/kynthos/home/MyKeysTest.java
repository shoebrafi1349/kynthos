package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The keys are their own layer: their own places, switches and editor. */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class MyKeysTest {
    private static final TouchLayout.Orientation LAND = TouchLayout.Orientation.LAND;
    private static final TouchLayout.Orientation PORT = TouchLayout.Orientation.PORT;
    private static final TouchElement.Layer PAD = TouchElement.Layer.GAMEPAD;
    private static final TouchElement.Layer KEYS = TouchElement.Layer.KEYS;
    private static final List<TouchAutoHide.Device> CONTROLLER = Arrays.asList(new TouchAutoHide.Device(false, true, false, false));

    private static TouchKeys.Choice key(String label) {
        for (TouchKeys.Choice c : TouchKeys.all()) if (c.label.equals(label)) return c;
        throw new AssertionError(label);
    }

    private static boolean hides(TouchSettings s, TouchElement.Layer l) {
        return TouchAutoHide.shouldHide(CONTROLLER, s.hidesWithController(l), s.hidesWithKeyboardMouse(l));
    }

    @Test
    public void aControllerHidesTheGamepadAndLeavesTheKeys() {
        TouchSettings s = TouchSettings.defaults();
        assertTrue(hides(s, PAD));
        assertFalse(hides(s, KEYS));
        assertTrue(hides(s.withHideWithController(KEYS, true), KEYS));
    }

    @Test
    public void aSaveFromBeforeAlsoLeavesTheKeys() {
        TouchSettings s = TouchLayout.fromJson("{\"version\":1,\"settings\":{\"keysOn\":true,\"hideWithController\":true}}").settings;
        assertTrue(s.keysOn);
        assertFalse(hides(s, KEYS));
    }

    @Test
    public void arrangingTheGamepadNeverTouchesTheKeys() {
        List<TouchElement> pad = TouchEditing.move(TouchDefaults.gamepad(LAND), "pad-a", 0.5f, 0.5f);
        TouchLayout l = TouchLayout.fromJson(TouchLayout.defaults().withLayer(LAND, PAD, pad).toJson());
        assertEquals(0.5f, TouchEditing.find(l.elements(LAND, PAD), "pad-a").cx, 0.001f);
        // The keys are still the untouched defaults, so they follow the gamepad being on or off.
        assertEquals(TouchDefaults.keys(LAND, true).get(0).cy,
                l.withSettings(l.settings.withOn(PAD, true)).elements(LAND, KEYS).get(0).cy, 0.001f);
    }

    @Test
    public void oldUntouchedKeysGiveWayButChosenOnesStay() {
        StringBuilder old = new StringBuilder("{\"version\":1,\"land\":[");
        for (String id : TouchDefaults.OLD_KEY_IDS) old.append(element(id)).append(',');
        old.setLength(old.length() - 1);
        TouchLayout l = TouchLayout.fromJson(old + "]}");
        assertEquals("M", l.elements(LAND, KEYS).get(0).label);
        TouchLayout own = TouchLayout.fromJson("{\"version\":1,\"land\":[" + element("key-9") + "]}");
        assertEquals("key-9", own.elements(LAND, KEYS).get(0).id);
    }

    private static String element(String id) {
        return "{\"id\":\"" + id + "\",\"kind\":\"KEY\",\"layer\":\"KEYS\",\"code\":81,\"cx\":0.5,\"cy\":0.5,\"w\":0.1,\"h\":0.1}";
    }

    @Test
    public void theFirstKeysDoNotOverlapTheGamepadOrEachOther() {
        for (int[] size : new int[][]{{2400, 1080}, {1080, 2400}}) {
            TouchLayout.Orientation o = TouchLayout.Orientation.of(size[0], size[1]);
            List<TouchElement> all = new ArrayList<>(TouchDefaults.gamepad(o));
            all.addAll(TouchDefaults.keys(o, true));
            for (TouchElement k : TouchDefaults.keys(o, true)) {
                for (TouchElement e : all) {
                    if (e != k && !e.id.equals(k.id)) assertFalse(k.id + " on " + e.id + " " + o, overlap(k, e, size));
                }
            }
        }
    }

    @Test
    public void uprightR1IsClearOfTheRightStick() {
        List<TouchElement> pad = TouchDefaults.gamepad(PORT);
        assertFalse(overlap(TouchEditing.find(pad, "pad-rb"), TouchEditing.find(pad, "pad-rs"), new int[]{1080, 2400}));
    }

    private static boolean overlap(TouchElement a, TouchElement b, int[] size) {
        TouchGeometry.Box x = TouchGeometry.box(a, size[0], size[1], 100);
        TouchGeometry.Box y = TouchGeometry.box(b, size[0], size[1], 100);
        return x.left < y.left + y.width && y.left < x.left + x.width && x.top < y.top + y.height && y.top < x.top + x.height;
    }

    @Test
    public void aComboPressesItsKeysTogether() {
        List<TouchKeys.Choice> picked = TouchKeys.toggle(TouchKeys.toggle(new ArrayList<>(), key("Ctrl")), key("M"));
        TouchElement e = TouchEditing.combo(new ArrayList<>(), picked);
        assertEquals("Ctrl+M", e.label);
        assertEquals(1, e.steps.size());
        assertArrayEquals(new short[]{162, 77}, e.steps.get(0).keys);
        assertEquals("Ctrl+M", TouchEditing.describe(e));
        assertEquals(1, TouchKeys.toggle(picked, key("Ctrl")).size());
    }

    @Test
    public void aComboHasFourKeysAtMostAndNoMouse() {
        List<TouchKeys.Choice> p = new ArrayList<>();
        for (String k : new String[]{"Ctrl", "Shift", "Alt", "Win", "M", "LMB"}) p = TouchKeys.toggle(p, key(k));
        assertEquals("Ctrl + Shift + Alt + Win", TouchKeys.comboName(p, " + "));
    }

    @Test
    public void stayDownIsSavedAndOnlyForKeysAndMouseButtons() {
        TouchElement shift = TouchEditing.fromChoice(new ArrayList<>(), KEYS, key("Shift")).staying(true);
        List<TouchElement> list = new ArrayList<>(Arrays.asList(shift));
        TouchLayout l = TouchLayout.fromJson(TouchLayout.defaults().withLayer(LAND, KEYS, list).toJson());
        assertTrue(l.elements(LAND, KEYS).get(0).stay);
        assertTrue(TouchEditing.move(list, shift.id, 0.3f, 0.3f).get(0).stay);
        assertFalse(TouchDefaults.wasd(LAND).staying(true).stay);
    }

    @Test
    public void spaceIsNotCalledSelect() {
        assertEquals("Space", TouchEditing.describe(TouchEditing.fromChoice(new ArrayList<>(), KEYS, key("Space"))));
    }

    @Test
    public void everyKeyIsInExactlyOneTab() {
        int n = 0;
        for (TouchKeys.Group g : TouchKeys.Group.values()) n += g.choices().size();
        assertEquals(TouchKeys.all().size(), n);
    }

    @Test
    public void oneSetForEveryGameAndBack() {
        Context c = ApplicationProvider.getApplicationContext();
        List<TouchElement> one = new ArrayList<>(Arrays.asList(TouchEditing.fromChoice(new ArrayList<>(), KEYS, key("Q"))));
        TouchLayout mine = TouchLayout.defaults().withLayer(LAND, KEYS, one);
        TouchStore.save(c, "game-a", mine);
        assertEquals("M", TouchStore.load(c, "game-b").elements(LAND, KEYS).get(0).label);
        TouchStore.setKeysEverywhere(c, true, mine);
        assertEquals("Q", TouchStore.load(c, "game-b").elements(LAND, KEYS).get(0).label);
        // Android replaces the file; on Windows, where this test runs, AtomicFile cannot rename over an existing one.
        assertTrue(new java.io.File(new java.io.File(c.getFilesDir(), "kynthos_touch"), TouchStore.fileName("every-game-keys")).delete());
        TouchStore.save(c, "game-b", TouchStore.load(c, "game-b").withLayer(LAND, KEYS, new ArrayList<>()));
        assertTrue(TouchStore.load(c, "game-a").elements(LAND, KEYS).isEmpty());
        TouchStore.setKeysEverywhere(c, false, mine);
        assertEquals("Q", TouchStore.load(c, "game-a").elements(LAND, KEYS).get(0).label);
        assertEquals("M", TouchStore.load(c, "game-b").elements(LAND, KEYS).get(0).label);
    }
}
