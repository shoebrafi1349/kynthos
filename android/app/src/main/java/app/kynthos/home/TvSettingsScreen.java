package app.kynthos.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The TV's Settings (round 65): sections down the left, every row of the focused section on the right, values
 * changed in place. Left and Right change a choice, a slider, the theme or the fonts; OK flips a switch or runs an
 * action; Up and Down move between rows; Back goes from the rows to the sections and then leaves. Never more than
 * section and row: no row opens another screen of its own. The Rows row is inline: each home row is a line here, OK
 * hides or shows it and Left or Right moves it. The screen draws itself from {@link TvSettings#SECTIONS}, so it
 * always matches the phone's page.
 *
 * <p>Round 67: the lists have no summary row of their own any more (their lines sit under a small caption), the theme
 * names itself next to its dots, OK on Wall layout shows a QR code and a short guide to the Wall Studio on the phone,
 * and "Start from" asks before it replaces the layout ({@link Overlay#CONFIRM}).
 */
final class TvSettingsScreen {
    /** One line of an inline list (a home row, a hidden app or game, a game with its own quality). */
    static final class Line {
        final String title;
        final String value;
        /** Draw the value as an on/off pill ({@link #on} says which), otherwise as text. */
        final boolean pill;
        final boolean on;
        /** Show the left and right arrows around the value. */
        final boolean arrows;

        Line(String title, String value, boolean pill, boolean on, boolean arrows) {
            this.title = title;
            this.value = value;
            this.pill = pill;
            this.on = on;
            this.arrows = arrows;
        }
    }

    /** What only the launcher knows. */
    interface Actions {
        /** The text at the right of an INFO, ACTION, STUDIO or LIST row. */
        String value(TvSettings.Row row);

        /** OK on an INFO or ACTION row (and on the screensaver switch when Android still needs a step). */
        void run(TvSettings.Row row);

        /** The lines of the inline list {@code key} ("rows", "hidden" or "pergame"). */
        List<Line> lines(String key);

        /** OK on line {@code index} of a list. */
        void lineOk(String key, int index);

        /** Left (-1) or Right (+1) on line {@code index} of a list. */
        void lineMove(String key, int index, int dir);
    }

    /** The two boxes drawn over the rows. */
    enum Overlay { NONE, QR, CONFIRM }

    /** The deep link the QR code holds: the phone opens the Wall Studio for this TV. */
    static final String STUDIO_LINK = "kynthos://tv/wall";

    private static final int VISIBLE_ROWS = 7;

    private final Activity activity;
    private final TvUi ui;
    private final FrameLayout host;
    private final Actions actions;
    private View root;
    private int section;
    /** -1 while the focus is in the section list. */
    private int line = -1;
    private Overlay overlay = Overlay.NONE;
    /** The template "Start from" is about to put in (while {@link Overlay#CONFIRM} is up). */
    private String pendingTemplate;
    /** 0 = Keep my wall, 1 = Replace; the prototype opens on Replace. */
    private int confirmFocus = 1;

    TvSettingsScreen(Activity activity, TvUi ui, FrameLayout host, Actions actions) {
        this.activity = activity;
        this.ui = ui;
        this.host = host;
        this.actions = actions;
    }

    boolean isOpen() {
        return root != null && root.getParent() == host && host.getVisibility() == View.VISIBLE;
    }

    /** One entry of the right column: a schema row, one line of an inline list, or a caption above a list. */
    private static final class Entry {
        final TvSettings.Row row;
        final int item;
        final Line line;
        /** Non-null for a caption or a hint: drawn small, never focused. */
        final String caption;
        final boolean hint;

        Entry(TvSettings.Row row, int item, Line line, String caption, boolean hint) {
            this.row = row;
            this.item = item;
            this.line = line;
            this.caption = caption;
            this.hint = hint;
        }

        boolean isItem() {
            return item >= 0;
        }

        boolean focusable() {
            return caption == null;
        }
    }

    /** The small heading over an inline list, or null when the section's own heading is enough. */
    static String captionFor(String listKey) {
        switch (listKey) {
            case "hidden": return "Hidden apps and games";
            case "pergame": return "Quality for one game";
            default: return null;
        }
    }

    /** What an empty inline list says. */
    static String emptyTextFor(String listKey) {
        switch (listKey) {
            case "hidden": return "Nothing is hidden";
            case "pergame": return "Every game uses the stream quality above";
            default: return null;
        }
    }

    private List<Entry> entries(int sectionIndex) {
        List<Entry> out = new ArrayList<>();
        for (TvSettings.Row r : TvSettings.SECTIONS.get(sectionIndex).rows) {
            if (r.type != TvSettings.Type.LIST) {
                out.add(new Entry(r, -1, null, null, false));
                continue;
            }
            // No summary row ("3 of 4 shown"): the lines themselves are the list.
            List<Line> lines = actions.lines(r.key);
            String cap = captionFor(r.key);
            if (cap != null) out.add(new Entry(r, -1, null, cap, false));
            String none = emptyTextFor(r.key);
            if (lines.isEmpty() && none != null) out.add(new Entry(r, -1, null, none, true));
            for (int i = 0; i < lines.size(); i++) out.add(new Entry(r, i, lines.get(i), null, false));
        }
        return out;
    }

    /** The first entry from {@code from} (inclusive) going {@code dir} that can take the focus, or -1. */
    private static int focusableFrom(List<Entry> es, int from, int dir) {
        for (int i = from; i >= 0 && i < es.size(); i += dir) if (es.get(i).focusable()) return i;
        return -1;
    }

    /** Opens on {@code sectionIndex}; the focus goes to the row with key {@code rowKey}, or the section list. */
    void show(int sectionIndex, String rowKey) {
        section = Math.max(0, Math.min(TvSettings.SECTIONS.size() - 1, sectionIndex));
        line = -1;
        overlay = Overlay.NONE;
        if (rowKey != null) {
            List<Entry> es = entries(section);
            for (int i = 0; i < es.size(); i++) if (es.get(i).focusable() && es.get(i).row.key.equals(rowKey)) line = i;
        }
        host.removeAllViews();
        host.setBackgroundColor(TvUi.PAGE);
        host.setVisibility(View.VISIBLE);
        KynthosLayers.of(host.getParent() instanceof FrameLayout ? (FrameLayout) host.getParent() : host).block(host);
        draw();
    }

    int section() {
        return section;
    }

    /** The key of the row that has the focus, or "" while the focus is in the section list. */
    String rowKey() {
        List<Entry> es = entries(section);
        return line < 0 || line >= es.size() ? "" : es.get(line).row.key;
    }

    void refresh() {
        if (isOpen()) draw();
    }

    /** Back: closes a box, or goes from a row to its section; false when the focus is already in the section list. */
    boolean onBack() {
        if (!isOpen()) return false;
        if (overlay != Overlay.NONE) {
            overlay = Overlay.NONE;
            draw();
            return true;
        }
        if (line < 0) return false;
        line = -1;
        draw();
        return true;
    }

    /** Every D-pad key while open; true when taken. */
    boolean onKey(KeyEvent e) {
        if (!isOpen()) return false;
        int code = e.getKeyCode();
        if (overlay != Overlay.NONE) return overlayEvent(e);
        boolean arrow = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (!arrow && !ok) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        int dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        if (overlay != Overlay.NONE) {
            overlayKey(ok, dir);
        } else if (line < 0) {
            sectionKey(code, ok);
        } else {
            rowKey(code, ok, dir);
        }
        return true;
    }

    /** What a key does while a box is up. */
    enum BoxKey { BACK, LEFT, RIGHT, OK, EAT, PASS }

    /** Every key of a remote or pad is taken by the box (none reaches the row underneath); only system keys pass. */
    static BoxKey boxKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_BUTTON_B:
                return BoxKey.BACK;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return BoxKey.LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return BoxKey.RIGHT;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                return BoxKey.OK;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_UP_LEFT:
            case KeyEvent.KEYCODE_DPAD_UP_RIGHT:
            case KeyEvent.KEYCODE_DPAD_DOWN_LEFT:
            case KeyEvent.KEYCODE_DPAD_DOWN_RIGHT:
            case KeyEvent.KEYCODE_TAB:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return BoxKey.EAT;
            default:
                return BoxKey.PASS;
        }
    }

    /** The focus after Left (-1) or Right (+1) on the two buttons: 0 = Keep my wall, 1 = Replace. */
    static int confirmFocusAfter(int focus, int dir) {
        return dir < 0 ? 0 : dir > 0 ? 1 : focus;
    }

    /** A key while a box is up; Back closes it ("Keep my wall" on the confirm box). */
    private boolean overlayEvent(KeyEvent e) {
        BoxKey k = boxKey(e.getKeyCode());
        if (k == BoxKey.PASS) return false;
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (k == BoxKey.BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) onBack();
            return true;
        }
        if (!down) return true;
        if (k == BoxKey.LEFT) overlayKey(false, -1);
        else if (k == BoxKey.RIGHT) overlayKey(false, 1);
        else if (k == BoxKey.OK && e.getRepeatCount() == 0) overlayKey(true, 0);
        return true;
    }

    private void overlayKey(boolean ok, int dir) {
        if (overlay == Overlay.QR) {
            if (ok) {
                overlay = Overlay.NONE;
                draw();
            }
            return;
        }
        if (dir != 0) {
            confirmFocus = confirmFocusAfter(confirmFocus, dir);
        } else if (ok) {
            String template = pendingTemplate;
            boolean replace = confirmFocus == 1;
            overlay = Overlay.NONE;
            pendingTemplate = null;
            if (replace && template != null) TvSettings.set(activity, "tpl", template);
        }
        draw();
    }

    private void sectionKey(int code, boolean ok) {
        int n = TvSettings.SECTIONS.size();
        if (code == KeyEvent.KEYCODE_DPAD_UP) section = Math.max(0, section - 1);
        else if (code == KeyEvent.KEYCODE_DPAD_DOWN) section = Math.min(n - 1, section + 1);
        else if (code == KeyEvent.KEYCODE_DPAD_RIGHT || ok) {
            int first = focusableFrom(entries(section), 0, 1);
            if (first >= 0) line = first;
        }
        draw();
    }

    private void rowKey(int code, boolean ok, int dir) {
        List<Entry> es = entries(section);
        int first = focusableFrom(es, 0, 1);
        if (first < 0) {
            line = -1;
            draw();
            return;
        }
        line = Math.max(0, Math.min(es.size() - 1, line));
        if (!es.get(line).focusable()) line = first;
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            int up = focusableFrom(es, line - 1, -1);
            if (up >= 0) line = up;
            draw();
            return;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            int down = focusableFrom(es, line + 1, 1);
            if (down >= 0) line = down;
            draw();
            return;
        }
        Entry en = es.get(line);
        if (en.isItem()) {
            if (ok) {
                actions.lineOk(en.row.key, en.item);
            } else {
                actions.lineMove(en.row.key, en.item, dir);
                if (en.row.key.equals("rows")) line = Math.max(0, Math.min(es.size() - 1, line + dir));
            }
            List<Entry> after = entries(section);
            line = Math.max(0, Math.min(after.size() - 1, line));
            if (!after.get(line).focusable()) {
                int near = focusableFrom(after, line, -1);
                line = near >= 0 ? near : Math.max(-1, focusableFrom(after, 0, 1));
            }
            draw();
            return;
        }
        change(en.row, ok, dir);
    }

    /** Applies Left, Right or OK to a schema row. */
    private void change(TvSettings.Row r, boolean ok, int dir) {
        switch (r.type) {
            case BOOL:
                if (ok && dir == 0 && "on".equals(r.key) && sawStepLeft()) {
                    // Android has not accepted Kynthos as the saver yet: OK explains the one step instead of flipping.
                    actions.run(r);
                    return;
                }
                TvSettings.set(activity, r.key, Boolean.toString(!"true".equals(TvSettings.get(activity, r.key))));
                break;
            case CHOICE:
            case RANGE:
            case THEME:
            case FONTS: {
                if (dir == 0) return;
                String now = TvSettings.get(activity, r.key);
                String next = TvSettings.stepFor(activity, r, now, dir);
                if (next.equals(now)) break;
                if ("tpl".equals(r.key)) {
                    // Replaces the whole layout: ask first (round 67).
                    pendingTemplate = next;
                    confirmFocus = 1;
                    overlay = Overlay.CONFIRM;
                    draw();
                    return;
                }
                TvSettings.set(activity, r.key, next);
                break;
            }
            case STUDIO:
                if (ok) {
                    overlay = Overlay.QR;
                    draw();
                    return;
                }
                break;
            default:
                if (ok) actions.run(r);
                break;
        }
        refresh();
    }

    /** True while the screensaver is wanted but Android has not taken Kynthos as its saver. */
    private boolean sawStepLeft() {
        return "true".equals(TvSettings.get(activity, "on")) && !ScreensaverSetup.isSet(activity);
    }

    // ------------------------------------------------------------ drawing

    private void draw() {
        host.removeAllViews();
        FrameLayout page = new FrameLayout(activity);
        page.setBackgroundColor(TvUi.PAGE);
        // The mountain landscape along the top (T37); the title stands on its line.
        View strip = new View(activity);
        strip.setBackground(new KynthosScene.Strip(TvUi.PAIR, KynthosScene.Time.DUSK, 0));
        page.addView(strip, new FrameLayout.LayoutParams(-1, ui.cq(7.4f)));
        String bodyFace = Fonts.load(activity).family("body");
        String titleFace = Fonts.load(activity).family("title");

        LinearLayout both = new LinearLayout(activity);
        both.setOrientation(LinearLayout.HORIZONTAL);
        both.setPadding(ui.cq(4f), ui.cq(4f), ui.cq(4f), ui.cq(4.6f));

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView h = ui.text("Settings", 2.9f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        h.setTypeface(Fonts.typeface(activity, titleFace, true));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.bottomMargin = ui.cq(1.2f);
        left.addView(h, hp);
        for (int i = 0; i < TvSettings.SECTIONS.size(); i++) {
            boolean cur = i == section;
            boolean focus = cur && line < 0 && overlay == Overlay.NONE;
            TextView t = ui.text(TvSettings.SECTIONS.get(i).name, 1.75f, focus ? TvUi.DARK_TEXT : cur ? TvUi.ACCENT : TvUi.SOFT_TEXT,
                    KynthosUi.Weight.MEDIUM, 1);
            t.setTypeface(Fonts.typeface(activity, bodyFace, false));
            t.setPadding(ui.cq(1f), ui.cq(0.7f), ui.cq(1f), ui.cq(0.7f));
            t.setBackground(rounded(focus ? TvUi.TEXT : cur ? TvUi.CHOSEN : 0));
            final int at = i;
            t.setOnClickListener(v -> {
                section = at;
                line = -1;
                draw();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = ui.cq(0.35f);
            left.addView(t, lp);
        }
        both.addView(left, new LinearLayout.LayoutParams(ui.cq(24f), -2));

        LinearLayout right = new LinearLayout(activity);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -1, 1f);
        rp.leftMargin = ui.cq(3f);
        TextView cap = ui.text(TvSettings.SECTIONS.get(section).name, 1.75f, TvUi.ACCENT,
                KynthosUi.Weight.SEMIBOLD, 1);
        cap.setTypeface(Fonts.typeface(activity, titleFace, true));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.topMargin = ui.cq(4.6f);
        cp.bottomMargin = ui.cq(0.9f);
        right.addView(cap, cp);

        List<Entry> es = entries(section);
        if ("look".equals(TvSettings.SECTIONS.get(section).key)) {
            right.addView(lookPage(es, bodyFace, titleFace), new LinearLayout.LayoutParams(-1, -2));
        } else {
            LinearLayout card = card();
            int start = Math.max(0, Math.min(line - 3, es.size() - VISIBLE_ROWS));
            for (int i = start; i < Math.min(es.size(), start + VISIBLE_ROWS); i++) addEntry(card, es.get(i), i, i == start, bodyFace);
            right.addView(card, new LinearLayout.LayoutParams(-1, -2));
        }
        both.addView(right, rp);
        page.addView(both, new FrameLayout.LayoutParams(-1, -1));

        TextView foot = ui.text("◀︎ ▶︎ change     OK switch or open     Back leave", 1.1f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        fp.leftMargin = ui.cq(4f);
        fp.bottomMargin = ui.cq(1.6f);
        page.addView(foot, fp);
        TextView note = ui.text("Every setting is here. Wall layout and per-widget fonts open on your phone.", 1.1f,
                TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        np.rightMargin = ui.cq(4f);
        np.bottomMargin = ui.cq(1.6f);
        page.addView(note, np);

        if (overlay == Overlay.QR) page.addView(qrBox(bodyFace, titleFace), new FrameLayout.LayoutParams(-1, -1));
        if (overlay == Overlay.CONFIRM) page.addView(confirmBox(bodyFace, titleFace), new FrameLayout.LayoutParams(-1, -1));

        host.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root = page;
    }

    private View captionView(Entry en) {
        TextView t = en.hint
                ? ui.text(en.caption, 1.35f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1)
                : ui.text(en.caption, 1.25f, TvUi.ACCENT, KynthosUi.Weight.SEMIBOLD, 1);
        return t;
    }

    private LinearLayout.LayoutParams captionParams(Entry en) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = ui.cq(en.hint ? 0.6f : 0.9f);
        lp.leftMargin = ui.cq(1.3f);
        lp.bottomMargin = ui.cq(0.5f);
        return lp;
    }

    /** The rounded panel a group of rows sits in. */
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(activity);
        c.setOrientation(LinearLayout.VERTICAL);
        int pad = ui.cq(0.5f);
        c.setPadding(pad, pad, pad, pad);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(1.4f));
        d.setColor(TvUi.SURFACE);
        c.setBackground(d);
        return c;
    }

    private void addEntry(LinearLayout card, Entry en, int at, boolean first, String bodyFace) {
        if (!en.focusable()) {
            card.addView(captionView(en), captionParams(en));
            return;
        }
        if (!first) {
            View rule = new View(activity);
            rule.setBackgroundColor(0x14FFFFFF);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, Math.max(1, ui.cq(0.06f)));
            rp.setMargins(ui.cq(1.3f), 0, ui.cq(1.3f), 0);
            card.addView(rule, rp);
        }
        LinearLayout rowView = rowView(en, line == at && overlay == Overlay.NONE, bodyFace);
        card.addView(rowView, new LinearLayout.LayoutParams(-1, -2));
        rowView.setOnClickListener(v -> {
            line = at;
            if (en.isItem()) actions.lineOk(en.row.key, en.item);
            else change(en.row, true, 0);
            draw();
        });
    }

    // ------------------------------------------------------------ Look and fonts (T39)

    /** Left the colour pairs and the app icon as pictures, right the plain rows. Up and Down go through them in order. */
    private View lookPage(List<Entry> es, String bodyFace, String titleFace) {
        LinearLayout both = new LinearLayout(activity);
        LinearLayout pictures = new LinearLayout(activity);
        pictures.setOrientation(LinearLayout.VERTICAL);
        LinearLayout rows = card();
        boolean firstRow = true;
        for (int i = 0; i < es.size(); i++) {
            Entry en = es.get(i);
            boolean focused = line == i && overlay == Overlay.NONE;
            View v;
            if (en.row.key.equals("theme")) {
                v = coloursCard(en, focused, bodyFace, titleFace);
            } else if (en.row.key.equals("icon")) {
                v = iconCard(en, focused, bodyFace, titleFace);
            } else if (en.row.key.equals("iconColour")) {
                LinearLayout c = card();
                addEntry(c, en, i, true, bodyFace);
                v = c;
            } else {
                addEntry(rows, en, i, firstRow, bodyFace);
                firstRow = false;
                continue;
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            if (pictures.getChildCount() > 0) lp.topMargin = ui.cq(0.8f);
            pictures.addView(v, lp);
        }
        both.addView(pictures, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ui.cq(27f), -2);
        rp.leftMargin = ui.cq(1.4f);
        both.addView(rows, rp);
        return both;
    }

    /** A card with a title and one line about it; a white outline while the remote is on it. */
    private LinearLayout pictureCard(Entry en, boolean focused, String bodyFace, String titleFace) {
        LinearLayout c = card();
        c.setPadding(ui.cq(1.6f), ui.cq(0.8f), ui.cq(1.6f), ui.cq(0.8f));
        if (focused) ((GradientDrawable) c.getBackground()).setStroke(Math.max(2, ui.cq(0.26f)), TvUi.TEXT);
        LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = ui.text(en.row.label, 1.6f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        t.setTypeface(Fonts.typeface(activity, titleFace, true));
        head.addView(t);
        TextView s = ui.text(en.row.sub, 1.1f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        s.setTypeface(Fonts.typeface(activity, bodyFace, false));
        s.setPadding(ui.cq(1f), 0, 0, 0);
        head.addView(s);
        c.addView(head);
        return c;
    }

    private View coloursCard(Entry en, boolean focused, String bodyFace, String titleFace) {
        LinearLayout c = pictureCard(en, focused, bodyFace, titleFace);
        String now = TvSettings.get(activity, "theme");
        LinearLayout line = null;
        for (int i = 0; i < KynthosLook.THEMES.length; i++) {
            if (i % 4 == 0) {
                line = new LinearLayout(activity);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = ui.cq(0.7f);
                c.addView(line, lp);
            }
            KynthosLook.Theme t = KynthosLook.THEMES[i];
            View picture = new View(activity);
            picture.setBackground(new KynthosScene.Swatch(t.palette, ui.cq(0.7f)));
            line.addView(pick(picture, -1, ui.cq(3.3f), t.name, t.key.equals(now), bodyFace, "theme", t.key),
                    new LinearLayout.LayoutParams(0, -2, 1f));
        }
        return c;
    }

    private View iconCard(Entry en, boolean focused, String bodyFace, String titleFace) {
        LinearLayout c = pictureCard(en, focused, bodyFace, titleFace);
        String now = TvSettings.get(activity, "icon");
        String colour = TvSettings.get(activity, "iconColour");
        String key = "follow".equals(colour) ? TvSettings.get(activity, "theme") : KynthosPalettes.iconKey(false, colour);
        LinearLayout line = new LinearLayout(activity);
        for (String[] o : en.row.opts) {
            ImageView picture = new ImageView(activity);
            picture.setImageResource(KynthosLook.iconPicture(activity, key, o[0]));
            line.addView(pick(picture, ui.cq(4.2f), ui.cq(4.2f), o[1], o[0].equals(now), bodyFace, "icon", o[0]),
                    new LinearLayout.LayoutParams(0, -2, 1f));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = ui.cq(0.7f);
        c.addView(line, lp);
        return c;
    }

    /** One picture with its name; the chosen one has a white outline and a night-coloured ground. */
    private View pick(View picture, int w, int h, String name, boolean on, String bodyFace, String key, String value) {
        LinearLayout p = new LinearLayout(activity);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = ui.cq(0.55f);
        p.setPadding(pad, pad, pad, pad);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(1.1f));
        d.setColor(on ? TvUi.CHOSEN : 0);
        if (on) d.setStroke(Math.max(2, ui.cq(0.16f)), TvUi.TEXT);
        p.setBackground(d);
        p.addView(picture, new LinearLayout.LayoutParams(w, h));
        TextView t = ui.text(name, 1.05f, on ? TvUi.TEXT : TvUi.SOFT_TEXT, on ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR, 2);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Fonts.typeface(activity, bodyFace, false));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, -2);
        tp.topMargin = ui.cq(0.4f);
        p.addView(t, tp);
        p.setOnClickListener(v -> {
            TvSettings.set(activity, key, value);
            draw();
        });
        return p;
    }

    // ------------------------------------------------------------ the two boxes

    /** A dimmed full-screen layer that centres {@code box}. */
    private FrameLayout dimmed(View box) {
        FrameLayout layer = new FrameLayout(activity);
        layer.setBackgroundColor(TvUi.page(190));
        layer.addView(box, new FrameLayout.LayoutParams(ui.cq(62f), -2, Gravity.CENTER));
        return layer;
    }

    private GradientDrawable boxBackground() {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(ui.cq(1.3f));
        g.setColor(TvUi.SHEET);
        return g;
    }

    private TextView button(String label, boolean focused, String bodyFace) {
        TextView t = ui.text(label, 1.3f, focused ? TvUi.DARK_TEXT : TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        t.setTypeface(Fonts.typeface(activity, bodyFace, false));
        t.setPadding(ui.cq(2f), ui.cq(0.65f), ui.cq(2f), ui.cq(0.65f));
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(0.65f));
        d.setColor(focused ? TvUi.TEXT : 0x1AFFFFFF);
        t.setBackground(d);
        return t;
    }

    private View qrBox(String bodyFace, String titleFace) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(ui.cq(3f), ui.cq(2.2f), ui.cq(3f), ui.cq(2.2f));
        box.setBackground(boxBackground());

        int side = ui.cq(13.5f);
        FrameLayout qrFrame = new FrameLayout(activity);
        GradientDrawable white = new GradientDrawable();
        white.setCornerRadius(ui.cq(0.75f));
        white.setColor(Color.WHITE);
        qrFrame.setBackground(white);
        int pad = ui.cq(0.75f);
        qrFrame.setPadding(pad, pad, pad, pad);
        ImageView qr = new ImageView(activity);
        Bitmap bitmap = KynthosTv.qr(STUDIO_LINK, Math.max(64, side - 2 * pad));
        if (bitmap != null) qr.setImageBitmap(bitmap);
        qrFrame.addView(qr, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(side, side);
        qp.rightMargin = ui.cq(3f);
        box.addView(qrFrame, qp);

        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView title = ui.text("Lay out the wall on your phone", 2.0f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
        title.setTypeface(Fonts.typeface(activity, titleFace, true));
        text.addView(title);
        TextView how = ui.text("Scan this with your phone, or open Kynthos > TV > Screensaver on any paired phone.", 1.3f,
                TvUi.SOFT_TEXT, KynthosUi.Weight.REGULAR, 3);
        how.setTypeface(Fonts.typeface(activity, bodyFace, false));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.topMargin = ui.cq(0.8f);
        text.addView(how, hp);
        TextView what = ui.text("The code opens the Wall Studio for this TV.", 1.3f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        what.setTypeface(Fonts.typeface(activity, bodyFace, false));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(-2, -2);
        wp.topMargin = ui.cq(0.6f);
        text.addView(what, wp);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.topMargin = ui.cq(1.6f);
        text.addView(button("OK, got it", true, bodyFace), bp);
        box.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        return dimmed(box);
    }

    private View confirmBox(String bodyFace, String titleFace) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(ui.cq(3f), ui.cq(2.2f), ui.cq(3f), ui.cq(2.2f));
        box.setBackground(boxBackground());
        TvSettings.Row tpl = TvSettings.row("tpl");
        String name = pendingTemplate == null ? "" : tpl.optionLabel(pendingTemplate);
        TextView title = ui.text("Replace the wall with \"" + name + "\"?", 2.0f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
        title.setTypeface(Fonts.typeface(activity, titleFace, true));
        box.addView(title);
        int widgets = WallStore.load(activity).layout.widgets.size();
        TextView body = ui.text("Your current layout (" + widgets + (widgets == 1 ? " widget" : " widgets")
                + ") is replaced. You can bring it back from your phone with Undo in the Wall Studio for 10 minutes.",
                1.3f, TvUi.SOFT_TEXT, KynthosUi.Weight.REGULAR, 4);
        body.setTypeface(Fonts.typeface(activity, bodyFace, false));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.topMargin = ui.cq(0.8f);
        box.addView(body, bp);
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(-2, -2);
        first.rightMargin = ui.cq(1.4f);
        buttons.addView(button("Keep my wall", confirmFocus == 0, bodyFace), first);
        buttons.addView(button("Replace", confirmFocus == 1, bodyFace), new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams bt = new LinearLayout.LayoutParams(-2, -2);
        bt.topMargin = ui.cq(1.8f);
        box.addView(buttons, bt);
        return dimmed(box);
    }

    // ------------------------------------------------------------ rows

    private GradientDrawable rounded(int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(1f));
        d.setColor(fill);
        return d;
    }

    private LinearLayout rowView(Entry en, boolean focused, String bodyFace) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.cq(1.3f), ui.cq(0.7f), ui.cq(1.3f), ui.cq(0.7f));
        row.setBackground(rounded(focused ? TvUi.TEXT : 0));

        LinearLayout labels = new LinearLayout(activity);
        labels.setOrientation(LinearLayout.VERTICAL);
        String label = en.isItem() ? en.line.title : en.row.label;
        TextView l = ui.text(label, 1.6f, focused ? TvUi.DARK_TEXT : TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        // Round 67: the labels use the Title role of the Fonts page, as the phone's Fonts sample promises.
        l.setTypeface(Fonts.typeface(activity, Fonts.load(activity).family("title"), false));
        labels.addView(l);
        String sub = en.isItem() ? (en.row.key.equals("rows") ? "row" : null) : en.row.sub;
        if (sub != null && en.row.type != TvSettings.Type.INFO) {
            TextView s = ui.text(sub, 1.15f, focused ? 0xFF55535F : TvUi.MUTED, KynthosUi.Weight.REGULAR, 2);
            s.setTypeface(Fonts.typeface(activity, bodyFace, false));
            labels.addView(s);
        }
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(valueView(en, focused, bodyFace));
        return row;
    }

    private View valueView(Entry en, boolean focused, String bodyFace) {
        LinearLayout v = new LinearLayout(activity);
        v.setGravity(Gravity.CENTER_VERTICAL);
        if (en.isItem()) {
            if (en.line.pill) {
                v.addView(pill(en.line.value, en.line.on));
            } else {
                if (en.line.arrows) v.addView(arrow("◀︎", focused));
                v.addView(valueText(en.line.value, focused, bodyFace));
                if (en.line.arrows) v.addView(arrow("▶︎", focused));
            }
            return v;
        }
        TvSettings.Row r = en.row;
        String value = TvSettings.get(activity, r.key);
        switch (r.type) {
            case BOOL:
                if ("on".equals(r.key) && "true".equals(value) && !ScreensaverSetup.isSet(activity)) {
                    v.addView(pill("One step left", false));
                } else {
                    v.addView(pill("true".equals(value) ? "On" : "Off", "true".equals(value)));
                }
                break;
            case CHOICE: {
                v.addView(arrow("◀︎", focused));
                int left = "sleep".equals(r.key) ? TvSettings.sleepLeft(activity) : 0;
                String shown = left > 0 ? TvSettings.sleepLeftText(left) : r.optionLabel(value);
                v.addView(valueText(shown, focused, bodyFace));
                v.addView(arrow("▶︎", focused));
                break;
            }
            case RANGE:
                v.addView(arrow("◀︎", focused));
                v.addView(valueText(value + (r.unit == null ? "" : r.unit), focused, bodyFace));
                v.addView(arrow("▶︎", focused));
                break;
            case FONTS: {
                String[] p = Fonts.pairOf(value);
                v.addView(arrow("◀︎", focused));
                TextView t = valueText(p[3], focused, bodyFace);
                t.setTypeface(Fonts.typeface(activity, p[1], false));
                v.addView(t);
                v.addView(arrow("▶︎", focused));
                break;
            }
            case STUDIO:
                v.addView(valueText("On your phone ›", focused, bodyFace));
                break;
            default:
                v.addView(valueText(actions.value(r), focused, bodyFace));
                break;
        }
        return v;
    }

    private TextView valueText(String s, boolean focused, String bodyFace) {
        TextView t = ui.text(s == null ? "" : s, 1.5f, focused ? 0xFF3A3944 : TvUi.SOFT_TEXT, KynthosUi.Weight.REGULAR, 1);
        t.setTypeface(Fonts.typeface(activity, bodyFace, false));
        t.setPadding(ui.cq(0.5f), 0, ui.cq(0.5f), 0);
        return t;
    }

    private TextView arrow(String glyph, boolean focused) {
        TextView t = ui.text(glyph, 1.2f, TvUi.DARK_TEXT, KynthosUi.Weight.REGULAR, 1);
        t.setTypeface(Typeface.DEFAULT);
        t.setAlpha(focused ? 1f : 0f);
        return t;
    }

    private TextView pill(String s, boolean on) {
        TextView t = ui.text(s, 1.35f, on ? 0xFFC8F7DC : TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        t.setPadding(ui.cq(1f), ui.cq(0.25f), ui.cq(1f), ui.cq(0.25f));
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(0.7f));
        d.setColor(on ? 0xFF14553C : 0xFF4A4957);
        t.setBackground(d);
        return t;
    }
}
