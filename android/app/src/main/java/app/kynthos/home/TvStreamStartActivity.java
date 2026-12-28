package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * The TV's start screen for a stream a phone asked for (round 63): the game's cover, its name, one line
 * saying what is happening, a spinner. After a short moment it starts the stream through the same path
 * a game tile uses ({@link KynthosLaunch#intent}, which wakes nothing new and resumes a running game), then
 * leaves; {@link #end} closes it early when the phone sends stream.stop.
 */
public class TvStreamStartActivity extends Activity {
    private static final String EXTRA_UUID = "app_uuid";
    private static final String EXTRA_NAME = "name";
    private static final String EXTRA_REASON = "reason";
    private static final String EXTRA_FROM = "from";
    private static final long SHOW_MS = 1500;
    private static final long FAIL_MS = 3500;
    private static final long WAKE_WAIT_MS = 60_000;
    private static final long WAKE_POLL_MS = 3_000;
    private static final int COVER_WIDTH_PX = 600;
    private static final int COVER_WIDTH_DP = 190;
    private static final int COVER_HEIGHT_DP = 253;
    private static volatile TvStreamStartActivity current;

    private final Handler main = new Handler(Looper.getMainLooper());
    private StreamHandoff.Request request;
    private ImageView cover;
    private TextView line;
    private ProgressBar spinner;
    private boolean launched;
    private KynthosConfig config;
    /** Set when the screen is closed (Back, or the phone took the game back): ends the wait for the PC. */
    private volatile boolean closed;

    /** Opens the start screen from the Home service. */
    static void show(Context c, StreamHandoff.Request r) {
        Intent i = new Intent(c, TvStreamStartActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_UUID, r.appUuid).putExtra(EXTRA_NAME, r.name)
                .putExtra(EXTRA_REASON, r.reason).putExtra(EXTRA_FROM, r.from);
        c.startActivity(i);
    }

    /** Closes the start screen if it is up (the phone took the game back before the stream began). */
    static void end() {
        TvStreamStartActivity a = current;
        if (a != null) a.finish();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        request = new StreamHandoff.Request(str(in, EXTRA_UUID), str(in, EXTRA_NAME),
                str(in, EXTRA_REASON), str(in, EXTRA_FROM));
        current = this;
        TvUi.applyLook(KynthosLook.load(this));
        setContentView(build());
        config = KynthosConfig.load(this);
        if (config == null || request.appUuid.isEmpty()) {
            fail("This TV is not paired with the PC");
            return;
        }
        KynthosApi api = new KynthosApi(config);
        main.postDelayed(() -> begin(api), SHOW_MS);
        loadCover(api);
    }

    private static String str(Intent in, String key) {
        String s = in.getStringExtra(key);
        return s == null ? "" : s;
    }

    private View build() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(TvUi.PAGE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(KynthosUi.rounded(TvUi.SURFACE, 0, 14, this));
        cover.setClipToOutline(true);
        box.addView(cover, new LinearLayout.LayoutParams(KynthosUi.dp(this, COVER_WIDTH_DP), KynthosUi.dp(this, COVER_HEIGHT_DP)));
        TextView name = KynthosUi.text(this, request.name, 30, TvUi.TEXT, KynthosUi.Weight.BOLD, 2);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, KynthosUi.dp(this, 20), 0, KynthosUi.dp(this, 6));
        box.addView(name);
        line = KynthosUi.text(this, StreamHandoff.startLine(request), 17, TvUi.MUTED, KynthosUi.Weight.MEDIUM, 2);
        line.setGravity(Gravity.CENTER);
        box.addView(line);
        spinner = new ProgressBar(this);
        spinner.setIndeterminate(true);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(TvUi.ACCENT));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(KynthosUi.dp(this, 40), KynthosUi.dp(this, 40));
        sp.topMargin = KynthosUi.dp(this, 18);
        box.addView(spinner, sp);
        root.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return root;
    }

    /** The game's own cover, looked up by its host app id; the screen stays plain when the PC does not answer. */
    private void loadCover(KynthosApi api) {
        KynthosTasks.runQuietWith(this, () -> {
            for (KynthosApi.LibraryEntry g : api.library()) {
                if (request.appUuid.equals(g.apollo_uuid) && g.game_key != null) return g.game_key;
            }
            return null;
        }, key -> {
            if (key != null) {
                KynthosImages.load(this, api, KynthosApi.artPath(key, "portrait", COVER_WIDTH_PX), cover, COVER_WIDTH_PX);
            }
        }, e -> { });
    }

    /** Looks up the host, then starts the stream; a running game is resumed, a stopped one is started. */
    private void begin(KynthosApi api) {
        if (isFinishing() || launched) return;
        KynthosTasks.runQuietWith(this, () -> {
            wakeIfAsleep(api);
            return api.status().host_uuid;
        }, host -> {
            if (host == null || host.isEmpty()) {
                fail("The PC did not answer");
                return;
            }
            launched = true;
            ControllerLine.markLaunch(this);
            startActivity(KynthosLaunch.intent(this, host, request.appUuid, request.name, "landscape"));
            finish();
        }, e -> fail(KynthosText.failureWords(e)));
    }

    /** A sleeping PC gets a Wake-on-LAN from this device (when it knows the PC's address), then waits up to a minute. */
    private void wakeIfAsleep(KynthosApi api) {
        if (!KynthosWake.canWake(this)) return;
        try {
            api.status();
            return;
        } catch (java.io.IOException | RuntimeException asleep) {
            // No answer: send a wake and keep asking.
        }
        KynthosWake.send(this);
        long deadline = System.currentTimeMillis() + WAKE_WAIT_MS;
        while (System.currentTimeMillis() < deadline && !closed && !isFinishing()) {
            try {
                Thread.sleep(WAKE_POLL_MS);
                api.status();
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (java.io.IOException | RuntimeException stillAsleep) {
                // Ask again until the time is up.
            }
        }
    }

    private void fail(String words) {
        if (line != null) line.setText(words);
        if (spinner != null) spinner.setVisibility(View.GONE);
        main.postDelayed(this::finish, FAIL_MS);
    }

    @Override
    protected void onDestroy() {
        closed = true; // a Back press ends the activity, which ends the wait for the PC
        main.removeCallbacksAndMessages(null);
        if (current == this) current = null;
        super.onDestroy();
    }
}
