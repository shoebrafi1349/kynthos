package app.kynthos.home;

import android.app.Activity;
import android.app.Dialog;
import android.widget.Toast;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The play check for a game paused on the PC with its screen gone: ask, and on "Start again" close the
 * old session, wait for the PC to let it go, then run the normal launch. An old, unreachable or
 * confused PC never blocks a launch: every doubt means "carry on as before".
 */
final class ScreenLost {
    private ScreenLost() {}

    /**
     * Blocking: call off the UI thread. True when the question was put up; the caller must then not
     * launch. {@code launch} runs on the UI thread, once, only after a successful "Start again".
     */
    static boolean askIfLost(Activity a, String appUuid, String title, boolean isDesktop, Runnable launch) {
        if (isDesktop || appUuid == null || appUuid.isEmpty()) return false;
        KynthosConfig config = KynthosConfig.load(a);
        if (config == null) return false;
        KynthosApi.CurrentSession s;
        try {
            s = KynthosApi.quick(config).session();
        } catch (Exception e) {
            return false;
        }
        if (!ScreenGuard.decide(s, appUuid, isDesktop)) return false;
        // A second Play while a question or "Start again" is up does nothing (and does not launch).
        if (!GATE.tryEnter(System.currentTimeMillis())) return true;
        a.runOnUiThread(() -> show(a, config, appUuid, title, launch));
        return true;
    }

    /**
     * From the UI thread: asks if needed, otherwise runs {@code launch} (on the UI thread) at once.
     * {@code isDesktop} is whether the session's app is the Desktop, which is never asked about.
     */
    static void guardResume(Activity a, String appUuid, String title, boolean isDesktop, Runnable launch) {
        new Thread(() -> {
            if (!askIfLost(a, appUuid, title, isDesktop, launch)) a.runOnUiThread(launch);
        }).start();
    }

    /** True while one question or "Start again" sequence is on screen. */
    private static final ScreenGuard.Gate GATE = new ScreenGuard.Gate();

    private static boolean isGone(Activity a) {
        return a.isFinishing() || a.isDestroyed();
    }

    private static void show(Activity a, KynthosConfig config, String appUuid, String title, Runnable launch) {
        if (isGone(a)) {
            GATE.exit();
            return;
        }
        Runnable startAgain = () -> startAgain(a, config, appUuid, title, launch);
        Runnable cancel = GATE::exit;
        try {
            if (KynthosTv.isTv(a)) {
                ScreenLostTv.ask(a, title, startAgain, cancel);
            } else {
                ScreenLostSheet.show(a, title, startAgain, cancel);
            }
        } catch (RuntimeException e) {
            GATE.exit();
        }
    }

    private static void startAgain(Activity a, KynthosConfig config, String appUuid, String title, Runnable launch) {
        if (isGone(a)) {
            GATE.exit();
            return;
        }
        AtomicBoolean cancelled = new AtomicBoolean(false);
        String line = ScreenGuard.closingLine(title);
        Dialog progress = null;
        if (KynthosTv.isTv(a)) {
            progress = ScreenLostTv.progress(a, line, () -> cancelled.set(true));
        } else {
            Toast.makeText(a, line, Toast.LENGTH_LONG).show();
        }
        Dialog shown = progress;
        new Thread(() -> {
            String problem = closeOldSession(config, appUuid);
            a.runOnUiThread(() -> {
                try {
                    if (shown != null) shown.setOnCancelListener(null);
                    if (isGone(a)) return;
                    if (shown != null && shown.isShowing()) shown.dismiss();
                    if (cancelled.get()) return;
                    if (problem == null) {
                        launch.run();
                    } else {
                        Toast.makeText(a, problem, Toast.LENGTH_LONG).show();
                    }
                } finally {
                    GATE.exit();
                }
            });
        }).start();
    }

    /** Ends the session and waits for it to go. Null when all is well, else plain words for the person. */
    private static String closeOldSession(KynthosConfig config, String appUuid) {
        try {
            new KynthosApi(config).endSession();
        } catch (Exception e) {
            return KynthosText.failureWords(e);
        }
        KynthosApi quick = KynthosApi.quick(config);
        boolean gone = ScreenGuard.waitUntilGone(quick::session, appUuid, ScreenGuard.SYSTEM,
                ScreenGuard.WAIT_MS, ScreenGuard.POLL_MS);
        return gone ? null : KynthosText.SOMETHING_WENT_WRONG;
    }
}
