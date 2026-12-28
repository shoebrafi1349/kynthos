package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * The round 57 TV tab's cards around the remote: "On the TV now" with a live mini preview and media keys, "Open on
 * the TV", the four Send cards with real previews, "TV tools" and the Type button. The remote itself is
 * {@link OnlyTvRemoteScreen}. Every size is a cqw from the prototype, through {@link KynthosBlocks}.
 */
final class TvTab {
    private static final String PREFS = "kynthos_phone";
    private static final String KEY_ADB = "tv_adb_on";
    private static final String ADB_PORT = "5555";
    private static final int MINI_BASE = 0xFF08060C;
    private static final int SKETCH_PAPER = 0xFFF6F1F8;
    private static final int SKETCH_RED = 0xFFE2263F;
    private static final int[] APP_FALLBACK = {0xFFE53935, 0xFF1B1B1F, 0xFF1DB954, 0xFF1A5CFF, 0xFF2A1F6B, 0xFF00A8E1, 0xFFB23A48, 0xFF3A7BD5};
    private static final int CARD_ART_PX = 600;
    private static final float PREVIEW_RADIUS = 2.4f;

    private TvTab() {}

    // ---------------------------------------------------------------- shared drawing

    /** Two soft glows over near-black: the prototype's .mini and .wpv backgrounds. */
    static final class LampBackground extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int pink;
        private final int violet;

        LampBackground(int pink, int violet) {
            this.pink = pink;
            this.violet = violet;
        }

        @Override
        public void draw(Canvas c) {
            int w = getBounds().width();
            int h = getBounds().height();
            c.drawColor(MINI_BASE);
            glow(c, w * 0.75f, h * 0.2f, w * 0.7f, h * 0.8f, pink);
            glow(c, w * 0.1f, h * 0.9f, w * 0.6f, h * 0.7f, violet);
        }

        private void glow(Canvas c, float cx, float cy, float rx, float ry, int color) {
            c.save();
            c.translate(cx, cy);
            c.scale(1f, ry / rx);
            paint.setShader(new RadialGradient(0, 0, rx, new int[]{color, Color.TRANSPARENT}, new float[]{0f, 0.7f}, Shader.TileMode.CLAMP));
            c.drawCircle(0, 0, rx, paint);
            paint.setShader(null);
            c.restore();
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    static void roundClip(View v, Activity a, float radiusCqw) {
        v.setClipToOutline(true);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), KynthosBlocks.cqw(a, radiusCqw));
            }
        });
    }

    private static String clockText(Calendar now) {
        int h12 = now.get(Calendar.HOUR) == 0 ? 12 : now.get(Calendar.HOUR);
        return h12 + ":" + String.format(Locale.US, "%02d", now.get(Calendar.MINUTE));
    }

    // ---------------------------------------------------------------- On the TV now

    /** The 16:9 mini screen: clock, greeting and the sketch card, as the TV's Family home shows them. */
    static View mini(Activity a) {
        int edge = Math.max(1, KynthosBlocks.cqw(a, 0.5f));
        FrameLayout ring = new FrameLayout(a);
        ring.setBackground(KynthosBlocks.shape(Color.parseColor("#1B1622"), 0, 2.7f, a));
        ring.setPadding(edge, edge, edge, edge);
        FrameLayout screen = new FrameLayout(a);
        screen.setBackground(new LampBackground(Color.argb(191, 150, 40, 110), Color.argb(179, 60, 30, 120)));
        roundClip(screen, a, 2.2f);
        Calendar now = Calendar.getInstance();
        TextView clock = KynthosBlocks.text(a, clockText(now), 4.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        cp.setMargins(0, KynthosBlocks.cqw(a, 1.4f), KynthosBlocks.cqw(a, 2), 0);
        screen.addView(clock, cp);
        TextView greet = KynthosBlocks.text(a, HourLook.at(now.get(Calendar.HOUR_OF_DAY)).greeting, 2.2f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gp.setMargins(KynthosBlocks.cqw(a, 2), KynthosBlocks.cqw(a, 6.6f), 0, 0);
        screen.addView(greet, gp);
        if (SketchHistory.show(a).showsAt(System.currentTimeMillis())) {
            View sk = new View(a);
            sk.setBackground(KynthosBlocks.shape(SKETCH_PAPER, 0, 1, a));
            sk.setRotation(2.5f);
            FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(KynthosBlocks.cqw(a, 11), KynthosBlocks.cqw(a, 6.6f), Gravity.BOTTOM | Gravity.END);
            sp.setMargins(0, 0, KynthosBlocks.cqw(a, 2), KynthosBlocks.cqw(a, 2));
            screen.addView(sk, sp);
        }
        ring.addView(screen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        keepTime(clock, greet);
        return ring;
    }

    /**
     * Moves the mini clock and greeting on at each new minute while they are on screen. They were set once when the
     * tab was built, so an open tab showed 5:05 at 5:18 (2026-11-15).
     */
    private static void keepTime(TextView clock, TextView greet) {
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                Calendar now = Calendar.getInstance();
                clock.setText(clockText(now));
                greet.setText(HourLook.at(now.get(Calendar.HOUR_OF_DAY)).greeting);
                clock.postDelayed(this, msToNextMinute(now.getTimeInMillis()));
            }
        };
        clock.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.removeCallbacks(tick);
                tick.run();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.removeCallbacks(tick);
            }
        });
    }

    /** Milliseconds from {@code nowMs} to the start of the next minute (at least 1). Pure. */
    static long msToNextMinute(long nowMs) {
        return Math.max(1, 60_000L - (nowMs % 60_000L));
    }

    /** .nowtv: the mini screen, "On the TV now", the home's name, and the three media keys. */
    static View nowCard(Activity a, TvRemote tv) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = KynthosBlocks.cqw(a, 2.6f);
        card.setPadding(p, p, p, p);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, a));
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(top, KynthosUi.matchWidth());
        int edge = Math.max(1, KynthosBlocks.cqw(a, 0.5f));
        int mw = KynthosBlocks.cqw(a, 34);
        FrameLayout miniSlot = new FrameLayout(a);
        miniSlot.addView(mini(a));
        top.addView(miniSlot, new LinearLayout.LayoutParams(mw + 2 * edge, Math.round(mw * 9f / 16f) + 2 * edge));

        LinearLayout text = new LinearLayout(a);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout stateRow = KynthosUi.row(a);
        stateRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(a);
        GradientDrawable dd = new GradientDrawable();
        dd.setShape(GradientDrawable.OVAL);
        dd.setColor(KynthosUi.OK);
        dot.setBackground(dd);
        stateRow.addView(dot, new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 1.6f), KynthosBlocks.cqw(a, 1.6f)));
        TextView state = KynthosBlocks.text(a, "On the TV now", 2.9f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        LinearLayout.LayoutParams stp = KynthosUi.wrap();
        stp.setMarginStart(KynthosBlocks.cqw(a, 1.4f));
        stateRow.addView(state, stp);
        text.addView(stateRow);
        TextView name = KynthosBlocks.text(a, TvNowLogic.HOME_NAME, 4.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        name.setSingleLine(true);
        LinearLayout.LayoutParams np = KynthosUi.wrap();
        np.topMargin = KynthosBlocks.cqw(a, 0.4f);
        np.bottomMargin = KynthosBlocks.cqw(a, 0.4f);
        text.addView(name, np);
        TextView playing = KynthosBlocks.text(a, "", 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        playing.setContentDescription("What the TV is doing");
        // Two lines, as in the round 68 prototype: "Comes back when you press a key" was cut to one (2026-11-15).
        playing.setMaxLines(2);
        playing.setEllipsize(android.text.TextUtils.TruncateAt.END);
        playing.setVisibility(View.GONE);
        text.addView(playing, KynthosUi.wrap());
        LinearLayout media = KynthosUi.row(a);
        media.addView(mediaKey(a, tv, "⏮", "Previous", TvRemote.Key.PREVIOUS, false));
        media.addView(mediaKey(a, tv, "⏯", "Play / pause", TvRemote.Key.PLAY_PAUSE, true));
        media.addView(mediaKey(a, tv, "⏭", "Next", TvRemote.Key.NEXT, false));
        LinearLayout.LayoutParams mp = KynthosUi.wrap();
        mp.topMargin = KynthosBlocks.cqw(a, 1.6f);
        text.addView(media, mp);
        LinearLayout.LayoutParams tp = KynthosUi.grow();
        tp.setMarginStart(KynthosBlocks.cqw(a, 3));
        top.addView(text, tp);
        NowViews views = new NowViews(dd, state, name, playing, media);
        TvInputRow input = new TvInputRow(a, miniSlot, views::show);
        card.addView(input.view(), KynthosUi.matchWidth());
        Runnable poll = () -> {
            input.refreshFromTv();
            tv.status((status, problem) -> {
                if (status == null) return;
                boolean on = status.state == TvRemote.State.ON || status.state == TvRemote.State.UNKNOWN;
                String seen = input.lastSeen();
                views.offLine = on ? null : status.state == TvRemote.State.OFF
                        ? (seen.isEmpty() ? "The TV is off" : seen) : "Can't reach the TV";
                input.setTvOn(on);
                card.setContentDescription(stateWords(status.state));
                showTrack(views, status);
                if (on) tv.extras((extra, ignored) -> {
                    if (extra != null) showTrack(views, extra);
                });
            });
        };
        keepFresh(card, poll);
        return card;
    }

    /** How often the open card re-reads the TV, so a changed screen or input redraws the mini (not just the text). */
    private static final long CARD_POLL_MS = 8_000;

    /** Runs {@code poll} when the card appears and every {@link #CARD_POLL_MS} while it is on screen. */
    private static void keepFresh(View card, Runnable poll) {
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                poll.run();
                card.postDelayed(this, CARD_POLL_MS);
            }
        };
        card.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.removeCallbacks(tick);
                tick.run();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.removeCallbacks(tick);
            }
        });
    }

    /** The texts beside the mini screen, set from the card the input row works out and the TV's power state. */
    private static final class NowViews {
        private final GradientDrawable dot;
        private final TextView state;
        private final TextView title;
        private final TextView sub;
        private final View media;
        /** The state line while the TV is off or unreachable; null while it is on. */
        String offLine;
        private TvNowLogic.Card card = TvNowLogic.card(true, TvNowLogic.HOME_NAME, null, "");
        private String track = "";

        NowViews(GradientDrawable dot, TextView state, TextView title, TextView sub, View media) {
            this.dot = dot;
            this.state = state;
            this.title = title;
            this.sub = sub;
            this.media = media;
        }

        void setTrack(String line) {
            track = line;
            show(card);
        }

        void show(TvNowLogic.Card c) {
            card = c;
            boolean on = c.kind != TvNowLogic.Kind.OFF;
            dot.setColor(!on ? KynthosUi.MUTED : c.idle ? KynthosUi.WARN : KynthosUi.OK);
            state.setText(on ? TvNowLogic.onLine(c) : offLine == null ? "The TV is off" : offLine);
            title.setText(c.title);
            String line = c.kind == TvNowLogic.Kind.HOME ? track : c.sub;
            sub.setText(line);
            sub.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);
            media.setVisibility(c.media ? View.VISIBLE : View.GONE);
        }
    }

    /** The "♫ Title · Artist" line under the home's name; hidden while nothing plays. */
    private static void showTrack(NowViews views, TvRemote.Status status) {
        String track = TvPlaying.nowLine(status.title, status.artist);
        if (track.isEmpty()) return;
        views.setTrack("♫ " + track);
    }

    /** What the state line says (also the card's spoken description). */
    static String stateWords(TvRemote.State s) {
        switch (s) {
            case ON: return "● On the TV now";
            case OFF: return "The TV is off";
            case UNREACHABLE: return "Can't reach the TV";
            default: return "On the TV now";
        }
    }

    private static View mediaKey(Activity a, TvRemote tv, String glyph, String description, TvRemote.Key key, boolean filled) {
        TextView b = KynthosBlocks.text(a, glyph, 3.4f, filled ? Color.parseColor("#111111") : KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        b.setGravity(Gravity.CENTER);
        b.setBackground(KynthosBlocks.shape(filled ? KynthosUi.TEXT : Color.argb(18, 255, 255, 255), 0, 50, a));
        b.setContentDescription(description);
        KynthosViews.focusable(b);
        RemoteFeel feel = new RemoteFeel(a);
        b.setOnClickListener(v -> {
            feel.play(v, RemoteFeel.Kind.SOFT);
            tv.sendKey(key, (ok, problem) -> {
                if (problem != null) KynthosTasks.toast(a, problem);
            });
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 8), KynthosBlocks.cqw(a, 8));
        lp.setMarginEnd(KynthosBlocks.cqw(a, 2));
        b.setLayoutParams(lp);
        return b;
    }

    // ---------------------------------------------------------------- Open on the TV

    /** The TV's favourite apps in a row; a tap opens the app on the TV. Filled in when the list arrives. */
    static View appsRow(Activity a, TvRemote tv) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(KynthosBlocks.section(a, "Open on the TV", null, null));
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout strip = KynthosUi.row(a);
        scroll.addView(strip);
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.setMarginEnd(-KynthosBlocks.cqw(a, 5));
        box.addView(scroll, sp);
        tv.listApps((apps, problem) -> {
            if (apps == null) return;
            for (int i = 0; i < apps.size(); i++) strip.addView(appTile(a, tv, apps.get(i), i));
        });
        return box;
    }

    /** The brand colour of the apps the prototype shows; any other app gets a colour from a small set. */
    private static Drawable appFill(Activity a, String label, int index) {
        String l = label == null ? "" : label.toLowerCase(Locale.US);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(KynthosBlocks.cqw(a, 3.6f));
        if (l.contains("jio")) {
            d.setOrientation(GradientDrawable.Orientation.TL_BR);
            d.setColors(new int[]{0xFF1A5CFF, 0xFFE5007D});
        } else if (l.contains("smarttube")) d.setColor(0xFFE53935);
        else if (l.contains("netflix")) d.setColor(0xFF111111);
        else if (l.contains("spotify")) d.setColor(0xFF1DB954);
        else if (l.contains("stremio")) d.setColor(0xFF2A1F6B);
        else if (l.contains("prime")) d.setColor(0xFF00A8E1);
        else d.setColor(APP_FALLBACK[index % APP_FALLBACK.length]);
        return d;
    }

    private static String appMark(String label) {
        String l = label == null ? "" : label.toLowerCase(Locale.US);
        if (l.contains("spotify")) return "♫";
        if (l.contains("stremio")) return "▶";
        return appLetter(label);
    }

    private static View appTile(Activity a, TvRemote tv, TvRemote.TvApp app, int index) {
        LinearLayout tile = new LinearLayout(a);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView icon = KynthosBlocks.text(a, appMark(app.label), 5.4f, Color.WHITE, KynthosUi.Weight.BOLD);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(appFill(a, app.label, index));
        icon.setElevation(KynthosBlocks.cqw(a, 1f));
        tile.addView(icon, new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 14), KynthosBlocks.cqw(a, 14)));
        TextView label = KynthosBlocks.text(a, app.label, 2.7f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setEllipsize(null);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 15), ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = KynthosBlocks.cqw(a, 1.4f);
        tile.addView(label, labelLp);
        KynthosViews.focusable(tile);
        tile.setContentDescription("Open " + app.label + " on the TV");
        tile.setOnClickListener(v -> tv.openApp(app, (ok, problem) ->
                KynthosTasks.toast(a, problem != null ? problem : "Opening " + app.label + " on the TV")));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 15), ViewGroup.LayoutParams.WRAP_CONTENT);
        if (index > 0) tp.setMarginStart(KynthosBlocks.cqw(a, 3));
        tile.setLayoutParams(tp);
        return tile;
    }

    /** The first letter of an app's name for its tile. */
    static String appLetter(String label) {
        return label == null || label.trim().isEmpty() ? "?" : label.trim().substring(0, 1).toUpperCase(Locale.US);
    }

    // ---------------------------------------------------------------- Send to the TV

    private interface Open {
        void open(Activity a);
    }

    /** Draw, Photos, Wallpaper and Screensaver as 40cqw cards in one scroller, each with a real preview. */
    static View sendCards(Activity a) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(KynthosBlocks.section(a, "Send to the TV", null, null));
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        LinearLayout strip = KynthosUi.row(a);
        scroll.addView(strip, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        List<KynthosApi.LibraryEntry> games = savedGames(a);
        strip.addView(sendCard(a, drawPreview(a), "Draw", "sketches, pictures, show timer", DrawActivity::open), cardLp(a, 0));
        strip.addView(sendCard(a, photosPreview(a, games), "Photos", "full screen on the TV", act ->
                act.startActivity(OnlyTvEntryActivity.intent(act, OnlyTvRules.Entry.PHOTOS))), cardLp(a, 1));
        strip.addView(sendCard(a, wallpaperPreview(a, games), "Wallpaper", wallpaperName(a), act ->
                act.startActivity(OnlyTvEntryActivity.intent(act, OnlyTvRules.Entry.WALLPAPER))), cardLp(a, 1));
        View saverCard = sendCard(a, screensaverPreview(a), "Screensaver", SaverLine.cached(a), act ->
                PhoneHooks.open(act, PhoneHooks.WALL_STUDIO, "Wall Studio"));
        TextView saverSub = (TextView) ((LinearLayout) saverCard).getChildAt(2);
        SaverLine.refresh(a, saverSub::setText); // the real setting, not a fixed line
        strip.addView(saverCard, cardLp(a, 1));
        strip.addView(sendCard(a, alarmPreview(a), "Alarms", "wake up, nap timers", act ->
                act.startActivity(new Intent(act, AlarmActivity.class))), cardLp(a, 1));
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.setMarginEnd(-KynthosBlocks.cqw(a, 5));
        box.addView(scroll, sp);
        return box;
    }

    private static LinearLayout.LayoutParams cardLp(Activity a, int index) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 40), ViewGroup.LayoutParams.MATCH_PARENT);
        if (index > 0) p.setMarginStart(KynthosBlocks.cqw(a, 2.6f));
        return p;
    }

    private static List<KynthosApi.LibraryEntry> savedGames(Activity a) {
        try {
            return PcMemory.savedLibrary(a);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** .cardx: glass, 4cqw corners, 2.6cqw padding; the preview (20cqw tall), the title and a small line. */
    private static View sendCard(Activity a, View preview, String title, String sub, Open open) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = KynthosBlocks.cqw(a, 2.6f);
        card.setPadding(p, p, p, p);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, a));
        card.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, KynthosBlocks.cqw(a, 20)));
        TextView b = KynthosBlocks.text(a, title, 3.9f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        LinearLayout.LayoutParams bp = KynthosUi.wrap();
        bp.topMargin = KynthosBlocks.cqw(a, 2f);
        card.addView(b, bp);
        TextView s = KynthosBlocks.text(a, sub, 2.9f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        s.setMaxLines(2);
        LinearLayout.LayoutParams spp = KynthosUi.wrap();
        spp.topMargin = KynthosBlocks.cqw(a, 0.6f);
        card.addView(s, spp);
        KynthosViews.focusable(card);
        card.setContentDescription(title + ", " + sub);
        card.setOnClickListener(v -> open.open(a));
        return card;
    }

    /** An alarm preview showing the next alarm time or a bell icon in the TV tab strip. */
    private static View alarmPreview(Activity a) {
        FrameLayout box = new FrameLayout(a);
        box.setBackground(KynthosBlocks.shape(0xFF1D1B24, 0, PREVIEW_RADIUS, a));
        roundClip(box, a, PREVIEW_RADIUS);
        TextView tv = KynthosBlocks.text(a, "⏰", 8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        tv.setGravity(Gravity.CENTER);
        box.addView(tv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return box;
    }

    /** A paper preview with the last sketch the phone sent, or a red scribble when there is none. */
    private static View drawPreview(Activity a) {
        ImageView paper = new ImageView(a);
        paper.setScaleType(ImageView.ScaleType.CENTER_CROP);
        paper.setBackground(KynthosBlocks.shape(SKETCH_PAPER, 0, PREVIEW_RADIUS, a));
        roundClip(paper, a, PREVIEW_RADIUS);
        paper.setRotation(-1.5f);
        paper.setImageDrawable(scribble(a));
        KynthosTasks.runQuiet(a, () -> {
            List<SketchHistory.Entry> all = SketchHistory.all(a);
            return all.isEmpty() ? null : SketchHistory.picture(a, all.get(0));
        }, (Bitmap bmp) -> {
            if (bmp != null && !a.isFinishing()) paper.setImageBitmap(bmp);
        }, null);
        return paper;
    }

    /** The prototype's red scribble with a circle, drawn in the preview's own box. */
    private static Drawable scribble(Activity a) {
        return new Drawable() {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            @Override
            public void draw(Canvas c) {
                float w = getBounds().width();
                float h = getBounds().height();
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(SKETCH_RED);
                p.setStrokeWidth(Math.max(2f, KynthosBlocks.cqw(a, 0.9f)));
                path.reset();
                path.moveTo(w * 0.09f, h * 0.78f);
                path.cubicTo(w * 0.25f, h * 0.11f, w * 0.44f, h * 0.17f, w * 0.5f, h * 0.55f);
                path.cubicTo(w * 0.62f, h * 0.95f, w * 0.78f, h * 0.9f, w * 0.94f, h * 0.22f);
                c.drawPath(path, p);
                c.drawCircle(w * 0.74f, h * 0.33f, h * 0.13f, p);
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter colorFilter) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
    }

    /** A fan of three of the games' pictures, tilted, as the prototype's .stack. */
    private static View photosPreview(Activity a, List<KynthosApi.LibraryEntry> games) {
        FrameLayout fan = new FrameLayout(a);
        fan.setClipChildren(false);
        float[] tilt = {-6f, 3f, -1f};
        float[] left = {0f, 0.15f, 0.30f};
        float[] topF = {0.18f, 0.08f, 0f};
        int boxW = KynthosBlocks.cqw(a, 40) - 2 * KynthosBlocks.cqw(a, 2.6f);
        int boxH = KynthosBlocks.cqw(a, 20);
        for (int i = 0; i < 3; i++) {
            ImageView img = new ImageView(a);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackground(KynthosBlocks.shape(i == 2 ? KynthosUi.ACCENT_DIM : KynthosUi.SURFACE_2, Color.parseColor("#1C1724"), 1.8f, a));
            roundClip(img, a, 1.8f);
            img.setRotation(tilt[i]);
            img.setElevation(KynthosBlocks.cqw(a, 0.8f));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(boxW * 0.7f), Math.round(boxH * 0.8f));
            lp.leftMargin = Math.round(boxW * left[i]);
            lp.topMargin = Math.round(boxH * topF[i]);
            fan.addView(img, lp);
            loadArt(a, games, i, img);
        }
        return fan;
    }

    private static void loadArt(Activity a, List<KynthosApi.LibraryEntry> games, int index, ImageView into) {
        if (games == null || games.size() <= index || games.get(index).game_key == null) return;
        KynthosImages.load(a, TvEvents.api(a), KynthosApi.artPath(games.get(index).game_key, "landscape", CARD_ART_PX), into, CARD_ART_PX);
    }

    /** The wallpaper the TV was last given: the lamp for a wash, the photo, or a dimmed game picture. */
    private static View wallpaperPreview(Activity a, List<KynthosApi.LibraryEntry> games) {
        WallpaperStore.Choice c = WallpaperStore.load(a);
        ImageView v = new ImageView(a);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setBackground(new LampBackground(Color.argb(230, 170, 50, 120), Color.argb(217, 70, 40, 150)));
        roundClip(v, a, PREVIEW_RADIUS);
        if (c.isPhoto()) {
            Bitmap bmp = BitmapFactory.decodeFile(WallpaperStore.getPhotoFile(a).getPath(), previewOptions());
            if (bmp != null) v.setImageBitmap(bmp);
        } else if (c.isGameArt()) {
            v.setColorFilter(Color.argb(Math.round(c.dim * 255), 0, 0, 0));
            loadArt(a, games, 0, v);
        }
        return v;
    }

    private static BitmapFactory.Options previewOptions() {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = 4;
        return o;
    }

    /** What the Wallpaper card says: the current choice. */
    static String wallpaperName(Context c) {
        WallpaperStore.Choice ch = WallpaperStore.load(c);
        if (ch.isHourLamp()) return "Hour lamp";
        if (ch.isRandomWash()) return "Random palette";
        if (ch.isFixedWash()) return "Colour wash";
        if (ch.isPhoto()) return "A photo";
        if (ch.isMountain()) return "Mountain";
        return "Game art";
    }

    /** The TV's real mini wall: the layout it shared, with its own pictures and values (round 67). */
    private static View screensaverPreview(Activity a) {
        StudioMini mini = StudioMini.loading(a);
        roundClip(mini, a, PREVIEW_RADIUS);
        return mini;
    }

    // ---------------------------------------------------------------- TV tools

    /** "6:30 AM" for the next alarm that will ring, "none on" when all are off, "none yet" when there are none. */
    static String nextAlarmLine(Activity a) {
        AlarmStore.clearRung(a, System.currentTimeMillis());
        java.util.List<Alarm> alarms = AlarmStore.load(a);
        if (alarms.isEmpty()) return "none yet";
        Alarm best = null;
        Integer bestMin = null;
        for (Alarm al : alarms) {
            if (!al.on) continue;
            Integer m = al.untilMin();
            if (m != null && (bestMin == null || m < bestMin)) {
                bestMin = m;
                best = al;
            }
        }
        return best == null ? "none on" : best.formatTime12();
    }

    /** Wireless debugging switch (with its address), TV settings, Developer options and Restart the TV. */
    static View tools(Activity a) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(KynthosBlocks.section(a, "TV tools", null, null));
        LinearLayout rows = KynthosBlocks.rows(a);
        // Alarms first: the strip above hides it off screen, and it is the tool used every day.
        KynthosBlocks.row(a, rows, "Alarms", "ring on the TV, set from here", KynthosBlocks.value(a, SetBlocks.chevron(nextAlarmLine(a))))
                .setOnClickListener(v -> a.startActivity(new Intent(a, AlarmActivity.class)));
        boolean on = isAdbOn(a);
        TextView[] address = new TextView[1];
        View toggle = KynthosBlocks.toggle(a, on, isOn -> setAdb(a, isOn, address[0]));
        LinearLayout adbRow = KynthosBlocks.row(a, rows, "Wireless debugging", adbLine(on, GoogleRemote.host(a)), toggle);
        address[0] = (TextView) ((LinearLayout) adbRow.getChildAt(0)).getChildAt(1);
        address[0].setTypeface(KynthosUi.font(a, KynthosUi.Weight.MONO));
        readAdbFromTv(a, toggle, address[0]);
        KynthosBlocks.row(a, rows, "TV settings", "everything for the TV, one page", KynthosBlocks.value(a, "›"))
                .setOnClickListener(v -> PhoneHooks.open(a, PhoneHooks.TV_SETTINGS, "TV settings"));
        KynthosBlocks.row(a, rows, "Developer options", null, KynthosBlocks.value(a, "›"))
                .setOnClickListener(v -> sendTool(a, TvEvent.TOOL_DEV_OPTIONS, "Opening Developer options on the TV"));
        KynthosBlocks.row(a, rows, "Restart the TV", null, KynthosBlocks.value(a, "asks first ›"))
                .setOnClickListener(v -> restartSheet(a));
        box.addView(rows, KynthosUi.matchWidth());
        return box;
    }

    /** The line under the Wireless debugging switch: the address when it is on, "off" otherwise. With no saved TV address it says just "on". */
    static String adbLine(boolean on, String host) {
        if (!on) return "off";
        return host == null || host.trim().isEmpty() ? "on" : host + ":" + ADB_PORT;
    }

    /** What the TV says is true ({@code tv.adb} in its shared state) replaces the phone's last guess. */
    private static void readAdbFromTv(Activity a, View toggle, TextView address) {
        TvSettingsState.load(a, s -> {
            Boolean tvSays = adbFromTv(s);
            if (tvSays == null) return;
            a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ADB, tvSays).apply();
            KynthosBlocks.setToggle(toggle, tvSays);
            address.setText(adbLine(tvSays, GoogleRemote.host(a)));
        });
    }

    /** The TV's own wireless debugging state, or null while the TV has not said. */
    static Boolean adbFromTv(TvSettingsState s) {
        if (s == null || !s.known) return null;
        String v = s.values.get("adb");
        if (v == null) return null;
        return "true".equals(v);
    }

    private static boolean isAdbOn(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ADB, false);
    }

    private static void setAdb(Activity a, boolean on, TextView address) {
        a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ADB, on).apply();
        if (address != null) address.setText(adbLine(on, GoogleRemote.host(a)));
        sendTool(a, on ? TvEvent.TOOL_ADB_ON : TvEvent.TOOL_ADB_OFF,
                on ? "Wireless debugging on" : "Wireless debugging off");
    }

    private static void sendTool(Activity a, String tool, String done) {
        TvEvents.send(a, TvEvent.TV_TOOL, TvEvent.toolData(tool), () -> KynthosTasks.toast(a, done),
                problem -> KynthosTasks.toast(a, problem));
    }

    private static final String RESTART_TV_WORDS = "This phone cannot restart the TV. Hold the power button on the TV remote, then choose Restart.";

    /** Asks first. A phone cannot restart the TV: say so and where the button is. */
    private static void restartSheet(Activity a) {
        KynthosBlocks.confirm(a, "Restart the TV?", RESTART_TV_WORDS, "Cancel", "Got it", null).show();
    }

    // ---------------------------------------------------------------- Type button

    /** The floating Type button over the tab: opens Type on TV. */
    static View typeButton(Activity a) {
        LinearLayout fab = new LinearLayout(a);
        fab.setOrientation(LinearLayout.HORIZONTAL);
        fab.setGravity(Gravity.CENTER_VERTICAL);
        fab.setPadding(KynthosBlocks.cqw(a, 5), 0, KynthosBlocks.cqw(a, 5), 0);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, PhoneTheme.look()
                ? new int[]{KynthosUi.DAY, KynthosUi.DAY} : new int[]{KynthosUi.ACCENT, KynthosUi.ACCENT_DEEP});
        g.setCornerRadius(KynthosBlocks.cqw(a, 6));
        fab.setBackground(g);
        fab.setElevation(KynthosBlocks.cqw(a, 2f));
        fab.addView(KynthosBlocks.text(a, "⌨", 4.4f, KynthosUi.DAY_INK, KynthosUi.Weight.REGULAR));
        TextView t = KynthosBlocks.text(a, "Type", 3.8f, KynthosUi.DAY_INK, KynthosUi.Weight.SEMIBOLD);
        LinearLayout.LayoutParams tp = KynthosUi.wrap();
        tp.setMarginStart(KynthosBlocks.cqw(a, 2));
        fab.addView(t, tp);
        fab.setContentDescription("Type on the TV");
        KynthosViews.focusable(fab);
        fab.setOnClickListener(v -> a.startActivity(OnlyTvEntryActivity.intent(a, OnlyTvRules.Entry.TYPE_ON_TV)));
        return fab;
    }

    /** Wraps the tab so the Type button floats over it at the bottom right. */
    static FrameLayout withTypeButton(Activity a, View scroll) {
        FrameLayout frame = new FrameLayout(a);
        frame.setLayoutParams(scroll.getLayoutParams());
        frame.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, KynthosBlocks.cqw(a, 12),
                Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, KynthosBlocks.cqw(a, 5), KynthosBlocks.cqw(a, 4));
        frame.addView(typeButton(a), lp);
        return frame;
    }
}
