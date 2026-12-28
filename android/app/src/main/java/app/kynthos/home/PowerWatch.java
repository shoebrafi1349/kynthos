package app.kynthos.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The decision part of the phone's PC power warnings (round-17 frames 4a and 4b): fed one sample of
 * the PC's power every 30 seconds during a stream, it says which warning (if any) to show now.
 * Pure Java, no Android: PowerWatcher does the polling and the notifications.
 */
final class PowerWatch {
    enum Event { CHARGER_LOST, BATTERY_LOW }

    /** Battery at or under this is the second, louder low warning. */
    static final int CRITICAL_PERCENT = 15;

    /** The low warning re-arms only this many points above the threshold, so 29%/31% does not repeat it. */
    static final int REARM_MARGIN = 3;

    /** What the PC said about its power; percent is null when unknown. */
    static final class Sample {
        final boolean hasBattery;
        final boolean charging;
        final boolean onBattery;
        final Integer percent;

        Sample(boolean hasBattery, boolean charging, boolean onBattery, Integer percent) {
            this.hasBattery = hasBattery;
            this.charging = charging;
            this.onBattery = onBattery;
            this.percent = percent;
        }

        boolean pluggedIn() {
            return charging || !onBattery;
        }
    }

    private boolean wasPluggedIn;
    private boolean seenSample;
    private boolean chargerLostShown;
    private boolean lowShown;
    private boolean criticalShown;

    /**
     * One new sample. enabled and thresholdPercent come from Settings; muted is "mute this game"
     * for the rest of the stream. Muting only silences: the tracking carries on.
     */
    List<Event> next(Sample s, boolean enabled, int thresholdPercent, boolean muted) {
        if (s == null || !s.hasBattery) return Collections.emptyList();
        List<Event> out = new ArrayList<>();
        boolean pluggedIn = s.pluggedIn();
        if (pluggedIn) {
            chargerLostShown = false;
            lowShown = false;
            criticalShown = false;
        } else {
            if (seenSample && wasPluggedIn && !chargerLostShown) {
                chargerLostShown = true;
                out.add(Event.CHARGER_LOST);
            }
            addLowEvents(s.percent, thresholdPercent, out);
        }
        wasPluggedIn = pluggedIn;
        seenSample = true;
        return enabled && !muted ? out : Collections.<Event>emptyList();
    }

    private void addLowEvents(Integer percent, int threshold, List<Event> out) {
        if (percent == null) return;
        if (percent >= threshold + REARM_MARGIN) {
            lowShown = false;
            criticalShown = false;
        }
        if (percent > threshold) return;
        boolean critical = percent <= CRITICAL_PERCENT;
        if (!lowShown || (critical && !criticalShown)) out.add(Event.BATTERY_LOW);
        lowShown = true;
        if (critical) criticalShown = true;
    }
}
