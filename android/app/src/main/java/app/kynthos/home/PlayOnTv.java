package app.kynthos.home;

/**
 * Which game this phone last sent to the TV (round 63), so the Play tab can show "Playing on the TV"
 * instead of Resume while that game runs. In memory only: a restart of the app forgets it and the card
 * goes back to the plain running-game card, which is the safe state.
 */
final class PlayOnTv {
    private static volatile String appUuid;
    private static volatile String gameName;

    private PlayOnTv() {}

    static void mark(String uuid, String name) {
        gameName = name;
        appUuid = uuid;
    }

    static void clear() {
        appUuid = null;
        gameName = null;
    }

    /** The app on the TV, or null. */
    static String appUuid() {
        return appUuid;
    }

    static String gameName() {
        return gameName;
    }

    static boolean isOnTv(String uuid) {
        String on = appUuid;
        return on != null && on.equals(uuid);
    }
}
