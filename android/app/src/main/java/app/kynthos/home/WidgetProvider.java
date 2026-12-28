package app.kynthos.home;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.RemoteViews;

import app.kynthos.stream.R;

/**
 * Shared plumbing for Kynthos widgets: each redraw runs off the main thread
 * (the PC is asked over the network), resizing redraws with the layout for
 * the new size, and failures show a "tap to retry" card instead of stale data.
 */
abstract class WidgetProvider extends AppWidgetProvider {
    /** Each widget's redraw must be done by then; Android ends the broadcast at ~10 s. */
    private static final long BUILD_DEADLINE_MS = 7000;

    /** Builds the widget's views. Runs on a background thread; may call the PC. */
    abstract RemoteViews build(Context c, AppWidgetManager m, int id, KynthosApi api) throws Exception;

    /** Drawn from what is saved when the PC is too slow or `build` failed; null shows a message instead. */
    RemoteViews fallback(Context c, AppWidgetManager m, int id, KynthosApi api) {
        return null;
    }

    /** False when a tap can be answered from what is saved, without asking the PC. */
    boolean needsPc(Context c, String action, int id) {
        return true;
    }

    /** Runs after the broadcast is done, for a later redraw. */
    void after(Context c, String action, int id) {}

    /** Handles this provider's own button broadcasts; returns true when handled. */
    boolean onAction(Context c, String action, int id, KynthosApi api) throws Exception {
        return false;
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        render(c, m, ids, null);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle options) {
        render(c, m, new int[]{id}, null);
    }

    @Override
    public void onEnabled(Context c) {
        Widgets.schedule(c);
    }

    @Override
    public void onDisabled(Context c) {
        Widgets.unscheduleIfUnused(c);
    }

    @Override
    public void onDeleted(Context c, int[] ids) {
        for (int id : ids) {
            Widgets.Settings.delete(c, id);
        }
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        String action = intent.getAction();
        if (Widgets.ACTION_REFRESH.equals(action)) {
            Widgets.refreshAll(c);
            return;
        }
        if (action != null && action.startsWith("app.kynthos.home.widget.")) {
            int id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
            render(c, AppWidgetManager.getInstance(c), new int[]{id}, action);
            return;
        }
        super.onReceive(c, intent);
    }

    /**
     * Runs `action` (if any), then redraws `ids`, all on a worker thread that
     * keeps the broadcast alive until it is done (Android allows ~10 s).
     */
    private void render(Context c, AppWidgetManager m, int[] ids, String action) {
        PendingResult pending = goAsync();
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                // In-use PC on purpose: a home-screen widget has no PC of its own to choose, so it follows the PC in use (KynthosPcs.inUse).
                KynthosConfig config = KynthosConfig.load(app);
                KynthosApi api = config == null ? null : KynthosApi.quick(config);
                // One question to the PC; without an answer, widgets draw from what is saved.
                if (api != null && (action == null || needsPc(app, action, ids[0]))) WidgetCache.probe(api);
                if (api != null && action != null) {
                    try {
                        onAction(app, action, ids[0], api);
                    } catch (Exception ignored) {
                        // The redraw below shows the PC's real state either way.
                    }
                }
                for (int id : ids) {
                    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
                        continue;
                    }
                    RemoteViews views;
                    if (api == null) {
                        views = message(app, id, "Open Kynthos and pair with your PC");
                    } else {
                        try {
                            views = Widgets.within(BUILD_DEADLINE_MS / ids.length, () -> build(app, m, id, api));
                        } catch (java.util.concurrent.TimeoutException e) {
                            views = fallback(app, m, id, api);
                            if (views == null) views = message(app, id, "The PC is slow to answer");
                        } catch (Exception e) {
                            views = fallback(app, m, id, api);
                            if (views == null) views = message(app, id, "PC unreachable");
                        }
                    }
                    m.updateAppWidget(id, views);
                }
            } finally {
                pending.finish();
            }
            if (action != null) after(app, action, ids[0]);
        }, "kynthos-widget").start();
    }

    /** A card with one line of text; tapping it redraws the widget. */
    RemoteViews message(Context c, int id, String text) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.kynthos_widget_message);
        v.setTextViewText(R.id.w_message, text);
        v.setOnClickPendingIntent(R.id.w_root, Widgets.action(c, getClass(), "app.kynthos.home.widget.retry", id));
        return v;
    }
}
