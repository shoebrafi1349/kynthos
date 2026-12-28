package app.kynthos.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The PC tab's "Live" card: a small picture of the PC's screen, refreshed
 * every few seconds, with CPU and GPU temperature and the battery under it.
 *
 * It only polls while the PC tab is on screen and Kynthos is in front
 * (KynthosActivity calls {@link #setActive}); leaving the tab, switching apps or
 * turning the screen off stops it at once, so nothing runs in the background.
 * Tapping the picture streams the desktop.
 */
final class PcLive {
    interface OnOpenDesktop {
        void open();
    }

    private static final long SCREEN_EVERY_MS = 3000;
    /** Sensors change slowly; the PC caches them for 10 s anyway. */
    private static final int SENSORS_EVERY_TICKS = 4;
    private static final int HOT_CELSIUS = 85;
    private static final int LOW_BATTERY = 20;

    private final Activity a;
    private final KynthosApi api;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LinearLayout card;
    private final ImageView screen;
    private final TextView note;
    private final LinearLayout chips;

    private boolean active;
    private boolean busy;
    private int ticks;

    PcLive(Activity a, KynthosApi api, OnOpenDesktop onOpen) {
        this.a = a;
        this.api = api;
        card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, a));
        int pad = KynthosBlocks.cqw(a, 4);
        card.setPadding(pad, pad, pad, pad);
        note = KynthosBlocks.text(a, "starting...", 3f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        LinearLayout titleRow = KynthosUi.row(a);
        titleRow.addView(KynthosBlocks.text(a, "Live", 5.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.grow());
        titleRow.addView(note);
        card.addView(titleRow, KynthosUi.matchWidth());

        screen = KynthosUi.cover(a, 10, 10);
        screen.setScaleType(ImageView.ScaleType.FIT_CENTER);
        screen.setContentDescription("The PC's screen. Tap to stream the desktop.");
        screen.setOnClickListener(v -> onOpen.open());
        PlayTiles.round(screen, a);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        sp.topMargin = KynthosBlocks.cqw(a, 3);
        card.addView(screen, sp);
        // 16:9, whatever the card's width turns out to be.
        screen.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int want = Math.round((r - l) * 9f / 16f);
            if (want > 0 && v.getLayoutParams().height != want) {
                v.getLayoutParams().height = want;
                v.post(v::requestLayout);
            }
        });

        chips = KynthosUi.row(a);
        LinearLayout.LayoutParams cp = KynthosUi.matchWidth();
        cp.topMargin = KynthosBlocks.cqw(a, 3);
        card.addView(chips, cp);
    }

    /** The card; PcPanel re-adds the same view on every render. */
    View view() {
        if (card.getParent() instanceof ViewGroup) {
            ((ViewGroup) card.getParent()).removeView(card);
        }
        return card;
    }

    /** Starts polling when the PC tab is visible and Kynthos is in front; stops otherwise. */
    void setActive(boolean on) {
        if (on == active) return;
        active = on;
        main.removeCallbacks(tick);
        if (on) {
            ticks = 0;
            main.post(tick);
        } else {
            note.setText("paused");
        }
    }

    private int dp(int v) {
        return KynthosUi.dp(a, v);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            if (!busy) fetch(ticks++ % SENSORS_EVERY_TICKS == 0);
            main.postDelayed(this, SCREEN_EVERY_MS);
        }
    };

    private void fetch(boolean withSensors) {
        busy = true;
        int width = Math.max(320, Math.min(1280, screen.getWidth()));
        worker.execute(() -> {
            Bitmap picture = null;
            String problem = null;
            KynthosApi.Sensors sensors = null;
            try {
                byte[] jpeg = api.pcScreen(width);
                picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            } catch (Exception e) {
                problem = KynthosText.failureWords(e);
            }
            if (withSensors) {
                try {
                    sensors = api.sensors();
                } catch (Exception ignored) {
                    // An older Kynthos: no sensors row.
                }
            }
            Bitmap p = picture;
            String why = problem;
            KynthosApi.Sensors s = sensors;
            main.post(() -> {
                busy = false;
                if (!active || a.isFinishing()) return;
                if (p != null) {
                    screen.setImageBitmap(p);
                    note.setText("live · every 3 s");
                } else {
                    note.setText(why == null ? "not available" : why);
                }
                if (s != null) showSensors(s);
            });
        });
    }

    private void showSensors(KynthosApi.Sensors s) {
        chips.removeAllViews();
        if (s.cpu_celsius != null) addChip(String.format(Locale.US, "CPU %.0f°C", s.cpu_celsius), s.cpu_celsius >= HOT_CELSIUS);
        if (s.gpu_celsius != null) addChip(String.format(Locale.US, "GPU %.0f°C", s.gpu_celsius), s.gpu_celsius >= HOT_CELSIUS);
        if (s.battery_percent != null) {
            boolean plugged = Boolean.TRUE.equals(s.plugged_in);
            String state = Boolean.TRUE.equals(s.charging) ? " · charging" : plugged ? " · plugged in" : " · on battery";
            addChip("Battery " + s.battery_percent + "%" + state, !plugged && s.battery_percent <= LOW_BATTERY);
        }
    }

    private void addChip(String text, boolean warn) {
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        if (chips.getChildCount() > 0) lp.setMarginStart(dp(6));
        chips.addView(PcBlocks.state(a, warn ? PcBlocks.State.WAIT : PcBlocks.State.OFF, text), lp);
    }
}
