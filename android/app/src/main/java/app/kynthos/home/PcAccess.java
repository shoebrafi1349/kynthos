package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * What this phone may do on each PC, as the PC last said (GET /status {@code access}). Only used to
 * leave out buttons the PC would refuse: the PC itself decides what is allowed.
 */
final class PcAccess {
    private static final String PREFS = "kynthos_pc_access";
    private static final String PLAYER = "player";

    private PcAccess() {
    }

    /** True only when the PC said "player". An older PC app says nothing, and then nothing is hidden. */
    static boolean saysPlayOnly(String access) {
        return PLAYER.equals(access);
    }

    /** Whether the PC last said this phone may only play; false until it has answered once. */
    static boolean isPlayOnly(Context context, String pcId) {
        return pcId != null && prefs(context).getBoolean(pcId, false);
    }

    /** Remembers the PC's answer, so the right buttons show at once the next time. */
    static void remember(Context context, String pcId, String access) {
        if (pcId == null) return;
        prefs(context).edit().putBoolean(pcId, saysPlayOnly(access)).apply();
    }

    /** The line under the PC's name while it is on. */
    static String stateLine(boolean hostAnswers, boolean playOnly) {
        if (!hostAnswers) return "on, the streaming host is not answering";
        return playOnly ? "on, ready. This phone can only play." : "on, ready";
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
