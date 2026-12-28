package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;

import java.util.ArrayList;

/**
 * A 16:9 thumbnail of the TV's wall (round 67): the layout the TV shared, drawn by {@link StudioData} with the
 * TV's real pictures and values, not a drawing of a layout nobody has. Used by the TV settings page's wall row and the
 * TV tab's Screensaver card. It starts empty (a dark screen), reads the TV's wall in the background and draws it as
 * soon as it arrives; a TV that cannot be read stays dark.
 */
final class StudioMini extends View {
    private final StudioThumbs thumbs;
    private StudioData data;
    private KynthosLayout layout = new KynthosLayout("black", new ArrayList<>());

    StudioMini(Context c, StudioThumbs thumbs) {
        super(c);
        this.thumbs = thumbs;
        setBackground(KynthosBlocks.shape(Color.BLACK, KynthosBlocks.LINE, 2, c));
        setContentDescription("The TV's screensaver wall");
    }

    /** A mini wall that loads the TV's state itself and draws it when it comes. */
    static StudioMini loading(Activity a) {
        StudioMini[] box = new StudioMini[1];
        StudioThumbs thumbs = new StudioThumbs(a, TvEvents.api(a), () -> {
            if (box[0] != null) box[0].invalidate();
        });
        box[0] = new StudioMini(a, thumbs);
        TvSettingsState.load(a, s -> StudioLive.load(a, live -> box[0].show(s, live)));
        return box[0];
    }

    /** Draws this state: its layout when the TV shared one, a dark screen when not. */
    void show(TvSettingsState state, StudioLive live) {
        layout = state.layoutKnown() ? state.wall.layout : new KynthosLayout("black", new ArrayList<>());
        data = new StudioData(getContext(), state, live, thumbs);
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, width * 9 / 16);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (data != null) data.paint(canvas, getWidth(), getHeight(), layout);
    }
}
