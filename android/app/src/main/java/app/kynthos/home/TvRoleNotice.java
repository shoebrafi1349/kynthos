package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A TV that was paired with the phone role is refused every TV-only call ({@code /tv/state}, {@code /tv/wall},
 * the event reads) with a 403 "Only the TV can ...". Without a word it just looks broken, so the first such
 * refusal is logged clearly and shown once on screen (once per app start; the logs name every refusal).
 */
final class TvRoleNotice {
    private static final String TAG = "TvRole";
    static final String MESSAGE = "This TV is paired as a phone. On the PC: Devices > this TV > Only TV mode";
    private static final String REFUSAL_PREFIX = "Only the TV can";
    private static final AtomicBoolean SHOWN = new AtomicBoolean();

    private TvRoleNotice() {}

    /** True for the hub's and the PC's 403 on a TV-only call ("Only the TV can share its state" and the like). */
    static boolean isRoleRefusal(Throwable failure) {
        if (!(failure instanceof KynthosApi.ApiException)) return false;
        KynthosApi.ApiException e = (KynthosApi.ApiException) failure;
        String message = e.getMessage();
        return e.status == 403 && message != null && message.startsWith(REFUSAL_PREFIX);
    }

    /** True the first time it is asked (on this gate), false afterwards. */
    static boolean firstTime(AtomicBoolean gate) {
        return gate.compareAndSet(false, true);
    }

    /**
     * Call from a TV-only call's failure handler. Returns true when {@code failure} was a role refusal (so the
     * caller can skip its generic log line). Safe from any thread.
     */
    static boolean report(Context context, String call, IOException failure) {
        if (!isRoleRefusal(failure)) return false;
        Log.w(TAG, call + " refused: " + failure.getMessage() + ". " + MESSAGE);
        if (firstTime(SHOWN)) {
            Context app = context.getApplicationContext();
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    Toast.makeText(app, MESSAGE, Toast.LENGTH_LONG).show();
                } catch (RuntimeException e) {
                    Log.w(TAG, "notice not shown: " + e.getClass().getSimpleName());
                }
            });
        }
        return true;
    }
}
