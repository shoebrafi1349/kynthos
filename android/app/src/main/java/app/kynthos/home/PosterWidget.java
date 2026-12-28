package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.widget.RemoteViews;

import app.kynthos.stream.R;

/**
 * Game poster widget: only the chosen game's 2:3 cover picture, with no title, buttons or
 * details. A tap always opens that game's page in Kynthos.
 */
public class PosterWidget extends RichWidget {
    private static final long BITMAP_BUDGET = 5_000_000;

    @Override
    WidgetLogic.Dims defaultDims() {
        return WidgetLogic.Dims.S2X3;
    }

    @Override
    WidgetData.Needs needs(Widgets.Settings s, float w, float h) {
        return new WidgetData.Needs();
    }

    @Override
    RemoteViews views(Context c, int id, Widgets.Settings s, float w, float h, WidgetData d) {
        KynthosApi.LibraryEntry game = GameWidget.pick(s, d.library, d.history);
        if (game == null) {
            return message(c, id, !s.isAutomaticGame() && !d.library.isEmpty()
                    ? "This game is no longer in the library" : "No games in the library yet");
        }
        String name = KynthosLaunch.cleanName(game);
        float[] box = WidgetLogic.posterSize(w, h);
        float scale = WidgetLogic.scaleFor(density(c), BITMAP_BUDGET, box[0] * box[1]);
        Bitmap cover = d.cover(game);

        RemoteViews v = layout(c, R.layout.kynthos_widget_poster);
        v.setImageViewBitmap(R.id.w_bg, WidgetArt.poster(w, h, scale, s.round, cover, name));
        v.setContentDescription(R.id.w_bg, name);
        v.setOnClickPendingIntent(R.id.w_bg, Widgets.play(c, "poster." + id + ".root", game,
                WidgetLogic.tapAction(WidgetLogic.GAME_PAGE, false), "landscape"));
        return v;
    }
}
