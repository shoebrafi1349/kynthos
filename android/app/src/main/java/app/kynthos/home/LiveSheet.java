package app.kynthos.home;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.Locale;

/**
 * Details sheet opened when tapping the Live chip on Phone Home: game, device, route,
 * bitrate, frame rate, resolution, duration, and End stream with confirmation.
 */
final class LiveSheet {
    private LiveSheet() {}

    static BottomSheetDialog open(Activity a, KynthosApi api, KynthosApi.LiveView live, KynthosApi.CurrentSession session,
                                  Runnable onEnded) {
        LinearLayout body = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, body);

        String game = LiveFormat.gameTitle(live, session);
        String device = LiveFormat.deviceName(live, session);
        String route = LiveFormat.routeText(live != null ? live.route : null);
        String bitrate = LiveFormat.bitrateText(live != null ? live.bitrate_kbps : null);
        String fps = LiveFormat.fpsText(live != null ? live.fps : null);
        String res = LiveFormat.resolutionText(live != null ? live.width : null, live != null ? live.height : null);
        long seconds = live != null && live.seconds > 0
                ? live.seconds
                : (session != null && session.seconds > 0 ? session.seconds : 0);

        LinearLayout header = KynthosUi.row(a);
        View dot = new View(a);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(KynthosUi.OK);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 8), KynthosUi.dp(a, 8));
        dotLp.setMarginEnd(KynthosUi.dp(a, 8));
        header.addView(dot, dotLp);
        header.addView(KynthosUi.text(a, "Live stream", 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1), KynthosUi.grow());
        TextView dur = KynthosUi.text(a, LiveFormat.durationText(seconds), 13, KynthosUi.MUTED, KynthosUi.Weight.MONO, 1);
        header.addView(dur, KynthosUi.wrap());
        LinearLayout.LayoutParams hp = KynthosUi.matchWidth();
        hp.bottomMargin = KynthosUi.dp(a, 12);
        body.addView(header, hp);

        LinearLayout summary = KynthosUi.row(a);
        if (live != null && live.cover != null && !live.cover.trim().isEmpty()) {
            ImageView cover = KynthosUi.cover(a, 50, 72);
            LinearLayout.LayoutParams cp = (LinearLayout.LayoutParams) cover.getLayoutParams();
            cp.setMarginEnd(KynthosUi.dp(a, 12));
            summary.addView(cover, cp);
            KynthosImages.load(a, api, live.cover, cover, KynthosUi.dp(a, 50));
        }
        LinearLayout meta = new LinearLayout(a);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.addView(KynthosUi.text(a, game, 16, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2));
        TextView sub = KynthosUi.text(a, "Streaming to " + device, 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.topMargin = KynthosUi.dp(a, 2);
        meta.addView(sub, sp);
        if (!"-".equals(route)) {
            TextView routeLine = KynthosUi.text(a, route, 12, KynthosUi.OK, KynthosUi.Weight.MEDIUM, 1);
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            rp.topMargin = KynthosUi.dp(a, 2);
            meta.addView(routeLine, rp);
        }
        summary.addView(meta, KynthosUi.grow());
        LinearLayout.LayoutParams sumLp = KynthosUi.matchWidth();
        sumLp.bottomMargin = KynthosUi.dp(a, 14);
        body.addView(summary, sumLp);

        String[] labels = {"Route", "Bitrate", "Frame rate", "Resolution"};
        String[] values = {route, bitrate, fps, res};
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(a);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 2; col++) {
                int i = row * 2 + col;
                LinearLayout tile = new LinearLayout(a);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setBackground(PhoneTheme.isV79(a)
                        ? KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, KynthosUi.RADIUS_INNER, a)
                        : KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, KynthosUi.RADIUS_INNER, a));
                tile.setPadding(KynthosUi.dp(a, 12), KynthosUi.dp(a, 10), KynthosUi.dp(a, 12), KynthosUi.dp(a, 10));
                tile.addView(KynthosUi.text(a, labels[i].toUpperCase(Locale.US), 10, KynthosUi.MUTED, KynthosUi.Weight.MONO, 1));
                TextView val = KynthosUi.text(a, values[i], 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
                LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                vp.topMargin = KynthosUi.dp(a, 6);
                tile.addView(val, vp);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col == 0) tp.setMarginEnd(KynthosUi.dp(a, 10));
                line.addView(tile, tp);
                KynthosMotion.enter(tile, i);
            }
            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            lp.bottomMargin = KynthosUi.dp(a, 10);
            body.addView(line, lp);
        }

        TextView endBtn = KynthosUi.button(a, "End stream", KynthosUi.Kind.DANGER);
        KynthosMotion.press(endBtn);
        endBtn.setOnClickListener(v -> KynthosBlocks.confirm(a,
                LiveFormat.endConfirmTitle(game, device),
                "This stops the running stream on your PC.",
                "Keep streaming",
                "End stream",
                () -> {
                    d.dismiss();
                    KynthosTasks.run(a, () -> {
                        api.endSession();
                        return null;
                    }, r -> {
                        KynthosTasks.toast(a, "Stream ended");
                        if (onEnded != null) onEnded.run();
                    });
                }).show());
        LinearLayout.LayoutParams endLp = KynthosUi.matchWidth();
        endLp.topMargin = KynthosUi.dp(a, 4);
        body.addView(endBtn, endLp);

        TextView closeBtn = KynthosUi.button(a, "Close", KynthosUi.Kind.OUTLINE);
        KynthosMotion.press(closeBtn);
        closeBtn.setOnClickListener(v -> d.dismiss());
        LinearLayout.LayoutParams closeLp = KynthosUi.matchWidth();
        closeLp.topMargin = KynthosUi.dp(a, 8);
        body.addView(closeBtn, closeLp);

        d.show();
        return d;
    }
}
