package app.kynthos.home;

import android.app.Activity;

import com.google.gson.JsonObject;

import java.util.function.Consumer;

/**
 * The live values behind the Studio canvas and the TV tab's mini wall (round 67): the song playing on the TV, from
 * the state the TV shares, and the PC's status, asked of the PC itself (running a game, awake, or not answering).
 * Nothing here is invented: a value that could not be read is null and the canvas draws what it has.
 */
final class StudioLive {
    /** {title, artist} of the song, or null while nothing plays or the state is stale. */
    final String[] song;
    /** {line, "up" or "down"} for the PC status widget, or null when it could not be asked. */
    final String[] pc;

    StudioLive(String[] song, String[] pc) {
        this.song = song;
        this.pc = pc;
    }

    static StudioLive none() {
        return new StudioLive(null, null);
    }

    /** Reads both in the background; {@code done} runs on the UI thread (always, with whatever was readable). */
    static void load(Activity a, Consumer<StudioLive> done) {
        KynthosApi api = TvEvents.api(a);
        KynthosTasks.runQuiet(a, () -> {
            String[] song = null;
            try {
                JsonObject answer = api.tvState();
                TvPlaying now = TvState.now(answer, System.currentTimeMillis());
                if (now != null && now.title != null && !now.title.isEmpty()) song = new String[]{now.title, now.artist};
            } catch (java.io.IOException ignored) {
                // The song is simply not shown.
            }
            String[] pc;
            try {
                KynthosApi.CurrentSession s = api.session();
                pc = PcStatusLine.line(true, s == null ? null : s.app_name);
            } catch (java.io.IOException e) {
                pc = PcStatusLine.line(false, null);
            }
            return new StudioLive(song, pc);
        }, done::accept, () -> done.accept(none()));
    }
}
