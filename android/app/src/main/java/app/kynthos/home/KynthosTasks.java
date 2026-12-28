package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;

import java.util.function.Consumer;

/**
 * Runs Kynthos API calls off the UI thread and delivers results back on it. A 401
 * means the PC revoked this phone, so the screen sends the person to pairing.
 */
final class KynthosTasks {
    private KynthosTasks() {}

    interface Work<T> {
        T run() throws Exception;
    }

    interface Done<T> {
        void accept(T value);
    }

    static <T> void run(Activity activity, Work<T> work, Done<T> done) {
        run(activity, work, done, null);
    }

    /** As above; {@code failed} (may be null) runs on the UI thread when the call fails, besides the toast. */
    static <T> void run(Activity activity, Work<T> work, Done<T> done, Runnable failed) {
        start(activity, work, done, ignoringError(failed), true);
    }

    /**
     * As the four-argument {@link #run} but a failure shows no toast, for refreshes that repeat on their own.
     * A 401 still unpairs the phone exactly as {@link #run} does.
     */
    static <T> void runQuiet(Activity activity, Work<T> work, Done<T> done, Runnable failed) {
        start(activity, work, done, ignoringError(failed), false);
    }

    /**
     * As the {@link Runnable} form, but {@code failed} sees the exception, so a screen can tell a PC
     * that did not answer from an HTTP error of an awake PC (see OfflinePages.didNotAnswer).
     */
    static <T> void runQuietWith(Activity activity, Work<T> work, Done<T> done, Consumer<Exception> failed) {
        start(activity, work, done, failed, false);
    }

    private static Consumer<Exception> ignoringError(Runnable failed) {
        return failed == null ? null : e -> failed.run();
    }

    private static <T> void start(Activity activity, Work<T> work, Done<T> done, Consumer<Exception> failed, boolean toastOnFailure) {
        new Thread(() -> {
            try {
                T value = runGuarded(activity, work);
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing()) done.accept(value);
                });
            } catch (Unpaired e) {
                activity.runOnUiThread(() -> {
                    KynthosConfig.forget(activity);
                    toast(activity, "This phone was unpaired from the PC. Pair again.");
                    activity.startActivity(new Intent(activity, PairActivity.class));
                    activity.finish();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (toastOnFailure) toast(activity, failureText(e));
                    if (failed != null && !activity.isFinishing()) failed.accept(e);
                });
            }
        }).start();
    }

    /** Thrown when the paired PC itself answered 401 twice: the phone really was unpaired. */
    private static final class Unpaired extends Exception {
        Unpaired() {
            super("unpaired", null, false, false);
        }
    }

    /**
     * Runs the call. A 401 counts only when the machine that answered is the paired PC (UnpairGuard) and
     * a retry gets the same answer; any other 401 is an ordinary failure.
     */
    private static <T> T runGuarded(Activity activity, Work<T> work) throws Exception {
        try {
            return work.run();
        } catch (KynthosApi.ApiException e) {
            if (e.status != 401 || UnpairGuard.check(activity, e) != UnpairGuard.Decision.CONFIRM) throw e;
            try {
                return work.run();
            } catch (KynthosApi.ApiException again) {
                boolean real = again.status == 401
                        && UnpairGuard.check(activity, again) == UnpairGuard.Decision.CONFIRM;
                if (real) throw new Unpaired();
                throw again;
            }
        }
    }

    /** Plain words for a failed call: never the exception text, which can hold addresses. */
    static String failureText(Throwable e) {
        return KynthosText.failureWords(e);
    }

    static void toast(Activity activity, String message) {
        KynthosBlocks.toast(activity, message);
    }
}
