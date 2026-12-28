package app.kynthos.home;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

/**
 * Honest outcomes for a change sent to the TV (round 67, audit A2, B4, C2). "The hub accepted it" only means sent:
 * it is "on the TV" once the TV's own shared state shows it, which the TV pushes right after applying (see the
 * contract). So after a send the phone says "sent", re-reads the TV's state about once a second for about 5 seconds,
 * and then says either "on the TV" or "queued, applies when the TV wakes" (it is off or asleep and the hub keeps it).
 */
final class StudioAck {
    static final long STEP_MS = 1_000;
    static final long TOTAL_MS = 5_000;

    /** True when the state the TV shared already holds the change. */
    interface Check {
        boolean onTv(TvSettingsState state);
    }

    private StudioAck() {}

    /** Plain polling: {@code onTv} runs once when {@code check} holds, {@code queued} when 5 seconds pass without it. */
    static void watch(Activity a, Check check, Runnable onTv, Runnable queued) {
        Handler h = new Handler(Looper.getMainLooper());
        long started = System.currentTimeMillis();
        Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            TvSettingsState.load(a, s -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                if (s.known && check.onTv(s)) {
                    onTv.run();
                } else if (System.currentTimeMillis() - started >= TOTAL_MS) {
                    queued.run();
                } else {
                    h.postDelayed(step[0], STEP_MS);
                }
            });
        };
        h.postDelayed(step[0], STEP_MS);
    }

    /** How long to wait for something the TV has to create (a photo it downloads, a sketch it saves). */
    static final long CREATE_TOTAL_MS = 12_000;

    /**
     * Waits for the TV to show something new it was asked to create (a photo, a note, a date, a sketch) and hands it
     * over (with the state that shows it): {@code finder} looks at each fresh state and returns the new thing or null. {@code timeout} runs when
     * nothing appeared in {@link #CREATE_TOTAL_MS} (the TV is off, or an older TV that does not share it).
     */
    static <T> void await(Activity a, java.util.function.Function<TvSettingsState, T> finder,
                          java.util.function.BiConsumer<T, TvSettingsState> found, Runnable timeout) {
        Handler h = new Handler(Looper.getMainLooper());
        long started = System.currentTimeMillis();
        Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            TvSettingsState.load(a, s -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                T hit = s.known ? finder.apply(s) : null;
                if (hit != null) {
                    found.accept(hit, s);
                } else if (System.currentTimeMillis() - started >= CREATE_TOTAL_MS) {
                    timeout.run();
                } else {
                    h.postDelayed(step[0], STEP_MS);
                }
            });
        };
        h.postDelayed(step[0], STEP_MS);
    }

    /**
     * The whole sequence for one change: "{what} · sent" now, then "on the TV" or "queued" a few seconds later.
     * {@code action} (label and run, may be null) rides on the first notice only (Preview, Undo).
     */
    static void announce(Activity a, String what, Check check, String actionLabel, Runnable action) {
        KynthosBlocks.toast(a, NoticeLogic.sent(what), NoticeLogic.Kind.OK, actionLabel, action);
        watch(a, check, () -> KynthosBlocks.toast(a, NoticeLogic.onTv(what), NoticeLogic.Kind.OK, actionLabel, action),
                () -> KynthosBlocks.toast(a, NoticeLogic.queued(what), NoticeLogic.Kind.WAITING, null, null));
    }

    /** The failure notice with a Retry that runs {@code retry}. */
    static void failed(Activity a, String words, Runnable retry) {
        KynthosBlocks.toast(a, words == null ? "The TV could not be reached." : words, NoticeLogic.Kind.ERROR,
                retry == null ? null : "Retry", retry);
    }
}
