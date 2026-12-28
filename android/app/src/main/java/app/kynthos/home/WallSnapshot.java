package app.kynthos.home;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * What the TV adds to the wall file when it shares it with phones (round 67, see docs/review-2026-11/round67-contract.md):
 * the saved sketches (newest first), the games it knows, and under {@code tv} the screen it shows, the input it is on,
 * every input it lists, whether a preview is on, who it is paired as and which Kynthos version runs. The album, notes and
 * reminders are already part of the wall itself ({@link KynthosWall#toJson}). Built fresh at every push, never stored.
 */
final class WallSnapshot {
    private WallSnapshot() {}

    /** "13 Nov, 9:41 pm": how a saved sketch is called on the phone, which has no better name for it. */
    static String sketchName(long atMs, TimeZone zone) {
        if (atMs <= 0) return "Sketch";
        SimpleDateFormat f = new SimpleDateFormat("d MMM, h:mm a", Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(atMs)).replace("AM", "am").replace("PM", "pm");
    }

    /** [{id, name, at}] for the kept sketches, newest first. */
    static JsonArray sketches(Context c) {
        JsonArray a = new JsonArray();
        for (File f : SketchStore.distinctList(c)) {
            long at = SketchStore.savedAt(f);
            JsonObject j = new JsonObject();
            j.addProperty("id", SketchStore.idOf(f));
            j.addProperty("name", sketchName(at, TimeZone.getDefault()));
            j.addProperty("at", at);
            a.add(j);
        }
        return a;
    }

    /** True when {@code inputs} (the TV's list, {@link TvInput#listJson}) holds an HDMI input. */
    static boolean hasHdmi(JsonArray inputs) {
        for (int i = 0; i < inputs.size(); i++) {
            JsonObject o = inputs.get(i).getAsJsonObject();
            if (o.has("type") && "hdmi".equals(o.get("type").getAsString())) return true;
        }
        return false;
    }

    /** The weather parts the wall shows ("34°/21°", "UV 6", "AQI 151"), or null when none was ever read. */
    static com.google.gson.JsonArray weather(Context c) {
        FamilyWeather.Today t = FamilyWeather.lastKnown(c);
        if (t == null) return null;
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        a.add(Math.round(t.high) + "°/" + Math.round(t.low) + "°");
        if (t.uv >= 0) a.add("UV " + t.uv);
        if (t.aqi >= 0) a.add("AQI " + t.aqi);
        return a;
    }

    /** Adds the extras to the shared wall {@code o} (which already holds {@code tv} from TvSettings.snapshot). */
    static void addTo(Context c, JsonObject o) {
        o.add("sketches", sketches(c));
        o.add("games", GameList.toJson(GameList.load(c)));
        JsonObject tv = o.has("tv") && o.get("tv").isJsonObject() ? o.getAsJsonObject("tv") : new JsonObject();
        // The font pair always travels with the fo_* overrides; a phone that lacks it falls back to the Kynthos pair.
        tv.addProperty("pair", Fonts.load(c).pair);
        tv.addProperty("screen", TvStateSync.screen());
        tv.addProperty("screenPkg", TvStateSync.screenPkg());
        tv.add("input", TvInput.currentJson(c));
        JsonArray inputs = TvInput.listJson(c);
        tv.add("inputs", inputs);
        tv.addProperty("hasHdmi", hasHdmi(inputs));
        long now = System.currentTimeMillis();
        tv.addProperty("preview", LayoutPreview.active(now));
        // When "Start from" can still be undone (wall.layout.undo with {}); 0 when there is nothing to undo.
        tv.addProperty("undoUntil", LayoutUndo.until(c, now));
        tv.addProperty("pairedAs", TvSettings.pairedAs(c));
        tv.addProperty("saverAccepted", ScreensaverSetup.isSet(c));
        int sleep = TvSettings.sleepLeft(c);
        if (sleep > 0) tv.addProperty("sleepLeftMin", sleep);
        com.google.gson.JsonArray weather = weather(c);
        if (weather != null) tv.add("weather", weather);
        tv.addProperty("version", KynthosUpdate.installedVersionName(c));
        o.add("tv", tv);
    }
}
