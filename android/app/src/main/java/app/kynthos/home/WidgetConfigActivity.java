package app.kynthos.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Customise a Shelf widget: what it shows, its corners and tint. */
public class WidgetConfigActivity extends Activity {
    private static final String[][] TINTS = {
            {"0", "None"}, {"#3322C3B8", "Teal"}, {"#337C5CFF", "Violet"}, {"#33F2A65A", "Amber"}, {"#33E5484D", "Rose"}};
    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    private KynthosApi api;
    private Widgets.Settings settings;
    private final List<KynthosApi.LibraryEntry> library = new ArrayList<>();
    private LinearLayout body;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        setResult(RESULT_CANCELED);
        widgetId = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        // In-use PC on purpose: the widget settings screen has no PC of its own to choose, so it follows the PC in use (KynthosPcs.inUse).
        KynthosConfig config = KynthosConfig.load(this);
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID || config == null) {
            if (config == null) {
                KynthosTasks.toast(this, "Pair Kynthos with your PC first");
            }
            finish();
            return;
        }
        api = new KynthosApi(config);
        settings = Widgets.Settings.load(this, widgetId);
        getWindow().setStatusBarColor(KynthosViews.BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(KynthosViews.BG);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(20), dp(20), dp(32));
        scroll.addView(body);
        setContentView(scroll);
        render();
        KynthosTasks.runQuiet(this, api::library, games -> {
            library.clear();
            library.addAll(games);
            render();
        }, null);
    }

    private int dp(int v) {
        return KynthosViews.dp(this, v);
    }

    // ---------------------------------------------------------------- Form

    private void render() {
        body.removeAllViews();
        renderShelf();
    }

    private void renderShelf() {
        TextView title = KynthosViews.text(this, 22, KynthosViews.TEXT, true, 1);
        title.setText("Shelf widget");
        body.addView(title);

        label("Shows");
        row(new String[][]{{"most", "Most played"}, {"recent", "Recently played"}, {"pick", "Pick three..."}},
                settings.shelf, value -> {
                    settings.shelf = value;
                    if ("pick".equals(value)) pickThree();
                });

        label("Corners");
        row(new String[][]{{"round", "Round"}, {"square", "Square"}}, settings.round ? "round" : "square",
                value -> settings.round = "round".equals(value));

        label("Tint");
        row(TINTS, currentTint(), value -> settings.tint = tintOf(value));

        Button save = KynthosViews.button(this, "Add widget", true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.setMargins(0, dp(28), 0, 0);
        save.setLayoutParams(lp);
        save.setOnClickListener(v -> save());
        body.addView(save);
    }

    private String currentTint() {
        String current = "0";
        for (String[] t : TINTS) {
            if (!"0".equals(t[0]) && Color.parseColor(t[0]) == settings.tint) current = t[0];
        }
        return current;
    }

    private static int tintOf(String value) {
        return "0".equals(value) ? 0 : Color.parseColor(value);
    }

    private interface Choice {
        void set(String value);
    }

    /** Shelf: a row of pill buttons from {value, label} pairs; the chosen one is filled. Choosing redraws the form. */
    private void row(String[][] options, String selected, Choice choice) {
        LinearLayout row = new LinearLayout(this);
        for (String[] o : options) {
            String value = o[0];
            Button b = KynthosViews.button(this, o[1], value.equals(selected));
            b.setOnClickListener(v -> {
                choice.set(value);
                render();
            });
            row.addView(b);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        body.addView(scroll);
    }

    /** Shelf: an accent caption. */
    private void label(String text) {
        TextView t = KynthosViews.text(this, 12, KynthosViews.ACCENT, true, 1);
        t.setText(text.toUpperCase(Locale.US));
        t.setPadding(0, dp(20), 0, 0);
        body.addView(t);
    }

    private void pickThree() {
        if (library.isEmpty()) {
            KynthosTasks.toast(this, "The library is still loading");
            return;
        }
        String[] names = new String[library.size()];
        boolean[] checked = new boolean[library.size()];
        for (int i = 0; i < library.size(); i++) {
            names[i] = library.get(i).title;
            checked[i] = settings.picks.contains(library.get(i).game_key);
        }
        new AlertDialog.Builder(this).setTitle("Pick up to three")
                .setMultiChoiceItems(names, checked, (d, which, on) -> checked[which] = on)
                .setPositiveButton("Done", (d, w) -> {
                    settings.picks.clear();
                    for (int i = 0; i < checked.length && settings.picks.size() < 3; i++) {
                        if (checked[i]) settings.picks.add(library.get(i).game_key);
                    }
                    render();
                }).show();
    }

    // ---------------------------------------------------------------- Save

    private void save() {
        settings.save(this, widgetId);
        Intent result = new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
        setResult(RESULT_OK, result);
        Widgets.refreshAll(this);
        finish();
    }
}
