package app.kynthos.home;

import android.app.Activity;
import android.provider.Settings;
import android.widget.Toast;

import app.kynthos.stream.Game;

/**
 * The phone's side of round 63: Play on TV, Move to TV, Play here instead and Stop. Each sends one event
 * through the PC ({@link TvEvents}) and keeps {@link PlayOnTv} in step. The game itself is only ever
 * started by the TV's own launch path, and a move never quits it: the phone just stops streaming.
 */
final class PlayOnTvFlow {
    private PlayOnTvFlow() {}

    /** This phone's name for the TV's "Taking over from ..." line. */
    static String phoneName(Activity a) {
        try {
            String n = Settings.Global.getString(a.getContentResolver(), "device_name");
            if (n != null && !n.trim().isEmpty()) return n.trim();
        } catch (RuntimeException ignored) {
            // Fall back to the model below.
        }
        return android.os.Build.MODEL;
    }

    /** Play on TV: the TV opens the stream; the PC starts the game when the TV connects. */
    static void playOnTv(Activity a, String appUuid, String name, Runnable sent) {
        start(a, appUuid, name, StreamHandoff.REASON_PLAY, sent);
    }

    /** Move to TV: this phone stops streaming but leaves the game running, then the TV picks it up. */
    static void moveToTv(Activity a, String appUuid, String name, Runnable sent) {
        Game stream = Game.instance;
        if (stream != null) stream.disconnect(); // stops streaming only: never the quit path
        start(a, appUuid, name, StreamHandoff.REASON_MOVE, sent);
    }

    private static void start(Activity a, String appUuid, String name, String reason, Runnable sent) {
        String data = StreamHandoff.startData(appUuid, name, reason, phoneName(a));
        if (data == null) {
            Toast.makeText(a, "That game cannot be sent to the TV", Toast.LENGTH_SHORT).show();
            return;
        }
        TvEvents.send(a, StreamHandoff.STREAM_START, data, () -> {
            PlayOnTv.mark(appUuid, name);
            if (sent != null) sent.run();
        }, words -> Toast.makeText(a, "Could not reach the TV. " + words, Toast.LENGTH_LONG).show());
    }

    /**
     * Play here instead: the TV ends its stream and goes home, then {@code resume} takes the running game
     * over on this phone. A TV that cannot be reached does not stop the phone taking its own game back.
     */
    static void playHereInstead(Activity a, Runnable resume) {
        TvEvents.send(a, StreamHandoff.STREAM_STOP, null, () -> {
            PlayOnTv.clear();
            resume.run();
        }, words -> {
            PlayOnTv.clear();
            resume.run();
        });
    }

    /** Stop: the TV goes home, then {@code quit} closes the game on the PC. */
    static void stop(Activity a, Runnable quit) {
        TvEvents.send(a, StreamHandoff.STREAM_STOP, null, () -> {
            PlayOnTv.clear();
            quit.run();
        }, words -> {
            PlayOnTv.clear();
            quit.run();
        });
    }
}
