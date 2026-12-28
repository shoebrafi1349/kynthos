package app.kynthos.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Remote keys and app links for the TV protocol, kept apart from Android so they can be tested. */
final class GoogleRemoteKeys {
    /** The protocol's KEYCODE_POWER: a short press flips the TV between on and standby. */
    static final int KEYCODE_POWER = 26;
    private static final String MARKET_LAUNCH = "market://launch?id=";

    private GoogleRemoteKeys() {}

    /**
     * The protocol's key codes are Android's own, so most keys pass straight through. Power is the
     * exception: the screen's Power button is sleep, which cannot wake the TV, so it sends the
     * power key that toggles.
     */
    static int code(TvRemote.Key key) {
        return key == TvRemote.Key.POWER ? KEYCODE_POWER : key.keyCode;
    }

    /** A web link or other scheme goes as it is; a bare package name becomes a Play Store "launch" link. */
    static String appLink(String idOrLink) {
        String s = idOrLink == null ? "" : idOrLink.trim();
        return s.contains("://") ? s : MARKET_LAUNCH + s;
    }

    /**
     * The protocol cannot list the TV's apps, only open one by link, so these are the well known
     * ones; a link to an app that is not on the TV simply opens its store page.
     */
    static List<TvRemote.TvApp> knownApps() {
        List<TvRemote.TvApp> apps = new ArrayList<>();
        apps.add(new TvRemote.TvApp("com.teamsmart.videomanager.tv", "SmartTube"));
        apps.add(new TvRemote.TvApp("https://www.netflix.com", "Netflix"));
        apps.add(new TvRemote.TvApp("com.spotify.tv.android", "Spotify"));
        apps.add(new TvRemote.TvApp("https://www.hotstar.com", "JioHotstar"));
        apps.add(new TvRemote.TvApp("com.stremio.one", "Stremio"));
        apps.add(new TvRemote.TvApp("https://app.primevideo.com", "Prime Video"));
        apps.add(new TvRemote.TvApp("https://www.youtube.com", "YouTube"));
        apps.add(new TvRemote.TvApp("com.android.vending", "Play Store"));
        return Collections.unmodifiableList(apps);
    }
}
