package app.kynthos.home;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;

/**
 * The Home button on the TV opens Kynthos (plan-tv-launcher.html, "Home-button
 * fix"). Google TV sends Home to its own launcher whatever the default home
 * screen is, so, like Projectivy, Kynthos takes the key through an
 * accessibility service. A short press opens the launcher; a long press
 * opens the launcher and asks it to switch homes (EXTRA_SWITCH_HOME).
 *
 * On a TV the service also hosts the phone-to-TV event channel: a poller
 * (TvEventsPoller) and the overlays it feeds (TvOverlay), drawn above
 * whatever is running, plus typing into the focused text box (TvTypeText).
 *
 * Kynthos also comes to the foreground on boot and whenever the stock Google TV
 * launcher appears unprompted. Deliberate visits to the stock launcher are
 * temporarily permitted without redirection.
 *
 * Acts only while the launcher's HOME entry is enabled, which happens only on
 * TVs (KynthosLauncherActivity), so a phone with the service on is untouched.
 */
public class HomeKeyService extends AccessibilityService {
    static final String QUICK_KEY_TAG = "QuickKey";
    private static final String STOCK_HOME_PKG = "com.google.android.apps.tv.launcherx";
    private static final long REDIRECT_DEBOUNCE_MS = 2500;
    private static final long BOOT_WINDOW_MS = 5 * 60_000L;
    private static final long LOOP_WINDOW_MS = 15_000;
    private static final int LOOP_MAX = 3;
    private static final long LOOP_PAUSE_MS = 60_000;
    private static final long BOOT_OPEN_DELAY_MS = 1500;
    private static final long LONG_PRESS_MS = HoldHomeLogic.LONG_PRESS_MS;

    private static long stockHomeAllowedUntil;

    /** The running service, for the sleep timer; null when the service is off. */
    private static HomeKeyService running;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable sleep = () -> {
        SleepTimer.save(this, 0);
        performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    };
    private final Runnable bootRedirect = this::redirectToKynthos;
    private final Runnable holdTick = this::holdTick;
    private TvOverlay overlay;
    private HoldHomeHint holdHint;
    private QuickPanel quickPanel;
    /** Round 66: holding the remote's Input button switches to HDMI 1 (InputHold). */
    private final InputHold inputHold = new InputHold("service", () -> TvInput.toggle(this));
    /** Uptime of the Home press being held (KeyEvent.getDownTime); 0 when Home is not held. */
    private long holdDownTime;
    /** True once the hold reached the threshold and switched homes, so its release is ignored. */
    private boolean holdFired;
    private TvEventsPoller poller;

    private long lastRedirect = -REDIRECT_DEBOUNCE_MS;
    private long pausedUntil;
    private final long[] recentRedirects = new long[LOOP_MAX];
    private int recentRedirectIndex;
    private int recentRedirectCount;

    static boolean isRunning() {
        return running != null;
    }

    static void allowStockHome(long ms) {
        stockHomeAllowedUntil = SystemClock.elapsedRealtime() + ms;
    }

    /** Puts the screen to sleep now (the quick menu's Sleep screen). False when the helper is off. */
    static boolean sleepScreenNow() {
        HomeKeyService s = running;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    /** Opens Android's own power dialog (Restart, Power off), which works even when the TV is stuck. False when the helper is off. */
    static boolean openPowerDialog() {
        HomeKeyService s = running;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
    }

    /** Opens the Kynthos quick panel from the launcher (the bar button). False when the helper is off. */
    static boolean openQuickPanel() {
        HomeKeyService s = running;
        if (s == null) return false;
        s.showQuickPanel();
        return true;
    }

    /** Puts the TV to sleep at the given time (System.currentTimeMillis); 0 cancels. */
    static void scheduleSleep(long at) {
        HomeKeyService s = running;
        if (s == null) return;
        s.handler.removeCallbacks(s.sleep);
        if (at > 0) s.handler.postDelayed(s.sleep, Math.max(0, at - System.currentTimeMillis()));
    }

    private void startEvents() {
        if (poller != null || !KynthosTv.isTv(this)) return;
        try {
            overlay = new TvOverlay(this);
            poller = new TvEventsPoller(this, events -> {
                if (overlay != null) overlay.handle(events);
            });
            poller.start();
            Fonts.enableForTv(this); // the TV-wide body face also covers the quick panel and Settings
            TvMigrations.runOnce(this); // round 67: refs instead of indexes, dim on its steps, dead keys gone
            WallSync.push(this); // share the wall with the phones once on boot (and the thumbnails, the backfill)
            TvStateSync.start(this); // and the volume, track and screen while the TV is on
        } catch (RuntimeException e) {
            // The Home button must keep working whatever happens to the event channel.
            Log.w("HomeKeyService", "event channel did not start: " + e.getClass().getSimpleName());
            stopEvents();
        }
    }

    private void stopEvents() {
        TvEventsPoller p = poller;
        TvOverlay o = overlay;
        poller = null;
        overlay = null;
        TvStateSync.stop();
        if (p != null) p.stop();
        if (o != null) {
            try {
                o.shutdown();
            } catch (RuntimeException ignored) {
                // Windows already gone.
            }
        }
    }

    /** Home went down: after a short delay a ring fills up to the long-press threshold. */
    private void startHold(long downTime) {
        try {
            stopHold();
            holdDownTime = downTime;
            holdFired = false;
            handler.postDelayed(holdTick, HoldHomeLogic.nextTickDelay(0));
        } catch (RuntimeException ex) {
            Log.w("HomeKeyService", "hold ring failed: " + ex.getClass().getSimpleName());
        }
    }

    /** Home came up (or the service is stopping): the ring goes away. */
    private void stopHold() {
        handler.removeCallbacks(holdTick);
        holdDownTime = 0;
        HoldHomeHint hint = holdHint;
        if (hint != null) {
            hint.hide();
        }
    }

    private void holdTick() {
        if (holdDownTime == 0) return;
        try {
            long held = SystemClock.uptimeMillis() - holdDownTime;
            if (HoldHomeLogic.reachedThreshold(held)) {
                holdFired = true;
                stopHold();
                openLauncherSwitchHome();
                return;
            }
            if (HoldHomeLogic.shouldShow(held)) {
                if (holdHint == null) holdHint = new HoldHomeHint(this);
                holdHint.show(HoldHomeLogic.progress(held));
            }
            handler.postDelayed(holdTick, HoldHomeLogic.nextTickDelay(held));
        } catch (RuntimeException ex) {
            // The Home button must keep working whatever happens to the ring.
            Log.w("HomeKeyService", "hold ring failed: " + ex.getClass().getSimpleName());
        }
    }

    @Override
    public void onDestroy() {
        stopHold();
        hideQuickPanel();
        stopEvents();
        super.onDestroy();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        running = null;
        stopEvents();
        stopHold();
        hideQuickPanel();
        handler.removeCallbacksAndMessages(null);
        lastRedirect = -REDIRECT_DEBOUNCE_MS;
        pausedUntil = 0;
        recentRedirectIndex = 0;
        recentRedirectCount = 0;
        Arrays.fill(recentRedirects, 0);
        return super.onUnbind(intent);
    }

    @Override
    protected void onServiceConnected() {
        running = this;
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) info = new AccessibilityServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        setServiceInfo(info);
        SleepTimer.rearm(this, System.currentTimeMillis());
        startEvents();

        if (launcherIsHome() && SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) {
            handler.postDelayed(bootRedirect, BOOT_OPEN_DELAY_MS);
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        // Every remote key, so a button that never does anything can be identified from one press (gear key, 2026-11-14).
        if (e.getRepeatCount() == 0) Log.i("KeyAll", describe(e));

        // TV alarm clock (Round 82): while an alarm is ringing, remote keys (OK, hold OK, Back) snooze or dismiss.
        try {
            if (TvAlarmManager.onKeyEvent(e)) return true;
        } catch (RuntimeException ex) {
            Log.w("HomeKeyService", "alarm ring key failed: " + ex.getClass().getSimpleName());
        }

        // A game controller's buttons are never filtered: they reach the launcher or the stream untouched.
        // Not decided by the input source: the Sharp remote's own devices (virtual-remote, BLE remote)
        // report GAMEPAD or JOYSTICK sources, which made Home, hold Home and the drawer key dead.
        // The Kynthos quick panel (round 48): while it is open it owns the remote and a controller's A and B,
        // so nothing reaches the app behind it. Checked before the gamepad rule below for that reason.
        try {
            if (quickPanel != null && quickPanel.onKey(e)) return true;
        } catch (RuntimeException ex) {
            Log.w("HomeKeyService", "quick panel key failed: " + ex.getClass().getSimpleName());
        }
        // Hold the Input button for HDMI 1; a short press and its release stay the TV's own.
        if (KynthosTv.isTv(this) && inputHold.onKey(e)) return true;
        logUnknownKey(e);
        if (KeyEvent.isGamepadButton(e.getKeyCode())) return false;
        // The remote's YouTube button opens SmartTube (the YouTube app may be off). Taken here, before the
        // TV's own global-key handler sees it.
        if (RemoteButtons.isYouTubeButton(e.getScanCode())) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                return openApp(RemoteButtons.SMARTTUBE_PKG);
            }
            return true;
        }
        // The quick settings key (scan 0x000c009f, or key code 0 with scan code 240). Google TV's home is switched
        // off for good, so the key opens the Kynthos panel whenever Kynthos is the home app.
        if (QuickPanelLogic.isQuickKey(e.getKeyCode(), e.getScanCode())) {
            boolean home = launcherIsHome();
            Log.i(QUICK_KEY_TAG, "quick key: " + describe(e) + " launcherIsHome=" + home
                    + " stockHomeDisabled=" + stockHomeDisabled() + " -> " + (home ? "toggle panel" : "passed on"));
            if (!home) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) toggleQuickPanel();
            return true;
        }
        // A message, board or slideshow on screen gets its keys (OK, Back, D-pad) first.
        try {
            if (overlay != null && overlay.onKey(e)) return true;
        } catch (RuntimeException ex) {
            Log.w("HomeKeyService", "overlay key failed: " + ex.getClass().getSimpleName());
        }

        // Sharp remote drawer key: scan code 439 or KEYCODE_ALL_APPS (284)
        if (e.getScanCode() == 439 || e.getKeyCode() == KeyEvent.KEYCODE_ALL_APPS || e.getKeyCode() == 284) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (e.getRepeatCount() == 0) {
                    Log.d("DrawerKey", "keycode=" + e.getKeyCode() + " scan=" + e.getScanCode());
                    openDrawer();
                }
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_UP) {
                return true;
            }
            return true;
        }

        if (e.getKeyCode() != KeyEvent.KEYCODE_HOME || !launcherIsHome()) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) startHold(e.getDownTime());
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_UP) {
            // A hold that already switched homes at the threshold has nothing left to do.
            boolean switched = holdFired;
            holdFired = false;
            stopHold();
            if (switched) return true;
            // The press's own start time: some remotes (the Sharp's BLE remote) send
            // Home without a down event reaching this service, so a separately kept
            // start time made every press look like a long hold.
            if (e.getEventTime() - e.getDownTime() >= LONG_PRESS_MS) {
                openLauncherSwitchHome();
            } else {
                openLauncher();
            }
            return true;
        }
        return false;
    }

    /** Opens an installed app's TV entry; false (the key goes on to the TV) when it is not installed. */
    private boolean openApp(String pkg) {
        PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) return false;
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException ex) {
            Log.w("HomeKeyService", "openApp failed: " + ex.getClass().getSimpleName());
        }
        return true;
    }

    private void openDrawer() {
        Intent i = new Intent(this, KynthosLauncherActivity.class);
        if (KynthosLauncherActivity.inFront) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        } else {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        }
        i.putExtra(KynthosLauncherActivity.EXTRA_OPEN_DRAWER, true);
        try {
            startActivity(i);
        } catch (RuntimeException ex) {
            Log.w("HomeKeyService", "openDrawer failed: " + ex.getClass().getSimpleName());
        }
    }

    /** True when Google TV's own home app is switched off (or not installed), so its quick panel cannot open. */
    private boolean stockHomeDisabled() {
        try {
            return QuickPanelLogic.isStockDisabled(getPackageManager().getApplicationEnabledSetting(STOCK_HOME_PKG));
        } catch (IllegalArgumentException notInstalled) {
            return true;
        }
    }

    private void toggleQuickPanel() {
        try {
            if (quickPanel == null) quickPanel = new QuickPanel(this);
            quickPanel.toggle();
        } catch (RuntimeException ex) {
            Log.w("HomeKeyService", "quick panel failed: " + ex.getClass().getSimpleName());
        }
    }

    private void showQuickPanel() {
        try {
            if (quickPanel == null) quickPanel = new QuickPanel(this);
            if (!quickPanel.isShowing()) quickPanel.show();
        } catch (RuntimeException ex) {
            Log.w("HomeKeyService", "quick panel failed: " + ex.getClass().getSimpleName());
        }
    }

    private void hideQuickPanel() {
        QuickPanel p = quickPanel;
        quickPanel = null;
        if (p != null) p.hide();
    }

    private boolean launcherIsHome() {
        ComponentName home = new ComponentName(this, "app.kynthos.home.LauncherHome");
        int setting = getPackageManager().getComponentEnabledSetting(home);
        return QuickPanelLogic.isKynthosHome(setting, homeRoleHolder(), getPackageName());
    }

    /** The package holding the HOME role (the default home app), or null when it cannot be read. */
    private String homeRoleHolder() {
        try {
            android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
            return ri == null || ri.activityInfo == null ? null : ri.activityInfo.packageName;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String describe(KeyEvent e) {
        android.view.InputDevice d = e.getDevice();
        return "action=" + e.getAction() + " keyCode=" + e.getKeyCode() + " scanCode=" + e.getScanCode()
                + " source=0x" + Integer.toHexString(e.getSource()) + " device=" + (d == null ? "?" : d.getName())
                + " repeat=" + e.getRepeatCount();
    }

    /** Logs the keys that arrive with no Android key code (the quick settings key does), so a press shows up here. */
    private void logUnknownKey(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_UNKNOWN && e.getAction() == KeyEvent.ACTION_DOWN) {
            Log.i(QUICK_KEY_TAG, "unknown key reached the service: " + describe(e));
        }
    }

    private void openLauncher() {
        Intent i = new Intent(this, KynthosLauncherActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            startActivity(i);
        } catch (RuntimeException ex) {
            // Never leave the Home button dead: fall back to the system's home.
            performGlobalAction(GLOBAL_ACTION_HOME);
        }
    }

    /** Hold Home: the launcher opens (or comes forward) and switches between its homes. */
    private void openLauncherSwitchHome() {
        Intent i = new Intent(this, KynthosLauncherActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(KynthosLauncherActivity.EXTRA_SWITCH_HOME, true);
        try {
            startActivity(i);
        } catch (RuntimeException ex) {
            performGlobalAction(GLOBAL_ACTION_HOME);
        }
    }

    private void redirectToKynthos() {
        if (!launcherIsHome()) return;
        long now = SystemClock.elapsedRealtime();
        if (now < stockHomeAllowedUntil || now < pausedUntil || now - lastRedirect < REDIRECT_DEBOUNCE_MS) {
            return;
        }
        if (recentRedirectCount >= LOOP_MAX && now - recentRedirects[recentRedirectIndex] < LOOP_WINDOW_MS) {
            pausedUntil = now + LOOP_PAUSE_MS;
            recentRedirectCount = 0;
            return;
        }
        recentRedirects[recentRedirectIndex] = now;
        recentRedirectIndex = (recentRedirectIndex + 1) % LOOP_MAX;
        if (recentRedirectCount < LOOP_MAX) {
            recentRedirectCount++;
        }
        lastRedirect = now;

        Intent i = new Intent(this, KynthosLauncherActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            startActivity(i);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        noteScreen(event);
        if (event != null
                && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && event.getPackageName() != null
                && STOCK_HOME_PKG.contentEquals(event.getPackageName())
                && launcherIsHome()) {
            redirectToKynthos();
        }
    }

    /** Tells the TV state sync which app came to the front, by its label ("Family home" for Kynthos). */
    private void noteScreen(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || event.getPackageName() == null || poller == null) {
            return;
        }
        String pkg = event.getPackageName().toString();
        if (pkg.equals("android") || pkg.startsWith("com.android.systemui")) return;
        // The screensaver runs in Kynthos's own package (android.service.dreams.DreamActivity), so the package alone
        // said "Family home" while the wall screensaver was up (2026-11-15).
        CharSequence cls = event.getClassName();
        boolean dream = pkg.equals(getPackageName()) && cls != null && cls.toString().endsWith("DreamActivity");
        TvStateSync.noteScreen(dream ? TvStateSync.SCREENSAVER : TvStateSync.labelFor(this, pkg), pkg);
        TvInput.noteScreen(this, pkg);
    }

    public static HomeKeyService getInstance() {
        return running;
    }

    private View alarmOverlayView;

    public static void showAlarmOverlay(Alarm alarm) {
        HomeKeyService s = running;
        if (s != null) {
            s.handler.post(() -> s.displayAlarmOverlay(alarm));
        }
    }

    public static void dismissAlarmOverlay() {
        HomeKeyService s = running;
        if (s != null) {
            s.handler.post(s::fadeOutAlarmOverlay);
        }
    }

    /** Percent-of-width sizes and text for the alarm overlay (a service has no Activity, which TvUi needs). */
    private final class OverlayUi {
        private final float unit = getResources().getDisplayMetrics().widthPixels / 100f;

        int cq(float percent) {
            return Math.round(percent * unit);
        }

        TextView text(String s, float sizeCq, int color, KynthosUi.Weight weight, int maxLines) {
            TextView t = new TextView(HomeKeyService.this);
            t.setText(s);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizeCq * unit);
            t.setTextColor(color);
            t.setTypeface(KynthosUi.font(HomeKeyService.this, weight));
            t.setIncludeFontPadding(false);
            if (maxLines > 0) {
                t.setMaxLines(maxLines);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            }
            return t;
        }
    }

    private void displayAlarmOverlay(Alarm alarm) {
        removeAlarmOverlay();
        if (alarm == null) return;

        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;

        TvUi.applyLook(KynthosLook.load(this));

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);

        FrameLayout root = new FrameLayout(this);
        OverlayUi ui = new OverlayUi();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int bg = (TvUi.SHEET & 0x00FFFFFF) | (200 << 24);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(bg);
        shape.setCornerRadius(ui.cq(3.2f));
        shape.setStroke(ui.cq(0.1f), Color.argb(50, 255, 255, 255));
        card.setBackground(shape);
        int p = ui.cq(2f);
        card.setPadding(p, p, p, p);

        // Time
        Alarm.Time12 t12 = Alarm.splitTime12(alarm.t);
        TextView timeView = ui.text(t12.h + ":" + t12.m + " " + t12.ap, 5.4f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
        timeView.setTypeface(Fonts.roleFace(this, "clock", KynthosUi.Weight.BOLD));
        card.addView(timeView);

        // Title and sound subtitle
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        String label = alarm.label != null && !alarm.label.isEmpty() ? alarm.label : "Alarm";
        TextView labelView = ui.text(label, 2.2f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        mid.addView(labelView);
        TextView sndView = ui.text("♪ " + alarm.snd.displayText(), 1.4f, TvUi.SOFT_TEXT, KynthosUi.Weight.REGULAR, 1);
        mid.addView(sndView);

        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mp.setMarginStart(ui.cq(3));
        mp.setMarginEnd(ui.cq(3));
        card.addView(mid, mp);

        // Buttons: Snooze & Dismiss
        TextView snBtn = ui.text("Snooze " + alarm.snooze + " min", 1.6f, TvUi.DAY_INK, KynthosUi.Weight.SEMIBOLD, 1);
        GradientDrawable snBg = new GradientDrawable();
        snBg.setColor(TvUi.DAY);
        snBg.setCornerRadius(ui.cq(2f));
        snBtn.setBackground(snBg);
        snBtn.setPadding(ui.cq(2), ui.cq(0.8f), ui.cq(2), ui.cq(0.8f));
        card.addView(snBtn);

        TextView dmBtn = ui.text("Dismiss (hold OK)", 1.6f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        GradientDrawable dmBg = new GradientDrawable();
        dmBg.setColor(Color.argb(40, 255, 255, 255));
        dmBg.setCornerRadius(ui.cq(2f));
        dmBtn.setBackground(dmBg);
        dmBtn.setPadding(ui.cq(2), ui.cq(0.8f), ui.cq(2), ui.cq(0.8f));
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dp.setMarginStart(ui.cq(1.5f));
        card.addView(dmBtn, dp);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(ui.cq(76), ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        cardLp.topMargin = ui.cq(2.8f);
        root.addView(card, cardLp);

        try {
            wm.addView(root, lp);
            alarmOverlayView = root;
            // Round 46 TV motion: the card drops in from the top edge with the soft spring; nothing moves with motion reduced.
            if (TvMotion.enabled(root) && !TvMotion.reduced) {
                card.setAlpha(0f);
                card.setTranslationY(-ui.cq(6f));
                card.animate().alpha(1f).translationY(0f).setDuration(420).setInterpolator(TvMotion.SPRING).start();
            }
        } catch (Exception e) {
            Log.w("HomeKeyService", "overlay add failed: " + e.getMessage());
        }
    }

    /** Dismiss and snooze: the card lifts and fades out in 180 ms, then the window goes. */
    private void fadeOutAlarmOverlay() {
        View view = alarmOverlayView;
        if (view == null) return;
        if (!TvMotion.enabled(view) || TvMotion.reduced || !(view instanceof ViewGroup) || ((ViewGroup) view).getChildCount() == 0) {
            removeAlarmOverlay();
            return;
        }
        View card = ((ViewGroup) view).getChildAt(0);
        card.animate().alpha(0f).translationY(-KynthosUi.dp(this, 24)).setDuration(180).setInterpolator(TvMotion.EASE)
                .withEndAction(() -> {
                    if (alarmOverlayView == view) removeAlarmOverlay();
                }).start();
    }

    private void removeAlarmOverlay() {
        if (alarmOverlayView != null) {
            try {
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm != null) wm.removeViewImmediate(alarmOverlayView);
            } catch (Exception ignored) {}
            alarmOverlayView = null;
        }
    }

    @Override
    public void onInterrupt() {
        // Nothing to stop.
    }
}
