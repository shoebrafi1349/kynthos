package app.kynthos.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import app.kynthos.stream.R;

/**
 * The 16:9 mini screens of the TV tab's "On the TV now" card for the states other than the Family home (round 68):
 * the screensaver wall, an app with its icon, an HDMI input, and the TV off. The Family home is
 * {@link TvTab#mini}. All share the same ring and size.
 */
final class TvNowMini {
    private static final int[] TILE_COLORS = {0xFFE53935, 0xFF1B1B1F, 0xFF1DB954, 0xFF1A5CFF, 0xFF2A1F6B, 0xFF00A8E1, 0xFFB23A48, 0xFF3A7BD5};
    private static final long ICON_RETRY_MS = 8_000;
    private static final int ICON_RETRIES = 5;

    private TvNowMini() {}

    /** The ring the card has always put around the mini screen, with {@code screen} inside it. */
    private static FrameLayout ring(Activity a, View screen) {
        int edge = Math.max(1, KynthosBlocks.cqw(a, 0.5f));
        FrameLayout ring = new FrameLayout(a);
        ring.setBackground(KynthosBlocks.shape(Color.parseColor("#1B1622"), 0, 2.7f, a));
        ring.setPadding(edge, edge, edge, edge);
        TvTab.roundClip(screen, a, 2.2f);
        ring.addView(screen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return ring;
    }

    private static void tag(Activity a, FrameLayout screen, String text) {
        TextView t = KynthosBlocks.text(a, text, 2.0f, KynthosUi.TEXT, KynthosUi.Weight.MONO);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        lp.setMargins(KynthosBlocks.cqw(a, 1.6f), 0, 0, KynthosBlocks.cqw(a, 1.4f));
        t.setBackground(KynthosBlocks.shape(Color.argb(150, 0, 0, 0), 0, 1.0f, a));
        int h = KynthosBlocks.cqw(a, 1.0f);
        int v = KynthosBlocks.cqw(a, 0.4f);
        t.setPadding(h, v, h, v);
        screen.addView(t, lp);
    }

    /** The TV off: a dark screen. */
    static View off(Activity a) {
        FrameLayout screen = new FrameLayout(a);
        screen.setBackgroundColor(Color.BLACK);
        return ring(a, screen);
    }

    /** The screensaver: a small copy of the wall the TV shared, tagged SCREENSAVER. */
    static View saver(Activity a) {
        FrameLayout screen = new FrameLayout(a);
        screen.setBackgroundColor(Color.BLACK);
        screen.addView(StudioMini.loading(a), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        tag(a, screen, "SCREENSAVER");
        return ring(a, screen);
    }

    /** An HDMI input: a dark gradient, a small monitor glyph and the input's name as a tag. */
    static View hdmi(Activity a, String label) {
        FrameLayout screen = new FrameLayout(a);
        screen.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF1A1622, 0xFF0A090C}));
        ImageView glyph = new ImageView(a);
        glyph.setImageResource(R.drawable.ic_tv_monitor);
        glyph.setAlpha(0.85f);
        int g = KynthosBlocks.cqw(a, 6f);
        screen.addView(glyph, new FrameLayout.LayoutParams(g, g, Gravity.CENTER));
        tag(a, screen, label);
        return ring(a, screen);
    }

    /**
     * An app: a dark screen with its icon centred in a rounded square. The icon is the TV's own (it uploads it to the
     * hub when the app first shows); until it arrives, or when the TV never sent one, a tile with the name's first letter.
     */
    static View app(Activity a, String name, String pkg) {
        FrameLayout screen = new FrameLayout(a);
        screen.setBackgroundColor(0xFF0F0F0F);
        int size = KynthosBlocks.cqw(a, 8.6f);
        FrameLayout tile = new FrameLayout(a);
        tile.setBackground(KynthosBlocks.shape(TILE_COLORS[Math.floorMod(name.hashCode(), TILE_COLORS.length)], 0, 2.0f, a));
        TextView letter = KynthosBlocks.text(a, TvNowLogic.initial(name), 4.6f, Color.WHITE, KynthosUi.Weight.SEMIBOLD);
        letter.setGravity(Gravity.CENTER);
        tile.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ImageView icon = new ImageView(a);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        icon.setVisibility(View.GONE);
        tile.addView(icon, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TvTab.roundClip(tile, a, 2.0f);
        screen.addView(tile, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        if (!pkg.isEmpty()) loadIcon(a, tile, icon, letter, pkg);
        return ring(a, screen);
    }

    private static void loadIcon(Activity a, View tile, ImageView icon, TextView letter, String pkg) {
        StudioThumbs[] box = new StudioThumbs[1];
        Runnable show = () -> {
            Bitmap b = box[0].app(pkg);
            if (b == null) return;
            icon.setImageBitmap(b);
            icon.setVisibility(View.VISIBLE);
            letter.setVisibility(View.GONE);
        };
        box[0] = new StudioThumbs(a, TvEvents.api(a), show);
        show.run();
        // The TV uploads the icon a moment after the app comes up, so the first ask can be early: ask again a few times.
        Runnable retry = new Runnable() {
            private int left = ICON_RETRIES;

            @Override
            public void run() {
                if (icon.getVisibility() == View.VISIBLE || left-- <= 0 || !tile.isAttachedToWindow()) return;
                StudioThumbs.retryFailed();
                show.run();
                tile.postDelayed(this, ICON_RETRY_MS);
            }
        };
        tile.postDelayed(retry, ICON_RETRY_MS);
    }
}
