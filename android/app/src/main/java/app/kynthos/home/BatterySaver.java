package app.kynthos.home;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

/**
 * Pure logic and Android monitor for battery and thermal saver throttling.
 * Triggers when battery <= 15% and not charging, or when the device is hot.
 * When active, clamps frame rate to 30 fps and halves bitrate (minimum 1500 kbps).
 */
public final class BatterySaver {

    public static final int THRESHOLD_PERCENT = 15;

    public enum Status {
        ACTIVE,
        INACTIVE
    }

    public enum Reason {
        NONE,
        BATTERY_LOW,
        HOT
    }

    /** State snapshot for pure evaluation. */
    public static final class State {
        public final int battery;
        public final boolean charging;
        public final boolean hot;
        public final boolean tempDisabled;
        public final boolean enabled;
        public final boolean heatEnabled;

        public State(int battery, boolean charging, boolean hot,
                     boolean tempDisabled, boolean enabled, boolean heatEnabled) {
            this.battery = battery;
            this.charging = charging;
            this.hot = hot;
            this.tempDisabled = tempDisabled;
            this.enabled = enabled;
            this.heatEnabled = heatEnabled;
        }

        public State(int battery, boolean charging, boolean powerSave, boolean hot,
                     boolean tempDisabled, boolean enabled, int threshold, boolean heatEnabled) {
            this(battery, charging, hot, tempDisabled, enabled, heatEnabled);
        }

        public State(int battery, boolean charging, boolean powerSave, boolean hot, int threshold) {
            this(battery, charging, hot, false, true, true);
        }
    }

    private static volatile boolean tempDisabled = false;
    private static volatile boolean chargingReconnectUsed = false;

    private BatterySaver() {}

    public static void setTempDisabled(boolean disabled) {
        tempDisabled = disabled;
    }

    public static boolean isTempDisabled() {
        return tempDisabled;
    }

    /** Resets the per-stream charging reconnect guard when a fresh user stream begins. */
    public static void resetChargingReconnect() {
        chargingReconnectUsed = false;
    }

    /** Consumes the single reconnect-on-charge allowance for an active reduced stream. */
    public static boolean consumeChargingReconnect(boolean batterySaverReduced) {
        if (!batterySaverReduced || chargingReconnectUsed) return false;
        chargingReconnectUsed = true;
        return true;
    }

    static boolean isChargingReconnectUsed() {
        return chargingReconnectUsed;
    }

    /** Pure evaluation accepting state POJO. */
    public static Status evaluate(State state) {
        return evaluateReason(state) != Reason.NONE ? Status.ACTIVE : Status.INACTIVE;
    }

    /** Evaluates the active reason if triggered, or Reason.NONE. */
    public static Reason evaluateReason(State state) {
        if (state == null || !state.enabled || state.tempDisabled) {
            return Reason.NONE;
        }
        if (state.battery <= THRESHOLD_PERCENT && !state.charging) {
            return Reason.BATTERY_LOW;
        }
        if (state.heatEnabled && state.hot) {
            return Reason.HOT;
        }
        return Reason.NONE;
    }

    /** Pure check for stream start: (battery <= 15 && !charging) or hot. */
    public static Status evaluate(int battery, boolean charging, boolean hot) {
        return evaluate(new State(battery, charging, hot, false, true, true));
    }

    /** Convenience overload for unit tests: battery, charging, powerSave, hot, thresh. */
    public static Status evaluate(int battery, boolean charging, boolean powerSave, boolean hot, int thresh) {
        return evaluate(new State(battery, charging, powerSave, hot, false, true, thresh, true));
    }

    /** Convenience overload for unit tests: battery, charging, powerSave, hot, thresh, heatEnabled. */
    public static Status evaluate(int battery, boolean charging, boolean powerSave, boolean hot, int thresh, boolean heatEnabled) {
        return evaluate(new State(battery, charging, powerSave, hot, false, true, thresh, heatEnabled));
    }

    /** Convenience overload for unit tests: battery, charging, powerSave, hot, tempDisabled, thresh. */
    public static Status evaluate(int battery, boolean charging, boolean powerSave, boolean hot, boolean tempDisabled, int thresh) {
        return evaluate(new State(battery, charging, powerSave, hot, tempDisabled, true, thresh, true));
    }

    /** Convenience overload for unit tests: full parameter set. */
    public static Status evaluate(int battery, boolean charging, boolean powerSave, boolean hot,
                                  boolean tempDisabled, boolean enabled, int thresh, boolean heatEnabled) {
        return evaluate(new State(battery, charging, powerSave, hot, tempDisabled, enabled, thresh, heatEnabled));
    }

    /** Reads live Android sensors and user preferences into a State POJO. */
    public static State readState(Context context) {
        boolean enabled = StreamChoice.batterySaverEnabled(context);
        boolean heatEnabled = StreamChoice.batterySaverHeat(context);
        boolean sessionDisabled = isTempDisabled();

        int batteryLevel = 100;
        boolean charging = false;
        int temperature = 0;

        try {
            Intent intent = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (intent != null) {
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
                if (scale > 0 && level >= 0) {
                    batteryLevel = Math.round(level * 100f / scale);
                }
                charging = plugged != 0
                        || status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (Exception ignored) {
        }

        boolean hot = false;
        try {
            PowerManager pm = context.getSystemService(PowerManager.class);
            if (pm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                hot = pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE;
            }
        } catch (Exception ignored) {
        }

        if (!hot && temperature > 420) {
            hot = true;
        }

        return new State(batteryLevel, charging, hot, sessionDisabled, enabled, heatEnabled);
    }

    /** True when battery saver is currently triggered on this device. */
    public static boolean isTriggered(Context context) {
        return evaluate(readState(context)) == Status.ACTIVE;
    }

    /** Returns active reason on this device. */
    public static Reason currentReason(Context context) {
        return evaluateReason(readState(context));
    }

    /** User-facing explanation for the active condition. */
    public static String reasonText(Context context) {
        State state = readState(context);
        Reason reason = evaluateReason(state);
        switch (reason) {
            case BATTERY_LOW:
                return "the battery is at " + state.battery + "%";
            case HOT:
                return "the phone is hot";
            default:
                return "";
        }
    }
}
