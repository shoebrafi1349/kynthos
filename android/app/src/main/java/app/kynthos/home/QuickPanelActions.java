package app.kynthos.home;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * What each tile of the Kynthos quick panel does (round 48). Every action is a plain Android settings
 * intent or an existing Kynthos call, so nothing is faked. Nothing here throws: a tile that cannot do its
 * job says so in a short message and the panel stays usable.
 */
final class QuickPanelActions {
    private static final String TAG = "QuickPanelActions";

    /** Picture settings have no public action; these are tried in order, then the general settings. */
    private static final String[] PICTURE_ACTIONS = {
            "android.settings.PICTURE_SETTINGS",
            "com.android.tv.settings.PICTURE",
            Settings.ACTION_DISPLAY_SETTINGS};

    private QuickPanelActions() {}

    /** What the panel does after a tile ran. */
    enum After { CLOSE, STAY, INPUTS }

    static After run(Context s, String key) {
        try {
            switch (key) {
                case QuickPanelLogic.INPUT_KYNTHOS:
                    TvInput.toKynthos(s);
                    return After.CLOSE;
                case QuickPanelLogic.INPUT_HDMI:
                    // A TV with no HDMI input says so (a toast) and the panel stays open (round 67).
                    return TvInput.toHdmi1(s) ? After.CLOSE : After.STAY;
                case QuickPanelLogic.SWITCH_HOME:
                    launcher(s, KynthosLauncherActivity.EXTRA_SWITCH_HOME);
                    return After.CLOSE;
                case QuickPanelLogic.ALL_APPS:
                    launcher(s, KynthosLauncherActivity.EXTRA_OPEN_DRAWER);
                    return After.CLOSE;
                case QuickPanelLogic.SLEEP_TIMER:
                    stepSleep(s);
                    return After.STAY;
                case QuickPanelLogic.SCREENSAVER:
                    settings(s, Settings.ACTION_DREAM_SETTINGS, Settings.ACTION_DISPLAY_SETTINGS);
                    return After.CLOSE;
                case QuickPanelLogic.INPUTS:
                    return After.INPUTS;
                case QuickPanelLogic.PICTURE:
                    settings(s, PICTURE_ACTIONS);
                    return After.CLOSE;
                case QuickPanelLogic.SOUND:
                    settings(s, Settings.ACTION_SOUND_SETTINGS);
                    return After.CLOSE;
                case QuickPanelLogic.WIFI:
                    settings(s, Settings.ACTION_WIFI_SETTINGS);
                    return After.CLOSE;
                case QuickPanelLogic.BLUETOOTH:
                    openBluetooth(s);
                    return After.CLOSE;
                case QuickPanelLogic.ACCESSIBILITY:
                    settings(s, Settings.ACTION_ACCESSIBILITY_SETTINGS);
                    return After.CLOSE;
                case QuickPanelLogic.POWER:
                    if (!HomeKeyService.openPowerDialog()) say(s, "The power menu needs the Kynthos Home button helper");
                    return After.CLOSE;
                case QuickPanelLogic.KYNTHOS_SETTINGS:
                    launcher(s, KynthosLauncherActivity.EXTRA_OPEN_SETTINGS);
                    return After.CLOSE;
                case QuickPanelLogic.CONTROLLERS:
                    s.startActivity(new Intent(s, ControllersActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return After.CLOSE;
                case QuickPanelLogic.STREAM_QUALITY:
                    // The stream's own quality page: the full settings page would end the stream.
                    app.kynthos.stream.Game stream = app.kynthos.stream.Game.instance;
                    if (stream != null && stream.openStreamQuality()) return After.CLOSE;
                    s.startActivity(new Intent(s, app.kynthos.stream.preferences.StreamSettings.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return After.CLOSE;
                default:
                    return After.STAY;
            }
        } catch (RuntimeException ex) {
            Log.w(TAG, key + " failed: " + ex.getClass().getSimpleName());
            say(s, "That did not open");
            return After.STAY;
        }
    }

    /** Google TV has no Bluetooth settings page of its own; its "connect a device" page is the closest. */
    static void openBluetooth(Context s) {
        settings(s, Settings.ACTION_BLUETOOTH_SETTINGS, "com.google.android.intent.action.CONNECT_INPUT");
    }

    /** The gear in the header: the TV's own Settings. */
    static void openSettings(Context s) {
        settings(s, Settings.ACTION_SETTINGS);
    }

    static int sleepMinutes(Context c) {
        return SleepTimer.minutesLeft(SleepTimer.load(c), System.currentTimeMillis());
    }

    /** OK on the sleep tile walks the steps and wraps to off, like the hold-Back quick menu. */
    private static void stepSleep(Context s) {
        if (!HomeKeyService.isRunning()) {
            say(s, "The sleep timer needs the Kynthos Home button helper");
            return;
        }
        int next = QuickPanelLogic.nextSleepMinutes(sleepMinutes(s));
        long end = next == 0 ? 0 : System.currentTimeMillis() + next * 60_000L;
        SleepTimer.save(s, end);
        HomeKeyService.scheduleSleep(end);
    }

    // ---------------------------------------------------------------- Inputs

    /** HDMI and the other pass-through sources the TV lists, without the hidden ones. */
    static List<TvInputInfo> inputs(Context c) {
        List<TvInputInfo> out = new ArrayList<>();
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return out;
        for (TvInputInfo i : tim.getTvInputList()) {
            if (i.isPassthroughInput() && !i.isHidden(c)) out.add(i);
        }
        // The TV lists them in its own odd order (AV, 2, 3, 1).
        out.sort(java.util.Comparator.comparing(i -> String.valueOf(i.loadLabel(c)), String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    static void switchTo(Context s, TvInputInfo input) {
        try {
            s.startActivity(new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(input.getId()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            TvInput.noteTuned(s, input);
        } catch (RuntimeException ex) {
            say(s, "The TV would not switch to " + input.loadLabel(s));
        }
    }

    // ---------------------------------------------------------------- helpers

    /** The "update ready" notice: Kynthos opens and downloads the build waiting on the PC. */
    static void installUpdate(Context s) {
        try {
            launcher(s, KynthosLauncherActivity.EXTRA_UPDATE_NOW);
        } catch (RuntimeException ex) {
            Log.w(TAG, "update failed: " + ex.getClass().getSimpleName());
            say(s, "That did not open");
        }
    }

    private static void launcher(Context s, String extra) {
        s.startActivity(new Intent(s, KynthosLauncherActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(extra, true));
    }

    /**
     * Starts the first of the given settings actions that some app on the TV answers; else general Settings.
     * It tries to start instead of asking the package manager first: Android 11 and later hide other apps
     * from a resolve check unless they are declared, which would send every tile to the general Settings.
     */
    private static void settings(Context s, String... actions) {
        for (String action : actions) {
            try {
                s.startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException | SecurityException notThere) {
                Log.d(TAG, action + " has no screen on this TV");
            }
        }
        s.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private static void say(Context c, String text) {
        Toast.makeText(c, text, Toast.LENGTH_SHORT).show();
    }
}
