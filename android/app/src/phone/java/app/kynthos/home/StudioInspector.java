package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.gson.JsonPrimitive;

/**
 * The Wall Studio's side panel (round 65, 67): the Add, Layers and Look tabs when nothing is selected, and the
 * inspector of the selected widget. Content that lives on the TV (photos, sketches, notes, dates, games) is chosen
 * by {@link StudioPickers}; the look of a widget (font, colour, tilt, see-through, shadow) and "Move and size"
 * are here. It draws into the panel it is given and asks {@link StudioHost} to change anything.
 */
final class StudioInspector {
    static final String[][] ALIGNS = {{"left", "Left"}, {"mid", "Centre"}, {"right", "Right"}};
    static final String[] COLORS = {"#ffffff", "accent", "#ffd9a8", "#9fd8ff", "#111111"};
    static final String[] TINTS = {"#ffe58a", "#ffb3c7", "#b6f0c8", "#cdb8ff"};
    static final String[][] BACKGROUNDS = {{"lamp", "Hour lamp"}, {"game", "Game art"}, {"photo", "Photo"},
            {"wash", "Colour wash"}, {"cover", "Song cover"}, {"black", "Black"}};

    private final StudioHost host;
    private final Activity a;
    private final LinearLayout panel;
    private final StudioControls ui;
    private final StudioPickers pickers;
    private String tab = "add";

    StudioInspector(StudioHost host, LinearLayout panel) {
        this.host = host;
        this.a = host.activity();
        this.panel = panel;
        this.ui = new StudioControls(a);
        this.pickers = new StudioPickers(host, ui);
    }

    void refreshThumbs() {
        pickers.refreshThumbs();
    }

    /** Draws the inspector of {@code selectedId}, or the tabs when it is null or gone. */
    void draw(String selectedId) {
        panel.removeAllViews();
        pickers.reset();
        KynthosLayout.Widget w = selectedId == null ? null : host.layout().find(selectedId);
        // "Manage album" ends when the inspector is left (Done, another widget, another tab).
        pickers.scope(w != null ? w.id : "bg".equals(tab) ? StudioPickers.LOOK : "");
        if (w != null) {
            inspector(w);
            return;
        }
        tabs();
        if ("add".equals(tab)) addTab();
        else if ("layers".equals(tab)) layersTab();
        else lookTab();
    }

    private void tabs() {
        LinearLayout tabs = new LinearLayout(a);
        String[][] names = {{"add", "Add"}, {"layers", "Layers"}, {"bg", "Look"}};
        for (String[] n : names) {
            boolean on = n[0].equals(tab);
            TextView t = KynthosUi.text(a, n[1], 12, on ? KynthosUi.TEXT : KynthosUi.MUTED, KynthosUi.Weight.MEDIUM, 1);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, ui.dp(7), 0, ui.dp(7));
            t.setBackground(KynthosBlocks.shape(on ? KynthosUi.SURFACE_2 : KynthosUi.SURFACE, on ? KynthosUi.ACCENT : 0, 2, a));
            t.setOnClickListener(v -> {
                tab = n[0];
                host.redrawPanel();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.rightMargin = ui.dp(4);
            tabs.addView(t, lp);
        }
        panel.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
    }

    // ------------------------------------------------------------ the tabs

    static String typeName(String type) {
        switch (type) {
            case "clock": return "Clock";
            case "date": return "Date";
            case "weather": return "Weather";
            case "np": return "Now playing";
            case "slides": return "Photo slideshow";
            case "photo": return "One photo";
            case "sketch": return "Sketch";
            case "note": return "Sticky note";
            case "reminder": return "Reminder";
            case "spot": return "Game spotlight";
            case "text": return "Text";
            default: return "PC status";
        }
    }

    static String typeSub(String type) {
        switch (type) {
            case "clock": return "time, 12 or 24 h";
            case "date": return "today's date";
            case "weather": return "temperature, UV, air";
            case "np": return "song on the TV";
            case "slides": return "album or game art";
            case "photo": return "from the album";
            case "sketch": return "from Draw";
            case "note": return "a family note";
            case "reminder": return "date with countdown";
            case "spot": return "art, logo, hours";
            case "text": return "anything you type";
            default: return "asleep or playing";
        }
    }

    private void addTab() {
        panel.addView(ui.label("Add to the wall"));
        LinearLayout grid = null;
        for (int i = 0; i < KynthosLayout.TYPES.size(); i++) {
            String type = KynthosLayout.TYPES.get(i);
            if (i % 2 == 0) {
                grid = new LinearLayout(a);
                panel.addView(grid, new LinearLayout.LayoutParams(-1, -2));
            }
            LinearLayout cell = new LinearLayout(a);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setPadding(ui.dp(9), ui.dp(9), ui.dp(9), ui.dp(9));
            cell.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE, KynthosBlocks.LINE, 2.4f, a));
            cell.addView(KynthosUi.text(a, typeName(type), 12, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
            cell.addView(KynthosUi.text(a, typeSub(type), 10, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2));
            cell.setOnClickListener(v -> add(type));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
            grid.addView(cell, lp);
        }
        panel.addView(KynthosUi.tiny(a, "Tap a widget on the canvas to select it. Drag to move, the white dot to resize."));
    }

    private void add(String type) {
        KynthosLayout next = host.layout().addCentered(type);
        if (next == host.layout()) {
            host.notice("The wall holds up to " + KynthosLayout.MAX_WIDGETS + " widgets.", NoticeLogic.Kind.ERROR, null, null);
            return;
        }
        KynthosLayout.Widget made = next.widgets.get(next.widgets.size() - 1);
        // A Text widget starts empty: no sample words on the TV (audit).
        if ("text".equals(type)) next = next.replace(made.with("text", new JsonPrimitive("")));
        host.select(made.id);
        host.edit(next);
    }

    private void layersTab() {
        panel.addView(ui.label("Layers"));
        KynthosLayout layout = host.layout();
        if (layout.widgets.isEmpty()) {
            panel.addView(KynthosUi.tiny(a, "Nothing on the wall yet."));
            return;
        }
        for (int i = layout.widgets.size() - 1; i >= 0; i--) {
            KynthosLayout.Widget w = layout.widgets.get(i);
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(8), ui.dp(9), ui.dp(8), ui.dp(9));
            row.addView(KynthosUi.text(a, typeName(w.type), 13, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 1), new LinearLayout.LayoutParams(0, -2, 1f));
            row.addView(KynthosUi.text(a, Math.round(w.w) + "×" + Math.round(w.h), 11, KynthosUi.MUTED, KynthosUi.Weight.MONO, 1));
            row.setOnClickListener(v -> host.select(w.id));
            panel.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void lookTab() {
        TvSettingsState state = host.state();
        KynthosLayout layout = host.layout();
        panel.addView(ui.label("Background"));
        StudioControls.FlowRow chips = ui.flow();
        for (String[] b : BACKGROUNDS) chips.addView(ui.chip(b[1], b[0].equals(layout.bg), null, v -> host.edit(layout.withBg(b[0]))));
        panel.addView(chips);
        pickers.backgroundPickers(panel, layout.bg);
        panel.addView(ui.label("Start from a template"));
        String style = state.get("tpl");
        boolean custom = "custom".equals(style) || StudioLogic.isCustom(state.wall.layout, style);
        StudioControls.FlowRow tpls = ui.flow();
        for (String[] t : TvSettings.row("tpl").opts) {
            tpls.addView(ui.chip(t[1], !custom && t[0].equals(style), null, v -> host.startFromTemplate(t[0])));
        }
        panel.addView(tpls);
        if (custom) panel.addView(KynthosUi.tiny(a, TvSettings.row("tpl").optionLabel("custom")
                + ": this wall was changed from its template."));
        if (state.snap.undoUntilMs > System.currentTimeMillis()) {
            LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(-2, -2);
            up.topMargin = ui.dp(6);
            panel.addView(ui.chip("Undo the last Start from", false, null, v -> host.undoTemplate()), up);
        }
        panel.addView(ui.label("Fonts for the whole TV"));
        StudioControls.FlowRow fonts = ui.flow();
        for (String[] p : Fonts.PAIRS) {
            fonts.addView(ui.chip(p[3], p[0].equals(state.get("pair")), p[1], v -> host.setTv("pair", p[0])));
        }
        panel.addView(fonts);
    }

    // ------------------------------------------------------------ the inspector

    private void inspector(KynthosLayout.Widget w) {
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(KynthosUi.text(a, typeName(w.type), 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1), new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(ui.chip("Done", false, null, v -> host.select(null)));
        panel.addView(head);
        content(w);
        look(w);
        panel.addView(ui.label("Move and size"));
        panel.addView(ui.nudge(w, host::edit));
        actions(w);
        panel.addView(KynthosUi.tiny(a, "Box: " + Math.round(w.x) + ", " + Math.round(w.y) + " · " + Math.round(w.w) + "×"
                + Math.round(w.h) + " (% of the screen)"));
    }

    private void content(KynthosLayout.Widget w) {
        String t = w.type;
        if ("clock".equals(t)) {
            panel.addView(ui.label("Style"));
            panel.addView(ui.seg(w, "style", new String[][]{{"plain", "Plain"}, {"outline", "Outline"}}, "plain", host::edit));
        }
        if (t.equals("clock") || t.equals("date") || t.equals("weather") || t.equals("text") || t.equals("pc")) {
            panel.addView(ui.label("Align"));
            panel.addView(ui.seg(w, "align", ALIGNS, "clock".equals(t) ? "right" : "left", host::edit));
        }
        if ("clock".equals(t)) panel.addView(KynthosUi.tiny(a, "12 or 24 h follows Home, 24-hour clock."));
        if ("text".equals(t)) textBox(w);
        if ("np".equals(t)) nowPlaying(w);
        if ("slides".equals(t)) pickers.slidesPicker(panel, w);
        if ("photo".equals(t)) pickers.photoPicker(panel, w);
        if ("sketch".equals(t)) pickers.sketchPicker(panel, w);
        if ("note".equals(t)) pickers.notePicker(panel, w);
        if ("reminder".equals(t)) pickers.reminderPicker(panel, w);
        if ("spot".equals(t)) pickers.spotPicker(panel, w);
    }

    private void nowPlaying(KynthosLayout.Widget w) {
        panel.addView(ui.label("Style"));
        panel.addView(ui.seg(w, "style", new String[][]{{"pill", "Pill"}, {"big", "Big cover"}}, "pill", host::edit));
        panel.addView(ui.label("Shows"));
        String[] song = host.live().song;
        String words = song == null ? "What is playing on the TV right now. Nothing is playing."
                : "What is playing on the TV right now: " + song[0] + (song[1] == null || song[1].isEmpty() ? "" : ", " + song[1]) + ".";
        panel.addView(KynthosUi.tiny(a, words));
    }

    private void look(KynthosLayout.Widget w) {
        String t = w.type;
        if (t.equals("photo") || t.equals("sketch") || t.equals("note") || t.equals("reminder")) {
            panel.addView(ui.label("Tilt"));
            panel.addView(ui.slider(-KynthosLayout.MAX_TILT, KynthosLayout.MAX_TILT, w.tilt, v -> host.edit(w.withTilt(v))));
        }
        if (!t.equals("slides") && !t.equals("photo") && !t.equals("sketch")) fontList(w);
        if (t.equals("clock") || t.equals("date") || t.equals("weather") || t.equals("text") || t.equals("pc")
                || t.equals("np") || t.equals("spot")) colors(w);
        panel.addView(ui.label("See-through"));
        panel.addView(ui.slider(KynthosLayout.MIN_OP, 100, w.op, v -> host.edit(w.withOp(v))));
    }

    private void actions(KynthosLayout.Widget w) {
        panel.addView(ui.label("Order"));
        StudioControls.FlowRow buttons = ui.flow();
        buttons.addView(ui.chip(w.shadow ? "Shadow on" : "Shadow off", false, null, v -> host.edit(w.withShadow(!w.shadow))));
        buttons.addView(ui.chip("To front", false, null, v -> host.edit(host.layout().reorder(w.id, true))));
        buttons.addView(ui.chip("To back", false, null, v -> host.edit(host.layout().reorder(w.id, false))));
        buttons.addView(ui.chip("Duplicate", false, null, v -> host.duplicate(w)));
        buttons.addView(ui.chip("Remove", false, null, v -> host.remove(w)));
        panel.addView(buttons);
    }

    private void textBox(KynthosLayout.Widget w) {
        panel.addView(ui.label("Text"));
        EditText e = pickers.input("Type what the TV should say", KynthosLayout.TEXT_MAX);
        e.setText(w.str("text", ""));
        e.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int x, int y, int z) {}
            @Override public void onTextChanged(CharSequence s, int x, int y, int z) {}

            @Override
            public void afterTextChanged(android.text.Editable s) {
                host.typed(w.id, s.toString());
            }
        });
        panel.addView(e, new LinearLayout.LayoutParams(-1, -2));
    }

    private void fontList(KynthosLayout.Widget w) {
        panel.addView(ui.label("Font"));
        StudioControls.FlowRow chips = ui.flow();
        String role = KynthosLayout.create("x", w.type, 0, 0, 10, 10, null).font;
        chips.addView(ui.chip("From the TV", w.font.equals(role), null, v -> host.edit(w.withFont(role))));
        for (String f : Fonts.FAMILIES) chips.addView(ui.chip(f, w.font.equals(f), f, v -> host.edit(w.withFont(f))));
        panel.addView(chips);
    }

    private void colors(KynthosLayout.Widget w) {
        panel.addView(ui.label("Colour"));
        LinearLayout sw = new LinearLayout(a);
        int accent = KynthosLook.theme(host.state().get("theme")).accent;
        for (String c : COLORS) {
            sw.addView(ui.swatch("accent".equals(c) ? accent : Color.parseColor(c), c.equals(w.color), v -> host.edit(w.withColor(c))));
        }
        panel.addView(sw);
    }
}
