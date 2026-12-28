package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;

/** Which settings questions a page shows, and their words. */
final class KeepSettingsLogic {
    private KeepSettingsLogic() { }

    /** The questions for this page: all of them on Home ({@code gameKey} null), else that game's. */
    static List<KynthosApi.SettingsQuestion> shown(List<KynthosApi.SettingsQuestion> all, String gameKey) {
        List<KynthosApi.SettingsQuestion> out = new ArrayList<>();
        if (all == null) return out;
        for (KynthosApi.SettingsQuestion q : all) {
            if (q != null && q.game_id != null && (gameKey == null || gameKey.equals(q.game_key))) out.add(q);
        }
        return out;
    }

    static String screenName(String screen) {
        if ("tv".equals(screen)) return "TV";
        if ("phone".equals(screen)) return "Phone";
        return "Desk";
    }

    static String heading(KynthosApi.SettingsQuestion q) {
        return "Keep your changes for " + screenName(q.screen) + "?";
    }

    static String detail(KynthosApi.SettingsQuestion q) {
        String game = q.title == null ? "this game" : q.title;
        return "The settings changed while you played " + game + " on the " + screenName(q.screen) + ".";
    }
}
