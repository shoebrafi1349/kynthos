package app.kynthos.home;

/**
 * Pure state transition engine for Kynthos TV alarm triggers, presentation,
 * snooze rules, and dismissal.
 */
public final class AlarmDecision {
    private AlarmDecision() {}

    public enum TriggerResult {
        MISSED,
        RING
    }

    public enum Presentation {
        FULL_SCREEN,
        CARD_OVERLAY
    }

    /**
     * Determines whether an alarm should ring or be marked missed.
     * When the TV display is off, alarms do not wake the display and are marked missed.
     */
    public static TriggerResult evaluateTrigger(Alarm alarm, boolean isTvOn) {
        if (!isTvOn) {
            return TriggerResult.MISSED;
        }
        return TriggerResult.RING;
    }

    /**
     * Determines presentation style based on whether the Kynthos launcher is in front.
     * If the launcher is in front, show full screen ring view.
     * If another app is active, show card overlay via accessibility overlay.
     */
    public static Presentation ringPresentation(boolean isLauncherInFront) {
        if (isLauncherInFront) {
            return Presentation.FULL_SCREEN;
        }
        return Presentation.CARD_OVERLAY;
    }

    public static final class SnoozeResult {
        public final boolean ok;
        public final int newFireTimeMinutes;
        public final int newSnoozeCount;
        public final String error;

        public SnoozeResult(boolean ok, int newFireTimeMinutes, int newSnoozeCount, String error) {
            this.ok = ok;
            this.newFireTimeMinutes = newFireTimeMinutes;
            this.newSnoozeCount = newSnoozeCount;
            this.error = error;
        }
    }

    /**
     * Evaluates a snooze action against the alarm's max snoozes limit.
     */
    public static SnoozeResult snooze(Alarm alarm, int currentSnoozeCount) {
        return snooze(alarm, currentSnoozeCount, alarm != null ? alarm.t : 0);
    }

    public static SnoozeResult snooze(Alarm alarm, int currentSnoozeCount, int currentMinutes) {
        if (alarm == null) {
            return new SnoozeResult(false, currentMinutes, currentSnoozeCount, "Alarm is null");
        }
        if (currentSnoozeCount >= alarm.maxSn) {
            return new SnoozeResult(false, currentMinutes, currentSnoozeCount, "No snoozes left");
        }
        int interval = alarm.snooze > 0 ? alarm.snooze : 10;
        int nextTime = (currentMinutes + interval) % 1440;
        return new SnoozeResult(true, nextTime, currentSnoozeCount + 1, null);
    }

    public static final class DismissResult {
        public final boolean shouldRemove;
        public final boolean updatedOn;

        public DismissResult(boolean shouldRemove, boolean updatedOn) {
            this.shouldRemove = shouldRemove;
            this.updatedOn = updatedOn;
        }
    }

    /**
     * Evaluates a dismiss action. Nap alarms are removed; one-time alarms are switched off.
     */
    public static DismissResult dismiss(Alarm alarm) {
        if (alarm == null) {
            return new DismissResult(false, false);
        }
        if (alarm.nap) {
            return new DismissResult(true, alarm.on);
        }
        boolean hasAnyDay = false;
        if (alarm.days != null) {
            for (int d : alarm.days) {
                if (d != 0) {
                    hasAnyDay = true;
                    break;
                }
            }
        }
        if (!hasAnyDay) {
            alarm.on = false;
            return new DismissResult(false, false);
        }
        return new DismissResult(false, alarm.on);
    }
}
