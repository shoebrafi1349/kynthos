package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.HapticFeedbackConstants;
import android.view.View;

/**
 * How the TV remote feels (round 62). Each kind is composed from vibration primitives on Android 11+
 * phones that support them, and is a system haptic constant elsewhere. The settings live in this phone's
 * preferences; nothing is sent to the TV.
 */
final class RemoteFeel {
    static final String LEVEL_OFF = "off";
    static final String LEVEL_LIGHT = "light";
    static final String LEVEL_STRONG = "strong";

    private static final String PREFS = "kynthos_remote_feel";
    private static final String K_LEVEL = "level";
    private static final String K_TICKS = "ticks";
    private static final String K_EDGE = "edge";
    private static final String K_SOUND = "sound";
    private static final int PRIMITIVE_GAP_MS = 60;
    private static final int BUZZ_MS = 80;

    /** The feels of the round 62 table. */
    /** BUZZ is the one long low buzz of "TV not reachable"; REJECT is the two low taps of the end of a row. */
    enum Kind { TICK, CLICK, SOFT, LOWTICK, THUD, REJECT, DOUBLE, BUZZ }

    private final Context context;
    private final SharedPreferences prefs;
    private final Vibrator vibrator;

    RemoteFeel(Context c) {
        context = c.getApplicationContext();
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
    }

    String level() {
        return prefs.getString(K_LEVEL, LEVEL_LIGHT);
    }

    void setLevel(String level) {
        prefs.edit().putString(K_LEVEL, level).apply();
    }

    boolean swipeTicks() {
        return prefs.getBoolean(K_TICKS, true);
    }

    void setSwipeTicks(boolean on) {
        prefs.edit().putBoolean(K_TICKS, on).apply();
    }

    boolean endBump() {
        return prefs.getBoolean(K_EDGE, true);
    }

    void setEndBump(boolean on) {
        prefs.edit().putBoolean(K_EDGE, on).apply();
    }

    boolean clickSound() {
        return prefs.getBoolean(K_SOUND, false);
    }

    void setClickSound(boolean on) {
        prefs.edit().putBoolean(K_SOUND, on).apply();
    }

    /** Plays one feel. The anchor view carries the system haptic fallback. */
    void play(View anchor, Kind kind) {
        float gain = RemoteFeelLogic.gain(level());
        if (gain <= 0f) return;
        if (clickSound()) {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD);
        }
        if (!playPrimitives(kind, gain)) anchor.performHapticFeedback(fallback(kind));
    }

    private boolean playPrimitives(Kind kind, float gain) {
        if (vibrator == null || !vibrator.hasVibrator()) return false;
        try {
            if (kind == Kind.REJECT && Build.VERSION.SDK_INT >= 26) {
                int amp = Math.max(1, Math.round(255 * RemoteFeelLogic.scale(0.55f, gain)));
                vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0, 12, 58, 12}, new int[]{0, amp, 0, amp}, -1));
                return true;
            }
            if (kind == Kind.BUZZ && Build.VERSION.SDK_INT < 30 && Build.VERSION.SDK_INT >= 26) {
                int amp = Math.max(1, Math.round(255 * RemoteFeelLogic.scale(0.6f, gain)));
                vibrator.vibrate(VibrationEffect.createOneShot(BUZZ_MS, amp));
                return true;
            }
            if (Build.VERSION.SDK_INT < 30) return false;
            return composeAndPlay(kind, gain);
        } catch (RuntimeException e) {
            return false; // a phone that refuses falls back to the system haptic
        }
    }

    private boolean composeAndPlay(Kind kind, float gain) {
        if (Build.VERSION.SDK_INT < 30) return false;
        int[] ids = primitivesFor(kind);
        for (int id : ids) {
            if (!vibrator.areAllPrimitivesSupported(id)) return false;
        }
        VibrationEffect.Composition c = VibrationEffect.startComposition();
        float scale = RemoteFeelLogic.scale(baseScale(kind), gain);
        for (int i = 0; i < ids.length; i++) {
            c.addPrimitive(ids[i], scale, i == 0 || kind == Kind.BUZZ ? 0 : PRIMITIVE_GAP_MS);
        }
        vibrator.vibrate(c.compose());
        return true;
    }

    private static int[] primitivesFor(Kind kind) {
        if (Build.VERSION.SDK_INT < 30) return new int[0];
        switch (kind) {
            case CLICK: case SOFT: return new int[]{VibrationEffect.Composition.PRIMITIVE_CLICK};
            case LOWTICK: return new int[]{VibrationEffect.Composition.PRIMITIVE_LOW_TICK};
            case THUD: return new int[]{VibrationEffect.Composition.PRIMITIVE_THUD};
            case DOUBLE: return new int[]{VibrationEffect.Composition.PRIMITIVE_TICK, VibrationEffect.Composition.PRIMITIVE_TICK};
            case REJECT: case BUZZ: return new int[]{VibrationEffect.Composition.PRIMITIVE_THUD, VibrationEffect.Composition.PRIMITIVE_THUD};
            default: return new int[]{VibrationEffect.Composition.PRIMITIVE_TICK};
        }
    }

    private static float baseScale(Kind kind) {
        switch (kind) {
            case CLICK: return 0.9f;
            case SOFT: return 0.6f;
            case LOWTICK: return 0.3f;
            case THUD: return 1f;
            case BUZZ: return 0.6f;
            default: return 0.5f;
        }
    }

    private static int fallback(Kind kind) {
        switch (kind) {
            case CLICK: return HapticFeedbackConstants.KEYBOARD_TAP;
            case SOFT: return HapticFeedbackConstants.VIRTUAL_KEY;
            case THUD: case BUZZ: return HapticFeedbackConstants.LONG_PRESS;
            case REJECT: return Build.VERSION.SDK_INT >= 30 ? HapticFeedbackConstants.REJECT : HapticFeedbackConstants.LONG_PRESS;
            default: return Build.VERSION.SDK_INT >= 27 ? HapticFeedbackConstants.CLOCK_TICK : HapticFeedbackConstants.VIRTUAL_KEY;
        }
    }
}
