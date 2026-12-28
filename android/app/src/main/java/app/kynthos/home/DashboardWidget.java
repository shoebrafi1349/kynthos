package app.kynthos.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import com.google.gson.Gson;
import app.kynthos.stream.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Dashboard widget (round-102-widgets.html): the PC's state, one wake or shut down button, the
 * four last games, and the lights or the signal they are pulsing. 4x3 adds temperatures, today's
 * play time and Open desktop when switched on.
 */
public class DashboardWidget extends RichWidget {
    private static final String WAKE = ACTION + "wake";
    private static final String POWER = ACTION + "down";
    private static final String ASLEEP = ACTION + "asleep";
    private static final String LAMP = ACTION + "lamp";
    private static final String NEXT = ACTION + "nextlook";
    private static final String DISMISS = ACTION + "dismiss";
    private static final String TICK = ACTION + "tick";
    private static final String ARMED = ".armed";
    private static final int[] RECENT = {R.id.w_recent_0, R.id.w_recent_1, R.id.w_recent_2, R.id.w_recent_3};
    private static final long BITMAP_BUDGET = 5_000_000;

    /** When the tap that is being handled arrived, and whether it confirms a shut down. */
    private long tappedAt;
    private boolean confirmed;

    @Override
    WidgetLogic.Dims defaultDims() {
        return WidgetLogic.Dims.S4X3;
    }

    @Override
    WidgetData.Needs needs(Widgets.Settings s, float w, float h) {
        boolean tall = WidgetLogic.dashDims(w, h) == WidgetLogic.Dims.S4X3;
        WidgetData.Needs n = new WidgetData.Needs();
        n.session = true;
        n.lights = true;
        n.temps = tall && s.temps;
        n.week = tall && s.today;
        return n;
    }

    @Override
    boolean isLocal(Context c, String action, int id) {
        if (POWER.equals(action)) {
            tappedAt = SystemClock.elapsedRealtime();
            confirmed = WidgetLogic.armed(Widgets.prefs(c).getLong(id + ARMED, 0), tappedAt);
            return !confirmed;
        }
        return ASLEEP.equals(action);
    }

    @Override
    boolean onAction(Context c, String action, int id, KynthosApi api) throws Exception {
        String pcId = KynthosPcs.inUseId(c);
        if (POWER.equals(action)) {
            mark(c, id + ARMED, confirmed ? 0 : tappedAt);
            if (confirmed) shutDown(c, api);
            return true;
        }
        if (ASLEEP.equals(action)) {
            toast(c, "The PC is asleep. Wake it first.");
            return true;
        }
        if (WAKE.equals(action)) {
            wake(c);
            return true;
        }
        if (!LAMP.equals(action) && !NEXT.equals(action) && !DISMISS.equals(action)) return false;
        if (!WidgetCache.pcReachable) {
            toast(c, "The PC is asleep. Wake it first.");
            return true;
        }
        try {
            LightsModels.LightsState next;
            if (DISMISS.equals(action)) {
                next = LightsClient.dismissSignal(api, pcId);
            } else {
                LightsModels.LightsState now = LightsClient.getState(api, pcId).state;
                if (now == null) return true;
                next = LAMP.equals(action) ? LightsClient.setLights(api, pcId, null, !now.on) : nextLook(api, pcId, now);
            }
            WidgetCache.keep(c, "lights", next);
        } catch (Exception e) {
            toast(c, KynthosText.failureWords(e));
        }
        return true;
    }

    private static LightsModels.LightsState nextLook(KynthosApi api, String pcId, LightsModels.LightsState now)
            throws Exception {
        if (now.profiles == null || now.profiles.isEmpty()) return now;
        boolean[] skip = new boolean[now.profiles.size()];
        for (int i = 0; i < skip.length; i++) skip[i] = LightsPlusLogic.isBuiltInOff(now.profiles.get(i));
        int to = WidgetLogic.nextLook(currentLook(now), skip);
        if (to < 0) return now;
        LightsModels.LightsState after = LightsClient.applyProfile(api, pcId, now.profiles.get(to).id);
        return after.on ? after : LightsClient.setLights(api, pcId, null, true);
    }

    /** The saved look the lights show now, or -1. */
    private static int currentLook(LightsModels.LightsState state) {
        if (state.now == null || state.profiles == null) return -1;
        Gson gson = new Gson();
        String now = gson.toJson(state.now);
        for (int i = 0; i < state.profiles.size(); i++) {
            if (now.equals(gson.toJson(state.profiles.get(i).look))) return i;
        }
        return -1;
    }

    private static void wake(Context c) {
        if (!KynthosWake.canWake(c)) {
            toast(c, "Open Kynthos once while the PC is on, so it can be woken from here.");
            return;
        }
        mark(c, OFF_UNTIL, 0);
        mark(c, WAKING_UNTIL, SystemClock.elapsedRealtime() + WAKING_MS);
        KynthosWake.send(c);
    }

    private static void shutDown(Context c, KynthosApi api) {
        try {
            KynthosApi.PowerResponse first = api.power("shutdown", null);
            if (!first.done) api.power("shutdown", first.confirm);
            mark(c, OFF_UNTIL, SystemClock.elapsedRealtime() + OFF_MS);
            mark(c, WAKING_UNTIL, 0);
        } catch (Exception e) {
            toast(c, "Could not shut down the PC. " + KynthosText.failureWords(e));
        }
    }

    @Override
    void after(Context c, String action, int id) {
        if (POWER.equals(action) && !confirmed) {
            sleep(tappedAt + WidgetLogic.CONFIRM_MS - SystemClock.elapsedRealtime());
            if (Widgets.prefs(c).getLong(id + ARMED, 0) == tappedAt) {
                mark(c, id + ARMED, 0);
                redraw(c, id);
            }
        } else if (WAKE.equals(action) && recent(c, WAKING_UNTIL, WAKING_MS)) {
            // Android may freeze the app after a while; the two alarms cover that.
            alarm(c, id, 30_000, 1);
            alarm(c, id, 75_000, 2);
            KynthosConfig config = KynthosConfig.load(c);
            if (config == null) return;
            KynthosApi api = KynthosApi.quick(config);
            while (recent(c, WAKING_UNTIL, WAKING_MS)) {
                sleep(5_000);
                try {
                    api.status();
                } catch (Exception stillAsleep) {
                    continue;
                }
                mark(c, WAKING_UNTIL, 0);
                Widgets.refreshAll(c);
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(Math.max(0, ms));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void alarm(Context c, int id, long inMs, int n) {
        android.app.AlarmManager am = (android.app.AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(c, DashboardWidget.class).setAction(TICK)
                .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        am.set(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + inMs,
                android.app.PendingIntent.getBroadcast(c, TICK.hashCode() + n, i,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE));
    }

    @Override
    RemoteViews views(Context c, int id, Widgets.Settings s, float w, float h, WidgetData d) {
        boolean tall = WidgetLogic.dashDims(w, h) == WidgetLogic.Dims.S4X3;
        boolean waking = !d.online && recent(c, WAKING_UNTIL, WAKING_MS);
        boolean asleep = !d.online;
        String slot = "dash." + id + ".";
        KynthosApi.CurrentSession session = d.session;
        String thisPhone = DeviceName.get(c);
        WidgetLogic.PcState state = WidgetLogic.pcState(d.online, waking, session != null,
                session != null && Widgets.connected(session), session == null ? null : session.device, thisPhone,
                session != null && PlayOnTv.isOnTv(session.app_uuid));
        int accent = accent();
        int ink = onAccent();

        List<KynthosApi.LibraryEntry> recent = Widgets.recentlyPlayed(d.history, d.library);
        boolean runningFirst = false;
        for (KynthosApi.LibraryEntry g : d.library) {
            if (session != null && g.apollo_uuid != null && g.apollo_uuid.equals(session.app_uuid)) {
                recent.remove(g);
                recent.add(0, g);
                runningFirst = true;
                break;
            }
        }

        LightsModels.ActiveSignal signal = !asleep && d.lights != null && LightsSignalLogic.hasActiveSignal(d.lights)
                ? d.lights.active_signal : null;
        int signalColor = signal == null ? 0
                : LightsSignalLogic.parseColorArgb(LightsSignalLogic.signalColorHex(signal), "#7E22CE");

        int top = tall ? 102 : 54;
        int bottom = tall ? 70 : 60;
        float coverW = Math.max(24, (w - 58) / 4);
        float coverH = Math.max(24, h - top - bottom);
        float scale = WidgetLogic.scaleFor(density(c), BITMAP_BUDGET, w * h + 4 * coverW * coverH + 3 * 44 * 44 + w * 6);

        RemoteViews v = layout(c, R.layout.kynthos_widget_dash);
        Bitmap art = s.art ? d.hero(recent.isEmpty() ? null : recent.get(0)) : null;
        if (art == null && s.art && !recent.isEmpty()) art = d.cover(recent.get(0));
        v.setImageViewBitmap(R.id.w_bg, WidgetArt.dashboard(w, h, scale, s.round, tall, art, signalColor));

        v.setTextViewText(R.id.w_name, d.pcName);
        v.setTextViewText(R.id.w_state, WidgetLogic.stateText(state, session == null ? null : session.device));

        boolean armed = !asleep && WidgetLogic.armed(Widgets.prefs(c).getLong(id + ARMED, 0), SystemClock.elapsedRealtime());
        v.setViewVisibility(R.id.w_arm, armed ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.w_power, armed ? View.GONE : View.VISIBLE);
        v.setImageViewBitmap(R.id.w_power, WidgetArt.button(c, R.drawable.kynthos_w_power, scale,
                asleep && !waking ? accent : 0, asleep && !waking ? ink : 0xFFFFFFFF));
        v.setContentDescription(R.id.w_power, waking ? "Waking the PC" : asleep ? "Wake the PC" : "Shut down the PC");
        if (!waking) v.setOnClickPendingIntent(R.id.w_power, Widgets.action(c, getClass(), asleep ? WAKE : POWER, id));
        v.setContentDescription(R.id.w_arm, "Tap again to shut down the PC");
        v.setOnClickPendingIntent(R.id.w_arm, Widgets.action(c, getClass(), POWER, id));

        String temps = tall && s.temps && d.sensors != null ? temps(d.sensors) : null;
        String today = null;
        if (tall && s.today && d.week != null) {
            today = WidgetLogic.duration(WidgetLogic.week(d.week, today()).days[6].minutes) + " today";
        }
        boolean desktop = tall && s.desktop;
        v.setViewVisibility(R.id.w_extras, temps != null || today != null || desktop ? View.VISIBLE : View.GONE);
        text(v, R.id.w_temps, temps);
        text(v, R.id.w_today, today);
        v.setViewVisibility(R.id.w_desktop, desktop ? View.VISIBLE : View.GONE);
        v.setContentDescription(R.id.w_desktop, "Open the PC desktop on this phone");
        v.setOnClickPendingIntent(R.id.w_desktop, Widgets.portraitDesktop(c, slot + "desktop"));

        v.setViewPadding(R.id.w_covers, px(c, 14), px(c, top), px(c, 14), px(c, bottom));
        for (int i = 0; i < RECENT.length; i++) {
            if (i >= recent.size()) {
                v.setViewVisibility(RECENT[i], View.INVISIBLE);
                continue;
            }
            KynthosApi.LibraryEntry game = recent.get(i);
            boolean live = i == 0 && runningFirst;
            int badge = !live ? 0 : state == WidgetLogic.PcState.TV ? R.drawable.kynthos_w_tv : R.drawable.kynthos_w_phone;
            v.setViewVisibility(RECENT[i], View.VISIBLE);
            v.setImageViewBitmap(RECENT[i], WidgetArt.coverTile(c, d.cover(game), KynthosLaunch.shownName(game), coverW, coverH, scale,
                    asleep, live, badge, accent, ink));
            v.setContentDescription(RECENT[i], live ? "Resume " + KynthosLaunch.shownName(game) : KynthosLaunch.shownName(game));
            v.setOnClickPendingIntent(RECENT[i], gameTap(c, slot + "cover" + i, game, s.cover, live ? session : null));
        }

        if (signal != null) {
            v.setViewVisibility(R.id.w_row, View.GONE);
            v.setViewVisibility(R.id.w_sig, View.VISIBLE);
            v.setTextViewText(R.id.w_sig_title, LightsSignalLogic.bannerTitle(signal));
            v.setTextColor(R.id.w_sig_title, WidgetLogic.inkOn(signalColor));
            v.setContentDescription(R.id.w_dismiss, "Dismiss the light signal");
            v.setOnClickPendingIntent(R.id.w_dismiss, Widgets.action(c, getClass(), DISMISS, id));
        } else {
            v.setViewVisibility(R.id.w_sig, View.GONE);
            v.setViewVisibility(R.id.w_row, View.VISIBLE);
            lights(c, v, id, d, asleep, w, scale, accent, ink);
        }

        if ("pc".equals(s.dashTap)) v.setOnClickPendingIntent(R.id.w_root, Widgets.openApp(c, slot + "root", TvPaired.TAB_HOME));
        else if ("home".equals(s.dashTap)) v.setOnClickPendingIntent(R.id.w_root, Widgets.openApp(c, slot + "root", TvPaired.TAB_PLAY));
        return v;
    }

    private void lights(Context c, RemoteViews v, int id, WidgetData d, boolean asleep, float w, float scale,
                        int accent, int ink) {
        LightsModels.LightsState state = d.lights;
        boolean known = state != null && state.available;
        boolean on = known && state.on && !asleep;
        String name;
        if (asleep) name = "Lights are off";
        else if (!known) name = "Lights";
        else if (!state.on) name = "Lights off";
        else {
            int current = currentLook(state);
            name = current >= 0 ? state.profiles.get(current).name
                    : LightsPlusLogic.isBlank(state.source_label) ? "Lights on" : state.source_label;
        }
        v.setTextViewText(R.id.w_look, name);
        List<Integer> colors = new ArrayList<>();
        if (on && state.now != null) {
            for (String hex : LightsPlusLogic.previewColors(state.now)) {
                colors.add(LightsSignalLogic.parseColorArgb(hex, "#FFFFFF"));
            }
        }
        v.setImageViewBitmap(R.id.w_beam, WidgetArt.beam(w - 14 * 2 - 2 * 54, scale, colors));
        v.setContentDescription(R.id.w_lamp, name + ". Open Lights");
        Intent page = new Intent(c, HardwareActivity.class)
                .putExtra(HardwareActivity.EXTRA_PAGE, HardwareActivity.LIGHTS)
                .putExtra(HardwareActivity.EXTRA_PC, d.pcId);
        v.setOnClickPendingIntent(R.id.w_lamp, open(c, "dash." + id + ".lights", page));

        boolean buttons = known || asleep;
        v.setViewVisibility(R.id.w_next, buttons ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.w_bulb, buttons ? View.VISIBLE : View.GONE);
        v.setImageViewBitmap(R.id.w_next, WidgetArt.button(c, R.drawable.kynthos_w_next, scale, 0, 0xFFFFFFFF));
        v.setContentDescription(R.id.w_next, "Next light look");
        v.setImageViewBitmap(R.id.w_bulb, WidgetArt.button(c, R.drawable.kynthos_w_bulb, scale, on ? accent : 0, on ? ink : 0xFFFFFFFF));
        v.setContentDescription(R.id.w_bulb, on ? "Turn lights off" : "Turn lights on");
        v.setOnClickPendingIntent(R.id.w_next, Widgets.action(c, getClass(), asleep ? ASLEEP : NEXT, id));
        v.setOnClickPendingIntent(R.id.w_bulb, Widgets.action(c, getClass(), asleep ? ASLEEP : LAMP, id));
    }

    private static String temps(KynthosApi.Sensors s) {
        List<String> parts = new ArrayList<>();
        if (s.cpu_celsius != null) parts.add("CPU " + Math.round(s.cpu_celsius) + "°");
        if (s.gpu_celsius != null) parts.add("GPU " + Math.round(s.gpu_celsius) + "°");
        return parts.isEmpty() ? null : android.text.TextUtils.join(", ", parts);
    }

    static String today() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
    }

    private static void text(RemoteViews v, int view, String value) {
        v.setViewVisibility(view, value == null ? View.GONE : View.VISIBLE);
        if (value != null) v.setTextViewText(view, value);
    }

    private static int px(Context c, int dp) {
        return KynthosViews.dp(c, dp);
    }
}
