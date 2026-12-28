package app.kynthos.home;

import android.app.Activity;

import java.util.function.Consumer;

/** Sends one event to the TV through the PC (the phone side of tv_channel.rs), with plain words when it fails. */
final class TvEvents {
    private TvEvents() {}

    static KynthosApi api(Activity a) {
        return new KynthosApi(KynthosConfig.load(a));
    }

    /** What to tell the person: the refusal in plain words, or why the PC could not be reached. */
    static String problem(Exception e) {
        if (e instanceof KynthosApi.ApiException) return TvEvent.problemFor(((KynthosApi.ApiException) e).status);
        return KynthosText.failureWords(e);
    }

    /** Sends {@code kind} off the UI thread; {@code ok} or {@code failed} (with the words to show) runs on it afterwards. */
    static void send(Activity a, String kind, String dataJson, Runnable ok, Consumer<String> failed) {
        KynthosApi api = api(a);
        KynthosTasks.runQuietWith(a, () -> {
            api.tvEvent(kind, dataJson);
            return Boolean.TRUE;
        }, done -> {
            if (ok != null) ok.run();
        }, e -> {
            if (failed != null) failed.accept(problem(e));
        });
    }
}
