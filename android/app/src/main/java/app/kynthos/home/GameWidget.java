package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.RemoteViews;

import app.kynthos.stream.R;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * Game widget (round-102-widgets.html): one game's art with its hours and a play button. 2x2 and
 * 2x3 show the cover, 4x2 the hero with the logo. While the game runs it says where and resumes.
 */
public class GameWidget extends RichWidget {
    /** Below this width the words are left off the art. */
    private static final int NAME_MIN_DP = 100;
    /** Below this on either side the play button is left off too (the whole widget still works). */
    private static final int PLAY_MIN_DP = 70;
    private static final long BITMAP_BUDGET = 5_000_000;

    @Override
    WidgetLogic.Dims defaultDims() {
        return WidgetLogic.Dims.S2X3;
    }

    @Override
    WidgetData.Needs needs(Widgets.Settings s, float w, float h) {
        WidgetData.Needs n = new WidgetData.Needs();
        n.session = true;
        return n;
    }

    @Override
    RemoteViews views(Context c, int id, Widgets.Settings s, float w, float h, WidgetData d) {
        KynthosApi.LibraryEntry game = pick(s, d.library, d.history);
        if (game == null) {
            return message(c, id, !s.isAutomaticGame() && !d.library.isEmpty()
                    ? "This game is no longer in the library" : "No games in the library yet");
        }
        boolean wide = WidgetLogic.gameDims(w, h) == WidgetLogic.Dims.S4X2;
        KynthosApi.CurrentSession session = d.session;
        boolean live = session != null && game.apollo_uuid != null && game.apollo_uuid.equals(session.app_uuid);
        float scale = WidgetLogic.scaleFor(density(c), BITMAP_BUDGET, w * h + 46 * 46);
        int accent = accent();
        int ink = onAccent();

        WidgetArt.Words words = new WidgetArt.Words();
        words.name = KynthosLaunch.cleanName(game);
        String badge = null;
        int badgeIcon = 0;
        if (live) {
            WidgetLogic.PcState state = WidgetLogic.pcState(true, false, true, Widgets.connected(session),
                    session.device, DeviceName.get(c), PlayOnTv.isOnTv(session.app_uuid));
            badge = WidgetLogic.badgeText(state, session.device);
            badgeIcon = state == WidgetLogic.PcState.TV ? R.drawable.kynthos_w_tv : R.drawable.kynthos_w_phone;
        }
        boolean room = w >= NAME_MIN_DP;
        if (room && !live) {
            KynthosApi.PlayedGame played = Widgets.stats(d.history, game);
            List<String> info = new ArrayList<>();
            if (s.hours) info.add(played == null ? "Not played yet" : WidgetLogic.hoursPlayed(played.total_seconds));
            if (s.last && played != null) {
                String last = WidgetLogic.lastPlayed(played.last_played, System.currentTimeMillis(), TimeZone.getDefault());
                if (!last.isEmpty()) info.add(last);
            }
            if (wide && !info.isEmpty()) words.info.add(android.text.TextUtils.join(", ", info));
            else words.info.addAll(info);
        }
        if (room && "text".equals(s.title)) words.title = words.name;
        if (room && wide && "logo".equals(s.title)) {
            words.logo = d.logo(game.game_key);
            if (words.logo == null) words.title = words.name;
        }
        boolean play = s.btn && Math.min(w, h) >= PLAY_MIN_DP;
        words.roomForButton = play;

        RemoteViews v = layout(c, R.layout.kynthos_widget_game);
        v.setImageViewBitmap(R.id.w_bg, WidgetArt.game(c, w, h, scale, s.round, art(c, id, s, game, wide, w, h, d),
                words, badge, badgeIcon, accent, ink));
        StringBuilder said = new StringBuilder(words.name);
        if (badge != null) said.append(", ").append(badge);
        for (String line : words.info) said.append(", ").append(line);
        v.setContentDescription(R.id.w_root, said.toString());

        String slot = "game." + id + ".";
        v.setOnClickPendingIntent(R.id.w_root, gameTap(c, slot + "root", game, s.tap, live ? session : null));
        v.setViewVisibility(R.id.w_play, play ? View.VISIBLE : View.GONE);
        if (play) {
            v.setImageViewBitmap(R.id.w_play, WidgetArt.playButton(c, scale, accent, ink));
            v.setContentDescription(R.id.w_play, (live ? "Resume " : "Play ") + words.name);
            v.setOnClickPendingIntent(R.id.w_play, gameTap(c, slot + "play", game, s.button, live ? session : null));
        }
        return v;
    }

    /** The widget's photo or chosen picture, else the hero on 4x2 and the cover elsewhere. */
    private static Bitmap art(Context c, int id, Widgets.Settings s, KynthosApi.LibraryEntry game, boolean wide,
                              float w, float h, WidgetData d) {
        int want = wide ? 960 : 400;
        if ("gallery".equals(s.poster) && Widgets.galleryFile(c, id).exists()) {
            Bitmap photo = d.image("file:" + Widgets.galleryFile(c, id).getPath(), want);
            if (photo != null) return photo;
        }
        String shape = Widgets.artShape(s.shape.isEmpty() ? "auto" : s.shape, new float[]{w, h}).api;
        String picture = s.pictures.get(shape);
        if (picture == null) picture = s.pictures.get(wide ? "landscape" : "portrait");
        if (picture == null && !wide && "url".equals(s.poster)) picture = s.posterUrl;
        if (picture != null && !picture.isEmpty()) {
            Bitmap chosen = d.image(picture, want);
            if (chosen != null) return chosen;
        }
        Bitmap art = wide ? d.hero(game) : null;
        return art != null ? art : d.cover(game);
    }

    /** The configured game, or the most played / recently played one when the widget follows habits. */
    static KynthosApi.LibraryEntry pick(Widgets.Settings s, List<KynthosApi.LibraryEntry> library, KynthosApi.History history) {
        if (s == null || library == null || library.isEmpty()) {
            return null;
        }
        if (s.isMostPlayed()) {
            List<KynthosApi.LibraryEntry> ordered = Widgets.mostPlayed(history, library);
            return ordered.isEmpty() ? null : ordered.get(0);
        }
        if (s.isRecentGame()) {
            List<KynthosApi.LibraryEntry> ordered = Widgets.recentlyPlayed(history, library);
            return ordered.isEmpty() ? null : ordered.get(0);
        }
        for (KynthosApi.LibraryEntry g : library) {
            if (s.game.equals(g.game_key)) {
                return g;
            }
        }
        return null;
    }
}
