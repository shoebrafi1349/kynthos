package app.kynthos.home;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.RemoteViews;
import android.widget.Toast;

import app.kynthos.stream.R;

/**
 * The round 102 widgets (Dashboard, Play time, Game): one picture drawn for the widget's size.
 * {@link #views} is also what the Customise screen previews.
 */
abstract class RichWidget extends WidgetProvider {
    static final String ACTION = "app.kynthos.home.widget.";
    private static final String ONLINE = "pc.online";
    static final String WAKING_UNTIL = "pc.wakingUntil";
    static final String OFF_UNTIL = "pc.offUntil";
    static final long WAKING_MS = 90_000;
    static final long OFF_MS = 60_000;

    /** Did this broadcast ask the PC? Providers are made afresh for each broadcast. */
    private volatile boolean probed = true;

    abstract WidgetLogic.Dims defaultDims();

    abstract WidgetData.Needs needs(Widgets.Settings s, float w, float h);

    abstract RemoteViews views(Context c, int id, Widgets.Settings s, float w, float h, WidgetData d);

    /** True for taps answered from what is saved. */
    boolean isLocal(Context c, String action, int id) {
        return false;
    }

    @Override
    final boolean needsPc(Context c, String action, int id) {
        probed = !isLocal(c, action, id);
        return probed;
    }

    @Override
    final RemoteViews build(Context c, AppWidgetManager m, int id, KynthosApi api) {
        return draw(c, m, id, api, probed);
    }

    @Override
    final RemoteViews fallback(Context c, AppWidgetManager m, int id, KynthosApi api) {
        try {
            return draw(c, m, id, api, false);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private RemoteViews draw(Context c, AppWidgetManager m, int id, KynthosApi api, boolean ask) {
        boolean online;
        if (ask) {
            online = WidgetCache.pcReachable;
            Widgets.prefs(c).edit().putBoolean(ONLINE, online).apply();
        } else {
            online = Widgets.prefs(c).getBoolean(ONLINE, false);
        }
        if (recent(c, OFF_UNTIL, OFF_MS)) online = false;
        Widgets.Settings s = Widgets.Settings.load(c, id);
        float[] size = Widgets.sizeDp(m, id);
        float w = size != null ? size[0] : defaultDims().w;
        float h = size != null ? size[1] : defaultDims().h;
        WidgetData d = WidgetData.load(c, api, ask && online, online, needs(s, w, h));
        PhoneTheme.ensure(c);
        return views(c, id, s, w, h, d);
    }

    static boolean recent(Context c, String key, long length) {
        return WidgetLogic.within(Widgets.prefs(c).getLong(key, 0), SystemClock.elapsedRealtime(), length);
    }

    static void mark(Context c, String key, long value) {
        Widgets.prefs(c).edit().putLong(key, value).apply();
    }

    /** Redraws one widget from a background thread, without asking the PC. */
    void redraw(Context c, int id) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            KynthosConfig config = KynthosConfig.load(c);
            if (config == null) return;
            m.updateAppWidget(id, draw(c, m, id, KynthosApi.quick(config), false));
        } catch (RuntimeException | OutOfMemoryError ignored) {
            // The next refresh draws it.
        }
    }

    static void toast(Context c, String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, text, Toast.LENGTH_SHORT).show());
    }

    static android.app.PendingIntent open(Context c, String slot, Intent i) {
        i.setAction("kynthos.widget." + slot).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return android.app.PendingIntent.getActivity(c, slot.hashCode(), i,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
    }

    /** A tap on a game, doing what the widget's option says; a running one is resumed here. */
    static android.app.PendingIntent gameTap(Context c, String slot, KynthosApi.LibraryEntry game, String choice,
                                             KynthosApi.CurrentSession running) {
        if (running != null) return Widgets.resume(c, slot, running);
        return Widgets.play(c, slot, game, WidgetLogic.tapAction(choice, false), "landscape");
    }

    static float density(Context c) {
        return c.getResources().getDisplayMetrics().density;
    }

    static int accent() {
        return KynthosUi.ACCENT;
    }

    static int onAccent() {
        return PhoneTheme.v79Applied() ? KynthosUi.ON_ACCENT : WidgetLogic.inkOn(KynthosUi.ACCENT);
    }

    static RemoteViews layout(Context c, int layout) {
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        v.setContentDescription(R.id.w_bg, "");
        return v;
    }
}
