package app.kynthos.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The prototype's tap on the PC tab's live shot: a full-screen view of the PC's screen, refreshed every 3 seconds
 * while the screen is in front (and only then). Tap the picture or the back button to leave. The CPU, GPU and
 * battery readings stay on the PC tab's shot and on the Live and sensors page behind "More details".
 */
public class PcLiveActivity extends Activity {
    private static final long EVERY_MS = 3000;
    private static final int MAX_WIDTH = 1600;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private KynthosApi api;
    private ImageView screen;
    private TextView note;
    private boolean active;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            finish();
            return;
        }
        PhoneTheme.ensure(this);
        api = new KynthosApi(config);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        screen = new ImageView(this);
        screen.setScaleType(ImageView.ScaleType.FIT_CENTER);
        screen.setContentDescription("The PC's screen. Tap to close.");
        KynthosViews.focusable(screen);
        screen.setOnClickListener(v -> finish());
        root.addView(screen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        note = KynthosBlocks.text(this, "asking the PC...", 3f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        np.bottomMargin = KynthosBlocks.cqw(this, 6);
        root.addView(note, np);

        View back = KynthosBlocks.iconButton(this, KynthosBlocks.icon(this, KynthosBlocks.Icon.BACK, 4.6f, KynthosUi.TEXT), "Back", v -> finish());
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(KynthosBlocks.cqw(this, 9.6f), KynthosBlocks.cqw(this, 9.6f), Gravity.TOP | Gravity.START);
        bp.setMargins(KynthosBlocks.cqw(this, 4), KynthosBlocks.cqw(this, 10), 0, 0);
        root.addView(back, bp);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        main.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        active = false;
        main.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdownNow();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            if (!busy) fetch();
            main.postDelayed(this, EVERY_MS);
        }
    };

    private void fetch() {
        busy = true;
        int width = Math.max(480, Math.min(MAX_WIDTH, Math.max(screen.getWidth(), screen.getHeight())));
        worker.execute(() -> {
            Bitmap picture = null;
            String problem = null;
            try {
                byte[] jpeg = api.pcScreen(width);
                picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            } catch (Exception e) {
                problem = KynthosText.failureWords(e);
            }
            Bitmap p = picture;
            String why = problem;
            main.post(() -> {
                busy = false;
                if (!active || isFinishing()) return;
                if (p != null) {
                    screen.setImageBitmap(p);
                    note.setText("live · every 3 s");
                } else {
                    note.setText(why == null ? "not available" : why);
                }
            });
        });
    }
}
