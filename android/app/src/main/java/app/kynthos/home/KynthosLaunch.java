package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;

import app.kynthos.stream.AppView;
import app.kynthos.stream.Game;
import app.kynthos.stream.ShortcutTrampoline;

/**
 * Starts streams for Kynthos's library through the stream engine's own shortcut path, which
 * already handles waking the PC, pairing checks and "quit the running game?".
 */
public final class KynthosLaunch {
    /** "portrait" or "landscape": forces the stream's shape (see Game.onCreate). */
    public static final String EXTRA_ORIENTATION = "app.kynthos.home.ORIENTATION";
    /**
     * An EXTRA_ORIENTATION value for Desktop shortcuts: "the shape Desktop was
     * last opened in", looked up when the shortcut is used, not when it was made.
     */
    public static final String REMEMBERED = "remembered";

    /** Turns {@link #REMEMBERED} in a launch intent into this device's Desktop shape. */
    public static void resolveRemembered(android.content.Context c, android.content.Intent i) {
        if (REMEMBERED.equals(i.getStringExtra(EXTRA_ORIENTATION))) {
            i.putExtra(EXTRA_ORIENTATION, desktopShape(c));
        }
    }

    /** Apollo's portrait virtual-desktop app. */
    public static final String PORTRAIT_DESKTOP = "Mobile";

    private KynthosLaunch() {}

    /**
     * @param orientation the orientation to stream in
     * @param oneOff true for "Launch in ..." (Kynthos sets Apollo up for this launch only),
     *               false for a plain tap (Apollo already matches the saved orientation)
     */
    public static void launch(Activity activity, KynthosApi api, String hostUuid, KynthosApi.LibraryEntry game,
                              String orientation, boolean oneOff) {
        if (game != null && !isDesktopEntry(game) && GameFinds.isMissing(game)) {
            KynthosBlocks.toast(activity, GameFinds.missingPlayMessage(shownName(game)), NoticeLogic.Kind.ERROR, null, null);
            return;
        }
        if (isDesktopEntry(game) && orientation != null) {
            rememberDesktopShape(activity, orientation);
        }
        String appUuid = game == null ? null : game.apollo_uuid;
        String appTitle = game == null ? null : game.title;
        String streamProfile = game == null ? null : game.stream_profile;
        if (appUuid != null && !appUuid.isEmpty()) {
            StreamChoice.setServerProfileForGame(activity, appUuid, streamProfile);
        }
        String shownTitle = game == null ? null : shownName(game.display_name, appTitle);
        new Thread(() -> {
            // A paused game whose screen is gone cannot be resumed: ask first (any doubt means carry on).
            Runnable proceed = () -> new Thread(() -> checkNetAndLaunch(activity, api, hostUuid, appUuid, appTitle, shownTitle, streamProfile, orientation, oneOff)).start();
            if (game != null && ScreenLost.askIfLost(activity, appUuid, cleanName(game), isDesktopEntry(game), proceed)) {
                return;
            }
            checkNetAndLaunch(activity, api, hostUuid, appUuid, appTitle, shownTitle, streamProfile, orientation, oneOff);
        }).start();
    }

    /** Compares current network key against last stream start; prompts picker via NetProbe only on change. */
    private static void checkNetAndLaunch(Activity activity, KynthosApi api, String hostUuid, String appUuid,
                                          String appTitle, String shownTitle, String streamProfile,
                                          String orientation, boolean oneOff) {
        String lastNet = StreamChoice.lastLaunchNetKey(activity);
        String nowNet = StreamChoice.currentNetChangeKey(activity);
        if (!StreamChoice.hasNetworkChangedForLaunch(lastNet, nowNet)) {
            StreamChoice.setLastLaunchNetKey(activity, nowNet);
            launchBody(activity, api, hostUuid, appUuid, appTitle, orientation, oneOff);
            return;
        }
        NetProbe.Result probe = NetProbe.measureBlocking(activity, api);
        activity.runOnUiThread(() -> StreamPicker.show(activity, shownTitle, appUuid, streamProfile, lastNet, nowNet, probe,
                () -> new Thread(() -> launchBody(activity, api, hostUuid, appUuid, appTitle, orientation, oneOff)).start()));
    }

    /** The launch itself, off the UI thread: set Apollo up when asked, then start the stream. */
    private static void launchBody(Activity activity, KynthosApi api, String hostUuid, String appUuid,
                                   String appTitle, String orientation, boolean oneOff) {
        if (!ensureHostPaired(activity)) {
            return;
        }
        if (oneOff) {
            try {
                api.launchOrientation(appUuid, orientation);
            } catch (Exception e) {
                activity.runOnUiThread(() -> Toast.makeText(activity,
                        "Could not set up " + orientation + ". " + KynthosText.failureWords(e), Toast.LENGTH_LONG).show());
                return;
            }
        }
        activity.runOnUiThread(() -> activity.startActivity(intent(activity, hostUuid, appUuid, appTitle, orientation)));
    }

    /**
     * "Launch in ..." from the stream engine's own app grid. With Kynthos paired, Kynthos first sets
     * Apollo up for this launch (portrait: virtual display at 150%); without it,
     * only the stream's shape changes.
     */
    public static void launchApp(Activity activity, String hostUuid, String appUuid, String appName, String orientation) {
        KynthosConfig config = KynthosConfig.load(activity);
        if (config == null || appUuid == null || appUuid.isEmpty()) {
            if ("portrait".equals(orientation)) {
                Toast.makeText(activity, "Pair Kynthos with your PC for 175% scaling in portrait", Toast.LENGTH_SHORT).show();
            }
            activity.startActivity(intent(activity, hostUuid, appUuid, appName, orientation));
            return;
        }
        KynthosApi.LibraryEntry game = new KynthosApi.LibraryEntry();
        game.apollo_uuid = appUuid;
        game.title = appName;
        launch(activity, new KynthosApi(config), hostUuid, game, orientation, true);
    }

    private static final String PREFS = "kynthos_launch";
    private static final String KEY_DESKTOP_SHAPE = "desktop_shape";
    /** Per PC: its streaming host has confirmed this device is paired (set after KynthosHostPair succeeds). */
    private static final String KEY_HOST_PAIRED = "host_paired_";

    /**
     * Makes sure the in-use PC's streaming host knows this device before a stream starts. A device paired
     * with Kynthos on one PC but whose host pairing happened only on another PC (two PCs, a host reset) would
     * otherwise hit the host's bare "PC not paired" error. Runs KynthosHostPair once per PC: already paired
     * passes straight through, otherwise it pairs with a one-time code. Blocking: call off the UI thread.
     *
     * @return true to go on with the stream
     */
    static boolean ensureHostPaired(Activity activity) {
        String pcId = KynthosPcs.inUseId(activity);
        KynthosConfig config = KynthosConfig.load(activity);
        if (pcId == null || config == null) {
            return true; // not a Kynthos PC: the stream reports its own state
        }
        android.content.SharedPreferences prefs =
                activity.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_HOST_PAIRED + pcId, false)) {
            return true;
        }
        activity.runOnUiThread(() ->
                Toast.makeText(activity, "Getting your PC ready to stream...", Toast.LENGTH_SHORT).show());
        KynthosHostPair.Outcome outcome = KynthosHostPair.run(activity, config, DeviceName.get(activity));
        if (outcome.ok) {
            prefs.edit().putBoolean(KEY_HOST_PAIRED + pcId, true).apply();
            return true;
        }
        activity.runOnUiThread(() -> Toast.makeText(activity, outcome.message, Toast.LENGTH_LONG).show());
        return false;
    }

    /** The shape the desktop was last opened in on this device (landscape at first). */
    public static String desktopShape(android.content.Context c) {
        String s = c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString(KEY_DESKTOP_SHAPE, "landscape");
        return "portrait".equals(s) ? "portrait" : "landscape";
    }

    /** Sets the shape the desktop opens in next time (the app sheet's switch). */
    public static void setDesktopShape(android.content.Context c, String shape) {
        rememberDesktopShape(c, shape);
    }

    private static void rememberDesktopShape(android.content.Context c, String shape) {
        c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putString(KEY_DESKTOP_SHAPE, shape).apply();
    }

    /**
     * Opens Apollo's Desktop in the shape it was last opened in on this
     * device. Portrait also sets Apollo up for it (scaling, taskbar).
     */
    static void openDesktop(Activity activity, KynthosApi api, String hostUuid) {
        String shape = desktopShape(activity);
        new Thread(() -> {
            KynthosApi.LibraryEntry desktop = null;
            try {
                int best = Integer.MAX_VALUE;
                for (KynthosApi.ApolloApp app : api.apolloApps()) {
                    if (!isDesktopEntry(app)) continue;
                    int rank = Math.min(desktopRank(app.name), 1); // Windows Desktop first
                    if (rank < best) {
                        best = rank;
                        desktop = Widgets.appEntry(app.uuid, app.name);
                        desktop.is_desktop = app.is_desktop;
                        desktop.display_name = app.display_name;
                    }
                }
            } catch (Exception ignored) {
                // An older Kynthos: open it by name below.
            }
            KynthosApi.LibraryEntry found = desktop;
            activity.runOnUiThread(() -> {
                if (found == null) {
                    activity.startActivity(intent(activity, hostUuid, null, WINDOWS_DESKTOP, shape));
                } else {
                    launch(activity, api, hostUuid, found, shape, "portrait".equals(shape));
                }
            });
        }).start();
    }

    /** The host entry every desktop button opens (migration of 2026-11-08: Remote Input and Remote Monitor are gone). */
    static final String WINDOWS_DESKTOP = "Windows Desktop";
    private static final String BUILT_IN_DESKTOP = "Desktop";

    /** Portrait is offered only for the desktop: the host's "Windows Desktop" entry, or the built-in "Desktop". */
    public static boolean isDesktop(String appName) {
        return desktopRank(appName) != Integer.MAX_VALUE;
    }

    /** The one "is this the desktop" rule for entries: the PC's word when it sends one, else the name. */
    static boolean isDesktopEntry(Boolean isDesktop, String hostName) {
        return isDesktop != null ? isDesktop : isDesktop(hostName);
    }

    static boolean isDesktopEntry(KynthosApi.LibraryEntry e) {
        return e != null && isDesktopEntry(e.is_desktop, e.title);
    }

    static boolean isDesktopEntry(KynthosApi.ApolloApp app) {
        return app != null && isDesktopEntry(app.is_desktop, app.name);
    }

    /** The name to show: the one picked on the PC when there is one, else {@code usual}. Never for launching or keys. */
    static String shownName(String displayName, String usual) {
        String d = displayName == null ? "" : displayName.trim();
        return d.isEmpty() ? usual : d;
    }

    static String shownName(KynthosApi.LibraryEntry e) {
        return shownName(e.display_name, e.title);
    }

    /** {@link #shownName} where the title is shown cleaned of version tags. A picked name stays as typed. */
    static String cleanName(KynthosApi.LibraryEntry e) {
        return shownName(e.display_name, KynthosText.cleanTitle(e.title));
    }

    /** 0 for Windows Desktop (preferred), 1 for the built-in Desktop, MAX_VALUE for anything else. */
    static int desktopRank(String appName) {
        if (appName == null) return Integer.MAX_VALUE;
        String n = appName.trim();
        if (n.equalsIgnoreCase(WINDOWS_DESKTOP)) return 0;
        return n.equalsIgnoreCase(BUILT_IN_DESKTOP) ? 1 : Integer.MAX_VALUE;
    }

    /** Launches an Apollo app by name, e.g. the portrait "Mobile" desktop used to solve a check on the PC. */
    public static void launchByName(Activity activity, String hostUuid, String appName, String orientation) {
        activity.startActivity(intent(activity, hostUuid, null, appName, orientation));
    }

    static Intent intent(android.content.Context context, String hostUuid, String appUuid, String appName, String orientation) {
        Intent i = new Intent(context, ShortcutTrampoline.class);
        i.putExtra(AppView.UUID_EXTRA, hostUuid);
        if (appUuid != null) {
            i.putExtra(Game.EXTRA_APP_UUID, appUuid);
        }
        i.putExtra(Game.EXTRA_APP_NAME, appName);
        if (orientation != null) {
            i.putExtra(EXTRA_ORIENTATION, orientation);
        }
        return i;
    }
}
