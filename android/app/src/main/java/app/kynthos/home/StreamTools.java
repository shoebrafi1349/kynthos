package app.kynthos.home;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.FocusFinder;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.core.view.ViewCompat;

import app.kynthos.stream.binding.input.ControllerHandler;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The in-stream tools of Kynthos (round-9-stream-tools.html, part 1): the stats pill, the quick
 * panel with its More screen, the PC key strip, Auto quality and the first-stream hint. Game owns
 * one of these and forwards it the stream's keys, motion, stats and lifecycle; everything else is
 * drawn into {@link #layers()}, a transparent layer above the video.
 *
 * <p>Extension points for the touch gamepad, on-screen keys and macros (part 2): add views that
 * belong under the panel with {@link #addUnderlay}, and rows to the More screen by extending
 * StreamMore. The panel and pill stay above anything added there. TouchTools is the first
 * user: it draws the touch gamepad and on-screen keys that way.
 */
public final class StreamTools implements StreamPanel.Actions {
    private static final long NAV_REPEAT_FIRST_MS = 380;
    private static final long NAV_REPEAT_MS = 110;
    private static final float STICK_DEADZONE = 0.6f;
    private static final long SENSOR_POLL_MS = 10_000;
    private static final long CLOSE_RECONNECT_DELAY_MS = 150;
    private static final long TV_HINT_MS = 6000;
    private static final long TV_CHOPPY_MS = 8000;

    private final StreamHost host;
    private final Activity a;
    private final StreamStyle st;
    private final FrameLayout layers;
    private final StreamPill pill;
    private final KeyStrip strip;
    private final StreamToast toast;
    /** The TV stats badge; null on a phone. */
    private final StreamBadge badge;
    private final StreamBadge.Gate badgeGate = new StreamBadge.Gate();
    static StreamBadge.Gate bannerGate = new StreamBadge.Gate();
    private boolean isFixing;
    private boolean swallowOkUp;
    /** The touch gamepad and on-screen keys; null on a TV, which has no touch. */
    private final TouchTools touch;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<Integer> forwarded = new HashSet<>();
    private final StreamQuality.Tracker tracker = new StreamQuality.Tracker();
    private final PowerWatcher powerWatcher;

    private StreamPanel panel;
    private boolean attached;
    private boolean ended;
    /** Round 89: the quality choice this stream started with (read when the stream's views are attached). */
    private StreamPlan.Preset startedPreset;
    private boolean downNoticeShown;
    private long connectedAt;
    private int stickDir;

    private final Runnable holdOpen = this::onHoldSelect;
    private final Runnable holdClose = this::closePanel;
    private final Runnable navRepeat = new Runnable() {
        @Override
        public void run() {
            if (stickDir == 0 || !isPanelOpen()) return;
            navigate(stickDir, true);
            navigate(stickDir, false);
            handler.postDelayed(this, NAV_REPEAT_MS);
        }
    };
    private final Runnable sensorPoll = new Runnable() {
        @Override
        public void run() {
            pollHostSensors();
            handler.postDelayed(this, SENSOR_POLL_MS);
        }
    };

    public StreamTools(StreamHost host) {
        this.host = host;
        this.a = host.activity();
        this.powerWatcher = new PowerWatcher(a);
        this.st = new StreamStyle(a, KynthosTv.isTv(a));
        this.layers = new FrameLayout(a);
        this.toast = new StreamToast(st, layers);
        this.badge = st.tv ? new StreamBadge(a, st) : null;
        this.pill = new StreamPill(a, st, StreamPrefs.pillExpanded(a), () -> StreamPrefs.setPillExpanded(host.activity(), pillIsExpanded()));
        this.strip = new KeyStrip(host, st);
        this.touch = host.hasTouchscreen() && !st.tv ? new TouchTools(host, st) : null;
    }

    private boolean pillIsExpanded() {
        return pill.isExpanded();
    }

    // ------------------------------------------------------------------ lifecycle

    /** Adds the tools' layer to the stream window. Call once the stream's views exist. */
    public void attach() {
        if (attached) return;
        attached = true;
        startedPreset = StreamResolver.resolve(a, host.gameKey()).preset;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
        host.overlayRoot().addView(layers, lp);
        ViewCompat.setElevation(layers, StreamStyle.LAYER_ELEVATION);
        layers.setClipChildren(false);

        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(-2, -2);
        pp.leftMargin = st.cq(3.6f);
        pp.topMargin = st.cq(3.2f);
        layers.addView(pill, pp);
        pill.setVisibility(StreamPrefs.pill(a) ? View.VISIBLE : View.GONE);
        if (badge != null) {
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            bp.topMargin = st.cq(2.6f);
            bp.rightMargin = st.cq(3.2f);
            layers.addView(badge, bp);
        }

        if (host.hasTouchscreen() && !st.tv) strip.attach();
        if (touch != null) touch.attach(this);
        if (!st.tv) {
            PowerWatcher.askOnce(a);
            powerWatcher.start();
        }
        refreshStatsWanted();
    }

    /** The first picture arrived: start the clock, and show the one-time hint. */
    public void onConnected() {
        connectedAt = SystemClock.elapsedRealtime();
        isFixing = false;
        StreamPlan.Network n = StreamChoice.network(a);
        if (StreamChoice.fixUndo(a, n) != null) {
            StreamPlan.Step sent = StreamQuality.runningStep();
            if (sent == null) sent = StreamProfile.startStep(a);
            toast.show(StreamQualityText.fixStreamToast(sent), "Undo", this::undoFixStream, null, () -> StreamChoice.setFixUndo(a, n, null), false);
            handler.postDelayed(() -> StreamChoice.setFixUndo(a, n, null), 7000);
        } else if (st.tv && ControllerLine.takeLaunch(a)) {
            String chip = ControllerLine.chip(ControllerLine.connectedNames());
            if (chip != null) toast.showTv(chip, null, null, null, null, false, ControllerLine.CHIP_MS);
        } else if (st.tv) {
            // Every stream start, and after a reconnect, until the tools were opened once.
            if (!StreamPrefs.toolsOpened(a)) {
                toast.showTv(StreamHint.TV_LABEL, StreamHint.TV_KEY, StreamHint.TV_REST, null, null, false, TV_HINT_MS);
            }
        } else if (!StreamPrefs.hintSeen(a)) {
            StreamPrefs.setHintSeen(a);
            toast.show(StreamHint.text(host.hasTouchscreen()), null, null, false);
        }
    }

    /** The stream window lost the screen: forget which keys the PC saw go down. */
    public void onPause() {
        forwarded.clear();
        handler.removeCallbacks(holdOpen);
        if (touch != null) touch.onPause();
    }

    /** The stream is over: judge it for the next start and tidy up. Safe to call twice. */
    public void onEnd() {
        if (ended) return;
        ended = true;
        StreamEnd.mark(a);
        recordHistory();
        handler.removeCallbacksAndMessages(null);
        powerWatcher.stop();
        if (touch != null) touch.onEnd();
        if (attached) {
            strip.detach();
            toast.dismiss();
            layers.removeAllViews();
            host.overlayRoot().removeView(layers);
            attached = false;
        }
        if (learning() && tracker.seconds() > 0) {
            StreamQuality.endStream(a, StreamProfile.qualityKey(a), tracker.finish(), tracker.isClean());
        }
        StreamPlan.Network n = StreamChoice.network(a);
        if (StreamChoice.isFixSession(a, n)) {
            StreamChoice.setLocked(a, n, null);
            StreamChoice.setFixSession(a, n, false);
            StreamChoice.setFixUndo(a, n, null);
        }
        bannerGate = new StreamBadge.Gate();
        isFixing = false;
    }

    /** Part 2 hook: a view that sits under the quick panel and the pill (a gamepad overlay). */
    public void addUnderlay(View v, FrameLayout.LayoutParams lp) {
        layers.addView(v, 0, lp);
    }

    FrameLayout layers() {
        return layers;
    }

    // ------------------------------------------------------------------ stats and Auto quality

    /** Auto quality is watching this stream: on, and no step locked on the quick panel (a lock is never learned under). */
    private boolean learning() {
        return StreamQuality.canLearn(a);
    }

    private void refreshStatsWanted() {
        // The phone always listens: the connection history and the 60-second strip are built from these numbers.
        host.setStatsWanted(true);
    }

    /** The last second of real numbers (the panel's connection ring starts from it). */
    private StreamStats.Snapshot lastStats;

    @Override
    public StreamStats.Snapshot lastStats() {
        return lastStats;
    }

    /** The last minute of speed and loss, and this stream's running totals for the connection history. */
    private StreamTrace trace = StreamTrace.EMPTY;
    private StreamHistory.Tally tally = StreamHistory.Tally.EMPTY;
    private String historyNet;

    @Override
    public StreamTrace trace() {
        return trace;
    }

    /** Keeps this stream's averages in the local history (phone only; a short stream leaves nothing). */
    private void recordHistory() {
        if (st.tv || historyNet == null) return;
        StreamPlan.Step running = StreamQuality.runningStep();
        String picture = running == null ? "-" : StreamHistory.pictureText(running.height, running.fps);
        StreamHistory.record(a, tally.toEntry(System.currentTimeMillis(), historyNet, picture));
    }

    /** One second of the stream's real numbers, on the UI thread. */
    public void onStats(StreamStats.Snapshot s) {
        if (!attached || ended) return;
        lastStats = s;
        trace = trace.with(s.bitrateMbps, s.lossPercent);
        tally = tally.add(s.bitrateMbps, s.rttMs, s.lossPercent);
        if (historyNet == null) historyNet = StreamChoice.currentNetKey(a);
        if (panel != null) panel.onStats(s);
        if (StreamPrefs.pill(a)) pill.update(s);
        if (badge != null) updateBadge(s);
        // While the rate still has room to go down, the stream helps itself: no advice and no smaller picture yet.
        boolean struggling = StreamQuality.needsHelp(s, LiveBitrate.isCoping());
        // A TV remote cannot tap this one; the TV has its own warning, with its own switch (updateBadge).
        if (bannerGate.record(struggling) && !isPanelOpen() && !st.tv) {
            android.util.Log.i("StreamTools", "struggling detected (loss=" + s.lossPercent + "%), displaying fix banner");
            toast.show("The connection is struggling. A smoother picture should help.", "Fix my stream", this::fixStream, true);
        }
        if (!learning()) return;
        if (tracker.record(struggling) == StreamQuality.Verdict.DOWN) {
            lowerNextStart();
        }
    }

    /** TV: the badge shows while Show stats is on, or by itself while the stream struggles. */
    private void updateBadge(StreamStats.Snapshot s) {
        boolean started = badgeGate.record(StreamQuality.isStruggling(s));
        boolean warn = StreamPrefs.tvWarn(a);
        boolean show = StreamPrefs.tvStats(a) || (warn && badgeGate.visible());
        badge.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) badge.update(s);
        if (started && warn && panel == null) {
            toast.showTv("Picture is choppy", null, "BACK", "Open stream tools", () -> openPanel(null, true), true, TV_CHOPPY_MS);
        }
    }

    private void lowerNextStart() {
        String profile = StreamProfile.qualityKey(a);
        StreamPlan.Step before = StreamChoice.learned(a, profile);
        StreamPlan.Step next = StreamQuality.applyVerdict(a, profile, StreamQuality.Verdict.DOWN);
        if (next == null || downNoticeShown) return;
        downNoticeShown = true;
        String msg = StreamQualityText.stepDownMessage(next);
        // The stream cannot change size while it runs, so the new step needs a restart: offered, never
        // automatic. Undo puts the next start back where it was. A TV has no pointer to tap either, so it only informs.
        if (st.tv) {
            toast.show(msg, null, null, true);
            return;
        }
        toast.show(msg, "Restart now", this::reconnect, "Undo", () -> StreamChoice.setLearned(a, profile, before), true);
    }

    private void pollHostSensors() {
        KynthosConfig cfg = KynthosConfig.load(a);
        if (cfg == null || !pill.isExpanded() || pill.getVisibility() != View.VISIBLE) return;
        new Thread(() -> {
            Float gpu = null;
            try {
                KynthosApi.Sensors s = KynthosApi.quick(cfg).sensors();
                gpu = s == null ? null : s.gpu_celsius;
            } catch (Exception ignored) {
                // The PC app may be closed: the host row simply stays out.
            }
            Float value = gpu;
            a.runOnUiThread(() -> {
                if (!ended) pill.setHostGpuCelsius(value);
            });
        }).start();
    }

    // ------------------------------------------------------------------ pill (Actions)

    @Override
    public boolean tvStatsOn() {
        return StreamPrefs.tvStats(a);
    }

    @Override
    public void setTvStatsOn(boolean on) {
        StreamPrefs.setTvStats(a, on);
        if (badge != null && !on && !badgeGate.visible()) badge.setVisibility(View.GONE);
    }

    @Override
    public boolean tvWarnOn() {
        return StreamPrefs.tvWarn(a);
    }

    @Override
    public void setTvWarnOn(boolean on) {
        StreamPrefs.setTvWarn(a, on);
        if (badge != null && !on && !StreamPrefs.tvStats(a)) badge.setVisibility(View.GONE);
    }

    @Override
    public boolean pillOn() {
        return StreamPrefs.pill(a);
    }

    @Override
    public void setPillOn(boolean on) {
        StreamPrefs.setPill(a, on);
        pill.setVisibility(on ? View.VISIBLE : View.GONE);
        refreshStatsWanted();
        handler.removeCallbacks(sensorPoll);
        if (on && pill.isExpanded()) sensorPoll.run();
    }

    @Override
    public boolean pillExpanded() {
        return pill.isExpanded();
    }

    @Override
    public void setPillExpanded(boolean on) {
        pill.setExpanded(on);
        handler.removeCallbacks(sensorPoll);
        if (on && pillOn()) sensorPoll.run();
    }

    @Override
    public long streamSeconds() {
        return connectedAt == 0 ? 0 : (SystemClock.elapsedRealtime() - connectedAt) / 1000;
    }

    @Override
    public StreamPlan.Preset startedPreset() {
        return startedPreset;
    }

    @Override
    public void reconnect() {
        handler.postDelayed(host::reconnect, CLOSE_RECONNECT_DELAY_MS);
    }

    @Override
    public boolean canFixStream() {
        StreamPlan.Step running = StreamQuality.runningStep();
        if (running == null) running = StreamProfile.startStep(a);
        List<StreamPlan.Step> ladder = StreamProfile.ladder(a);
        return !StreamRungs.lower(ladder, running).equals(running);
    }

    @Override
    public void fixStream() {
        if (isFixing) return;
        StreamPlan.Step running = StreamQuality.runningStep();
        if (running == null) running = StreamProfile.startStep(a);
        List<StreamPlan.Step> ladder = StreamProfile.ladder(a);
        StreamPlan.Step lower = StreamRungs.lower(ladder, running);
        if (lower.equals(running)) {
            toast.show(StreamQualityText.alreadySmoothestText(), null, null, false);
            return;
        }
        isFixing = true;
        StreamPlan.Network n = StreamChoice.network(a);
        StreamChoice.setFixUndo(a, n, running);
        StreamChoice.setFixSession(a, n, true);
        StreamChoice.setLocked(a, n, lower);
        if (panel != null) closePanel();
        reconnect();
    }

    /** The link is good again after a bad moment made the picture small: offered, because it restarts the stream. */
    public void offerFullPicture() {
        if (!attached || ended || isPanelOpen()) return;
        if (st.tv) {
            // A TV has no pointer to tap with, so it only informs.
            toast.show("The connection is good again. Start the stream again for the full picture.", null, null, true);
            return;
        }
        toast.show("The connection is good again.", "Full picture", this::reconnect, true);
    }

    void undoFixStream() {
        if (isFixing) return;
        isFixing = true;
        StreamPlan.Network n = StreamChoice.network(a);
        StreamPlan.Step prev = StreamChoice.fixUndo(a, n);
        StreamChoice.setLocked(a, n, prev);
        StreamChoice.setFixUndo(a, n, null);
        StreamChoice.setFixSession(a, n, false);
        if (panel != null) closePanel();
        reconnect();
    }

    // ------------------------------------------------------------------ touch controls (Actions)

    @Override
    public boolean touchLayerOn(TouchElement.Layer layer) {
        return touch != null && touch.isOn(layer);
    }

    @Override
    public void setTouchLayerOn(TouchElement.Layer layer, boolean on) {
        if (touch != null) touch.setOn(layer, on);
    }

    @Override
    public void editTouchLayout(TouchElement.Layer layer) {
        if (touch != null) touch.openEditor(layer);
    }

    @Override
    public TouchTools touchTools() {
        return touch;
    }

    /** True while a touch layout editor or the list of keys is open over the stream (Back then closes it). */
    public boolean isEditorOpen() {
        return touch != null && (touch.isEditing() || touch.isKeyListOpen());
    }

    // ------------------------------------------------------------------ the panel

    public boolean isPanelOpen() {
        return panel != null;
    }

    /**
     * Opens the quick panel. {@code deviceOptions} are the connected controller's own menu
     * options (from the Start hold); {@code viaKeys} says a controller, remote or keyboard opened
     * it, so the neon focus ring shows at once.
     */
    public void openPanel(List<StreamHost.Option> deviceOptions, boolean viaKeys) {
        if (!attached || panel != null || isEditorOpen()) return;
        st.keyNav = viaKeys || st.tv;
        if (st.tv) StreamPrefs.setToolsOpened(a);
        panel = new StreamPanel(host, st, this, deviceOptions);
        layers.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        refreshStatsWanted(); // the connection ring needs numbers while the panel is open
        panel.animateIn();
        if (st.keyNav) panel.focusFirst();
        toast.dismiss();
    }

    /** Opens the panel straight on its Quality page. */
    public boolean openQuality() {
        if (panel == null) openPanel(null, true);
        if (panel == null) return false;
        panel.go(StreamPanel.Screen.QUALITY);
        return true;
    }

    @Override
    public void close() {
        closePanel();
    }

    public void closePanel() {
        handler.removeCallbacks(holdClose);
        handler.removeCallbacks(navRepeat);
        stickDir = 0;
        if (panel == null) return;
        StreamPanel leaving = panel;
        panel = null;
        refreshStatsWanted();
        host.restoreStreamFocus();
        leaving.animateOut(() -> layers.removeView(leaving));
    }

    /** Back: closes the layout editor, or leaves a sub-screen, or closes the panel. */
    public void back() {
        if (isEditorOpen()) {
            touch.closeAllKeys();
            touch.closeEditor();
            return;
        }
        if (panel == null) return;
        if (!panel.back()) closePanel();
    }

    // ------------------------------------------------------------------ keys

    private static boolean isSelect(int code) {
        return code == KeyEvent.KEYCODE_BUTTON_SELECT || code == KeyEvent.KEYCODE_BACK;
    }

    private static boolean isRealPad(KeyEvent e) {
        InputDevice d = e.getDevice();
        return d != null && ControllerHandler.isRealGamepad(d)
                && (e.getSource() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
    }

    /**
     * Game's first look at every key. Returns true when the tools used the key (the panel is
     * open, so nothing reaches the PC). While closed it only watches for a held Select, and keeps
     * track of which keys the PC saw go down, so their release still reaches it after the panel
     * opens.
     */
    public boolean onKeyEvent(KeyEvent e) {
        if (!attached || ended) return false;
        return panel == null ? watchClosed(e) : handleOpen(e);
    }

    private boolean watchClosed(KeyEvent e) {
        int code = e.getKeyCode();
        if (st.tv && isRemoteOk(e) && toast.isActionOffered()) {
            // OK on the remote presses the offered "Open stream tools"; the game never sees it.
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                swallowOkUp = true;
                toast.runOffered();
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            forwarded.add(code);
        } else if (e.getAction() == KeyEvent.ACTION_UP) {
            forwarded.remove(code);
        }
        if (isSelect(code) && isRealPad(e) && StreamPrefs.holdSelect(a)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                handler.postDelayed(holdOpen, StreamPrefs.holdMs(a));
            } else if (e.getAction() == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(holdOpen);
            }
        }
        return false;
    }

    /** Select held alone for the hold time opens the panel; a chord (quit) never does. */
    private void onHoldSelect() {
        if (forwarded.size() != 1) return;
        openPanel(null, true);
    }

    private static boolean isRemoteOk(KeyEvent e) {
        int code = e.getKeyCode();
        return (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && !isRealPad(e);
    }

    private boolean handleOpen(KeyEvent e) {
        int code = e.getKeyCode();
        if (swallowOkUp && isRemoteOk(e)) {
            if (e.getAction() == KeyEvent.ACTION_UP) swallowOkUp = false;
            return true;
        }
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        if (up && forwarded.remove(code)) return false; // pressed before it opened: the PC must see it released

        if (isSelect(code) && isRealPad(e)) {
            // Holding Select again closes the panel, as in the mock-up's hint row.
            if (down && e.getRepeatCount() == 0 && StreamPrefs.holdSelect(a)) {
                handler.postDelayed(holdClose, StreamPrefs.holdMs(a));
            } else if (up) {
                handler.removeCallbacks(holdClose);
            }
            return true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_BUTTON_B:
                if (up) back();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                navigate(code, down);
                return true;
            case KeyEvent.KEYCODE_TAB:
                navigate(e.isShiftPressed() ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN, down);
                return true;
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_SPACE:
                press(down);
                return true;
            default:
                return true;
        }
    }

    /** Moves the ring, or lets the focused control (the slider) use the arrow. */
    private void navigate(int code, boolean down) {
        if (panel == null) return;
        if (down && !st.keyNav) {
            st.keyNav = true;
            st.refreshFocus(panel);
        }
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, code, 0);
        if (panel.findFocus() == null) {
            if (down) panel.focusFirst();
            return;
        }
        boolean used = panel.dispatchKeyEvent(ev);
        if (used || !down) return;
        View focused = panel.findFocus();
        int dir = code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                : code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : View.FOCUS_RIGHT;
        View next = focused == null ? null : FocusFinder.getInstance().findNextFocus(panel, focused, dir);
        if (next != null) next.requestFocus(dir);
    }

    private void press(boolean down) {
        if (panel == null) return;
        if (!st.keyNav) {
            st.keyNav = true;
            st.refreshFocus(panel);
        }
        View focused = panel.findFocus();
        if (focused == null) {
            if (down) panel.focusFirst();
            return;
        }
        long now = SystemClock.uptimeMillis();
        panel.dispatchKeyEvent(new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0));
    }

    // ------------------------------------------------------------------ gamepad sticks and mouse

    /**
     * Game's first look at every generic motion event. While the panel is open a controller's
     * D-pad (hat) or left stick moves the ring and nothing else reaches the PC.
     */
    public boolean onMotionEvent(MotionEvent e) {
        if (panel == null) return false;
        boolean joystick = (e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
        if (joystick && e.getActionMasked() == MotionEvent.ACTION_MOVE) {
            followStick(e);
        }
        // Everything else (a mouse moving over the panel) is swallowed so the PC's pointer stays put.
        return true;
    }

    private void followStick(MotionEvent e) {
        float x = e.getAxisValue(MotionEvent.AXIS_HAT_X);
        float y = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        if (x == 0 && y == 0) {
            x = e.getAxisValue(MotionEvent.AXIS_X);
            y = e.getAxisValue(MotionEvent.AXIS_Y);
        }
        int dir = 0;
        if (Math.abs(x) >= STICK_DEADZONE || Math.abs(y) >= STICK_DEADZONE) {
            if (Math.abs(x) > Math.abs(y)) {
                dir = x > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
            } else {
                dir = y > 0 ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP;
            }
        }
        if (dir == stickDir) return;
        handler.removeCallbacks(navRepeat);
        stickDir = dir;
        if (dir == 0) return;
        navigate(dir, true);
        navigate(dir, false);
        handler.postDelayed(navRepeat, NAV_REPEAT_FIRST_MS);
    }
}
