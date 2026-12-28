package app.kynthos.home;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Customise the Dashboard, Play time or Game widget (round-102-widgets.html): a live preview,
 * the Shows, Look and Taps tabs, Cancel and Save. The preview is the widget's own RemoteViews.
 */
public class WidgetCustomiseActivity extends Activity {
    private static final int PICK_PHOTO = 41;
    private static final int PHOTO_MAX_PX = 1080;
    private static final int PREVIEW_DP = 236;
    private static final int MAX_THUMBS = 12;
    private static final String[] TABS = {"Shows", "Look", "Taps"};
    private static final String[][] GAME_TAPS = {{WidgetLogic.PLAY_HERE, "Play here"},
            {WidgetLogic.GAME_PAGE, "Game page"}, {WidgetLogic.PLAY_TV, "Play on TV"}, {WidgetLogic.ASK, "Ask me"}};

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    private WidgetLogic.WidgetKind kind;
    private RichWidget widget;
    private String name;
    private KynthosApi api;
    private Widgets.Settings settings;
    private volatile WidgetData data;
    private WidgetLogic.Dims dims;
    private String tab;
    private FrameLayout preview;
    private LinearLayout tabs;
    private LinearLayout body;
    private int drawing;
    /** SteamGridDB candidates for the chosen game and shape. */
    private List<KynthosApi.ArtCandidate> candidates = new ArrayList<>();
    private String candidatesFor = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        setResult(RESULT_CANCELED);
        widgetId = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        // In-use PC on purpose: the widget launcher has no PC of its own to choose (KynthosPcs.inUse).
        KynthosConfig config = KynthosConfig.load(this);
        AppWidgetManager manager = AppWidgetManager.getInstance(this);
        AppWidgetProviderInfo info = widgetId == AppWidgetManager.INVALID_APPWIDGET_ID ? null : manager.getAppWidgetInfo(widgetId);
        if (info == null || config == null) {
            if (config == null) KynthosTasks.toast(this, "Pair Kynthos with your PC first");
            finish();
            return;
        }
        String provider = info.provider.getClassName();
        kind = WidgetLogic.widgetKind(provider);
        if (kind == WidgetLogic.WidgetKind.DASHBOARD) {
            widget = new DashboardWidget();
            name = "Dashboard";
        } else if (kind == WidgetLogic.WidgetKind.PLAY_TIME) {
            widget = new PlayTimeWidget();
            name = "Play time this week";
        } else if (kind == WidgetLogic.WidgetKind.POSTER) {
            widget = new PosterWidget();
            name = "Game poster";
        } else {
            widget = new GameWidget();
            name = "Game";
        }
        api = KynthosApi.quick(config);
        settings = Widgets.Settings.load(this, widgetId);
        float[] size = Widgets.sizeDp(manager, widgetId);
        float w = size != null ? size[0] : widget.defaultDims().w;
        float h = size != null ? size[1] : widget.defaultDims().h;
        dims = kind == WidgetLogic.WidgetKind.DASHBOARD ? WidgetLogic.dashDims(w, h)
                : kind == WidgetLogic.WidgetKind.PLAY_TIME ? WidgetLogic.playDims(w, h)
                : kind == WidgetLogic.WidgetKind.POSTER ? WidgetLogic.Dims.S2X3
                : WidgetLogic.gameDims(w, h);
        tab = WidgetLogic.defaultTab(kind);
        buildScreen();
        render();
        load();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void load() {
        worker.execute(() -> {
            WidgetCache.probe(api);
            boolean online = WidgetCache.pcReachable;
            WidgetData.Needs all = new WidgetData.Needs();
            all.session = true;
            all.lights = true;
            all.temps = true;
            all.week = true;
            data = WidgetData.load(getApplicationContext(), api, online, online, all);
            runOnUiThread(() -> {
                if (!isFinishing()) render();
            });
        });
    }

    private int dp(float v) {
        return KynthosUi.dp(this, v);
    }

    // ---------------------------------------------------------------- Screen

    private void buildScreen() {
        getWindow().setStatusBarColor(0xFF090B10);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF090B10);
        root.setFitsSystemWindows(true);

        LinearLayout head = KynthosUi.row(this);
        head.setPadding(dp(10), dp(8), dp(10), dp(6));
        TextView back = text("‹", 28, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription("Back without saving");
        click(back, this::finish);
        head.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        head.addView(text(name, 17, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.grow());
        root.addView(head);

        preview = new FrameLayout(this);
        preview.setBackgroundColor(0xFF0A0C12);
        root.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(PREVIEW_DP)));

        tabs = KynthosUi.row(this);
        root.addView(tabs);

        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(6), dp(16), dp(20));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout save = KynthosUi.row(this);
        save.setPadding(dp(14), dp(10), dp(14), dp(16));
        TextView cancel = bottomButton("Cancel", 0xFF1A1D25, KynthosUi.TEXT);
        click(cancel, this::finish);
        save.addView(cancel, new LinearLayout.LayoutParams(0, dp(50), 1f));
        TextView keep = bottomButton("Save", RichWidget.accent(), RichWidget.onAccent());
        click(keep, this::save);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(50), 2f);
        lp.setMarginStart(dp(10));
        save.addView(keep, lp);
        root.addView(save);
        setContentView(root);
    }

    private TextView text(String s, float sp, int color, KynthosUi.Weight w) {
        return KynthosUi.text(this, s, sp, color, w, 0);
    }

    private TextView bottomButton(String label, int fill, int ink) {
        TextView t = text(label, 15, ink, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(KynthosUi.rounded(fill, 0, 14, this));
        return t;
    }

    private static void click(View v, Runnable run) {
        KynthosViews.focusable(v);
        v.setOnClickListener(x -> run.run());
    }

    private void render() {
        renderPreview();
        String[] tabList = WidgetLogic.customiseTabs(kind);
        tabs.removeAllViews();
        tabs.setVisibility(tabList.length == 0 ? View.GONE : View.VISIBLE);
        for (String t : tabList) {
            boolean on = t.equals(tab);
            LinearLayout column = new LinearLayout(this);
            column.setOrientation(LinearLayout.VERTICAL);
            TextView label = text(t, 14, on ? Color.WHITE : KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD);
            label.setGravity(Gravity.CENTER);
            column.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
            View mark = new View(this);
            mark.setBackgroundColor(on ? RichWidget.accent() : 0x1AFFFFFF);
            column.addView(mark, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
            column.setSelected(on);
            column.setContentDescription(t);
            click(column, () -> {
                tab = t;
                render();
            });
            tabs.addView(column, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.removeAllViews();
        if (kind == WidgetLogic.WidgetKind.POSTER) poster();
        else if (kind == WidgetLogic.WidgetKind.DASHBOARD) dashboard();
        else if (kind == WidgetLogic.WidgetKind.PLAY_TIME) playTime();
        else game();
    }

    // ---------------------------------------------------------------- Preview

    private void renderPreview() {
        WidgetData current = data;
        int mine = ++drawing;
        if (current == null) return;
        WidgetLogic.Dims size = dims;
        worker.execute(() -> {
            RemoteViews views;
            try {
                views = widget.views(getApplicationContext(), AppWidgetManager.INVALID_APPWIDGET_ID, settings, size.w, size.h, current);
            } catch (RuntimeException | OutOfMemoryError e) {
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || mine != drawing) return;
                show(views, size);
            });
        });
    }

    private void show(RemoteViews views, WidgetLogic.Dims size) {
        preview.removeAllViews();
        FrameLayout box = new FrameLayout(this);
        box.addView(views.apply(this, box));
        float screen = getResources().getDisplayMetrics().widthPixels;
        float scale = Math.min(1f, Math.min((screen - dp(28)) / dp(size.w), dp(PREVIEW_DP - 16) / (float) dp(size.h)));
        box.setScaleX(scale);
        box.setScaleY(scale);
        preview.addView(box, new FrameLayout.LayoutParams(dp(size.w), dp(size.h), Gravity.CENTER));
        // The preview is for looking: its taps would open things.
        View shield = new View(this);
        shield.setClickable(true);
        shield.setContentDescription("Preview of the " + name + " widget");
        preview.addView(shield, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ---------------------------------------------------------------- Tabs

    private void dashboard() {
        if ("Shows".equals(tab)) {
            if (dims == WidgetLogic.Dims.S4X3) {
                toggle("Temperatures", null, settings.temps, on -> settings.temps = on);
                toggle("Play time today", null, settings.today, on -> settings.today = on);
                toggle("Open desktop button", null, settings.desktop, on -> settings.desktop = on);
            } else {
                note("This size has room for your games and lights only. Pick 4 × 3 for more.");
            }
        } else if ("Look".equals(tab)) {
            sizes(WidgetLogic.Dims.S4X2, WidgetLogic.Dims.S4X3);
            toggle("Art behind the widget", "Uses the last game you played", settings.art, on -> settings.art = on);
            corners();
        } else {
            options("Tap the background", new String[][]{{"pc", "PC page"}, {"home", "Kynthos home"}, {"none", "Nothing"}},
                    settings.dashTap, v -> settings.dashTap = v);
            options("Tap a game", GAME_TAPS, settings.cover, v -> settings.cover = v);
        }
    }

    private void playTime() {
        if ("Shows".equals(tab)) {
            toggle("Short line of text", "Changes when you tap a day", settings.line, on -> settings.line = on);
        } else if ("Look".equals(tab)) {
            options("Style", new String[][]{{"title", "Title card"}, {"reel", "Reel"}, {"sky", "Skyline"}},
                    settings.style, v -> settings.style = v);
            sizes(WidgetLogic.Dims.S2X2, WidgetLogic.Dims.S4X2, WidgetLogic.Dims.S4X3);
            corners();
        } else {
            options("Tap the widget", new String[][]{{"playtime", "Playtime page"}, {"game", "Most played game"}, {"none", "Nothing"}},
                    settings.playTap, v -> settings.playTap = v);
        }
    }

    private void poster() {
        java.util.Set<WidgetLogic.CustomiseOption> shown = WidgetLogic.customiseOptions(WidgetLogic.WidgetKind.POSTER);
        if (shown.contains(WidgetLogic.CustomiseOption.GAME_CHOICE)) whichGame();
        if (shown.contains(WidgetLogic.CustomiseOption.CORNERS)) corners();
    }

    private void game() {
        if ("Shows".equals(tab)) {
            whichGame();
            toggle("Play button", null, settings.btn, on -> settings.btn = on);
            toggle("Hours played", null, settings.hours, on -> settings.hours = on);
            toggle("Last played", null, settings.last, on -> settings.last = on);
        } else if ("Look".equals(tab)) {
            sizes(WidgetLogic.Dims.S2X2, WidgetLogic.Dims.S2X3, WidgetLogic.Dims.S4X2);
            options("Title", new String[][]{{"logo", "Logo"}, {"text", "Text"}, {"none", "None"}},
                    settings.title, v -> settings.title = v);
            corners();
            pictures();
        } else {
            options("Tap the picture", GAME_TAPS, settings.tap, v -> settings.tap = v);
            options("Tap the play button", GAME_TAPS, settings.button, v -> settings.button = v);
        }
    }

    private void whichGame() {
        List<String[]> games = new ArrayList<>();
        games.add(new String[]{Widgets.GAME_RECENT, "Last played"});
        games.add(new String[]{Widgets.GAME_MOST_PLAYED, "Most played"});
        WidgetData current = data;
        if (current != null) {
            for (KynthosApi.LibraryEntry g : current.library) {
                if (g.game_key != null) games.add(new String[]{g.game_key, KynthosLaunch.cleanName(g)});
            }
        }
        options("Which game", games.toArray(new String[0][]), settings.game, v -> {
            if (!v.equals(settings.game)) {
                // Another game's pictures would be wrong.
                settings.pictures.clear();
                settings.poster = "portrait";
            }
            settings.game = v;
        });
    }

    private void corners() {
        options("Corners", new String[][]{{"round", "Round"}, {"square", "Square"}}, settings.round ? "round" : "square",
                v -> settings.round = "round".equals(v));
    }

    /** The launcher sets the real size, so this only changes what is previewed. */
    private void sizes(WidgetLogic.Dims... choices) {
        String[][] options = new String[choices.length][];
        for (int i = 0; i < choices.length; i++) options[i] = new String[]{choices[i].name(), choices[i].label};
        LinearLayout field = options("Size", options, dims.name(), v -> dims = WidgetLogic.Dims.valueOf(v));
        TextView hint = text("To change the size on your home screen, touch and hold the widget, then drag its edges.",
                12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        hint.setPadding(0, dp(8), 0, 0);
        field.addView(hint);
    }

    // ---------------------------------------------------------------- Controls

    private interface Choice {
        void set(String value);
    }

    private LinearLayout field() {
        LinearLayout field = new LinearLayout(this);
        field.setOrientation(LinearLayout.VERTICAL);
        field.setPadding(0, dp(14), 0, dp(14));
        body.addView(field);
        View line = new View(this);
        line.setBackgroundColor(0x12FFFFFF);
        body.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return field;
    }

    private void note(String words) {
        TextView t = text(words, 14, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        t.setPadding(0, dp(18), 0, dp(18));
        body.addView(t);
    }

    private LinearLayout options(String label, String[][] choices, String selected, Choice choice) {
        LinearLayout field = field();
        TextView t = text(label, 13, 0xFFC3C9D3, KynthosUi.Weight.REGULAR);
        t.setPadding(0, 0, 0, dp(8));
        field.addView(t);
        Wrap wrap = new Wrap(this, dp(8));
        for (String[] o : choices) {
            boolean on = o[0].equals(selected);
            TextView chip = text(o[1], 13, on ? 0xFF0C0E13 : 0xFFC3C9D3, KynthosUi.Weight.SEMIBOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(dp(44));
            chip.setMinWidth(dp(44));
            chip.setPadding(dp(14), 0, dp(14), 0);
            chip.setBackground(KynthosUi.rounded(on ? 0xFFEEF2F7 : 0xFF1A1D25, 0, 12, this));
            chip.setSelected(on);
            chip.setContentDescription(label + ": " + o[1] + (on ? ", chosen" : ""));
            click(chip, () -> {
                choice.set(o[0]);
                render();
            });
            wrap.addView(chip);
        }
        field.addView(wrap);
        return field;
    }

    private interface Switch {
        void set(boolean on);
    }

    private void toggle(String label, String hint, boolean on, Switch change) {
        LinearLayout row = KynthosUi.row(this);
        row.setMinimumHeight(dp(52));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(text(label, 14, KynthosUi.TEXT, KynthosUi.Weight.REGULAR));
        if (hint != null) words.addView(text(hint, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        row.addView(words, KynthosUi.grow());
        View knob = KynthosUi.toggle(this, on, value -> {
            change.set(value);
            render();
        });
        knob.setContentDescription(label + (on ? ", on" : ", off"));
        row.addView(knob);
        click(row, () -> {
            change.set(!on);
            render();
        });
        LinearLayout field = field();
        field.setPadding(0, dp(4), 0, dp(4));
        field.addView(row);
    }

    // ---------------------------------------------------------------- Picture

    /** The game's picture for this size: the PC's own, SteamGridDB's others, or a photo. */
    private void pictures() {
        WidgetData current = data;
        if (current == null) return;
        KynthosApi.LibraryEntry game = settings.isAutomaticGame() ? null : current.game(settings.game);
        LinearLayout field = field();
        TextView t = text("Picture", 13, 0xFFC3C9D3, KynthosUi.Weight.REGULAR);
        t.setPadding(0, 0, 0, dp(8));
        field.addView(t);
        String shape = dims == WidgetLogic.Dims.S4X2 ? "landscape" : "portrait";
        int tw = dp(shape.equals("landscape") ? 107 : 51);
        int th = dp(shape.equals("landscape") ? 50 : 76);
        boolean photo = "gallery".equals(settings.poster) && Widgets.galleryFile(this, widgetId).exists();
        String chosen = settings.pictures.get(shape);
        LinearLayout row = KynthosUi.row(this);
        if (game != null) {
            thumb(row, KynthosApi.artPath(game.game_key, shape, tw), "The PC's picture", tw, th, chosen == null && !photo,
                    () -> choosePicture(shape, null));
            String key = game.game_key + "|" + shape;
            if (!key.equals(candidatesFor)) {
                candidatesFor = key;
                candidates = new ArrayList<>();
                worker.execute(() -> {
                    try {
                        List<KynthosApi.ArtCandidate> got = api.artCandidates(game.game_key, shape);
                        runOnUiThread(() -> {
                            if (isFinishing() || got == null || !key.equals(candidatesFor)) return;
                            candidates = got;
                            render();
                        });
                    } catch (Exception ignored) {
                        // Only the PC's own picture and a photo are offered.
                    }
                });
            }
            for (int i = 0; i < Math.min(MAX_THUMBS, candidates.size()); i++) {
                KynthosApi.ArtCandidate c = candidates.get(i);
                thumb(row, c.thumb, "Picture " + (i + 1), tw, th, c.url.equals(chosen) && !photo,
                        () -> choosePicture(shape, c.url));
            }
        }
        TextView own = text(photo ? "Photo ✓" : "+ Photo", 12, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM);
        own.setGravity(Gravity.CENTER);
        own.setBackground(KynthosUi.rounded(0xFF1A1D25, photo ? RichWidget.accent() : 0, 8, this));
        click(own, () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK_PHOTO));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.max(tw, dp(64)), th);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(8));
        row.addView(own, lp);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        field.addView(scroll);
        if (game == null) {
            field.addView(text("Pick one game to choose among its pictures.", 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        }
    }

    private void choosePicture(String shape, String url) {
        // A choice made here replaces older ones, whatever shape they were saved for.
        settings.pictures.clear();
        if (url != null) settings.pictures.put(shape, url);
        settings.poster = "portrait";
        settings.shape = "";
    }

    private void thumb(LinearLayout row, String url, String label, int w, int h, boolean on, Runnable choose) {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(KynthosUi.rounded(0xFF1A1D25, on ? RichWidget.accent() : 0, 8, this));
        frame.setPadding(dp(2), dp(2), dp(2), dp(2));
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        frame.setContentDescription(label + (on ? ", chosen" : ""));
        click(frame, () -> {
            choose.run();
            render();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(8));
        row.addView(frame, lp);
        KynthosImages.load(this, api, url, image, w);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent result) {
        super.onActivityResult(requestCode, resultCode, result);
        if (requestCode != PICK_PHOTO || resultCode != RESULT_OK || result == null || result.getData() == null) return;
        Uri uri = result.getData();
        worker.execute(() -> {
            boolean ok = copyPhoto(uri);
            runOnUiThread(() -> {
                if (ok) {
                    settings.poster = "gallery";
                    render();
                } else {
                    KynthosTasks.toast(this, "Could not read that photo");
                }
            });
        });
    }

    /** Stores a downscaled JPEG copy, so the widget never depends on the original. */
    private boolean copyPhoto(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeStream(in);
            if (bmp == null) return false;
            if (bmp.getWidth() > PHOTO_MAX_PX) {
                bmp = android.graphics.Bitmap.createScaledBitmap(bmp, PHOTO_MAX_PX,
                        bmp.getHeight() * PHOTO_MAX_PX / bmp.getWidth(), true);
            }
            java.io.File dest = Widgets.galleryFile(this, widgetId);
            java.io.File tmp = new java.io.File(dest.getPath() + ".new");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out);
            }
            return tmp.renameTo(dest) || (dest.delete() && tmp.renameTo(dest));
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- Save

    private void save() {
        settings.save(this, widgetId);
        Widgets.prefs(this).edit().remove(widgetId + ".day").apply();
        setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId));
        Widgets.schedule(this);
        Widgets.refreshAll(this);
        finish();
    }

    /** Children side by side, wrapping onto new lines. */
    private static final class Wrap extends ViewGroup {
        private final int gap;

        Wrap(android.content.Context c, int gap) {
            super(c);
            this.gap = gap;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            measureChildren(MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthSpec), MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), place(MeasureSpec.getSize(widthSpec), false));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            place(r - l, true);
        }

        private int place(int width, boolean apply) {
            int x = 0;
            int y = 0;
            int line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (x > 0 && x + v.getMeasuredWidth() > width) {
                    x = 0;
                    y += line + gap;
                    line = 0;
                }
                if (apply) v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
                x += v.getMeasuredWidth() + gap;
                line = Math.max(line, v.getMeasuredHeight());
            }
            return y + line;
        }
    }
}
