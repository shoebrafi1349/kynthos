package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class TouchEditingTest {
    private static final TouchLayout.Orientation LAND = TouchLayout.Orientation.LAND;
    private static final TouchElement.Layer KEYS = TouchElement.Layer.KEYS;
    private static final TouchElement.Layer PAD = TouchElement.Layer.GAMEPAD;

    private static List<TouchElement> defaults() {
        return TouchDefaults.all(LAND);
    }

    @Test
    public void movingChangesOnlyThatControlAndNeverTheOriginalList() {
        List<TouchElement> before = defaults();
        TouchElement q = TouchEditing.find(before, "key-m");
        List<TouchElement> after = TouchEditing.move(before, "key-m", 0.2f, 0.3f);
        assertEquals(0.2f, TouchEditing.find(after, "key-m").cx, 1e-6f);
        assertEquals(q.cx, TouchEditing.find(before, "key-m").cx, 0f);
        assertEquals(before.size(), after.size());
        assertSame(before, TouchEditing.move(before, "nope", 0.1f, 0.1f));
    }

    @Test
    public void resizingKeepsASquareOnlyControlSquare() {
        List<TouchElement> after = TouchEditing.resize(defaults(), "pad-ls", 0.2f, 0.3f);
        TouchElement stick = TouchEditing.find(after, "pad-ls");
        assertEquals(0.3f, stick.w, 1e-6f);
        assertEquals(stick.w, stick.h, 0f);
        List<TouchElement> keys = TouchEditing.resize(defaults(), "key-esc", 0.3f, 0.1f);
        assertEquals(0.3f, TouchEditing.find(keys, "key-esc").w, 1e-6f);
        assertEquals(0.1f, TouchEditing.find(keys, "key-esc").h, 1e-6f);
    }

    @Test
    public void scalingStepsGrowAndShrinkWithinTheLimits() {
        List<TouchElement> list = defaults();
        float w = TouchEditing.find(list, "key-m").w;
        assertEquals(w * TouchEditing.SIZE_STEP, TouchEditing.find(TouchEditing.scale(list, "key-m", TouchEditing.SIZE_STEP), "key-m").w, 1e-5f);
        List<TouchElement> tiny = list;
        for (int i = 0; i < 40; i++) tiny = TouchEditing.scale(tiny, "key-m", 1f / TouchEditing.SIZE_STEP);
        assertEquals(TouchElement.MIN_SIZE, TouchEditing.find(tiny, "key-m").w, 1e-6f);
    }

    @Test
    public void removingDropsOnlyThatControl() {
        List<TouchElement> after = TouchEditing.remove(defaults(), "key-m");
        assertNull(TouchEditing.find(after, "key-m"));
        assertEquals(defaults().size() - 1, after.size());
    }

    @Test
    public void anAddedKeyGetsAFreshIdAndSpreadsFromTheLast() {
        List<TouchElement> list = defaults();
        Set<String> ids = new HashSet<>();
        for (TouchElement e : list) ids.add(e.id);
        TouchKeys.Choice x = TouchKeys.letters().get('X' - 'A');
        TouchElement first = TouchEditing.fromChoice(list, KEYS, x);
        assertTrue(ids.add(first.id));
        assertEquals("X", first.label);
        assertEquals('X', first.code);
        list = TouchEditing.append(list, first);
        TouchElement second = TouchEditing.fromChoice(list, KEYS, x);
        assertTrue(ids.add(second.id));
        assertTrue(second.cx != first.cx || second.cy != first.cy);
    }

    @Test
    public void theDeletedDefaultsCanBePutBack() {
        List<TouchElement> list = TouchEditing.remove(defaults(), "pad-ls");
        List<TouchElement> missing = TouchEditing.missing(list, PAD, LAND);
        assertEquals(1, missing.size());
        assertEquals("pad-ls", missing.get(0).id);
        assertTrue(TouchEditing.missing(defaults(), PAD, LAND).isEmpty());
    }

    @Test
    public void onTheKeysLayerOnlyTheWasdStickCanBePutBack() {
        List<TouchElement> list = TouchEditing.remove(TouchEditing.remove(defaults(), "key-wasd"), "key-m");
        List<TouchElement> missing = TouchEditing.missing(list, KEYS, LAND);
        assertEquals(1, missing.size());
        assertEquals(TouchElement.Kind.STICK, missing.get(0).kind);
    }

    @Test
    public void everyChoiceIsUsableAndKeyNamesRoundTrip() {
        assertEquals(26, TouchKeys.letters().size());
        assertEquals(10, TouchKeys.digits().size());
        assertEquals(12, TouchKeys.functionKeys().size());
        for (TouchKeys.Choice c : TouchKeys.all()) {
            assertNotNull(c.label);
            assertTrue(c.w >= TouchElement.MIN_SIZE && c.h >= TouchElement.MIN_SIZE);
        }
        assertEquals("Q", TouchKeys.nameOf((short) 'Q'));
        assertEquals("F5", TouchKeys.nameOf((short) 116));
        assertEquals("Ctrl", TouchKeys.nameOf((short) 162));
        assertEquals("Win", TouchKeys.nameOf((short) 91));
        assertEquals("#999", TouchKeys.nameOf((short) 999));
    }

    @Test
    public void aNewMacroKeepsItsStepsAndTheLayerItWasAddedTo() {
        List<KynthosMacro.Step> steps = new ArrayList<>();
        steps.add(KynthosMacro.Step.of('Q'));
        TouchElement m = TouchEditing.newMacro(defaults(), PAD, steps);
        assertEquals(TouchElement.Kind.MACRO, m.kind);
        assertEquals(PAD, m.layer);
        assertEquals(1, m.steps.size());
        assertEquals("Macro", m.label);
    }

    @Test
    public void testScaleToPercent() {
        List<TouchElement> list = TouchDefaults.gamepad(LAND);
        TouchElement a = TouchEditing.find(list, "pad-a");
        assertNotNull(a);
        assertEquals(0.14f, a.w, 1e-6f);
        assertEquals(0.14f, a.h, 1e-6f);
        List<TouchElement> scaled = TouchEditing.scaleToPercent(list, "pad-a", 150, LAND);
        TouchElement el = TouchEditing.find(scaled, "pad-a");
        assertNotNull(el);
        assertEquals(0.21f, el.w, 1e-5f);
        assertEquals(0.21f, el.h, 1e-5f);
    }

    @Test
    public void testScaleBoundsClamped() {
        List<TouchElement> list = new ArrayList<>();
        list.add(TouchElement.of("pad-test", TouchElement.Kind.BUTTON, PAD, 0, "T", 0.5f, 0.5f, 0.14f, 0.14f));
        List<TouchElement> scaled = TouchEditing.scaleToPercent(list, "pad-test", 500, LAND);
        TouchElement el = TouchEditing.find(scaled, "pad-test");
        assertNotNull(el);
        assertEquals(TouchElement.MAX_SIZE, el.w, 1e-6f);
        assertEquals(TouchElement.MAX_SIZE, el.h, 1e-6f);

        List<TouchElement> list2 = new ArrayList<>();
        list2.add(TouchElement.of("pad-test2", TouchElement.Kind.BUTTON, PAD, 0, "T2", 0.5f, 0.5f, 0.25f, 0.25f));
        List<TouchElement> scaled2 = TouchEditing.scaleToPercent(list2, "pad-test2", 300, LAND);
        TouchElement el2 = TouchEditing.find(scaled2, "pad-test2");
        assertNotNull(el2);
        assertEquals(TouchElement.MAX_SIZE, el2.w, 1e-6f);
        assertEquals(TouchElement.MAX_SIZE, el2.h, 1e-6f);
    }

    @Test
    public void testMoveClampedToScreen() {
        List<TouchElement> list = new ArrayList<>();
        list.add(TouchElement.of("test-box", TouchElement.Kind.BUTTON, PAD, 0, "Box", 0.90f, 0.90f, 0.20f, 0.20f));
        List<TouchElement> moved = TouchEditing.move(list, "test-box", 1.20f, 1.10f);
        TouchElement el = TouchEditing.find(moved, "test-box");
        assertNotNull(el);
        assertTrue(el.cx <= 0.90f + 1e-6f);
        assertTrue(el.cy <= 0.90f + 1e-6f);
        assertEquals(0.90f, el.cx, 1e-6f);
        assertEquals(0.90f, el.cy, 1e-6f);
    }

    @Test
    public void testRemoveAndMissingList() {
        List<TouchElement> defaults = TouchDefaults.gamepad(LAND);
        assertEquals(13, defaults.size());
        List<TouchElement> result = TouchEditing.remove(defaults, "pad-lb");
        assertEquals(12, result.size());
        List<TouchElement> missing = TouchEditing.missing(result, PAD, LAND);
        assertNotNull(TouchEditing.find(missing, "pad-lb"));
    }

    @Test
    public void testAddAtCenter() {
        List<TouchElement> list = TouchDefaults.gamepad(LAND);
        TouchElement guideTemplate = TouchEditing.find(TouchDefaults.all(LAND), "pad-guide");
        assertNotNull(guideTemplate);
        List<TouchElement> after = TouchEditing.addAtCenter(list, guideTemplate);
        TouchElement added = TouchEditing.find(after, "pad-guide");
        assertNotNull(added);
        assertEquals(0.50f, added.cx, 1e-6f);
        assertEquals(0.35f, added.cy, 1e-6f);
    }

    @Test
    public void testSanitizeGameKeyFileName() {
        String name = TouchStore.fileName("God of War: Ragnarök / Steam");
        assertTrue(name.matches("^[a-zA-Z0-9_\\-]+-[0-9a-f]+\\.json$"));
    }
}
