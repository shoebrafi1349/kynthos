package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class MacroTest {
    private static final short CTRL = 162;
    private static final short Q = 81;
    private static final short E = 69;

    @Test
    public void aStepPressesInOrderAndReleasesInReverse() {
        List<KynthosMacro.Event> t = KynthosMacro.timeline(Arrays.asList(new KynthosMacro.Step(new short[]{CTRL, Q}, 50, 0)));
        assertEquals(4, t.size());
        assertTrue(t.get(0).down && t.get(0).key == CTRL && t.get(0).atMs == 0);
        assertTrue(t.get(1).down && t.get(1).key == Q && t.get(1).atMs == 0);
        assertTrue(!t.get(2).down && t.get(2).key == Q && t.get(2).atMs == 50);
        assertTrue(!t.get(3).down && t.get(3).key == CTRL && t.get(3).atMs == 50);
    }

    @Test
    public void stepsAreSpacedByHoldPlusDelay() {
        List<KynthosMacro.Step> steps = Arrays.asList(
                new KynthosMacro.Step(new short[]{Q}, 40, 100),
                new KynthosMacro.Step(new short[]{E}, 40, 0));
        List<KynthosMacro.Event> t = KynthosMacro.timeline(steps);
        assertEquals(4, t.size());
        assertEquals(140, t.get(2).atMs);
        assertEquals(E, t.get(2).key);
        assertTrue(t.get(2).down);
        assertEquals(180, KynthosMacro.totalMs(steps));
    }

    @Test
    public void aReleaseAndTheNextPressAtTheSameInstantKeepTheirOrder() {
        List<KynthosMacro.Event> t = KynthosMacro.timeline(Arrays.asList(
                new KynthosMacro.Step(new short[]{Q}, 40, 0), new KynthosMacro.Step(new short[]{Q}, 40, 0)));
        assertFalse(t.get(1).down);
        assertTrue(t.get(2).down);
        assertEquals(t.get(1).atMs, t.get(2).atMs);
    }

    @Test
    public void everyKeyPressedIsReleased() {
        List<KynthosMacro.Step> steps = Arrays.asList(KynthosMacro.Step.of(Q, E), KynthosMacro.Step.of(CTRL), KynthosMacro.Step.of(Q).withDelay(0));
        int down = 0;
        for (KynthosMacro.Event e : KynthosMacro.timeline(steps)) down += e.down ? 1 : -1;
        assertEquals(0, down);
    }

    @Test
    public void anEmptyMacroDoesNothing() {
        assertTrue(KynthosMacro.timeline(new ArrayList<KynthosMacro.Step>()).isEmpty());
        assertEquals(0, KynthosMacro.totalMs(new ArrayList<KynthosMacro.Step>()));
    }

    @Test
    public void timesAndKeyCountsAreLimited() {
        KynthosMacro.Step s = new KynthosMacro.Step(new short[]{1, 2, 3, 4, 5, 6}, 99_999, 99_999);
        assertEquals(KynthosMacro.MAX_KEYS_PER_STEP, s.keys.length);
        assertEquals(KynthosMacro.MAX_HOLD_MS, s.holdMs);
        assertEquals(KynthosMacro.MAX_DELAY_MS, s.delayMs);
        assertEquals(KynthosMacro.MIN_HOLD_MS, new KynthosMacro.Step(new short[]{1}, 0, 0).holdMs);
    }

    @Test
    public void summaryJoinsKeysWithPlusAndStepsWithCommas() {
        List<KynthosMacro.Step> steps = Arrays.asList(KynthosMacro.Step.of(Q), KynthosMacro.Step.of(CTRL, E));
        assertEquals("Q, Ctrl+E", KynthosMacro.summary(steps, vk -> vk == Q ? "Q" : vk == E ? "E" : "Ctrl"));
    }

    @Test
    public void nudgingStepsThroughTheChoicesAndStopsAtTheEnds() {
        int[] c = KynthosMacro.HOLD_CHOICES_MS;
        assertEquals(80, KynthosMacro.nudge(c, 60, true));
        assertEquals(40, KynthosMacro.nudge(c, 60, false));
        assertEquals(c[c.length - 1], KynthosMacro.nudge(c, c[c.length - 1], true));
        assertEquals(c[0], KynthosMacro.nudge(c, c[0], false));
        // A value between two choices (a hand-edited file) moves to the next one in that direction.
        assertEquals(100, KynthosMacro.nudge(c, 90, true));
        assertEquals(80, KynthosMacro.nudge(c, 90, false));
    }

    @Test
    public void everyChoiceIsInsideTheLimits() {
        for (int ms : KynthosMacro.HOLD_CHOICES_MS) assertTrue(ms >= KynthosMacro.MIN_HOLD_MS && ms <= KynthosMacro.MAX_HOLD_MS);
        for (int ms : KynthosMacro.DELAY_CHOICES_MS) assertTrue(ms >= 0 && ms <= KynthosMacro.MAX_DELAY_MS);
    }

    @Test
    public void editingTheStepListNeverChangesTheOriginal() {
        List<KynthosMacro.Step> a = Arrays.asList(KynthosMacro.Step.of(Q), KynthosMacro.Step.of(E));
        List<KynthosMacro.Step> moved = KynthosMacro.moveUp(a, 1);
        assertEquals(E, moved.get(0).keys[0]);
        assertEquals(Q, a.get(0).keys[0]);
        assertEquals(1, KynthosMacro.removeAt(a, 0).size());
        assertEquals(2, KynthosMacro.removeAt(a, 5).size());
        assertEquals(3, KynthosMacro.append(a, KynthosMacro.Step.of(CTRL)).size());
        assertEquals(200, KynthosMacro.replaceAt(a, 0, a.get(0).withHold(200)).get(0).holdMs);
        assertEquals(KynthosMacro.DEFAULT_HOLD_MS, a.get(0).holdMs);
    }

    @Test
    public void aMacroCannotGrowPastTheStepLimit() {
        List<KynthosMacro.Step> steps = new ArrayList<>();
        for (int i = 0; i < KynthosMacro.MAX_STEPS + 5; i++) steps = KynthosMacro.append(steps, KynthosMacro.Step.of(Q));
        assertEquals(KynthosMacro.MAX_STEPS, steps.size());
    }

    @Test
    public void aMacroButtonIsLabelledByItsFirstStep() {
        KynthosMacro.KeyNames names = vk -> vk == Q ? "Q" : "Ctrl";
        assertEquals("Macro", KynthosMacro.label(new ArrayList<KynthosMacro.Step>(), names));
        assertEquals("Q", KynthosMacro.label(Arrays.asList(KynthosMacro.Step.of(Q)), names));
        assertEquals("Ctrl+Q +2", KynthosMacro.label(Arrays.asList(KynthosMacro.Step.of(CTRL, Q), KynthosMacro.Step.of(Q), KynthosMacro.Step.of(Q)), names));
    }

    @Test
    public void newStepKeysPutTheLitModifiersFirstAndNeverRepeatOne() {
        assertArrayEquals(new short[]{162, 81}, MacroEditor.stepKeys(new boolean[]{true, false, false}, 81));
        assertArrayEquals(new short[]{162, 160, 164, 81}, MacroEditor.stepKeys(new boolean[]{true, true, true}, 81));
        assertArrayEquals(new short[]{160}, MacroEditor.stepKeys(new boolean[]{false, true, false}, 160));
        assertArrayEquals(new short[]{81}, MacroEditor.stepKeys(new boolean[]{false, false, false}, 81));
    }
}
