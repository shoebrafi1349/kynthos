package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import androidx.core.content.res.ResourcesCompat;

import com.google.gson.JsonElement;
import app.kynthos.stream.R;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the phone's Wall Studio and the small previews draw behind a layout (round 65, 67): the real time, date and
 * theme, the TV's own fonts, and the TV's real pictures and values: album photos and sketches (thumbnails the TV
 * uploaded to the hub), game art (the PC's art routes), notes and dates the TV shared, the song playing and the PC's
 * status. Nothing is a sample: what is not known yet (a picture still loading, no weather shared) is simply not drawn.
 *
 * <p>The painter names content, not positions: "album:REF", "sketch:ID", "game:KEY", "spot:KEY:hero|logo|cover",
 * "bg:photo:REF", "bg:game:KEY" (the old index forms of layouts saved before round 67 still arrive and count into
 * the TV's lists).
 */
final class StudioData implements LayoutPainter.Data {
    private final Context context;
    private final StudioSnapshot snap;
    private final StudioLive live;
    private final StudioThumbs thumbs;
    private final boolean h24;
    private final Fonts.Choice fonts;
    private final int accent;
    private final Map<String, Drawable> icons = new HashMap<>();
    private final LayoutPainter painter = new LayoutPainter(this);

    StudioData(Context context, TvSettingsState state, StudioLive live, StudioThumbs thumbs) {
        this.context = context.getApplicationContext();
        this.snap = state.snap;
        this.live = live == null ? StudioLive.none() : live;
        this.thumbs = thumbs;
        this.h24 = state.on("h24");
        this.fonts = state.fonts();
        this.accent = KynthosLook.theme(state.get("theme")).accent;
    }

    /** Draws the background and every widget with the painter. */
    void paint(Canvas c, float w, float h, KynthosLayout layout) {
        painter.paint(c, w, h, layout);
    }

    // ------------------------------------------------------------ text

    @Override
    public String[] clock() {
        Calendar c = Calendar.getInstance();
        int h = c.get(Calendar.HOUR_OF_DAY), m = c.get(Calendar.MINUTE);
        String mm = (m < 10 ? "0" : "") + m;
        if (h24) return new String[]{(h < 10 ? "0" : "") + h + ":" + mm, ""};
        return new String[]{(h % 12 == 0 ? 12 : h % 12) + ":" + mm, h < 12 ? "am" : "pm"};
    }

    @Override
    public String dateLine() {
        return KynthosClock.dateLine(System.currentTimeMillis(), java.util.TimeZone.getDefault());
    }

    @Override
    public String[] weather() {
        return snap.weather.isEmpty() ? null : snap.weather.toArray(new String[0]);
    }

    @Override
    public String[] song() {
        return live.song;
    }

    @Override
    public String[] pcStatus() {
        return live.pc;
    }

    @Override
    public String noteText(int index) {
        if (snap.notes.isEmpty()) return "Pick a note";
        return snap.notes.get(Math.floorMod(index, snap.notes.size())).text;
    }

    @Override
    public String noteTextById(long id) {
        KynthosWall.Note n = snap.note(id);
        return n == null ? null : n.text;
    }

    @Override
    public String spotLine(int index) {
        return spotLineRef(Integer.toString(index));
    }

    @Override
    public String spotLineRef(String ref) {
        StudioSnapshot.Game g = gameFor(ref);
        return g == null || g.line.isEmpty() ? null : g.line;
    }

    @Override
    public String spotTitle(String ref) {
        StudioSnapshot.Game g = gameFor(ref);
        return g == null ? null : g.title;
    }

    @Override
    public String[] reminder() {
        return reminder("next", true);
    }

    @Override
    public String[] reminder(String rem, boolean hidePast) {
        Calendar now = Calendar.getInstance();
        int y = now.get(Calendar.YEAR), m = now.get(Calendar.MONTH) + 1, d = now.get(Calendar.DAY_OF_MONTH);
        JsonElement which = new com.google.gson.JsonPrimitive("next");
        try {
            if (rem != null && !"next".equals(rem)) which = new com.google.gson.JsonPrimitive(Long.parseLong(rem));
        } catch (NumberFormatException e) {
            // Anything else means the next date.
        }
        return StudioLogic.reminderWords(StudioLogic.pickReminder(snap.reminders, which, hidePast, y, m, d), y, m, d);
    }

    /** Past dates hide unless the widget says otherwise. */
    static boolean hidePast(KynthosLayout.Widget w) {
        JsonElement e = w.extra.get("hidePast");
        return e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean() || e.getAsBoolean();
    }

    // ------------------------------------------------------------ pictures

    @Override
    public String[] slideKeys(String src, List<String> pick) {
        List<String> keys = new ArrayList<>();
        if ("games".equals(src)) {
            for (StudioSnapshot.Game g : snap.games) keys.add("game:" + g.key);
        } else {
            List<String> refs = new ArrayList<>();
            for (StudioSnapshot.Photo p : snap.album) refs.add(p.ref);
            com.google.gson.JsonArray picked = new com.google.gson.JsonArray();
            for (String r : pick) picked.add(r);
            for (String r : StudioLogic.slideRefs(picked, refs)) keys.add("album:" + r);
        }
        return keys.toArray(new String[0]);
    }

    @Override
    public Bitmap image(String key) {
        if (key == null) return null;
        String[] part = key.split(":", 3);
        String kind = part[0];
        String ref = part.length > 1 ? part[1] : "";
        switch (kind) {
            case "bg": return background(ref, part.length > 2 ? part[2] : "");
            case "album": return albumThumb(photoRef(ref));
            case "sketch": return sketch(ref);
            case "game": return heroOf(gameFor(ref));
            case "spot": {
                StudioSnapshot.Game g = gameFor(ref);
                String shape = part.length > 2 ? part[2] : "hero";
                return g == null ? null : thumbs.game(g.key, "cover".equals(shape) ? "portrait" : shape);
            }
            default: return null;
        }
    }

    private Bitmap background(String kind, String ref) {
        if ("photo".equals(kind)) return albumThumb(ref.isEmpty() ? photoRef("0") : ref);
        if ("game".equals(kind)) return heroOf(ref.isEmpty() ? gameFor("0") : gameFor(ref));
        return null;
    }

    private Bitmap heroOf(StudioSnapshot.Game g) {
        return g == null ? null : thumbs.game(g.key, "hero");
    }

    /** An album ref from the painter's key: the ref itself, or an old list position. */
    private String photoRef(String ref) {
        if (isIndex(ref)) {
            int i = Integer.parseInt(ref);
            return i < snap.album.size() ? snap.album.get(i).ref : "";
        }
        return ref;
    }

    private Bitmap albumThumb(String ref) {
        StudioSnapshot.Photo p = snap.photo(ref);
        return p == null ? null : thumbs.album(p.ref, p.at);
    }

    private Bitmap sketch(String id) {
        StudioSnapshot.Sketch s;
        if (isIndex(id)) {
            int i = Integer.parseInt(id);
            s = i < snap.sketches.size() ? snap.sketches.get(i) : null;
        } else {
            s = snap.sketch(id);
        }
        return s == null ? null : thumbs.sketch(s.id, s.at);
    }

    /** A game by its key, "recent" (the first the TV lists) or an old list position. */
    private StudioSnapshot.Game gameFor(String ref) {
        if (snap.games.isEmpty() || ref == null) return null;
        if (isIndex(ref)) return snap.games.get(Math.min(Integer.parseInt(ref), snap.games.size() - 1));
        if ("recent".equals(ref)) return snap.games.get(0);
        return snap.game(ref);
    }

    private static boolean isIndex(String s) {
        return s != null && s.length() <= 2 && !s.isEmpty() && s.chars().allMatch(Character::isDigit);
    }

    @Override
    public Drawable icon(String name) {
        Drawable d = icons.get(name);
        if (d != null) return d;
        int id = "prev".equals(name) ? R.drawable.kynthos_media_prev : "next".equals(name) ? R.drawable.kynthos_media_next
                : R.drawable.kynthos_media_pause;
        Drawable raw = ResourcesCompat.getDrawable(context.getResources(), id, null);
        if (raw == null) return null;
        d = raw.mutate();
        icons.put(name, d);
        return d;
    }

    @Override
    public Typeface face(String widgetFont, boolean bold) {
        return Fonts.typeface(context, fonts.widget(widgetFont), bold);
    }

    @Override
    public int accent() {
        return accent;
    }

    @Override
    public int hour() {
        return Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
    }

    @Override
    public int tick() {
        return 0;
    }

    @Override
    public float tickProgress() {
        return 1f;
    }

    /** The template's display name ("Family wall"), from the settings schema. */
    static String shortName(String template) {
        return TvSettings.row("tpl").optionLabel(template);
    }
}
