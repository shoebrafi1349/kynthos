package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.ScreenType.Type;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Shape;
import app.kynthos.home.StreamPlan.Step;

import org.junit.Test;

import java.util.List;

/**
 * Unit tests covering Stream Profiles: screen type detection, defaults per screen type,
 * Auto learning bounded under the profile ceiling, network-change picker triggers,
 * NetProbe thresholds, 15% battery saver rules, and charging reconnect-once guard.
 */
public class StreamProfilesTest {

    @Test
    public void screenTypeDetectsTvTabletAndPhoneByTvFlagAndSmallestWidth() {
        assertEquals(Type.TV, ScreenType.detect(true, 360));
        assertEquals(Type.TV, ScreenType.detect(true, 800));
        assertEquals(Type.TABLET, ScreenType.detect(false, 600));
        assertEquals(Type.TABLET, ScreenType.detect(false, 840));
        assertEquals(Type.PHONE, ScreenType.detect(false, 599));
        assertEquals(Type.PHONE, ScreenType.detect(false, 411));
    }

    @Test
    public void defaultProfilesMatchContractPerScreenType() {
        // Phone
        assertEquals(new Step(1080, 60, 25_000, Shape.NATIVE), StreamPlan.defaultStep(Type.PHONE, Preset.GOOD));
        assertEquals(new Step(900, 60, 12_000, Shape.NATIVE), StreamPlan.defaultStep(Type.PHONE, Preset.OK));
        assertEquals(new Step(720, 30, 5_000, Shape.NATIVE), StreamPlan.defaultStep(Type.PHONE, Preset.POOR));
        assertEquals(new Step(360, 30, 800, Shape.NATIVE), StreamPlan.defaultStep(Type.PHONE, Preset.VERY_POOR));

        // TV
        assertEquals(new Step(2160, 60, 55_000, Shape.STANDARD), StreamPlan.defaultStep(Type.TV, Preset.GOOD));
        assertEquals(new Step(1080, 60, 24_000, Shape.STANDARD), StreamPlan.defaultStep(Type.TV, Preset.OK));
        assertEquals(new Step(720, 30, 10_000, Shape.STANDARD), StreamPlan.defaultStep(Type.TV, Preset.POOR));
        assertEquals(new Step(480, 30, 1_200, Shape.STANDARD), StreamPlan.defaultStep(Type.TV, Preset.VERY_POOR));

        // Tablet
        assertEquals(new Step(1440, 60, 35_000, Shape.NATIVE), StreamPlan.defaultStep(Type.TABLET, Preset.GOOD));
        assertEquals(new Step(1080, 60, 16_000, Shape.NATIVE), StreamPlan.defaultStep(Type.TABLET, Preset.OK));
        assertEquals(new Step(720, 30, 7_000, Shape.NATIVE), StreamPlan.defaultStep(Type.TABLET, Preset.POOR));
        assertEquals(new Step(360, 30, 1_000, Shape.NATIVE), StreamPlan.defaultStep(Type.TABLET, Preset.VERY_POOR));
    }

    @Test
    public void autoLearningStaysAtOrBelowChosenProfileCeiling() {
        List<Step> phoneLadder = StreamPlan.ladder(false);
        Step okCap = StreamPlan.defaultStep(Type.PHONE, Preset.OK); // 900p60 12 Mbps

        // Struggling steps down under the OK cap
        Step down1 = StreamQuality.learnDown(phoneLadder, okCap);
        assertTrue(StreamPlan.isLeaner(down1, okCap));
        assertTrue(StreamPlan.isNoBetter(down1, okCap));

        Step down2 = StreamQuality.learnDown(phoneLadder, down1);
        assertTrue(StreamPlan.isNoBetter(down2, okCap));

        // Stepping back up recovers inside OK and clears to null upon reaching OK (never above it)
        Step up1 = StreamQuality.learnUp(phoneLadder, down2, okCap);
        assertEquals(down1, up1);
        assertTrue(StreamPlan.isNoBetter(up1, okCap));
        assertNull(StreamQuality.learnUp(phoneLadder, down1, okCap));
    }

    @Test
    public void networkChangeDetectionIncludesHomePrefixAndSkipsSameOrFirstLaunch() {
        String homeRouter = StreamChoice.formatNetChangeKey("home", "192.168.1.");
        String homeHotspot = StreamChoice.formatNetChangeKey("home", "192.168.137.");
        String away = StreamChoice.formatNetChangeKey("away", "10.0.0.");
        String mobile = StreamChoice.formatNetChangeKey("mobile", null);

        assertEquals("home:192.168.1.", homeRouter);
        assertEquals("home:192.168.137.", homeHotspot);
        assertEquals("away", away);
        assertEquals("mobile", mobile);

        // First launch ever (null) or identical key skips picker
        assertFalse(StreamChoice.hasNetworkChangedForLaunch(null, homeRouter));
        assertFalse(StreamChoice.hasNetworkChangedForLaunch(homeRouter, homeRouter));

        // Prefix switch at home or network switch triggers picker
        assertTrue(StreamChoice.hasNetworkChangedForLaunch(homeRouter, homeHotspot));
        assertTrue(StreamChoice.hasNetworkChangedForLaunch(homeRouter, away));
        assertTrue(StreamChoice.hasNetworkChangedForLaunch(away, mobile));

        assertEquals("Home (192.168.1.x)", StreamChoice.netChangeLabel(homeRouter));
        assertEquals("Mobile data", StreamChoice.netChangeLabel(mobile));
    }

    @Test
    public void netProbeClassifiesTiersAndFormatsStats() {
        assertEquals(Preset.GOOD, NetProbe.classify(14, 0));
        assertEquals(Preset.OK, NetProbe.classify(15, 0));
        assertEquals(Preset.OK, NetProbe.classify(10, 1));
        assertEquals(Preset.OK, NetProbe.classify(44, 1));
        assertEquals(Preset.POOR, NetProbe.classify(45, 0));
        assertEquals(Preset.POOR, NetProbe.classify(10, 2));
        assertEquals(Preset.POOR, NetProbe.classify(-1, 5));

        NetProbe.Result good = NetProbe.summarize(new long[]{10, 12, 11, 13, 9}, 5);
        assertEquals(Preset.GOOD, good.tier);
        assertEquals(11, good.rttMs);
        assertEquals(0, good.lossPercent);
        assertEquals("11 ms, 0% loss", good.statsLine());

        NetProbe.Result partial = NetProbe.summarize(new long[]{30, -1, 34, 32, 31}, 5);
        assertEquals(Preset.OK, partial.tier);
        assertEquals(20, partial.lossPercent);
        assertEquals("32 ms, 20% loss", partial.statsLine());

        // NetProbe must never return VERY_POOR automatically.
        assertEquals(Preset.POOR, NetProbe.classify(5000, 100));
        assertEquals(Preset.POOR, NetProbe.summarize(new long[]{-1, -1, -1}, 3).tier);
    }

    @Test
    public void batterySaverEnforces15PercentRuleWithoutPowerSaveTrigger() {
        assertEquals(BatterySaver.Status.ACTIVE, BatterySaver.evaluate(15, false, false));
        assertEquals(BatterySaver.Status.ACTIVE, BatterySaver.evaluate(10, false, false));
        assertEquals(BatterySaver.Status.INACTIVE, BatterySaver.evaluate(16, false, false));
        assertEquals(BatterySaver.Status.INACTIVE, BatterySaver.evaluate(10, true, false));
        assertEquals(BatterySaver.Status.ACTIVE, BatterySaver.evaluate(80, true, true));

        // Legacy powerSave flag and custom thresholds no longer trigger battery saver
        BatterySaver.State powerSaveOnly = new BatterySaver.State(50, false, true, false, false, true, 30, true);
        assertEquals(BatterySaver.Reason.NONE, BatterySaver.evaluateReason(powerSaveOnly));
    }

    @Test
    public void chargingReconnectFiresAtMostOncePerStream() {
        BatterySaver.resetChargingReconnect();
        assertFalse(BatterySaver.consumeChargingReconnect(false));
        assertTrue(BatterySaver.consumeChargingReconnect(true));
        assertFalse(BatterySaver.consumeChargingReconnect(true));

        BatterySaver.resetChargingReconnect();
        assertTrue(BatterySaver.consumeChargingReconnect(true));
    }

    @Test
    public void resolverPrecedenceSupportsGoodOkPoorVeryPoorAndVeryPoorString() {
        assertEquals(Preset.VERY_POOR, StreamResolver.parsePreset("very_poor"));
        assertEquals(Preset.VERY_POOR, StreamResolver.parsePreset("VERY_POOR"));
        assertEquals(Preset.VERY_POOR, StreamResolver.parsePreset("Very_Poor"));
        assertEquals("very_poor", StreamResolver.formatPreset(Preset.VERY_POOR));

        assertEquals(Preset.VERY_POOR, StreamResolver.resolvePreset("Very_Poor", true, "good", true, "good", "good", "home"));
        assertEquals(Preset.VERY_POOR, StreamResolver.resolvePreset(true, "very_poor", true, "good", "ok", "home"));
        assertEquals(Preset.POOR, StreamResolver.resolvePreset(true, "poor", true, "good", "ok", "home"));
        assertEquals(Preset.OK, StreamResolver.resolvePreset(true, "net", true, "ok", "good", "home"));
        assertEquals(Preset.GOOD, StreamResolver.resolvePreset(false, "poor", false, "ok", "good", "mobile"));
        assertEquals(Preset.GOOD, StreamResolver.resolvePreset(false, null, false, null, null, "home"));
        assertEquals(Preset.OK, StreamResolver.resolvePreset(false, null, false, null, null, "away"));
        assertEquals(Preset.POOR, StreamResolver.resolvePreset(false, null, false, null, null, "mobile"));
    }

    @Test
    public void veryGoodIsForThePcHotspot() {
        Step top = StreamPlan.defaultStep(Type.PHONE, Preset.VERY_GOOD);
        assertEquals(new Step(1440, 120, 40_000), top);
        assertEquals(top, StreamPlan.fitVeryGood(top, 1440, true));
        assertEquals(new Step(1440, 60, 40_000), StreamPlan.fitVeryGood(top, 1440, false));
        assertEquals(new Step(1080, 120, 40_000), StreamPlan.fitVeryGood(top, 1080, true));
        assertEquals(StreamPlan.defaultStep(Type.TV, Preset.GOOD), StreamPlan.defaultStep(Type.TV, Preset.VERY_GOOD));

        assertEquals("very_good", StreamChoice.defaultNetQuality(Hotspot.KEY));
        assertEquals("good", StreamChoice.defaultNetQuality("home"));
        assertEquals(Preset.VERY_GOOD, StreamResolver.resolvePreset(false, null, false, null, null, Hotspot.KEY));
        assertEquals(Preset.VERY_GOOD, StreamResolver.parsePreset("very_good"));
        assertEquals("very_good", StreamMigration.migrateQualityValue("very_good", true, false));
        assertEquals("Very good network", StreamPicker.profileCardTitle(Preset.VERY_GOOD));
    }

    @Test
    public void aPhoneCanPick1440WhenItsPanelHasIt() {
        assertEquals(1440, ScreenType.heightsFor(Type.PHONE, 1440)[0]);
        assertEquals(1080, ScreenType.heightsFor(Type.PHONE, 1080)[0]);
        assertEquals(2160, ScreenType.heightsFor(Type.TV, 0)[0]);
    }

    @Test
    public void pickerTitlesAndScreenClampAllowVeryPoorDefaults() {
        assertEquals("Very poor network", StreamPicker.profileCardTitle(Preset.VERY_POOR));
        assertEquals("keeps going on the worst links", StreamPicker.profileBlurb(Preset.VERY_POOR));
        assertTrue(ScreenType.MIN_PROFILE_KBPS <= 800);
    }
}
