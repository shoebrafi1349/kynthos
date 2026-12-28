package app.kynthos.home;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.transition.ChangeBounds;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.stream.R;

/**
 * The Family home's music player (round 53): a glass pill with the song's square cover (still,
 * never a spinning disc), the title and the artist. Playing, it is wide with controls and a progress line;
 * paused, it folds to the cover, title and artist only. It takes focus: OK plays or pauses, Left and Right go
 * to the previous or next song while playing. Hidden when no app has a song. Sizes are the page's at scale 1.
 */
final class FamilyPlayer implements MediaListener.Store.Listener {
    static final String TAG = "family:player";
    private static final float W_PLAYING = 40f;
    private static final float H_PLAYING = 6.2f;
    private static final float W_PAUSED = 30f;
    private static final float H_PAUSED = 5.4f;

    private final TvUi ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout pill;
    private ImageView cover;
    private TextView title;
    private TextView artist;
    /** Previous, play or pause, next: drawn icons, never text, so no TV font turns them into colour emoji. */
    private LinearLayout controls;
    private ImageView playPause;
    private FrameLayout track;
    private View fill;
    private int lineColor = TvUi.ACCENT;
    private boolean playing;
    private Runnable onShownChanged;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            progress();
            main.postDelayed(this, 1000);
        }
    };

    FamilyPlayer(TvUi ui) {
        this.ui = ui;
    }

    View build() {
        pill = new FrameLayout(ui.a());
        pill.setTag(TAG);
        pill.setFocusable(true);
        pill.setClickable(true);
        pill.setClipToOutline(true);
        LinearLayout row = new LinearLayout(ui.a());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.cq(0.9f), 0, ui.cq(1.8f), 0);
        cover = new ImageView(ui.a());
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setClipToOutline(true);
        GradientDrawable art = new GradientDrawable();
        art.setColor(TvUi.SURFACE);
        art.setCornerRadius(ui.cq(1f));
        cover.setBackground(art);
        row.addView(cover, new LinearLayout.LayoutParams(ui.cq(4.4f), ui.cq(4.4f)));
        LinearLayout words = new LinearLayout(ui.a());
        words.setOrientation(LinearLayout.VERTICAL);
        title = ui.text("", 1.62f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        artist = ui.text("", 1.46f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        words.addView(title);
        words.addView(artist);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.leftMargin = ui.cq(1.4f);
        row.addView(words, wp);
        controls = new LinearLayout(ui.a());
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(mediaIcon(R.drawable.kynthos_media_prev, false));
        playPause = mediaIcon(R.drawable.kynthos_media_pause, true);
        controls.addView(playPause);
        controls.addView(mediaIcon(R.drawable.kynthos_media_next, true));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.leftMargin = ui.cq(1.4f);
        row.addView(controls, cp);
        pill.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        track = new FrameLayout(ui.a());
        track.setBackground(round(Color.argb(36, 255, 255, 255), 1f));
        fill = new View(ui.a());
        track.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(2, ui.cq(0.24f)), Gravity.BOTTOM);
        tp.leftMargin = ui.cq(5.4f);
        tp.rightMargin = ui.cq(2f);
        tp.bottomMargin = ui.cq(0.7f);
        pill.addView(track, tp);

        pill.setOnFocusChangeListener((v, has) -> paintFrame());
        pill.setOnClickListener(v -> togglePlay());
        pill.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN || !playing) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                skip(code == KeyEvent.KEYCODE_DPAD_RIGHT);
                return true;
            }
            return false;
        });
        paintFrame();
        return pill;
    }

    /** Runs when the player appears or goes (a song starts in an app, or the app lets go of it). */
    void setOnShownChanged(Runnable r) {
        onShownChanged = r;
    }

    void start() {
        MediaListener.Store.add(this);
        main.removeCallbacks(tick);
        main.post(tick);
        bind();
    }

    void stop() {
        MediaListener.Store.remove(this);
        main.removeCallbacks(tick);
    }

    /** The lamp's colour for the progress line (the page's --b). */
    void setLineColor(int rgb) {
        lineColor = 0xFF000000 | rgb;
        if (fill != null) fill.setBackground(round(lineColor, 1f));
    }

    boolean isShown() {
        return pill != null && pill.getVisibility() == View.VISIBLE;
    }

    boolean isPlaying() {
        return playing;
    }

    @Override
    public void onChanged() {
        bind();
    }

    private void bind() {
        if (pill == null) return;
        MediaListener.Snapshot s = MediaListener.Store.current();
        boolean wasShown = isShown();
        if (s == null) {
            if (pill.hasFocus()) pill.clearFocus();
            pill.setVisibility(View.GONE);
            if (wasShown && onShownChanged != null) onShownChanged.run();
            return;
        }
        pill.setVisibility(View.VISIBLE);
        title.setText(s.title == null || s.title.isEmpty() ? "Unknown song" : s.title);
        String who = s.artist != null && !s.artist.isEmpty() ? s.artist : s.appName;
        artist.setText(who == null ? "" : who);
        artist.setVisibility(who == null || who.isEmpty() ? View.GONE : View.VISIBLE);
        cover.setImageBitmap(s.cover);
        setPlaying(s.playing);
        progress();
        if (!wasShown && onShownChanged != null) onShownChanged.run();
    }

    private void setPlaying(boolean now) {
        boolean changed = now != playing || pill.getLayoutParams() == null;
        playing = now;
        playPause.setImageResource(now ? R.drawable.kynthos_media_pause : R.drawable.kynthos_media_play);
        if (!changed && pill.getLayoutParams() != null && pill.getLayoutParams().width == ui.cq(now ? W_PLAYING : W_PAUSED)) return;
        if (pill.getParent() instanceof ViewGroup && !TvMotion.reduced) {
            ChangeBounds cb = new ChangeBounds();
            cb.setDuration(550);
            TransitionManager.beginDelayedTransition((ViewGroup) pill.getParent(), cb);
        }
        ViewGroup.LayoutParams lp = pill.getLayoutParams();
        if (lp != null) {
            lp.width = ui.cq(now ? W_PLAYING : W_PAUSED);
            lp.height = ui.cq(now ? H_PLAYING : H_PAUSED);
            pill.setLayoutParams(lp);
        }
        int art = ui.cq(now ? 4.4f : 3.8f);
        LinearLayout.LayoutParams cl = (LinearLayout.LayoutParams) cover.getLayoutParams();
        cl.width = art;
        cl.height = art;
        cover.setLayoutParams(cl);
        controls.setVisibility(now ? View.VISIBLE : View.GONE);
        track.setVisibility(now ? View.VISIBLE : View.GONE);
        paintFrame();
    }

    /** Width and height of the pill now, in px (the home places it with these). */
    int widthPx() {
        return ui.cq(playing ? W_PLAYING : W_PAUSED);
    }

    int heightPx() {
        return ui.cq(playing ? H_PLAYING : H_PAUSED);
    }

    private void paintFrame() {
        boolean on = pill.isFocused();
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(ui.cq(6f));
        bg.setColor(on ? (TvUi.SHEET & 0x00FFFFFF) | (230 << 24) : (TvUi.SURFACE & 0x00FFFFFF) | (148 << 24));
        if (on) bg.setStroke(ui.cq(0.26f), TvUi.ringColor());
        else bg.setStroke(Math.max(1, ui.cq(0.1f)), Color.argb(38, 255, 255, 255));
        pill.setBackground(bg);
        pill.setElevation(on ? ui.cq(1.2f) : 0f);
    }

    private void progress() {
        MediaListener.Snapshot s = MediaListener.Store.current();
        if (s == null || track == null || track.getWidth() == 0) return;
        float f = (float) MediaLogic.fraction(s.position(), s.duration);
        ViewGroup.LayoutParams lp = fill.getLayoutParams();
        int w = Math.round(track.getWidth() * Math.max(0f, Math.min(1f, f)));
        if (lp.width != w) {
            lp.width = w;
            fill.setLayoutParams(lp);
        }
        if (fill.getBackground() == null) fill.setBackground(round(lineColor, 1f));
    }

    private void togglePlay() {
        MediaListener.Snapshot s = MediaListener.Store.current();
        if (s == null || s.controller == null) return;
        try {
            if (s.playing) s.controller.getTransportControls().pause();
            else s.controller.getTransportControls().play();
        } catch (RuntimeException e) {
            KynthosTasks.toast(ui.a(), "That app did not answer");
        }
    }

    private void skip(boolean next) {
        MediaListener.Snapshot s = MediaListener.Store.current();
        if (s == null || s.controller == null) return;
        try {
            if (next) s.controller.getTransportControls().skipToNext();
            else s.controller.getTransportControls().skipToPrevious();
        } catch (RuntimeException e) {
            KynthosTasks.toast(ui.a(), "That app did not answer");
        }
    }

    /** One media key icon in the text colour, sized like the old 2.2 cq glyphs, with a gap before it. */
    private ImageView mediaIcon(int drawable, boolean gapBefore) {
        ImageView v = new ImageView(ui.a());
        v.setImageResource(drawable);
        v.setColorFilter(TvUi.TEXT);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.cq(2.4f), ui.cq(2.4f));
        if (gapBefore) lp.leftMargin = ui.cq(1.3f);
        v.setLayoutParams(lp);
        return v;
    }

    private GradientDrawable round(int color, float radiusCq) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(ui.cq(radiusCq));
        return d;
    }
}
