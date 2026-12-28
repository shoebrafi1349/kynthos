package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.google.gson.JsonObject;

import java.util.function.Consumer;

/**
 * While the phone's remote is on screen: waits on the PC for the TV's end-of-row bumps
 * (GET /tv/edge, held up to 15 s) and hands each one to the main thread. One thread, stopped when the
 * remote leaves the screen; failures back off from 3 s to a minute, so a PC that is off costs nothing.
 */
final class RemoteEdgeWatcher {
    private final Context context;
    private final Consumer<RemoteEdgeLogic.Edge> sink;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Thread thread;
    private volatile boolean stopped;

    RemoteEdgeWatcher(Context context, Consumer<RemoteEdgeLogic.Edge> sink) {
        this.context = context.getApplicationContext();
        this.sink = sink;
    }

    synchronized void start() {
        if (thread != null) return;
        stopped = false;
        Thread t = new Thread(this::loop, "kynthos-remote-edge");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    synchronized void stop() {
        stopped = true;
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private void loop() {
        long cursor = 0;
        long backoff = 0;
        while (!stopped) {
            long wait = RemoteEdgeLogic.POLL_GAP_MS;
            try {
                KynthosConfig config = KynthosConfig.load(context);
                if (config == null) {
                    wait = RemoteEdgeLogic.BACKOFF_MAX_MS;
                } else {
                    JsonObject answer = new KynthosApi(config).tvEdgeRead(cursor);
                    String json = answer == null ? null : answer.toString();
                    cursor = RemoteEdgeLogic.nextCursor(cursor, json);
                    RemoteEdgeLogic.Edge edge = RemoteEdgeLogic.parse(json);
                    if (edge != null) main.post(() -> sink.accept(edge));
                    backoff = 0;
                }
            } catch (Exception e) {
                backoff = RemoteEdgeLogic.backoff(backoff);
                wait = backoff;
            }
            if (!pause(wait)) return;
        }
    }

    private boolean pause(long ms) {
        try {
            long until = SystemClock.uptimeMillis() + ms;
            while (!stopped && SystemClock.uptimeMillis() < until) Thread.sleep(Math.min(250, ms));
            return !stopped;
        } catch (InterruptedException e) {
            return false;
        }
    }
}