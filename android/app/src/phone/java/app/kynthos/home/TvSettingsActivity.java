package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * TV settings on the phone (round 65, 67): every setting the TV's own Settings screen has, on one searchable page, in
 * the same sections and rows (the schema is TvSettings, shared with the TV). A change goes out as
 * {@code tv.settings.set} the moment it is made and the row shows it at once; if the hub refuses, the row goes back
 * and the notice says so with a Retry, and when it is accepted the notice says "sent", then "on the TV" once the
 * TV's own state shows it, or "queued" when it does not follow. While the TV's settings cannot be read the rows are
 * greyed out with the app's own defaults and a Retry, never shown as if they were the TV's. Wall layout opens the
 * Wall Studio, Fonts the font page.
 */
public class TvSettingsActivity extends Activity {
    private LinearLayout list;
    private LinearLayout statusBox;
    private TextView status;
    private TextView retry;
    private EditText search;
    private GreyOut greyOut;
    private TvSettingsState state = TvSettingsState.unknown();
    private StudioLive live = StudioLive.none();
    private StudioThumbs thumbs;
    private StudioMini mini;
    private String query = "";
    private boolean loaded;
    /** The newest TV build on the hub ("checking..." until the hub answers). */
    private String newest = "checking...";

    public static void open(Context c) {
        c.startActivity(new Intent(c, TvSettingsActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        thumbs = new StudioThumbs(this, TvEvents.api(this), () -> {
            if (mini != null) mini.invalidate();
        });
        LinearLayout body = SubPage.body(this);
        search = WallUi.input(this, "Search TV settings", 40);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString();
                draw();
            }
        });
        body.addView(search, KynthosUi.matchWidth());
        statusBox = KynthosUi.row(this);
        statusBox.setGravity(Gravity.CENTER_VERTICAL);
        status = KynthosUi.tiny(this, "Reading the TV's settings...");
        statusBox.addView(status, KynthosUi.grow());
        retry = KynthosBlocks.button(this, "Retry", false);
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> load());
        statusBox.addView(retry, KynthosUi.wrap());
        body.addView(statusBox, WallUi.top(this, 8));
        greyOut = new GreyOut(this);
        greyOut.setOrientation(LinearLayout.VERTICAL);
        list = greyOut;
        body.addView(list, KynthosUi.matchWidth());
        setContentView(SubPage.wrap(this, "TV settings", body, true));
        draw();
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
        StudioLive.load(this, v -> {
            live = v;
            if (mini != null) mini.show(state, live);
        });
        KynthosTasks.runQuiet(this, () -> TvEvents.api(this).kynthosLatestFor("armeabi-v7a", "tv"), l -> {
            newest = l == null || l.version_name == null ? "unknown" : l.version_name;
            draw();
        }, () -> {
            newest = "unknown";
            draw();
        });
    }

    private void load() {
        status.setText("Reading the TV's settings...");
        retry.setVisibility(View.GONE);
        TvSettingsState.load(this, s -> {
            loaded = true;
            // A read that fails after a good one keeps the good one on screen, marked as old.
            if (s.known || !state.known) state = s;
            showStatus(s.known);
            draw();
        });
    }

    /** What the line under the search box says: how old the TV's copy is, or that it cannot be read (with Retry). */
    private void showStatus(boolean freshRead) {
        if (freshRead) {
            String age = StudioLogic.ageWords(System.currentTimeMillis(), state.atMs);
            status.setText(age.isEmpty() ? "" : "As the TV last shared it · " + age);
            retry.setVisibility(View.GONE);
        } else if (state.known) {
            status.setText("Can't reach the TV right now. Showing what it shared "
                    + StudioLogic.ageWords(System.currentTimeMillis(), state.atMs) + ".");
            retry.setVisibility(View.VISIBLE);
        } else {
            status.setText("Can't read the TV's settings. These are the app's defaults, not the TV's.");
            retry.setVisibility(View.VISIBLE);
        }
    }

    private void change(String key, String value) {
        change(key, value, null, null);
    }

    /** "Start from" replaced the wall: the TV keeps the old one for 10 minutes and {@code wall.layout.undo} puts it back. */
    private void undoTemplate() {
        TvEvents.send(this, LayoutUndo.KIND, "{}", () -> {
            KynthosBlocks.toast(this, "Your wall is back as it was · sent");
            load();
        }, words -> StudioAck.failed(this, words, this::undoTemplate));
    }

    private void change(String key, String value, String actionLabel, Runnable action) {
        if (!state.known) {
            KynthosBlocks.toast(this, "Can't read the TV yet.", NoticeLogic.Kind.ERROR, "Retry", this::load);
            return;
        }
        String old = state.get(key);
        state.values.put(key, value);
        TvSettingsState.send(this, key, value,
                () -> StudioAck.announce(this, labelOf(key), s -> s.holds(key, value), actionLabel, action),
                words -> {
                    state.values.put(key, old);
                    draw();
                    StudioAck.failed(this, words, () -> change(key, value));
                });
    }

    private static String labelOf(String key) {
        TvSettings.Row r = TvSettings.row(key);
        return r == null ? "Setting" : r.label;
    }

    /** The settings column: while the TV's settings are unknown the rows are greyed out and do not take touches. */
    private static final class GreyOut extends LinearLayout {
        private boolean blocked;

        GreyOut(Context c) {
            super(c);
        }

        void block(boolean on) {
            blocked = on;
            setAlpha(on ? 0.45f : 1f);
        }

        @Override
        public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
            return blocked || super.onInterceptTouchEvent(e);
        }
    }

    private void draw() {
        list.removeAllViews();
        greyOut.block(loaded && !state.known);
        List<TvSettings.Row> found = TvSettings.search(query);
        for (TvSettings.Section s : TvSettings.SECTIONS) {
            LinearLayout rows = null;
            for (TvSettings.Row r : s.rows) {
                if (!found.contains(r)) continue;
                if (rows == null) {
                    list.addView(WallUi.section(this, s.name.toUpperCase(), null));
                    rows = KynthosBlocks.rows(this);
                    list.addView(rows, KynthosUi.matchWidth());
                }
                addRow(rows, r);
            }
        }
        if (list.getChildCount() == 0) list.addView(SubPage.para(this, "No setting matches that."));
    }

    private void addRow(LinearLayout rows, TvSettings.Row r) {
        String v = state.get(r.key);
        switch (r.type) {
            case BOOL:
                KynthosBlocks.row(this, rows, r.label, boolSub(r), KynthosBlocks.toggle(this, "true".equals(v),
                        on -> change(r.key, Boolean.toString(on))));
                break;
            case CHOICE:
                choiceRow(rows, r, v);
                break;
            case RANGE:
                rangeRow(rows, r, v);
                break;
            case THEME:
                themeRow(rows, r, v);
                break;
            case FONTS: {
                String[] p = Fonts.pairOf(v);
                TextView t = KynthosBlocks.value(this, p[3] + (p[1].equals(p[2]) ? "" : " + " + p[2]) + "  ›");
                KynthosBlocks.row(this, rows, "Fonts", r.sub, t).setOnClickListener(x -> TvFontsActivity.open(this));
                break;
            }
            case STUDIO:
                studioRow(rows, r);
                break;
            case LIST:
                listRow(rows, r);
                break;
            case INFO:
                KynthosBlocks.row(this, rows, r.label, infoLine(r), null);
                break;
            default:
                actionRow(rows, r);
                break;
        }
    }

    /** The line under a switch; the screensaver says "one step left" while Android has not accepted Kynthos (A10). */
    private String boolSub(TvSettings.Row r) {
        if ("on".equals(r.key) && "false".equals(state.values.get("saverAccepted"))) {
            return "one step left: pick Kynthos as the screensaver in the TV's Android settings";
        }
        return r.sub;
    }

    private String infoLine(TvSettings.Row r) {
        if ("paired".equals(r.key)) {
            String name = state.values.get("pairedAs");
            return name == null || name.isEmpty() ? "TV, through the PC" : name;
        }
        if ("about".equals(r.key)) {
            return state.tvVersion().isEmpty() ? "The TV has not said its version yet" : "Kynthos on the TV " + state.tvVersion();
        }
        return "";
    }

    private void actionRow(LinearLayout rows, TvSettings.Row r) {
        if ("android".equals(r.key)) {
            TextView b = KynthosBlocks.button(this, r.act, false);
            b.setOnClickListener(x -> TvEvents.send(this, TvEvent.TV_TOOL, "{\"tool\":\"settings\"}",
                    () -> KynthosBlocks.toast(this, "Opening the TV's settings."), words -> StudioAck.failed(this, words, null)));
            KynthosBlocks.row(this, rows, r.label, r.sub, b);
            return;
        }
        if ("backup".equals(r.key) || "restore".equals(r.key)) {
            TextView b = KynthosBlocks.button(this, r.act, false);
            b.setOnClickListener(x -> TvSettingsState.op(this, opOf(r.key), () -> KynthosBlocks.toast(this,
                    "backup".equals(r.key) ? "The TV is backing its layout up to the PC." : "The TV is restoring its layout."), null));
            KynthosBlocks.row(this, rows, r.label, r.sub, b);
            return;
        }
        if ("update".equals(r.key)) {
            TextView b = KynthosBlocks.button(this, r.act, false);
            b.setOnClickListener(x -> TvSettingsState.op(this, opOf("update"), () -> KynthosBlocks.toast(this,
                    "The TV is checking for an update."), null));
            String on = state.tvVersion().isEmpty() ? "the TV has not said" : state.tvVersion();
            KynthosBlocks.row(this, rows, r.label, "On the TV: " + on + " · newest: " + newest, b);
            return;
        }
        KynthosBlocks.row(this, rows, r.label, r.sub, null);
    }

    private static JsonObject opOf(String op) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        return o;
    }

    // ------------------------------------------------------------ the TV's lists

    private void listRow(LinearLayout rows, TvSettings.Row r) {
        KynthosBlocks.row(this, rows, r.label, listSummary(r.key), null);
        switch (r.key) {
            case "rows": rowsEditor(rows); break;
            case "hidden": hiddenList(rows); break;
            default: gameQualityList(rows); break;
        }
    }

    private String listSummary(String key) {
        int n = state.list(key).size();
        if ("rows".equals(key)) return n == 0 ? "The TV has not shared its rows yet" : "show, hide and order";
        if ("hidden".equals(key)) return n == 0 ? "Nothing is hidden" : n + " hidden";
        return n == 0 ? "No game has its own quality" : n + " with their own";
    }

    private void saveList(String key, List<JsonObject> list) {
        JsonArray arr = new JsonArray();
        for (JsonObject o : list) arr.add(o);
        state.lists.add(key, arr);
    }

    private void rowsEditor(LinearLayout rows) {
        List<JsonObject> list = state.list("rows");
        for (int i = 0; i < list.size(); i++) {
            final int at = i;
            JsonObject row = list.get(i);
            boolean visible = row.has("visible") && row.get("visible").getAsBoolean();
            LinearLayout controls = new LinearLayout(this);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            controls.addView(moveButton("▲", at > 0, v -> moveRow(list, at, -1)));
            controls.addView(moveButton("▼", at < list.size() - 1, v -> moveRow(list, at, 1)));
            View toggle = KynthosBlocks.toggle(this, visible, on -> {
                row.addProperty("visible", on);
                sendRows(list);
            });
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(this, 10), KynthosBlocks.cqw(this, 6));
            tp.setMarginStart(KynthosBlocks.cqw(this, 2));
            controls.addView(toggle, tp);
            KynthosBlocks.row(this, rows, row.has("title") ? row.get("title").getAsString() : "Row", null, controls);
        }
    }

    private TextView moveButton(String glyph, boolean enabled, View.OnClickListener l) {
        TextView t = KynthosBlocks.text(this, glyph, 3.4f, enabled ? KynthosUi.TEXT : KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        t.setPadding(KynthosBlocks.cqw(this, 2.2f), KynthosBlocks.cqw(this, 1f), KynthosBlocks.cqw(this, 2.2f), KynthosBlocks.cqw(this, 1f));
        t.setAlpha(enabled ? 1f : 0.35f);
        if (enabled) t.setOnClickListener(l);
        return t;
    }

    private void moveRow(List<JsonObject> list, int at, int dir) {
        List<JsonObject> next = new ArrayList<>(list);
        JsonObject moved = next.remove(at);
        next.add(at + dir, moved);
        sendRows(next);
        draw();
    }

    /** Sends the whole new order and visibility; the TV applies it to its layout and backs it up. */
    private void sendRows(List<JsonObject> list) {
        JsonArray spec = new JsonArray();
        for (JsonObject o : list) {
            JsonObject j = new JsonObject();
            j.addProperty("id", o.get("id").getAsString());
            j.addProperty("visible", o.has("visible") && o.get("visible").getAsBoolean());
            spec.add(j);
        }
        JsonObject op = opOf("rows");
        op.add("rows", spec);
        saveList("rows", list);
        TvSettingsState.op(this, op, null, null);
    }

    private void hiddenList(LinearLayout rows) {
        List<JsonObject> list = state.list("hidden");
        for (JsonObject h : list) {
            String kind = h.get("kind").getAsString();
            TextView show = KynthosBlocks.button(this, "Show", false);
            show.setOnClickListener(x -> {
                JsonObject op = opOf("unhide");
                op.addProperty("kind", kind);
                op.addProperty("ref", h.get("ref").getAsString());
                List<JsonObject> rest = new ArrayList<>(list);
                rest.remove(h);
                saveList("hidden", rest);
                TvSettingsState.op(this, op, null, null);
                draw();
            });
            KynthosBlocks.row(this, rows, h.get("name").getAsString(), "game".equals(kind) ? "game" : "app", show);
        }
    }

    private void gameQualityList(LinearLayout rows) {
        List<JsonObject> list = state.list("pergame");
        String[] labels = {"Smooth", "Balanced", "Sharp", "Use default"};
        int[] kbps = {StreamQuality.SMOOTH_KBPS, StreamQuality.BALANCED_KBPS, GameQuality.SHARP_KBPS, 0};
        for (JsonObject g : list) {
            int now = g.has("kbps") ? g.get("kbps").getAsInt() : 0;
            int selected = -1;
            for (int i = 0; i < kbps.length; i++) if (kbps[i] == now) selected = i;
            // A speed that is none of the three presets is the game's own custom one, not "Use default" (audit A8).
            String sub = selected < 0 ? "Custom (" + Math.round(now / 1000f) + " Mb/s)" : null;
            KynthosBlocks.row(this, rows, g.get("name").getAsString(), sub, null);
            HorizontalScrollView scroll = new HorizontalScrollView(this);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.addView(KynthosBlocks.seg(this, labels, selected, i -> {
                JsonObject op = opOf("quality");
                op.addProperty("key", g.get("key").getAsString());
                op.addProperty("kbps", kbps[i]);
                List<JsonObject> next = new ArrayList<>(list);
                if (kbps[i] == 0) {
                    next.remove(g);
                } else {
                    g.addProperty("kbps", kbps[i]);
                }
                saveList("pergame", next);
                TvSettingsState.op(this, op, null, null);
                draw();
            }));
            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            lp.bottomMargin = KynthosBlocks.cqw(this, 3f);
            ((ViewGroup) rows.getChildAt(rows.getChildCount() - 1)).addView(scroll, lp);
        }
    }

    // ------------------------------------------------------------ choices, ranges, themes

    private void choiceRow(LinearLayout rows, TvSettings.Row r, String value) {
        String[] labels = new String[r.opts.length];
        for (int i = 0; i < labels.length; i++) labels[i] = r.opts[i][1];
        boolean custom = "tpl".equals(r.key) && ("custom".equals(value) || StudioLogic.isCustom(state.wall.layout, value));
        int selected = custom ? -1 : r.optionIndex(value);
        String sub = custom ? r.optionLabel("custom") + ": your wall was changed from its template" : r.sub;
        if ("sleep".equals(r.key) && !"0".equals(value) && state.sleepLeftMin() > 0) sub = state.sleepLeftMin() + " min left";
        KynthosBlocks.row(this, rows, r.label, sub, null);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(KynthosBlocks.seg(this, labels, selected, i -> pick(r, r.opts[i][0])));
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 3f);
        ViewGroup rowView = (ViewGroup) rows.getChildAt(rows.getChildCount() - 1);
        rowView.addView(scroll, lp);
        if ("quality".equals(r.key) && "CUSTOM".equals(value)) {
            TextView link = KynthosBlocks.button(this, "Stream settings", false);
            link.setOnClickListener(x -> StreamCustomActivity.open(this, StreamPlan.Network.TV, StreamPlan.Preset.OK));
            rowView.addView(link, KynthosUi.wrap());
        }
    }

    /** One tap on a choice. "Start from" asks first (audit A4); a photo wallpaper needs a photo (A12). */
    private void pick(TvSettings.Row r, String value) {
        if ("tpl".equals(r.key)) {
            String name = r.optionLabel(value);
            KynthosBlocks.confirm(this, "Start from " + name + "?",
                    "Your wall on the TV is replaced by the " + name + " layout. Open the Wall Studio first if you want to keep yours.",
                    "Cancel", "Replace", () -> change(r.key, value, "Undo", this::undoTemplate)).show();
            return;
        }
        if ("wp".equals(r.key) && "photo".equals(value) && !state.hasWallpaperPhoto()) {
            KynthosBlocks.toast(this, "Choose a photo first, in Wallpaper.", NoticeLogic.Kind.WAITING, "Open", () ->
                    startActivity(OnlyTvEntryActivity.intent(this, OnlyTvRules.Entry.WALLPAPER)));
            return;
        }
        change(r.key, value);
        draw();
    }

    private void rangeRow(LinearLayout rows, TvSettings.Row r, String value) {
        int cur;
        try {
            cur = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            cur = r.min;
        }
        TextView val = KynthosBlocks.value(this, cur + r.unit);
        KynthosBlocks.row(this, rows, r.label, r.sub, val);
        SeekBar bar = new SeekBar(this);
        bar.setMax((r.max - r.min) / r.step);
        bar.setProgress(Math.round((cur - r.min) / (float) r.step));
        bar.getProgressDrawable().setTint(KynthosUi.ACCENT);
        bar.getThumb().setTint(KynthosUi.ACCENT);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                val.setText((r.min + p * r.step) + r.unit);
            }

            @Override public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                change(r.key, Integer.toString(r.min + s.getProgress() * r.step));
            }
        });
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 2f);
        ((ViewGroup) rows.getChildAt(rows.getChildCount() - 1)).addView(bar, lp);
    }

    private void themeRow(LinearLayout rows, TvSettings.Row r, String value) {
        KynthosBlocks.row(this, rows, r.label, r.sub, null);
        LinearLayout sw = new LinearLayout(this);
        int size = KynthosBlocks.cqw(this, 7.4f);
        for (KynthosLook.Theme t : KynthosLook.THEMES) {
            View dot = new View(this);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(t.accent);
            if (t.key.equals(value)) d.setStroke(Math.max(3, KynthosBlocks.cqw(this, 0.6f)), Color.WHITE);
            dot.setBackground(d);
            dot.setContentDescription(t.name);
            dot.setOnClickListener(x -> {
                change("theme", t.key);
                draw();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.rightMargin = KynthosBlocks.cqw(this, 2f);
            sw.addView(dot, lp);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(sw);
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 3f);
        ((ViewGroup) rows.getChildAt(rows.getChildCount() - 1)).addView(scroll, lp);
    }

    private void studioRow(LinearLayout rows, TvSettings.Row r) {
        KynthosBlocks.row(this, rows, r.label, r.sub, KynthosBlocks.value(this, "›")).setOnClickListener(x -> WallStudioActivity.open(this));
        mini = new StudioMini(this, thumbs);
        mini.show(state, live);
        mini.setOnClickListener(x -> WallStudioActivity.open(this));
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 3f);
        ((ViewGroup) rows.getChildAt(rows.getChildCount() - 1)).addView(mini, lp);
    }
}
