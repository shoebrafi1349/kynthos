package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonObject;

import java.util.function.Consumer;

/**
 * The line under the TV tab's Screensaver card (round 65): the real setting ("Family wall · after 10 min", or "Off"),
 * where the card used to say a fixed "Gallery · after 10 min". The line is worked out from the settings the TV
 * shared, kept on the phone so the card shows the last known one at once and updates when the TV answers.
 */
final class SaverLine {
    private static final String PREFS = "kynthos_saver_line";
    private static final String KEY = "line";
    private static final String UNKNOWN = "Tap to set up";

    private SaverLine() {}

    /** Pure: "Off", or the template's name and the idle wait. */
    static String line(ScreensaverSettings s) {
        if (s == null || !s.on) return "Off";
        return TvSettings.row("tpl").optionLabel(s.style) + " · after " + s.afterMin + " min";
    }

    /** As {@link #line(ScreensaverSettings)}, but "Custom" once the layout was edited away from its template (audit A5). */
    static String line(KynthosWall wall) {
        if (wall == null || !wall.settings.on) return "Off";
        String name = StudioLogic.isCustom(wall.layout, wall.settings.style)
                ? "Custom" : TvSettings.row("tpl").optionLabel(wall.settings.style);
        return name + " · after " + wall.settings.afterMin + " min";
    }

    static String cached(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, UNKNOWN);
    }

    /** Asks the TV's shared wall (through the PC) and hands over the fresh line on the UI thread; keeps it for next time. */
    static void refresh(Activity a, Consumer<String> done) {
        KynthosApi api = TvEvents.api(a);
        KynthosTasks.runQuiet(a, api::tvWall, r -> {
            JsonObject wall = r != null && r.has("wall") && r.get("wall").isJsonObject() ? r.getAsJsonObject("wall") : null;
            if (wall == null) return;
            String line = line(KynthosWall.fromJson(wall.toString()));
            SharedPreferences.Editor e = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
            e.putString(KEY, line).apply();
            done.accept(line);
        }, () -> { });
    }
}
