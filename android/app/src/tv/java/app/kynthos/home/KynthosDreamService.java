package app.kynthos.home;

import android.service.dreams.DreamService;

/**
 * The screensaver (round 29, round 58): the system starts it when the TV has been idle for the time set in
 * Android's Screensaver settings. All drawing is in {@link SaverScene}, shared with the preview activity.
 * Any key wakes the TV (not interactive).
 */
public class KynthosDreamService extends DreamService {
    private SaverScene scene;

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);
        setFullscreen(true);
        scene = new SaverScene(this);
        setContentView(scene.attach());
    }

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        if (scene != null) scene.start();
        // The phone's TV card names the screen from accessibility window events, and those never named the
        // dream (device check 2026-11-15): report it from here.
        TvStateSync.enterScreensaver(getPackageName());
    }

    @Override
    public void onDreamingStopped() {
        if (scene != null) scene.stop();
        TvStateSync.leaveScreensaver();
        super.onDreamingStopped();
    }

    @Override
    public void onDetachedFromWindow() {
        if (scene != null) scene.stop();
        TvStateSync.leaveScreensaver();
        super.onDetachedFromWindow();
    }
}
