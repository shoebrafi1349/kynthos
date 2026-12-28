package app.kynthos.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * The TV home's slim music bar, player sheet and Spotify shortcut tiles
 * (round 30 frame A, round 38 frame M).
 * Slim bar states: rest, focused, paused, and hidden when nothing plays.
 */
final class NowPlayingView implements MediaListener.Store.Listener {
    private static final String PREFS = "kynthos_media";
    private static final String KEY_ACCESS_DISMISSED = "access_card_done";
    private static final int ROW_NONE = 0;
    private static final int ROW_PLAYING = 1;
    private static final int ROW_ACCESS = 2;

    private final Activity a;
    private final TvUi ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable rerender;
    private int builtState = ROW_NONE;

    // Slim music bar on the home screen
    private FrameLayout card;
    private ImageView cover;
    private TextView title;
    private TextView sub;
    private TextView timeText;
    private TextView btnPlay;
    private Bar bar;
    private int tint = TvUi.ACCENT;

    private Dialog player;
    private PlayerViews pv;
    private final HoldOk holdOk = new HoldOk();

    NowPlayingView(Activity a, TvUi ui) {
        this.a = a;
        this.ui = ui;
    }

    // ---------------------------------------------------------------- Lifecycle

    void start(Runnable rerender) {
        this.rerender = rerender;
        MediaListener.Store.add(this);
        main.removeCallbacks(tick);
        main.post(tick);
        if (stateNow() != builtState) rerender.run();
    }

    void stop() {
        MediaListener.Store.remove(this);
        main.removeCallbacks(tick);
        closePlayer();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            MediaListener.Snapshot s = MediaListener.Store.current();
            if (s != null) {
                if (card != null) updateSlimProgress(s);
                if (pv != null) updateProgress(s, pv.bar, pv.pos, pv.len);
            }
            main.postDelayed(this, 500);
        }
    };

    @Override
    public void onChanged() {
        int now = stateNow();
        if (now != builtState && rerender != null) {
            rerender.run();
            return;
        }
        MediaListener.Snapshot s = MediaListener.Store.current();
        if (card != null && s != null) bindCard(s);
        if (player != null) {
            if (s == null) closePlayer();
            else bindPlayer(s);
        }
    }

    private int stateNow() {
        if (MediaListener.Store.current() != null) return ROW_PLAYING;
        if (showAccessCard()) return ROW_ACCESS;
        return ROW_NONE;
    }

    // ---------------------------------------------------------------- Slim music bar

    /** The slim music bar for the Family home (round 38, frame M); null when hidden. */
    View slimBar() {
        builtState = stateNow();
        if (builtState != ROW_PLAYING) {
            if (card != null) card.setVisibility(View.GONE);
            return null;
        }
        if (card == null) buildSlimBar();
        card.setVisibility(View.VISIBLE);
        MediaListener.Snapshot s = MediaListener.Store.current();
        if (s != null) bindCard(s);
        return card;
    }

    /** Compatibility row call. */
    View row(String label) {
        return slimBar();
    }

    View card() {
        return card;
    }

    private void buildSlimBar() {
        card = new FrameLayout(a);
        int w = ui.cq(35f);
        int h = ui.cq(4.7f);
        card.setLayoutParams(new ViewGroup.LayoutParams(w, h));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor((TvUi.SURFACE & 0x00FFFFFF) | (128 << 24));
        bg.setCornerRadius(ui.cq(4f));
        bg.setStroke(Math.max(1, ui.cq(0.08f)), Color.argb(36, 255, 255, 255));
        card.setBackground(bg);
        card.setClipToOutline(true);

        LinearLayout inner = new LinearLayout(a);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(ui.cq(0.7f), 0, ui.cq(1f), 0);

        // Circular cover art
        cover = new ImageView(a);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable coverBg = new GradientDrawable();
        coverBg.setShape(GradientDrawable.OVAL);
        coverBg.setColor(TvUi.SURFACE);
        coverBg.setStroke(ui.cq(0.2f), Color.argb(51, 255, 255, 255));
        cover.setBackground(coverBg);
        cover.setClipToOutline(true);
        cover.setFocusable(false);
        cover.setOnClickListener(v -> openPlayer());
        int cvSize = ui.cq(3.4f);
        inner.addView(cover, new LinearLayout.LayoutParams(cvSize, cvSize));

        // Title and Subtitle
        LinearLayout txt = new LinearLayout(a);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.setGravity(Gravity.CENTER_VERTICAL);
        title = ui.text("", 1.45f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub = ui.text("", 1.25f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        txt.addView(title);
        txt.addView(sub);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = ui.cq(1.2f);
        tp.rightMargin = ui.cq(0.6f);
        inner.addView(txt, tp);

        // Time (visible only when focused)
        timeText = ui.text("", 1.2f, TvUi.MUTED, KynthosUi.Weight.MEDIUM, 1);
        timeText.setVisibility(View.GONE);
        LinearLayout.LayoutParams tmp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tmp.rightMargin = ui.cq(1.0f);
        inner.addView(timeText, tmp);

        // Controls: prev, play/pause, next
        LinearLayout ct = new LinearLayout(a);
        ct.setGravity(Gravity.CENTER_VERTICAL);
        ct.addView(miniButton("⏮︎", ui.cq(2.7f), 1.15f, false, v -> skip(-1)));
        btnPlay = miniButton("❚❚", ui.cq(3.3f), 1.3f, true, v -> togglePlay());
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ui.cq(3.3f), ui.cq(3.3f));
        pp.leftMargin = ui.cq(0.5f);
        pp.rightMargin = ui.cq(0.5f);
        ct.addView(btnPlay, pp);
        ct.addView(miniButton("⏭︎", ui.cq(2.7f), 1.15f, false, v -> skip(1)));
        inner.addView(ct);

        card.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Thin progress bar along bottom
        bar = new Bar(ui.cq(0.32f));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.cq(0.32f));
        bp.gravity = Gravity.BOTTOM;
        card.addView(bar.view, bp);

        setupCardInteractions();
    }

    private TextView miniButton(String glyph, int sizePx, float fontCq, boolean primary, View.OnClickListener click) {
        TextView b = ui.text(glyph, fontCq, primary ? TvUi.DARK_TEXT : TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(primary ? Color.WHITE : Color.argb(25, 255, 255, 255));
        b.setBackground(bg);
        b.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        b.setOnClickListener(click);
        return b;
    }

    private void setupCardInteractions() {
        card.setTag("nowplaying");
        card.setFocusable(true);
        card.setClickable(true);

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(ui.cq(4f));
        ring.setStroke(ui.cq(0.24f), TvUi.ringColor()); // Focus ring

        card.setOnFocusChangeListener((v, hasFocus) -> {
            v.setForeground(hasFocus ? ring : null);
            timeText.setVisibility(hasFocus ? View.VISIBLE : View.GONE);
            TvUi.grow(v, hasFocus, 1.02f);
        });

        card.setOnClickListener(v -> togglePlay());
        card.setOnLongClickListener(v -> { openPlayer(); return true; });
        card.setOnKeyListener((v, code, e) -> {
            if (holdOk.handle(v, code, e, this::openPlayer)) return true;
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { skip(-1); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { skip(1); return true; }
            return false;
        });
    }

    private void bindCard(MediaListener.Snapshot s) {
        title.setText(s.title == null ? "Unknown" : s.title);
        String sourceApp = s.appName != null && !s.appName.isEmpty() ? s.appName : "Spotify";
        sub.setText(s.artist != null ? (s.artist + " · " + (s.playing ? sourceApp : "Paused")) : (s.playing ? sourceApp : "Paused"));
        btnPlay.setText(s.playing ? "❚❚" : "▶︎");
        if (s.cover != null) {
            cover.setImageBitmap(s.cover);
            tint = coverTint(s.cover);
        } else {
            cover.setImageDrawable(null);
            tint = TvUi.ACCENT;
        }
        bar.setColor(tint);
        updateSlimProgress(s);
    }

    private void updateSlimProgress(MediaListener.Snapshot s) {
        long p = s.position();
        bar.set(MediaLogic.fraction(p, s.duration));
        String pos = MediaLogic.clock(p);
        String dur = s.duration > 0 ? MediaLogic.clock(s.duration) : "";
        timeText.setText(dur.isEmpty() ? pos : pos + " / " + dur);
    }

    private int coverTint(Bitmap b) {
        Bitmap small = Bitmap.createScaledBitmap(b, 24, 24, true);
        int[] px = new int[24 * 24];
        small.getPixels(px, 0, 24, 0, 0, 24, 24);
        return MediaLogic.dominantColor(px, TvUi.ACCENT);
    }

    private void updateProgress(MediaListener.Snapshot s, Bar b, TextView pos, TextView len) {
        long p = s.position();
        b.set(MediaLogic.fraction(p, s.duration));
        pos.setText(MediaLogic.clock(p));
        len.setText(s.duration > 0 ? MediaLogic.clock(s.duration) : "");
    }

    private GradientDrawable round(int fill, float radiusCq) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(ui.cq(radiusCq));
        return d;
    }

    // ---------------------------------------------------------------- Controls

    private void togglePlay() {
        MediaListener.Snapshot s = MediaListener.Store.current();
        if (s == null || s.controller == null) return;
        try {
            if (s.playing) s.controller.getTransportControls().pause();
            else s.controller.getTransportControls().play();
        } catch (RuntimeException e) {
            toast("That app did not answer");
        }
    }

    private void skip(int dir) {
        MediaListener.Snapshot s = MediaListener.Store.current();
        if (s == null || s.controller == null) return;
        try {
            if (dir < 0) s.controller.getTransportControls().skipToPrevious();
            else s.controller.getTransportControls().skipToNext();
        } catch (RuntimeException e) {
            toast("That app did not answer");
        }
    }

    private void toast(String m) {
        Toast.makeText(a, m, Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- Access card

    private boolean showAccessCard() {
        if (MediaListener.Store.hasAccess(a)) return false;
        return !prefs().getBoolean(KEY_ACCESS_DISMISSED, false);
    }

    private SharedPreferences prefs() {
        return a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private boolean canOpenListenerSettings() {
        return new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).resolveActivity(a.getPackageManager()) != null;
    }

    private void openListenerSettings() {
        try {
            a.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (RuntimeException e) {
            toast("This TV has no screen for it. It needs a one-time setup from the PC.");
        }
    }

    // ---------------------------------------------------------------- Player sheet

    private static final class PlayerViews {
        ImageView cover;
        TextView source;
        TextView title;
        TextView sub;
        TextView play;
        Bar bar;
        TextView pos;
        TextView len;
        TextView volumeValue;
        TextView openLabel;
    }

    void openPlayer() {
        MediaListener.Snapshot s = MediaListener.Store.current();
        if (s == null || player != null) return;
        pv = new PlayerViews();
        player = new Dialog(a);
        player.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout root = new FrameLayout(a);
        root.setBackgroundColor(TvUi.page(140));
        LinearLayout p = ui.panel();
        p.setPadding(ui.cq(1.8f), ui.cq(1.8f), ui.cq(1.8f), ui.cq(1.8f));
        p.addView(ui.text(MediaLogic.PLAYER_TITLE, 1.6f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1));
        pv.source = ui.text("", 1.1f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        p.addView(pv.source);

        pv.cover = new ImageView(a);
        pv.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        pv.cover.setBackground(round(TvUi.SURFACE, 1.2f));
        pv.cover.setClipToOutline(true);
        LinearLayout.LayoutParams cvp = new LinearLayout.LayoutParams(ui.cq(13f), ui.cq(13f));
        cvp.topMargin = ui.cq(1f);
        cvp.gravity = Gravity.CENTER_HORIZONTAL;
        p.addView(pv.cover, cvp);

        pv.title = ui.text("", 1.8f, TvUi.TEXT, KynthosUi.Weight.BOLD, 2);
        pv.title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = ui.cq(0.8f);
        p.addView(pv.title, tp);
        pv.sub = ui.text("", 1.2f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        pv.sub.setGravity(Gravity.CENTER);
        p.addView(pv.sub, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pv.bar = new Bar(ui.cq(0.45f));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.cq(0.45f));
        bp.topMargin = ui.cq(0.9f);
        p.addView(pv.bar.view, bp);
        LinearLayout times = new LinearLayout(a);
        pv.pos = ui.text("", 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        pv.len = ui.text("", 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        times.addView(pv.pos, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        times.addView(pv.len);
        p.addView(times);

        LinearLayout ctl = new LinearLayout(a);
        ctl.setGravity(Gravity.CENTER);
        ctl.addView(roundButton("⏮︎", false, v -> skip(-1)));
        pv.play = roundButton("⏸︎", true, v -> togglePlay());
        ctl.addView(pv.play);
        ctl.addView(roundButton("⏭︎", false, v -> skip(1)));
        LinearLayout.LayoutParams ctp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctp.topMargin = ui.cq(0.8f);
        p.addView(ctl, ctp);

        p.addView(volumeRow(), rowParams());
        LinearLayout open = ui.menuItem("", "›");
        pv.openLabel = (TextView) open.getChildAt(0);
        open.setOnClickListener(v -> openSourceApp());
        p.addView(open, rowParams());

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ui.cq(34f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        lp.rightMargin = ui.cq(3);
        root.addView(p, lp);
        player.setContentView(root);
        Window w = player.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        player.setOnDismissListener(d -> {
            player = null;
            pv = null;
        });
        bindPlayer(s);
        player.show();
        pv.play.requestFocus();
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.cq(0.55f);
        return lp;
    }

    private TextView roundButton(String glyph, boolean big, View.OnClickListener click) {
        int size = ui.cq(big ? 4.6f : 3.8f);
        TextView t = ui.text(glyph, big ? 2.2f : 1.8f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
        t.setGravity(Gravity.CENTER);
        t.setBackground(circle(Color.argb(40, 255, 255, 255)));
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnClickListener(click);
        t.setOnFocusChangeListener((v, has) -> {
            t.setBackground(circle(has ? TvUi.TEXT : Color.argb(40, 255, 255, 255)));
            t.setTextColor(has ? TvUi.DARK_TEXT : TvUi.TEXT);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.setMargins(ui.cq(0.5f), 0, ui.cq(0.5f), 0);
        t.setLayoutParams(lp);
        return t;
    }

    private GradientDrawable circle(int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        return d;
    }

    private View volumeRow() {
        AudioManager am = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
        LinearLayout row = ui.menuItem(MediaLogic.PLAYER_VOLUME, "");
        pv.volumeValue = (TextView) row.getChildAt(1);
        showVolume(am);
        row.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int now = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int next = Math.max(0, Math.min(max, now + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1)));
            am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
            showVolume(am);
            return true;
        });
        return row;
    }

    private void showVolume(AudioManager am) {
        if (pv == null || pv.volumeValue == null) return;
        pv.volumeValue.setText(MediaLogic.volumeLabel(am.getStreamVolume(AudioManager.STREAM_MUSIC),
                am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)));
    }

    private void bindPlayer(MediaListener.Snapshot s) {
        if (pv == null) return;
        pv.source.setText(MediaLogic.sourceLabel(s.appName, s.playing));
        pv.title.setText(s.title == null ? "Unknown" : s.title);
        pv.sub.setText(MediaLogic.subtitle(s.artist, s.album));
        pv.play.setText(s.playing ? "⏸︎" : "▶︎");
        pv.openLabel.setText(MediaLogic.openSourceLabel(s.appName));
        if (s.cover != null) {
            pv.cover.setImageBitmap(s.cover);
            pv.bar.setColor(coverTint(s.cover));
        } else {
            pv.cover.setImageDrawable(null);
            pv.bar.setColor(TvUi.ACCENT);
        }
        updateProgress(s, pv.bar, pv.pos, pv.len);
    }

    private void openSourceApp() {
        MediaListener.Snapshot s = MediaListener.Store.current();
        closePlayer();
        if (s == null) return;
        Intent i = launchIntentFor(a.getPackageManager(), s.pkg);
        try {
            if (i != null) a.startActivity(i);
            else toast("Could not open " + s.appName);
        } catch (RuntimeException e) {
            toast("Could not open " + s.appName);
        }
    }

    private static Intent launchIntentFor(PackageManager pm, String pkg) {
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        return i;
    }

    void closePlayer() {
        if (player != null) {
            Dialog d = player;
            player = null;
            pv = null;
            try {
                d.dismiss();
            } catch (RuntimeException ignored) {
            }
        }
    }

    // ---------------------------------------------------------------- Spotify shortcuts

    String spotifyPackage() {
        PackageManager pm = a.getPackageManager();
        return MediaLogic.pickSpotifyPackage(installed(pm, MediaLogic.SPOTIFY_TV), installed(pm, MediaLogic.SPOTIFY_PHONE));
    }

    private static boolean installed(PackageManager pm, String pkg) {
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    interface SpotifyHold {
        void hold(String name, Runnable openTile, Runnable openApp);
    }

    List<View> spotifyTiles(HomeViews home, SpotifyHold onHold) {
        List<View> out = new ArrayList<>();
        final String pkg = spotifyPackage();
        if (pkg == null) return out;
        Drawable icon = null;
        try {
            icon = a.getPackageManager().getApplicationIcon(pkg);
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        out.add(spotifyTile(home, icon, "Liked Songs", "spotify:collection:tracks", "@spotify-liked", pkg, onHold));
        out.add(spotifyTile(home, icon, "Your playlists", "spotify:", "@spotify-lists", pkg, onHold));
        return out;
    }

    private View spotifyTile(HomeViews home, Drawable icon, String name, String uri, String tag, String pkg, SpotifyHold onHold) {
        FrameLayout v = new FrameLayout(a);
        v.addView(home.appCard(name, (Drawable) null, icon).view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.setTag(tag);
        v.setFocusable(true);
        v.setClickable(true);
        Drawable ring = home.appRing();
        v.setOnFocusChangeListener((x, has) -> {
            x.setForeground(has ? ring : null);
            x.setElevation(has ? ui.cq(1.2f) : 0);
            TvUi.grow(x, has, 1f);
        });
        v.setOnClickListener(x -> openSpotify(pkg, uri));
        HoldOk hold = new HoldOk();
        v.setOnKeyListener((x, code, e) -> hold.handle(x, code, e,
                () -> onHold.hold(name, () -> openSpotify(pkg, uri), () -> openSpotifyApp(pkg))));
        return v;
    }

    private void openSpotifyApp(String pkg) {
        Intent i = launchIntentFor(a.getPackageManager(), pkg);
        try {
            if (i != null) a.startActivity(i);
            else toast("Spotify could not be opened");
        } catch (RuntimeException e) {
            toast("Spotify could not be opened");
        }
    }

    private void openSpotify(String pkg, String uri) {
        PackageManager pm = a.getPackageManager();
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        } catch (ActivityNotFoundException | SecurityException e) {
        }
        Intent i = launchIntentFor(pm, pkg);
        try {
            if (i != null) a.startActivity(i);
            else toast("Spotify could not be opened");
        } catch (RuntimeException e) {
            toast("Spotify could not be opened");
        }
    }

    // ---------------------------------------------------------------- Progress bar

    private final class Bar {
        final LinearLayout view;
        private final View fill;
        private final View rest;
        private final GradientDrawable fillShape;
        private float last = -1f;

        Bar(int heightPx) {
            view = new LinearLayout(a);
            view.setBackground(round(Color.argb(46, 255, 255, 255), 0.3f));
            fillShape = round(TvUi.ACCENT, 0.3f);
            fill = new View(a);
            fill.setBackground(fillShape);
            rest = new View(a);
            view.addView(fill, new LinearLayout.LayoutParams(0, heightPx, 0f));
            view.addView(rest, new LinearLayout.LayoutParams(0, heightPx, 1f));
        }

        void set(float fraction) {
            if (Math.abs(fraction - last) < 0.001f) return;
            last = fraction;
            ((LinearLayout.LayoutParams) fill.getLayoutParams()).weight = fraction;
            ((LinearLayout.LayoutParams) rest.getLayoutParams()).weight = 1f - fraction;
            view.requestLayout();
        }

        void setColor(int colour) {
            fillShape.setColor(colour);
        }
    }
}
