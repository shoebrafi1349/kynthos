package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.List;

/**
 * The TV asks for a weather city: a text card to type it (OK on the keyboard or the button), then a short list to
 * pick from when the search finds several. Public builds ask once on first run, and never when a city is saved
 * (see {@link CityPick#needsAsking}); TV settings, "Weather city", opens the same card to change it. Back leaves
 * the card without choosing; a first-run card then waits until the launcher is opened again.
 */
final class CityPrompt {
    private static boolean askedThisRun;

    private CityPrompt() {}

    /** True when the first-run question should be shown now: a public build, no city saved, not yet asked this run. */
    static boolean due(Context c) {
        if (askedThisRun) return false;
        SharedPreferences p = c.getSharedPreferences("kynthos_status", Context.MODE_PRIVATE);
        return CityPick.needsAsking(PrivateExtras.enabled(), p.getString("city", null), p.getString("lat", null),
                p.getString("lon", null));
    }

    /** Shows the card; {@code saved} runs on the main thread once a city is stored. */
    static void show(Activity a, Runnable saved) {
        askedThisRun = true;
        TvDialog.ask(a, "WEATHER", "Where are you?", "Type your city for the weather on the home screen.", "", "Search",
                typed -> search(a, typed, saved));
    }

    private static void search(Activity a, String typed, Runnable saved) {
        Thread t = new Thread(() -> {
            List<StatusBar.Place> found;
            try {
                found = CityPick.search(typed);
            } catch (Exception e) {
                found = null;
            }
            List<StatusBar.Place> result = found;
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                if (result == null) {
                    KynthosTasks.toast(a, "Could not reach the weather service. Check the internet and try again.");
                    show(a, saved);
                } else if (result.isEmpty()) {
                    KynthosTasks.toast(a, "No city found for that. Try another spelling.");
                    show(a, saved);
                } else if (result.size() == 1) {
                    store(a, result.get(0), saved);
                } else {
                    choose(a, result, saved);
                }
            });
        }, "kynthos-city-search");
        t.setDaemon(true);
        t.start();
    }

    private static void choose(Activity a, List<StatusBar.Place> found, Runnable saved) {
        String[] labels = new String[found.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = found.get(i).name;
        TvDialog.pick(a, "WEATHER", "Which one?", "Pick your city.", labels, "Search again",
                i -> store(a, found.get(i), saved), () -> show(a, saved));
    }

    private static void store(Activity a, StatusBar.Place place, Runnable saved) {
        StatusBar.savePlace(a, new StatusBar.Place(CityPick.shortName(place.name), place.lat, place.lon));
        saved.run();
    }
}
