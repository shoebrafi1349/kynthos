package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * TV Ring Execution Engine (round 82).
 * Inspects KynthosLauncherActivity.inFront:
 * - If true: renders full-screen ring view inside KynthosLauncherActivity.
 * - If false: displays accessibility card overlay over active 3rd-party app.
 * Key mapping:
 * - OK / Enter short press: Snooze.
 * - OK / Enter hold (900ms): Dismiss.
 * - Back: Snooze.
 * Audio playback with gentle wake ramp and auto-silence timer.
 */
public final class TvAlarmManager {
    private static final String TAG = "TvAlarmManager";
    public static final long HOLD_DISMISS_MS = 900L;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile Alarm activeAlarm;
    private static volatile int activeSnoozeCount;
    private static volatile MediaPlayer activePlayer;
    private static volatile boolean isRinging;

    private static Runnable autoSilenceRunnable;
    private static Runnable gentleRampRunnable;
    private static long ringStartTimeMs;

    // Hold state for OK key
    private static boolean okHeld;
    private static long okDownTimeMs;
    private static Runnable holdDismissRunnable;

    // Full screen view reference if Kynthos is in front
    private static FrameLayout fullScreenRingView;

    private TvAlarmManager() {}

    public static boolean isRinging() {
        return isRinging && activeAlarm != null;
    }

    public static Alarm getActiveAlarm() {
        return activeAlarm;
    }

    public static int getActiveSnoozeCount() {
        return activeSnoozeCount;
    }

    /**
     * Triggers the alarm ring UI and sound.
     */
    public static void ring(Context context, Alarm alarm, int snoozes) {
        if (context == null || alarm == null) return;

        MAIN_HANDLER.post(() -> {
            stopCurrentRing(false);

            activeAlarm = alarm;
            activeSnoozeCount = snoozes;
            isRinging = true;
            ringStartTimeMs = SystemClock.uptimeMillis();

            // Presentation decision
            AlarmDecision.Presentation pres = AlarmDecision.ringPresentation(KynthosLauncherActivity.inFront);

            if (pres == AlarmDecision.Presentation.FULL_SCREEN && KynthosLauncherActivity.getActiveInstance() != null) {
                showFullScreenRing(KynthosLauncherActivity.getActiveInstance(), alarm);
            } else {
                HomeKeyService.showAlarmOverlay(alarm);
            }

            startAudio(context, alarm);
            startAutoSilenceTimer(context, alarm);
        });
    }

    /** Plays the alarm's sound for five seconds, for the editor on the phone. Never over a ringing alarm. */
    static void preview(Context context, Alarm alarm) {
        MAIN_HANDLER.post(() -> {
            if (isRinging) return;
            stopCurrentRing(false);
            Alarm heard = alarm.copy();
            heard.gentle = 0;
            if (AlarmSound.SRC_SPOTIFY.equals(heard.snd.src)) heard.snd = new AlarmSound(); // no app opens for a preview
            startAudio(context, heard);
            MediaPlayer player = activePlayer;
            MAIN_HANDLER.postDelayed(() -> {
                if (!isRinging && player != null && player == activePlayer) stopCurrentRing(false);
            }, 5000L);
        });
    }

    private static void startAudio(Context context, Alarm alarm) {
        try {
            boolean playedSpotify = false;
            if (AlarmSound.SRC_SPOTIFY.equals(alarm.snd.src)) {
                playedSpotify = tryLaunchSpotify(context, alarm.snd.uri);
            }

            if (!playedSpotify) {
                activePlayer = new MediaPlayer();
                activePlayer.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build());

                boolean dataSourceSet = false;
                if (AlarmSound.SRC_FILE.equals(alarm.snd.src)) {
                    File file = new File(context.getFilesDir(), alarm.snd.name);
                    if (file.isFile() && file.length() > 0) {
                        activePlayer.setDataSource(file.getAbsolutePath());
                        dataSourceSet = true;
                    }
                }

                if (!dataSourceSet) {
                    // Our own tones: a TV often has no alarm sound at all, and then the alarm was silent.
                    boolean tone = AlarmSound.SRC_TONE.equals(alarm.snd.src);
                    activePlayer.setDataSource(context, toneUri(context, tone ? alarm.snd.name : alarm.fb));
                }

                activePlayer.setLooping(true);
                activePlayer.prepare();

                // Gentle wake volume ramp
                final int gentleSec = alarm.gentle;
                if (gentleSec > 0) {
                    activePlayer.setVolume(0.1f, 0.1f);
                    activePlayer.start();
                    startGentleRamp(gentleSec);
                } else {
                    activePlayer.setVolume(1.0f, 1.0f);
                    activePlayer.start();
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Audio playback error: " + e.getMessage());
        }
    }

    /** The file name of a tone: "Soft bells" is raw/alarm_soft_bells; an unknown one is Morning light. */
    static String toneFile(String tone) {
        String name = Alarm.TONES[0];
        for (String t : Alarm.TONES) if (t.equals(tone)) name = t;
        return "alarm_" + name.toLowerCase(Locale.US).replace(' ', '_');
    }

    private static Uri toneUri(Context c, String tone) {
        // By name: only the TV app carries the tones (src/tv/res/raw, made by tools/tones/make-tones.py).
        int id = c.getResources().getIdentifier(toneFile(tone), "raw", c.getPackageName());
        return Uri.parse("android.resource://" + c.getPackageName() + "/" + id);
    }

    private static boolean tryLaunchSpotify(Context context, String uriString) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setData(Uri.parse(uriString != null && !uriString.isEmpty() ? uriString : "spotify:search:morning"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.i(TAG, "Spotify launch unavailable, falling back to tone: " + e.getMessage());
            return false;
        }
    }

    private static void startGentleRamp(int seconds) {
        final long startMs = SystemClock.uptimeMillis();
        final long totalMs = seconds * 1000L;

        gentleRampRunnable = new Runnable() {
            @Override
            public void run() {
                if (activePlayer == null || !isRinging) return;
                long elapsed = SystemClock.uptimeMillis() - startMs;
                float progress = Math.min(1.0f, (float) elapsed / (float) totalMs);
                float volume = 0.1f + 0.9f * progress;
                try {
                    activePlayer.setVolume(volume, volume);
                } catch (Exception ignored) {}

                if (progress < 1.0f) {
                    MAIN_HANDLER.postDelayed(this, 1000L);
                }
            }
        };
        MAIN_HANDLER.postDelayed(gentleRampRunnable, 1000L);
    }

    private static void startAutoSilenceTimer(Context context, Alarm alarm) {
        long silenceMs = (alarm.silence > 0 ? alarm.silence : 10) * 60_000L;
        autoSilenceRunnable = () -> {
            if (!isRinging) return;
            Log.i(TAG, "Alarm auto-silenced after " + alarm.silence + " minutes");
            AlarmStore.addMissed(context, alarm);
            stopCurrentRing(true);
            AlarmReceiver.finish(context, alarm);
            AlarmReceiver.scheduleNext(context);
        };
        MAIN_HANDLER.postDelayed(autoSilenceRunnable, silenceMs);
    }

    public static void snooze(Context context) {
        MAIN_HANDLER.post(() -> {
            if (!isRinging || activeAlarm == null) return;
            Alarm alarm = activeAlarm;

            AlarmDecision.SnoozeResult sr = AlarmDecision.snooze(alarm, activeSnoozeCount);
            if (!sr.ok) {
                dismiss(context);
                return;
            }

            stopCurrentRing(true);
            AlarmReceiver.scheduleSnooze(context, alarm, alarm.snooze > 0 ? alarm.snooze : 10, sr.newSnoozeCount);
        });
    }

    public static void dismiss(Context context) {
        MAIN_HANDLER.post(() -> {
            AlarmReceiver.cancelSnooze(context);
            if (!isRinging || activeAlarm == null) return;
            AlarmReceiver.finish(context, activeAlarm);
            stopCurrentRing(true);
            AlarmReceiver.scheduleNext(context);
        });
    }

    public static void stopCurrentRing(boolean dismissUi) {
        isRinging = false;
        okHeld = false;
        if (holdDismissRunnable != null) {
            MAIN_HANDLER.removeCallbacks(holdDismissRunnable);
            holdDismissRunnable = null;
        }
        if (autoSilenceRunnable != null) {
            MAIN_HANDLER.removeCallbacks(autoSilenceRunnable);
            autoSilenceRunnable = null;
        }
        if (gentleRampRunnable != null) {
            MAIN_HANDLER.removeCallbacks(gentleRampRunnable);
            gentleRampRunnable = null;
        }

        if (activePlayer != null) {
            try {
                if (activePlayer.isPlaying()) activePlayer.stop();
                activePlayer.release();
            } catch (Exception ignored) {}
            activePlayer = null;
        }

        if (dismissUi) {
            if (fullScreenRingView != null) {
                ViewGroup parent = (ViewGroup) fullScreenRingView.getParent();
                if (parent != null) parent.removeView(fullScreenRingView);
                fullScreenRingView = null;
            }
            HomeKeyService.dismissAlarmOverlay();
            activeAlarm = null;
        }
    }

    /**
     * Intercepts key events for remote mapping when an alarm is ringing:
     * - OK / Enter short press: Snooze
     * - OK / Enter hold (900ms): Dismiss
     * - Back: Snooze
     */
    public static boolean onKeyEvent(KeyEvent e) {
        if (!isRinging() || activeAlarm == null) return false;

        int code = e.getKeyCode();
        boolean isEnter = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean isBack = code == KeyEvent.KEYCODE_BACK;

        if (isBack) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                Context c = KynthosLauncherActivity.getActiveInstance() != null
                        ? KynthosLauncherActivity.getActiveInstance()
                        : HomeKeyService.getInstance();
                snooze(c);
            }
            return true;
        }

        if (isEnter) {
            Context c = KynthosLauncherActivity.getActiveInstance() != null
                    ? KynthosLauncherActivity.getActiveInstance()
                    : HomeKeyService.getInstance();

            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (e.getRepeatCount() == 0) {
                    okHeld = true;
                    okDownTimeMs = SystemClock.uptimeMillis();
                    holdDismissRunnable = () -> {
                        okHeld = false;
                        holdDismissRunnable = null;
                        dismiss(c);
                    };
                    MAIN_HANDLER.postDelayed(holdDismissRunnable, HOLD_DISMISS_MS);
                }
                return true;
            } else if (e.getAction() == KeyEvent.ACTION_UP) {
                if (okHeld) {
                    okHeld = false;
                    if (holdDismissRunnable != null) {
                        MAIN_HANDLER.removeCallbacks(holdDismissRunnable);
                        holdDismissRunnable = null;
                        // Released before 900ms: trigger Snooze
                        snooze(c);
                    }
                }
                return true;
            }
            return true;
        }

        return false;
    }

    /**
     * Shows full-screen ringing view inside Kynthos KynthosLauncherActivity.
     */
    public static void showFullScreenRing(Activity activity, Alarm alarm) {
        if (activity == null || alarm == null) return;

        FrameLayout root = activity.findViewById(android.R.id.content);
        if (root == null) return;

        if (fullScreenRingView != null) {
            root.removeView(fullScreenRingView);
        }

        TvUi ui = new TvUi(activity);

        FrameLayout ringBox = new FrameLayout(activity);
        ringBox.setBackground(new KynthosScene.Land(TvUi.PAIR, KynthosScene.timeNow(), 0.8f));
        ringBox.setClickable(true);
        ringBox.setFocusable(true);

        // Bell Icon
        TextView bell = ui.text("🔔", 4.5f, TvUi.TEXT, KynthosUi.Weight.REGULAR, 1);
        bell.setGravity(Gravity.CENTER);
        bell.setBackground(roundShape(Color.argb(30, 255, 255, 255), ui.cq(0.1f), 50, activity));
        int bs = ui.cq(6.5f);
        ringBox.addView(bell, TvUi.at(ui.cq(6), ui.cq(5), bs, bs));

        // Giant Time Display
        Alarm.Time12 t12 = Alarm.splitTime12(alarm.t);
        TextView timeView = ui.text(t12.h + ":" + t12.m + " " + t12.ap, 12f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
        timeView.setTypeface(Fonts.roleFace(activity, "clock", KynthosUi.Weight.BOLD));
        ringBox.addView(timeView, TvUi.at(ui.cq(6), ui.cq(13), ui.cq(60), ui.cq(14)));

        // Title / Label
        String label = alarm.label != null && !alarm.label.isEmpty() ? alarm.label : "Alarm";
        TextView labelView = ui.text(label, 3.2f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        ringBox.addView(labelView, TvUi.at(ui.cq(6.2f), ui.cq(27), ui.cq(60), ui.cq(5)));

        // Date & weather strip
        SimpleDateFormat sdf = new SimpleDateFormat("EEE d MMM", Locale.US);
        String dateStr = sdf.format(new Date());
        TextView dateStrip = ui.text(dateStr + " · Kynthos TV", 2f, TvUi.SOFT_TEXT, KynthosUi.Weight.REGULAR, 1);
        dateStrip.setBackground(roundShape(TvUi.page(70), ui.cq(0.1f), 50, activity));
        dateStrip.setPadding(ui.cq(1.5f), ui.cq(0.6f), ui.cq(1.5f), ui.cq(0.6f));
        ringBox.addView(dateStrip, TvUi.at(ui.cq(6.2f), ui.cq(32.5f), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Right side info: sound name and auto-silence note
        LinearLayout rightMeta = new LinearLayout(activity);
        rightMeta.setOrientation(LinearLayout.VERTICAL);
        rightMeta.setGravity(Gravity.END);
        TextView soundMeta = ui.text("♪ " + alarm.snd.displayText(), 1.8f, TvUi.SOFT_TEXT, KynthosUi.Weight.REGULAR, 1);
        soundMeta.setGravity(Gravity.END);
        rightMeta.addView(soundMeta);

        TextView silMeta = ui.text("Stops by itself in " + alarm.silence + " min", 1.8f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        silMeta.setGravity(Gravity.END);
        rightMeta.addView(silMeta);
        ringBox.addView(rightMeta, TvUi.at(ui.screenW - ui.cq(35), ui.cq(5), ui.cq(30), ViewGroup.LayoutParams.WRAP_CONTENT));

        // Bottom action buttons: Snooze and Dismiss
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        boolean canSnooze = activeSnoozeCount < alarm.maxSn;
        String snText = canSnooze ? "Snooze " + alarm.snooze + " min" : "No snoozes left";
        TextView snBtn = ui.text(snText, 2.2f, TvUi.DAY_INK, KynthosUi.Weight.SEMIBOLD, 1);
        snBtn.setGravity(Gravity.CENTER);
        snBtn.setBackground(roundShape(TvUi.DAY, 0, 50, activity));
        snBtn.setPadding(ui.cq(3), ui.cq(1.2f), ui.cq(3), ui.cq(1.2f));
        snBtn.setFocusable(true);
        snBtn.setOnClickListener(v -> snooze(activity));
        btnRow.addView(snBtn);

        TextView dmBtn = ui.text("Dismiss (hold OK)", 2.2f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        dmBtn.setGravity(Gravity.CENTER);
        dmBtn.setBackground(roundShape(Color.argb(30, 255, 255, 255), ui.cq(0.1f), 50, activity));
        dmBtn.setPadding(ui.cq(3), ui.cq(1.2f), ui.cq(3), ui.cq(1.2f));
        LinearLayout.LayoutParams dmp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dmp.setMarginStart(ui.cq(2));
        dmBtn.setFocusable(true);
        dmBtn.setOnClickListener(v -> dismiss(activity));
        btnRow.addView(dmBtn, dmp);

        ringBox.addView(btnRow, TvUi.at(ui.cq(6), ui.cq(42), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Key legend hint at bottom
        TextView hint = ui.text("OK snooze · Hold OK dismiss · Back snooze", 1.6f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        ringBox.addView(hint, TvUi.at(ui.cq(6), ui.screenH - ui.cq(5), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fullScreenRingView = ringBox;
        root.addView(ringBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        snBtn.requestFocus();
    }

    private static GradientDrawable roundShape(int fill, int strokeWidth, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusDp);
        if (strokeWidth > 0) d.setStroke(strokeWidth, Color.argb(40, 255, 255, 255));
        return d;
    }
}
