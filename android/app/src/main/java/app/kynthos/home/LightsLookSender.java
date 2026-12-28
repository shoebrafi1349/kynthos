package app.kynthos.home;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.IOException;
import java.util.function.Consumer;

/**
 * Throttles live-preview look updates and drops pending or stale in-flight preview sends
 * via a generation counter when a final look is applied or a preview is discarded.
 */
final class LightsLookSender {
    private static final long THROTTLE_MS = 150L;

    private final Activity activity;
    private final KynthosApi api;
    private final String pcId;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Consumer<LightsModels.LightsState> onState;
    private final Consumer<Exception> onError;

    private Runnable pendingSend;
    private long lastSentMs;
    private int generation;

    LightsLookSender(
            Activity activity,
            KynthosApi api,
            String pcId,
            Consumer<LightsModels.LightsState> onState,
            Consumer<Exception> onError) {
        this.activity = activity;
        this.api = api;
        this.pcId = pcId;
        this.onState = onState;
        this.onError = onError;
    }

    void sendLook(LightsModels.Look look, boolean throttle, boolean done) {
        cancelPendingCallback();
        final int gen = ++generation;
        long now = SystemClock.uptimeMillis();
        long wait = !throttle || done || lastSentMs == 0 ? 0 : Math.max(0, lastSentMs + THROTTLE_MS - now);
        Runnable send = () -> {
            if (gen != generation) return;
            pendingSend = null;
            lastSentMs = SystemClock.uptimeMillis();
            KynthosTasks.runQuietWith(activity,
                    () -> LightsClient.setLights(api, pcId, look, null),
                    next -> {
                        if (gen != generation) return;
                        if (onState != null) onState.accept(next);
                    },
                    e -> {
                        if (gen != generation) return;
                        if (onError != null) onError.accept(e);
                    });
        };
        if (wait == 0) {
            send.run();
        } else {
            pendingSend = send;
            handler.postDelayed(send, wait);
        }
    }

    void restore(LightsModels.LightsState previousState, LightsModels.Look fallbackLook) {
        final int gen = cancelAndBumpGeneration();
        KynthosTasks.runQuietWith(activity,
                () -> restoreSync(api, pcId, previousState, fallbackLook),
                next -> {
                    if (gen != generation) return;
                    if (onState != null) onState.accept(next);
                },
                e -> {
                    if (gen != generation) return;
                    if (onError != null) onError.accept(e);
                });
    }

    int cancelAndBumpGeneration() {
        cancelPendingCallback();
        return ++generation;
    }

    void stop() {
        cancelAndBumpGeneration();
    }

    static LightsModels.LightsState restoreSync(
            KynthosApi api,
            String pcId,
            LightsModels.LightsState previousState,
            LightsModels.Look fallbackLook) throws IOException {
        if (LightsPlusLogic.isManualSource(previousState)) {
            LightsModels.Look look = LightsPlusLogic.lookToRestore(previousState, fallbackLook);
            if (look != null) {
                return LightsClient.setLights(api, pcId, look, null);
            }
        }
        return LightsClient.resume(api, pcId);
    }

    private void cancelPendingCallback() {
        if (pendingSend != null) {
            handler.removeCallbacks(pendingSend);
            pendingSend = null;
        }
    }
}
