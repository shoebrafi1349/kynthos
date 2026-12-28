package app.kynthos.home;

import android.content.Context;
import android.media.AudioManager;

/**
 * The volume guard: when the TV wakes, a loud volume comes down to the guard's level. Moved out of the retired
 * quick settings panel (round 54); its line now lives in Kynthos settings.
 */
final class VolumeGuard {
    private static final String PREFS = "kynthos_quick";
    private static final String KEY = "guard";

    private VolumeGuard() {}

    /** The level the volume is capped at when the TV wakes, in percent; 0 is off. */
    static int level(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, 0);
    }

    /** Off, then 25 to 40 in steps of 5, then off again. */
    static int next(int level) {
        return level == 0 ? 25 : level >= 40 ? 0 : level + 5;
    }

    static void save(Context c, int level) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, level).apply();
    }

    static String label(int level) {
        return level > 0 ? "start at " + level : "off";
    }

    /** Called when the TV has woken: brings a loud volume down to the guard's level. */
    static void apply(Context c) {
        int level = level(c);
        if (level <= 0) return;
        AudioManager am = c.getSystemService(AudioManager.class);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cap = Math.round(max * level / 100f);
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) > cap) {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, cap, 0);
        }
    }
}
