package app.kynthos.home;

import java.util.List;

/**
 * Pure logic for the TV's Now Playing row (no Android classes, so it is unit tested):
 * which media session to show, where the progress bar is right now, which Spotify app
 * to open, the plain-words copy, and the colour taken from a cover.
 */
final class MediaLogic {
    private MediaLogic() {}

    // PlaybackState values (copied so the tests need no Android).
    static final int STATE_PAUSED = 2;
    static final int STATE_PLAYING = 3;
    static final int STATE_BUFFERING = 6;
    static final int STATE_CONNECTING = 8;

    static final String SPOTIFY_TV = "com.spotify.tv.android";
    static final String SPOTIFY_PHONE = "com.spotify.music";

    /** The TV's own sessions (system UI, launcher, voice) are never a song. */
    private static final String[] SYSTEM_PACKAGES = {
            "android", "com.android.systemui", "com.google.android.tvlauncher",
            "com.google.android.tvrecommendations", "com.google.android.katniss",
            "com.google.android.apps.tv.launcherx", "com.android.tv.settings"};

    /** One active session as the chooser sees it. */
    static final class Candidate {
        final String pkg;
        final int state;

        Candidate(String pkg, int state) {
            this.pkg = pkg;
            this.state = state;
        }
    }

    static boolean isSystemPackage(String pkg, String ownPackage) {
        if (pkg == null) return true;
        if (pkg.equals(ownPackage)) return true;
        for (String s : SYSTEM_PACKAGES) if (s.equals(pkg)) return true;
        return false;
    }

    static boolean isPlaying(int state) {
        return state == STATE_PLAYING || state == STATE_BUFFERING || state == STATE_CONNECTING;
    }

    /**
     * The session to show: a playing one beats a paused one, the TV's own sessions are
     * skipped, stopped ones are ignored. Among equals the first (the system's priority
     * order) wins. Returns the index into the list, or -1 when nothing qualifies.
     */
    static int chooseSession(List<Candidate> sessions, String ownPackage) {
        int paused = -1;
        for (int i = 0; i < sessions.size(); i++) {
            Candidate c = sessions.get(i);
            if (isSystemPackage(c.pkg, ownPackage)) continue;
            if (isPlaying(c.state)) return i;
            if (c.state == STATE_PAUSED && paused < 0) paused = i;
        }
        return paused;
    }

    /**
     * Where the bar is now: the last reported position plus the time since that report
     * times the playback speed, only while playing, kept inside 0..duration.
     */
    static long interpolate(long lastPos, long updateElapsed, long nowElapsed, float speed,
                            boolean playing, long duration) {
        long pos = lastPos;
        if (playing) {
            long dt = Math.max(0, nowElapsed - updateElapsed);
            pos = lastPos + Math.round(dt * (double) speed);
        }
        if (pos < 0) pos = 0;
        if (duration > 0 && pos > duration) pos = duration;
        return pos;
    }

    /** 0..1, or 0 when the length is unknown (live streams report none). */
    static float fraction(long pos, long duration) {
        if (duration <= 0) return 0f;
        return Math.max(0f, Math.min(1f, pos / (float) duration));
    }

    /** "1:32", "12:05", "1:02:03". */
    static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long sec = s % 60;
        if (h > 0) return h + ":" + (m < 10 ? "0" : "") + m + ":" + (sec < 10 ? "0" : "") + sec;
        return m + ":" + (sec < 10 ? "0" : "") + sec;
    }

    /** The Spotify app to open: the TV app first, then the phone app; null when neither is installed. */
    static String pickSpotifyPackage(boolean hasTv, boolean hasPhone) {
        if (hasTv) return SPOTIFY_TV;
        if (hasPhone) return SPOTIFY_PHONE;
        return null;
    }

    /** True when the flat "enabled_notification_listeners" setting lists this app's listener. */
    static boolean isListenerEnabled(String flat, String ownPackage) {
        if (flat == null || flat.isEmpty()) return false;
        for (String part : flat.split(":")) {
            int slash = part.indexOf('/');
            String pkg = slash < 0 ? part : part.substring(0, slash);
            if (pkg.equals(ownPackage)) return true;
        }
        return false;
    }

    /** "Artist · Album", leaving out whichever is missing. */
    static String subtitle(String artist, String album) {
        boolean a = artist != null && !artist.trim().isEmpty();
        boolean b = album != null && !album.trim().isEmpty();
        if (a && b) return artist.trim() + " · " + album.trim();
        if (a) return artist.trim();
        if (b) return album.trim();
        return "";
    }

    /**
     * The colour that stands out most in a cover: pixels are bucketed by hue, weighted by
     * saturation and brightness so greys and near-black do not win. Falls back to the
     * average when the cover is all grey. Returns an opaque ARGB int.
     */
    static int dominantColor(int[] pixels, int fallback) {
        if (pixels == null || pixels.length == 0) return fallback;
        final int buckets = 12;
        double[] weight = new double[buckets];
        double[] r = new double[buckets];
        double[] g = new double[buckets];
        double[] b = new double[buckets];
        double total = 0;
        for (int p : pixels) {
            int pr = (p >> 16) & 0xFF;
            int pg = (p >> 8) & 0xFF;
            int pb = p & 0xFF;
            int max = Math.max(pr, Math.max(pg, pb));
            int min = Math.min(pr, Math.min(pg, pb));
            if (max < 40) continue; // near black
            double sat = max == 0 ? 0 : (max - min) / (double) max;
            if (sat < 0.25) continue; // grey or white
            double hue;
            double d = max - min;
            if (max == pr) hue = ((pg - pb) / d) % 6;
            else if (max == pg) hue = (pb - pr) / d + 2;
            else hue = (pr - pg) / d + 4;
            hue *= 60;
            if (hue < 0) hue += 360;
            int k = Math.min(buckets - 1, (int) (hue / (360.0 / buckets)));
            double w = sat * (max / 255.0);
            weight[k] += w;
            r[k] += pr * w;
            g[k] += pg * w;
            b[k] += pb * w;
            total += w;
        }
        if (total <= 0) return fallback;
        int best = 0;
        for (int k = 1; k < buckets; k++) if (weight[k] > weight[best]) best = k;
        int rr = (int) Math.round(r[best] / weight[best]);
        int gg = (int) Math.round(g[best] / weight[best]);
        int bb = (int) Math.round(b[best] / weight[best]);
        return 0xFF000000 | (rr << 16) | (gg << 8) | bb;
    }

    // ---------------------------------------------------------------- Copy (plain words, remote has no Menu button)

    static final String ACCESS_TITLE = "Show what is playing here";
    static final String ACCESS_BODY_SETTINGS =
            "Allow Kynthos to see your music apps. Open settings, find Kynthos in the list and "
                    + "switch it on. Then songs from Spotify and other apps show up on this screen.";
    static final String ACCESS_OPEN = "Open settings";
    static final String ACCESS_LATER = "Not now";

    /** For a TV with no settings screen for it; {@code packageName} is the app's real package. */
    static String accessBodyNoSettings(String packageName) {
        return "This TV has no screen for it, so it needs a one-time setup from the PC. "
                + "On the PC, open a command window and run: adb shell cmd notification allow_listener "
                + packageName + "/app.kynthos.home.MediaListener";
    }

    static final String PLAYER_TITLE = "Now playing";
    static final String PLAYER_VOLUME = "TV volume";

    static String sourceLabel(String appName, boolean playing) {
        String n = appName == null || appName.isEmpty() ? "Music" : appName;
        return n + " · " + (playing ? "now playing" : "paused");
    }

    static String openSourceLabel(String appName) {
        return "Open " + (appName == null || appName.isEmpty() ? "the music app" : appName);
    }

    static String volumeLabel(int volume, int max) {
        return "◀︎ " + (max <= 0 ? 0 : Math.round(volume * 100f / max)) + " ▶︎";
    }
}
