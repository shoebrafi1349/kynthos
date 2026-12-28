package app.kynthos.home;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * "Preview on the TV" (round 58). An app cannot start the system's saver without privileges, so this shows the
 * same scene ({@link SaverScene}) full screen for {@link ScreensaverPreview#PREVIEW_MS}, and closes on any
 * key or touch. The screen is kept on only while it is showing.
 */
public class SaverPreviewActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SaverScene scene;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        scene = new SaverScene(this);
        scene.previewOnly = true;
        View root = scene.attach();
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    protected void onStart() {
        super.onStart();
        scene.start();
        handler.postDelayed(this::finish, ScreensaverPreview.PREVIEW_MS);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacksAndMessages(null);
        scene.stop();
        finish();
        super.onStop();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) finish();
        return true;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_DOWN) finish();
        return true;
    }
}
