package app.kynthos.home;

import android.app.Activity;
import android.view.View;

/** Draw in Only TV (round-23, frame 5B): the pen, five colours, Undo and Clear, without the backdrop. See {@link DrawPanel}. */
final class OnlyTvDrawScreen implements OnlyTvScreen {
    private DrawPanel panel;

    @Override
    public View build(Activity a, TvRemote tv) {
        panel = new DrawPanel(a, false);
        return panel.build();
    }

    @Override
    public void onPause() {
        if (panel != null) panel.onPause();
    }
}
