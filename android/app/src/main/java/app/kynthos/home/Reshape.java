package app.kynthos.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;

import app.kynthos.stream.LimeLog;
import app.kynthos.stream.binding.PlatformBinding;
import app.kynthos.stream.computers.ComputerManagerService;
import app.kynthos.stream.nvstream.http.ComputerDetails;
import app.kynthos.stream.nvstream.http.HostHttpResponseException;
import app.kynthos.stream.nvstream.http.NvHTTP;
import app.kynthos.stream.utils.ServerHelper;

/**
 * "Launch/Relaunch in Portrait or Landscape" for an app that may already be
 * running. Apollo builds a session's virtual display (shape and Windows
 * scaling) only when the app starts, and resuming keeps the old display, so a
 * new shape needs the session ended first. Only then: a running session of
 * the same shape is resumed. Desktop-style apps restart automatically; games ask.
 */
public final class Reshape {
    private Reshape() {}

    /**
     * The shape (portrait / landscape) of the session running on the PC, as
     * Kynthos recorded it; null when unknown. Blocking: call off the main thread.
     */
    public static String runningShape(Activity activity) {
        KynthosConfig config = KynthosConfig.load(activity);
        if (config == null) return null;
        try {
            KynthosApi.CurrentSession s = new KynthosApi(config).session();
            return s == null ? null : s.orientation;
        } catch (Exception e) {
            return null;
        }
    }

    /** Apollo's desktop entries: ending them closes a virtual screen, not a game. */
    public static boolean isDesktopLike(String appName) {
        return appName != null && (appName.equalsIgnoreCase("Desktop")
                || appName.equalsIgnoreCase("Mobile")
                || appName.toLowerCase().contains("desktop"));
    }

    /** Built on the UI thread, before the trampoline unbinds its manager service. */
    public static NvHTTP http(Activity activity, ComputerDetails computer,
                              ComputerManagerService.ComputerManagerBinder binder) {
        try {
            return new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer), computer.httpsPort,
                    binder.getUniqueId(), computer.serverCert, PlatformBinding.getCryptoProvider(activity));
        } catch (Exception e) {
            LimeLog.warning("Kynthos: could not reach the host to end the session: " + e.getMessage());
            return null;
        }
    }

    /**
     * Ends the host's running session (if any), then runs `next` on the UI thread.
     * Nothing running is fine; a session another device owns cannot be ended here.
     */
    public static void endSessionThen(Activity activity, NvHTTP http, String appName, Runnable next) {
        Toast.makeText(activity, "Restarting " + appName + " in the new shape...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            if (http != null) {
                try {
                    http.quitApp();
                } catch (HostHttpResponseException e) {
                    if (e.getErrorCode() == 599) {
                        activity.runOnUiThread(() -> Toast.makeText(activity,
                                appName + " was started from another device. End it there to change its shape.",
                                Toast.LENGTH_LONG).show());
                    }
                    LimeLog.info("Kynthos: end session: " + e.getMessage());
                } catch (Exception e) {
                    LimeLog.info("Kynthos: end session: " + e.getMessage());
                }
                waitForTeardown(http);
            }
            activity.runOnUiThread(next);
        }).start();
    }

    /** How long Apollo may take to report the session gone. */
    private static final int END_POLL_TRIES = 10;
    private static final long END_POLL_MS = 1000;
    /**
     * After that, the old virtual display is still being removed (and the
     * host's clean-up script runs); a launch inside this window fails to
     * create the new display, and the stream falls back to the old shape.
     */
    private static final long DISPLAY_TEARDOWN_MS = 5000;

    private static void waitForTeardown(NvHTTP http) {
        try {
            for (int i = 0; i < END_POLL_TRIES; i++) {
                String info = http.getServerInfo(true);
                String uuid = http.getCurrentGameUUID(info);
                if (http.getCurrentGame(info) == 0 && (uuid == null || uuid.isEmpty())) {
                    break;
                }
                Thread.sleep(END_POLL_MS);
            }
            Thread.sleep(DISPLAY_TEARDOWN_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LimeLog.info("Kynthos: waiting for the session to end: " + e.getMessage());
        }
    }

    /** For a running game: restart it in the new shape, or keep it and reconnect as it is. */
    public static void confirmRestart(Activity activity, String appName, String orientation,
                                      Runnable restart, Runnable reconnect, Runnable cancel) {
        new AlertDialog.Builder(activity)
                .setTitle("Restart " + appName + " in " + orientation + "?")
                .setMessage(appName + " is running in the other shape. Restarting it applies the new shape"
                        + ("portrait".equals(orientation) ? " and 150% scaling" : "")
                        + ", but unsaved progress is lost.")
                .setPositiveButton("Restart", (d, w) -> restart.run())
                .setNeutralButton("Just reconnect", (d, w) -> reconnect.run())
                .setNegativeButton(android.R.string.cancel, (d, w) -> cancel.run())
                .setOnCancelListener(d -> cancel.run())
                .show();
    }
}
