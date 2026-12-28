package app.kynthos.home;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.graphics.Color;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.gson.JsonPrimitive;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The Wall Studio's content pickers (round 67, prototype round-67-studio-pickers-notices.html): every widget that
 * shows something of the family's picks it by what it is, with a picture or the words, and can make a new one right
 * there. One photo and Slideshow (album thumbnails, "Add from this phone"), Sketch (thumbnails, "Draw a new one"),
 * Sticky note (by text, "+ New note", "Edit text"), Reminder (next upcoming or one date, "+ New date", hide past),
 * Game spotlight and the Look tab's backgrounds (covers with names, or "Last played").
 */
final class StudioPickers {
    private static final int COLUMNS = 3;

    private final StudioHost host;
    private final StudioControls ui;
    private final Activity a;
    private final List<Runnable> refreshers = new ArrayList<>();
    private final Set<String> choosing = new HashSet<>();
    /** Which inline form is open ("note-new:w3", "note-edit:w3", "date-new:w5") or null. */
    private String openForm;
    private int pickedYear, pickedMonth, pickedDay;
    /** Where "Manage album" is open (a widget id, or {@link #LOOK}); null when it is closed (round 68). */
    private String managing;
    static final String LOOK = "look";
    private static final String MANAGE_HINT = "Tap X to delete a photo from the TV. Widgets showing it move to the next photo.";

    StudioPickers(StudioHost host, StudioControls ui) {
        this.host = host;
        this.ui = ui;
        this.a = host.activity();
        Calendar tomorrow = Calendar.getInstance();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        pickedYear = tomorrow.get(Calendar.YEAR);
        pickedMonth = tomorrow.get(Calendar.MONTH) + 1;
        pickedDay = tomorrow.get(Calendar.DAY_OF_MONTH);
    }

    /** What the panel is about now (a widget id, {@link #LOOK}, or ""): leaving it ends manage mode. */
    void scope(String key) {
        if (managing != null && !managing.equals(key)) managing = null;
    }

    /** The panel is drawn again: forget the pictures the old views waited for. */
    void reset() {
        refreshers.clear();
    }

    /** Puts every thumbnail that has arrived into its tile (called when the thumbnail loader reports something). */
    void refreshThumbs() {
        for (Runnable r : refreshers) r.run();
    }

    private StudioSnapshot snap() {
        return host.state().snap;
    }

    private DateFormat shortDate() {
        return DateFormat.getDateInstance(DateFormat.MEDIUM);
    }

    // ------------------------------------------------------------ tiles

    private StudioTile photoTile(StudioSnapshot.Photo p, boolean on, View.OnClickListener l) {
        String caption = p.by + (p.at > 0 ? " · " + shortDate().format(new Date(p.at)) : "");
        StudioTile t = new StudioTile(a, StudioTile.PHOTO, caption, on, false);
        t.setFallback(p.at > 0 ? shortDate().format(new Date(p.at)) : "Photo");
        t.setContentDescription("Photo " + p.ref + (on ? ", chosen" : ""));
        t.setOnClickListener(l);
        refreshers.add(() -> t.setBitmap(host.thumbs().album(p.ref, p.at)));
        t.setBitmap(host.thumbs().album(p.ref, p.at));
        return t;
    }

    private StudioTile addTile(String text, float aspect, View.OnClickListener l) {
        StudioTile t = new StudioTile(a, aspect, "+\n" + text, false, true);
        t.setContentDescription(text);
        t.setOnClickListener(l);
        return t;
    }

    private StudioTile gameTile(StudioSnapshot.Game g, boolean on, View.OnClickListener l) {
        StudioTile t = new StudioTile(a, StudioTile.COVER, g.title, on, false);
        t.setContentDescription(g.title + (on ? ", chosen" : ""));
        t.setOnClickListener(l);
        refreshers.add(() -> t.setBitmap(host.thumbs().game(g.key, "portrait")));
        t.setBitmap(host.thumbs().game(g.key, "portrait"));
        return t;
    }

    /** The games to pick from: the TV's list, else the games the phone saw in the PC's library. */
    private List<StudioSnapshot.Game> games() {
        if (!snap().games.isEmpty()) return snap().games;
        List<StudioSnapshot.Game> out = new ArrayList<>();
        try {
            List<KynthosApi.LibraryEntry> lib = PcMemory.savedLibrary(a);
            if (lib != null) {
                for (KynthosApi.LibraryEntry e : lib) {
                    if (e.game_key != null && out.size() < 40) {
                        out.add(new StudioSnapshot.Game(e.game_key, e.title == null ? e.game_key : e.title, ""));
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // No saved library: the picker offers "Last played" only.
        }
        return out;
    }

    // ------------------------------------------------------------ photos

    void photoPicker(LinearLayout into, KynthosLayout.Widget w) {
        List<String> refs = refs();
        String cur = StudioLogic.photoRef(w, refs);
        into.addView(ui.label("Photo · " + snap().album.size() + " in the album"));
        albumGrid(into, w.id, p -> p.ref.equals(cur), p -> host.edit(w.with("ref", new JsonPrimitive(p.ref))), w.id, 0);
        into.addView(ui.label("Frame"));
        into.addView(ui.seg(w, "frame", new String[][]{{"polaroid", "Polaroid"}, {"bare", "None"}}, "polaroid", host::edit));
    }

    private List<String> refs() {
        List<String> refs = new ArrayList<>();
        for (StudioSnapshot.Photo p : snap().album) refs.add(p.ref);
        return refs;
    }

    void slidesPicker(LinearLayout into, KynthosLayout.Widget w) {
        into.addView(ui.label("Pictures"));
        into.addView(ui.seg(w, "src", new String[][]{{"album", "Album"}, {"games", "Game art"}}, "album", host::edit));
        if (!"games".equals(w.str("src", "album"))) {
            albumChoice(into, w);
        }
        into.addView(ui.label("Change every"));
        int cur = StudioLogic.everyIndex(w.num("every", StudioLogic.DEFAULT_EVERY));
        StudioControls.FlowRow row = ui.flow();
        for (int i = 0; i < StudioLogic.EVERY_SECONDS.length; i++) {
            final int seconds = StudioLogic.EVERY_SECONDS[i];
            row.addView(ui.chip(StudioLogic.EVERY_LABELS[i], i == cur, null,
                    v -> host.edit(w.with("every", new JsonPrimitive(seconds)))));
        }
        into.addView(row);
        into.addView(ui.label("Transition"));
        into.addView(ui.seg(w, "trans", new String[][]{{"fade", "Fade"}, {"zoom", "Slow zoom"}}, "fade", host::edit));
        into.addView(ui.label("Fit"));
        into.addView(ui.seg(w, "fit", new String[][]{{"fill", "Fill"}, {"fit", "Fit"}}, "fill", host::edit));
    }

    private void albumChoice(LinearLayout into, KynthosLayout.Widget w) {
        com.google.gson.JsonElement pick = w.extra.get("pick");
        boolean hasPick = pick != null && pick.isJsonArray() && pick.getAsJsonArray().size() > 0;
        boolean choose = hasPick || choosing.contains(w.id);
        into.addView(ui.label("Which photos"));
        StudioControls.FlowRow modes = ui.flow();
        modes.addView(ui.chip("Whole album (" + snap().album.size() + ")", !choose, null, v -> {
            choosing.remove(w.id);
            host.edit(w.with("pick", new com.google.gson.JsonArray()));
        }));
        modes.addView(ui.chip("Choose…", choose, null, v -> {
            choosing.add(w.id);
            host.redrawPanel();
        }));
        into.addView(modes);
        if (!choose) return;
        albumGrid(into, w.id, p -> StudioLogic.slideRefs(pick, refs()).contains(p.ref) && hasPick,
                p -> host.edit(w.with("pick", StudioLogic.togglePick(pick, p.ref))), w.id, 8);
    }

    /**
     * The album's thumbnails (round 68): the "Manage album" link above them, and in manage mode a round X on each
     * photo, no "Add from this phone", no picking, and a one-line hint below.
     */
    private void albumGrid(LinearLayout into, String scope, java.util.function.Predicate<StudioSnapshot.Photo> chosen,
                           java.util.function.Consumer<StudioSnapshot.Photo> pick, String addFor, int gapDp) {
        if (snap().album.isEmpty() && scope.equals(managing)) managing = null;
        boolean manage = scope.equals(managing);
        if (!snap().album.isEmpty()) into.addView(manageLink(scope, manage));
        List<View> tiles = new ArrayList<>();
        for (StudioSnapshot.Photo p : snap().album) {
            StudioTile t = photoTile(p, !manage && chosen.test(p), v -> pick.accept(p));
            if (manage) t.markForDelete(() -> host.deletePhoto(p.ref), "Delete photo " + p.ref);
            tiles.add(t);
        }
        if (!manage) tiles.add(addTile("Add from this phone", StudioTile.PHOTO, v -> host.addPhotoFor(addFor)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = ui.dp(gapDp);
        into.addView(ui.grid(tiles, COLUMNS), lp);
        if (manage) into.addView(KynthosUi.tiny(a, MANAGE_HINT));
    }

    /** The small text link at the top right of the thumbnails. */
    private View manageLink(String scope, boolean manage) {
        TextView link = KynthosUi.text(a, manage ? "Done managing" : "Manage album", 12, 0xFFFF8AA3, KynthosUi.Weight.REGULAR, 1);
        link.setPaintFlags(link.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        link.setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(6));
        link.setOnClickListener(v -> {
            managing = manage ? null : scope;
            host.redrawPanel();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = android.view.Gravity.END;
        link.setLayoutParams(lp);
        return link;
    }

    /** A thin divider and a bin at the end of a note or date line (round 68); the line itself keeps its own tap. */
    private void addBin(LinearLayout row, String description, Runnable delete) {
        View divider = new View(a);
        divider.setBackgroundColor(KynthosBlocks.LINE);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(Math.max(1, ui.dp(1)), ui.dp(20));
        dp.leftMargin = ui.dp(6);
        row.addView(divider, dp);
        android.widget.ImageView bin = new android.widget.ImageView(a);
        bin.setImageResource(app.kynthos.stream.R.drawable.ic_kynthos_bin);
        bin.setImageTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_pressed}, {}}, new int[]{KynthosUi.ACCENT, KynthosUi.MUTED}));
        bin.setPadding(ui.dp(8), ui.dp(6), ui.dp(2), ui.dp(6));
        bin.setContentDescription(description);
        bin.setOnClickListener(v -> delete.run());
        row.addView(bin, new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)));
    }

    // ------------------------------------------------------------ sketches

    /** What a sketch tile says when its picture is missing: its date, else its name. */
    private String sketchLabel(StudioSnapshot.Sketch s) {
        if (s.at > 0) return shortDate().format(new Date(s.at));
        return s.name.isEmpty() ? "Sketch" : s.name;
    }

    void sketchPicker(LinearLayout into, KynthosLayout.Widget w) {
        List<StudioSnapshot.Sketch> all = snap().sketches;
        into.addView(ui.label("Sketch · " + all.size() + " saved"));
        List<String> ids = new ArrayList<>();
        for (StudioSnapshot.Sketch s : all) ids.add(s.id);
        String cur = StudioLogic.sketchId(w, ids);
        List<View> tiles = new ArrayList<>();
        for (StudioSnapshot.Sketch s : all) {
            boolean on = s.id.equals(cur);
            StudioTile t = new StudioTile(a, StudioTile.PHOTO, s.name.isEmpty() ? "Sketch" : s.name, on, false);
            t.setFallback(sketchLabel(s));
            t.setContentDescription("Sketch " + s.name + (on ? ", chosen" : ""));
            t.setOnClickListener(v -> host.edit(w.with("sk", new JsonPrimitive(s.id))));
            refreshers.add(() -> t.setBitmap(host.thumbs().sketch(s.id, s.at)));
            t.setBitmap(host.thumbs().sketch(s.id, s.at));
            tiles.add(t);
        }
        tiles.add(addTile("Draw a new one", StudioTile.PHOTO, v -> host.drawSketchFor(w.id)));
        into.addView(ui.grid(tiles, COLUMNS));
        if (all.isEmpty()) {
            into.addView(KynthosUi.tiny(a, "The TV has not shared its sketches yet. Draw one, or open the TV first."));
        }
    }

    // ------------------------------------------------------------ notes

    void notePicker(LinearLayout into, KynthosLayout.Widget w) {
        into.addView(ui.label("Which note"));
        com.google.gson.JsonElement idEl = w.extra.get("noteId");
        long cur = idEl != null && idEl.isJsonPrimitive() && idEl.getAsJsonPrimitive().isNumber() ? idEl.getAsLong() : -1;
        if (cur < 0 && !snap().notes.isEmpty()) {
            int legacy = Math.floorMod(w.num("note", 0), snap().notes.size());
            cur = snap().notes.get(legacy).id;
        }
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        for (KynthosWall.Note n : snap().notes) list.addView(noteRow(w, n, n.id == cur));
        if (snap().notes.isEmpty()) list.addView(KynthosUi.tiny(a, "No notes on the wall yet."));
        into.addView(list);
        String form = openForm == null ? "" : openForm;
        boolean newOpen = form.equals("note-new:" + w.id), editOpen = form.equals("note-edit:" + w.id);
        if (newOpen || editOpen) {
            KynthosWall.Note editing = editOpen ? snap().note(cur) : null;
            noteForm(into, w, editing);
        } else {
            StudioControls.FlowRow actions = ui.flow();
            actions.addView(ui.chip("+ New note", false, null, v -> open("note-new:" + w.id)));
            if (cur >= 0 && snap().note(cur) != null) actions.addView(ui.chip("Edit text", false, null, v -> open("note-edit:" + w.id)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = ui.dp(8);
            into.addView(actions, lp);
        }
        into.addView(ui.label("Paper"));
        LinearLayout sw = new LinearLayout(a);
        for (String c : StudioInspector.TINTS) {
            sw.addView(ui.swatch(Color.parseColor(c), c.equals(w.str("tint", "#ffe58a")), v -> host.edit(w.with("tint", new JsonPrimitive(c)))));
        }
        into.addView(sw);
    }

    private View noteRow(KynthosLayout.Widget w, KynthosWall.Note n, boolean on) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        row.setBackground(KynthosBlocks.shape(on ? Color.argb(30, 255, 45, 85) : Color.argb(12, 255, 255, 255),
                on ? KynthosUi.ACCENT : KynthosBlocks.LINE, 2.4f, a));
        row.addView(KynthosUi.text(a, n.text, 12, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 2), new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(KynthosUi.text(a, n.by, 10, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1));
        addBin(row, "Delete this note", () -> host.deleteNote(n.id));
        row.setOnClickListener(v -> host.edit(w.with("noteId", new JsonPrimitive(n.id))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = ui.dp(5);
        row.setLayoutParams(lp);
        return row;
    }

    private void noteForm(LinearLayout into, KynthosLayout.Widget w, KynthosWall.Note editing) {
        EditText input = input(editing == null ? "Write a note for the TV" : "Edit the note", KynthosWall.NOTE_MAX);
        if (editing != null) input.setText(editing.text);
        into.addView(input, new LinearLayout.LayoutParams(-1, -2));
        StudioControls.FlowRow row = ui.flow();
        row.addView(ui.chip(editing == null ? "Pin it" : "Save", true, null, v -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) {
                host.notice("Write something first.", NoticeLogic.Kind.ERROR, null, null);
                return;
            }
            openForm = null;
            if (editing == null) host.createNoteFor(w.id, text);
            else host.editNote(editing.id, text);
            host.redrawPanel();
        }));
        row.addView(ui.chip("Cancel", false, null, v -> open(null)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = ui.dp(6);
        into.addView(row, lp);
    }

    private void open(String form) {
        openForm = form;
        host.redrawPanel();
    }

    EditText input(String hint, int max) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextColor(KynthosUi.TEXT);
        e.setHintTextColor(KynthosUi.MUTED);
        e.setTextSize(13);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(max)});
        e.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE, KynthosBlocks.LINE, 2, a));
        e.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        return e;
    }

    // ------------------------------------------------------------ dates

    void reminderPicker(LinearLayout into, KynthosLayout.Widget w) {
        com.google.gson.JsonElement rem = w.extra.get("rem");
        boolean next = rem == null || !rem.isJsonPrimitive() || !rem.getAsJsonPrimitive().isNumber();
        Calendar now = Calendar.getInstance();
        int y = now.get(Calendar.YEAR), m = now.get(Calendar.MONTH) + 1, d = now.get(Calendar.DAY_OF_MONTH);
        into.addView(ui.label("Show"));
        StudioControls.FlowRow modes = ui.flow();
        modes.addView(ui.chip("Next upcoming date", next, null, v -> host.edit(w.with("rem", new JsonPrimitive("next")))));
        modes.addView(ui.chip("One date", !next, null, v -> {
            List<KynthosWall.Reminder> all = sorted(y, m, d);
            if (!all.isEmpty()) host.edit(w.with("rem", new JsonPrimitive(all.get(0).id)));
        }));
        into.addView(modes);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        for (KynthosWall.Reminder r : sorted(y, m, d)) {
            boolean on = !next && rem.getAsLong() == r.id;
            list.addView(dateRow(w, r, on, StudioLogic.reminderSub(r, y, m, d)));
        }
        if (snap().reminders.isEmpty()) list.addView(KynthosUi.tiny(a, "No dates on the wall yet."));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = ui.dp(8);
        into.addView(list, lp);
        if (("date-new:" + w.id).equals(openForm)) {
            dateForm(into, w, !next);
        } else {
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-2, -2);
            ap.topMargin = ui.dp(4);
            into.addView(ui.chip("+ New date", false, null, v -> open("date-new:" + w.id)), ap);
        }
        into.addView(ui.label("Past dates"));
        boolean hide = StudioData.hidePast(w);
        StudioControls.FlowRow past = ui.flow();
        past.addView(ui.chip("Hide them", hide, null, v -> host.edit(w.with("hidePast", new JsonPrimitive(true)))));
        past.addView(ui.chip("Show them", !hide, null, v -> host.edit(w.with("hidePast", new JsonPrimitive(false)))));
        into.addView(past);
    }

    private List<KynthosWall.Reminder> sorted(int y, int m, int d) {
        List<KynthosWall.Reminder> all = new ArrayList<>(snap().reminders);
        all.sort((p, q) -> Integer.compare(Math.abs(KynthosWall.daysUntil(p, y, m, d)) + (KynthosWall.daysUntil(p, y, m, d) < 0 ? 100000 : 0),
                Math.abs(KynthosWall.daysUntil(q, y, m, d)) + (KynthosWall.daysUntil(q, y, m, d) < 0 ? 100000 : 0)));
        return all;
    }

    private View dateRow(KynthosLayout.Widget w, KynthosWall.Reminder r, boolean on, String sub) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        row.setBackground(KynthosBlocks.shape(on ? Color.argb(30, 255, 45, 85) : Color.argb(12, 255, 255, 255),
                on ? KynthosUi.ACCENT : KynthosBlocks.LINE, 2.4f, a));
        row.addView(KynthosUi.text(a, r.title, 12, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 2), new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(KynthosUi.text(a, sub, 10, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1));
        addBin(row, "Delete this date", () -> host.deleteDate(r.id));
        row.setOnClickListener(v -> host.edit(w.with("rem", new JsonPrimitive(r.id))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = ui.dp(5);
        row.setLayoutParams(lp);
        return row;
    }

    private void dateForm(LinearLayout into, KynthosLayout.Widget w, boolean pointAtIt) {
        EditText title = input("What is it? (Birthday dinner)", KynthosWall.TITLE_MAX);
        into.addView(title, new LinearLayout.LayoutParams(-1, -2));
        TextView when = KynthosUi.text(a, dateWords(), 13, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 1);
        when.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        when.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE, KynthosBlocks.LINE, 2, a));
        when.setOnClickListener(v -> new DatePickerDialog(a, (dp, yy, mm, dd) -> {
            pickedYear = yy;
            pickedMonth = mm + 1;
            pickedDay = dd;
            when.setText(dateWords());
        }, pickedYear, pickedMonth - 1, pickedDay).show());
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(-1, -2);
        wp.topMargin = ui.dp(6);
        into.addView(when, wp);
        StudioControls.FlowRow row = ui.flow();
        row.addView(ui.chip("Add date", true, null, v -> {
            String t = title.getText().toString().trim();
            if (t.isEmpty() || !KynthosWall.validDate(pickedYear, pickedMonth, pickedDay)) {
                host.notice("Add a name and a date.", NoticeLogic.Kind.ERROR, null, null);
                return;
            }
            openForm = null;
            host.createDateFor(w.id, pointAtIt, t, pickedYear, pickedMonth, pickedDay);
            host.redrawPanel();
        }));
        row.addView(ui.chip("Cancel", false, null, v -> open(null)));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = ui.dp(6);
        into.addView(row, rp);
    }

    private String dateWords() {
        Calendar c = Calendar.getInstance();
        c.set(pickedYear, pickedMonth - 1, pickedDay);
        return shortDate().format(c.getTime());
    }

    // ------------------------------------------------------------ games

    void spotPicker(LinearLayout into, KynthosLayout.Widget w) {
        String cur = w.str("game", "recent");
        into.addView(ui.label("Game"));
        into.addView(ui.chip("Last played", "recent".equals(cur), null, v -> host.edit(w.with("game", new JsonPrimitive("recent")))));
        gameGrid(into, cur, key -> host.edit(w.with("game", new JsonPrimitive(key))));
    }

    private void gameGrid(LinearLayout into, String chosenKey, java.util.function.Consumer<String> onPick) {
        List<View> tiles = new ArrayList<>();
        for (StudioSnapshot.Game g : games()) tiles.add(gameTile(g, g.key.equals(chosenKey), v -> onPick.accept(g.key)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = ui.dp(8);
        if (tiles.isEmpty()) {
            into.addView(KynthosUi.tiny(a, "No games to pick from yet. Turn the PC or the TV on."), lp);
            return;
        }
        into.addView(ui.grid(tiles, COLUMNS), lp);
    }

    // ------------------------------------------------------------ the Look tab

    void backgroundPickers(LinearLayout into, String bg) {
        if ("photo".equals(bg)) {
            into.addView(ui.label("Which photo"));
            String cur = host.bgPhoto().isEmpty() && !snap().album.isEmpty() ? snap().album.get(0).ref : host.bgPhoto();
            albumGrid(into, LOOK, p -> p.ref.equals(cur), p -> {
                host.setBackground(p.ref, host.bgGame());
                host.redrawPanel();
            }, null, 0);
        } else if ("game".equals(bg)) {
            into.addView(ui.label("Which game"));
            String cur = host.bgGame().isEmpty() ? "recent" : host.bgGame();
            into.addView(ui.chip("Last played", "recent".equals(cur), null, v -> {
                host.setBackground(host.bgPhoto(), "recent");
                host.redrawPanel();
            }));
            gameGrid(into, cur, key -> {
                host.setBackground(host.bgPhoto(), key);
                host.redrawPanel();
            });
        }
    }
}
