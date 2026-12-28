package app.kynthos.home;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Notifications for what happens on the PC: downloads, verifications, games
 * that need an exe and things sent to this phone.
 * One place for the open app, the Stay connected service and the hourly
 * check, so an event heard by more than one of them notifies once.
 */
final class KynthosAlerts {
    /** The existing channel for PC events. */
    static final String CHANNEL_PC = "fit";
    private static final String PREFS = "kynthos_alerts";
    private static final String KEY_SEEN = "seen";
    private static final String KEY_FEED_AFTER = "feed_after";
    private static final int SEEN_KEEP = 80;
    /** Settings, Notifications: each kind can be turned off; all are on at first. */
    static final String ALERT_DOWNLOADS = "alert_downloads";
    static final String ALERT_HEAT = "alert_heat";
    private static final float HOT_CELSIUS = 90;
    private static final int LOW_BATTERY = 20;
    private static final String SOLVE_APP = KynthosLaunch.PORTRAIT_DESKTOP;

    private KynthosAlerts() {}

    static void createChannels(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_PC, "Kynthos", NotificationManager.IMPORTANCE_DEFAULT));
    }

    static boolean wants(Context c, String kind) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(kind, true);
    }

    static void setWants(Context c, String kind, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(kind, on).apply();
    }

    /** Turns one PC event into a notification, unless it has been shown already or its kind is off. */
    static void handle(Context c, String event, String data) {
        if (!"ddl::challenge".equals(event) && !wants(c, ALERT_DOWNLOADS)) return;
        AlertText.Message m = AlertText.message(event, data);
        if (m == null) return;
        if (m.solve && !KynthosVerifyRules.shouldNotify(c)) return;
        String channel = CHANNEL_PC;
        notify(c, channel, event, data, m.title, m.text, m.solve ? solveIntent(c) : null);
    }

    private static void notify(Context c, String channel, String event, String data, String title, String text, PendingIntent action) {
        if (OnlyTv.isOn(c)) return; // Only TV: nothing about the PC reaches her
        if (!firstTime(c, event + "|" + data)) return;
        Class<?> screen = KynthosActivity.class;
        int icon = android.R.drawable.stat_sys_download_done;
        Intent open = new Intent(c, screen)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent tap = PendingIntent.getActivity(c, channel.hashCode(), open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, channel)
                .setSmallIcon(icon)
                .setContentTitle(title == null || title.isEmpty() ? "Kynthos" : title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(tap)
                .setAutoCancel(true);
        if (action != null) b.addAction(0, "Solve now", action);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        try {
            nm.notify((event + data).hashCode(), b.build());
        } catch (SecurityException e) {
            // Notifications are off for Kynthos; nothing to show.
        }
    }

    private static PendingIntent solveIntent(Context c) {
        Intent i = KynthosLaunch.intent(c, Widgets.hostUuid(c), null, SOLVE_APP, "portrait");
        return PendingIntent.getActivity(c, 7, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ---------------------------------------------------------------- Each event once

    /** True the first time this exact event is seen on this phone (by any path). */
    private static synchronized boolean firstTime(Context c, String key) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String h = WidgetCache.hash(key);
        List<String> seen = new ArrayList<>(Arrays.asList(p.getString(KEY_SEEN, "").split(",")));
        if (seen.contains(h)) return false;
        seen.add(h);
        while (seen.size() > SEEN_KEEP) seen.remove(0);
        p.edit().putString(KEY_SEEN, android.text.TextUtils.join(",", seen)).apply();
        return true;
    }

    /** The last feed id handled; the hourly check asks only for newer ones. */
    static long feedAfter(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_FEED_AFTER, 0);
    }

    static void setFeedAfter(Context c, long id) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_FEED_AFTER, id).apply();
    }

    /** Catches up from the PC's feed: everything notable since the last check. */
    static void catchUp(Context c, KynthosApi api) throws java.io.IOException {
        long after = feedAfter(c);
        long newest = after;
        for (KynthosApi.FeedItem i : api.notifications(after)) {
            // First run: remember where the feed is without replaying the past.
            if (after > 0) handle(c, i.event, i.data);
            newest = Math.max(newest, i.id);
        }
        if (newest == 0) newest = System.currentTimeMillis();
        setFeedAfter(c, newest);
        if (wants(c, ALERT_HEAT)) heat(c, api);
    }

    /** "PC running hot" (and battery low on laptops), checked hourly; at most once an hour each. */
    private static void heat(Context c, KynthosApi api) {
        KynthosApi.Sensors s;
        try {
            s = api.sensors();
        } catch (Exception e) {
            return; // an older Kynthos, or no sensors
        }
        String hour = String.valueOf(System.currentTimeMillis() / 3_600_000L);
        if (s.cpu_celsius != null && s.cpu_celsius >= HOT_CELSIUS) {
            AlertText.Message m = AlertText.hot(s.cpu_celsius);
            notify(c, CHANNEL_PC, "pc::hot", hour, PcWord.word(c, m.title), m.text, null);
        }
        boolean onBattery = s.plugged_in != null && !s.plugged_in;
        if (s.battery_percent != null && s.battery_percent <= LOW_BATTERY && onBattery) {
            AlertText.Message m = AlertText.batteryLow(s.battery_percent);
            notify(c, CHANNEL_PC, "pc::battery", hour, PcWord.word(c, m.title), m.text, null);
        }
    }
}
