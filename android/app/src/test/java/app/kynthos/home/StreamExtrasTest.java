package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import app.kynthos.home.BatterySaver.Reason;
import app.kynthos.home.BatterySaver.Status;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

import org.junit.Test;

/**
 * Pure-Java unit tests for Stream Settings Extras (Round 81).
 * Tests battery saver throttling, trigger evaluation, quality lookup hierarchy, and Auto ceiling clamping.
 */
public class StreamExtrasTest {

    // ------------------------------------------------------------ 1. Battery Saver Throttling Logic

    @Test
    public void batterySaverThrottlingLogic() {
        // Input: Step(1080, 60, 15000). Expected: Step(1080, 30, 7500).
        Step s1 = StreamPlan.applyBatterySaver(new Step(1080, 60, 15000));
        assertEquals(new Step(1080, 30, 7500), s1);

        // Input: Step(720, 45, 4000). Expected: Step(720, 30, 2000).
        Step s2 = StreamPlan.applyBatterySaver(new Step(720, 45, 4000));
        assertEquals(new Step(720, 30, 2000), s2);

        // Input: Step(360, 30, 1200). Expected: unchanged (saver never raises a lean profile to the 1500 kbps minimum).
        Step s3 = StreamPlan.applyBatterySaver(new Step(360, 30, 1200));
        assertEquals(new Step(360, 30, 1200), s3);
    }

    // ------------------------------------------------------------ 2. Battery Saver Trigger Evaluation

    @Test
    public void batterySaverTriggerEvaluation() {
        // 15% rule: at or under 15 and not charging -> ACTIVE
        BatterySaver.State st1 = new BatterySaver.State(15, false, false, false, 15);
        assertEquals(Status.ACTIVE, BatterySaver.evaluate(st1));
        assertEquals(Reason.BATTERY_LOW, BatterySaver.evaluateReason(st1));
        // 16% is fine
        assertEquals(Status.INACTIVE, BatterySaver.evaluate(16, false, false));
        // charging bypasses low battery
        assertEquals(Status.INACTIVE, BatterySaver.evaluate(10, true, false));
        // heat triggers even while charging
        BatterySaver.State st3 = new BatterySaver.State(80, true, true, false, true, true);
        assertEquals(Reason.HOT, BatterySaver.evaluateReason(st3));
        // OS power saver no longer triggers
        BatterySaver.State st4 = new BatterySaver.State(80, false, true, false, 20);
        assertEquals(Status.INACTIVE, BatterySaver.evaluate(st4));
        // session override honored
        BatterySaver.State st5 = new BatterySaver.State(10, false, false, true, true, true);
        assertEquals(Status.INACTIVE, BatterySaver.evaluate(st5));
    }

    // ------------------------------------------------------------ 3. Quality Lookup Hierarchy

    @Test
    public void qualityLookupHierarchy() {
        // Given: remgame=true, game="wukong" has "sharp", network="home" has "smooth", global="auto". Expected: SHARP.
        Preset p1 = StreamResolver.resolvePreset(true, "good", true, "poor", "ok", "home");
        assertEquals(Preset.GOOD, p1);
        Preset p2 = StreamResolver.resolvePreset(true, "net", true, "poor", "ok", "home");
        assertEquals(Preset.POOR, p2);
        Preset p3 = StreamResolver.resolvePreset(false, "good", true, "poor", "ok", "home");
        assertEquals(Preset.POOR, p3);
        Preset p4 = StreamResolver.resolvePreset(false, "good", false, "poor", "ok", "home");
        assertEquals(Preset.OK, p4);
        Preset p5 = StreamResolver.resolvePreset(true, null, true, null, null, "home");
        assertEquals(Preset.GOOD, p5);
        Preset p6 = StreamResolver.resolvePreset(true, "net", true, null, null, "mobile");
        assertEquals(Preset.POOR, p6);
    }

    // ------------------------------------------------------------ 4. Auto Ceiling Clamping

    @Test
    public void autoCeilingClamping() {
        // Given: link capacity 100 Mb/s (usable 60 Mb/s), ceiling 40 Mb/s. Expected: cap at 40 Mb/s.
        assertEquals(40_000, StreamPlan.resolveAuto(60_000, 40));
        assertEquals(40, StreamPlan.resolveAuto(60, 40));
        assertEquals(40_000, StreamPlan.capAutoCeiling(60_000, 40));

        // Given: link capacity 30 Mb/s (usable 18 Mb/s), ceiling 50 Mb/s. Expected: cap at 18 Mb/s (link share wins).
        assertEquals(18_000, StreamPlan.resolveAuto(18_000, 50));
        assertEquals(18, StreamPlan.resolveAuto(18, 50));
        assertEquals(18_000, StreamPlan.capAutoCeiling(18_000, 50));
    }
}
