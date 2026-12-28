package app.kynthos.home;

import android.content.Context;

import app.kynthos.stream.R;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;

import androidx.core.content.res.ResourcesCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The TV side of the Wall layout (round 65): a View that draws a {@link KynthosLayout} with {@link LayoutPainter}
 * and the TV's real data: the clock, the weather (the last good reading is kept), the song playing, the album, the
 * saved sketches, game art from the PC and the PC's own status. Since round 67 widgets name their content (an album
 * file, a sketch id, a note id, a game key); a name that is gone falls back to the first item and is logged once, and
 * an old index still works until LayoutMigrate has rewritten it. Pictures load on one background thread and are
 * kept small in a bounded cache; the view draws a placeholder until they arrive. It redraws every 20 seconds for the
 * clock and every frame only while a slideshow is on screen (and motion is not reduced). Used by the screensaver
 * ({@code SaverScene}); {@link #release} lets go of everything.
 */
final class LayoutView extends View implements LayoutPainter.Data {
    private static final String TAG = "LayoutView";
    private static final int PIC_MAX_PX = 1280;
    private static final int PIC_CACHE = 20;
    private static final long PC_EVERY_MS = 60_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LayoutPainter painter = new LayoutPainter(this);
    /** Decoded pictures, least recently used out first; touched on the main thread only. */
    private final Map<String, Bitmap> pictures = new LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            if (size() <= PIC_CACHE) return false;
            asked.remove(eldest.getKey());
            return true;
        }
    };
    private final Set<String> asked = new HashSet<>();
    private final Set<String> warned = new HashSet<>();
    private final Map<String, Drawable> icons = new HashMap<>();
    private KynthosLayout layout = KynthosLayout.template("wall");
    private KynthosWall wall = KynthosWall.empty();
    private Fonts.Choice fonts = Fonts.defaults();
    private KynthosApi api;
    private List<GameList.Game> games = new ArrayList<>();
    /** The playtime line of each game by key ("38h played · last played Friday"), from the PC's history. */
    private final Map<String, String> gameLines = new HashMap<>();
    private volatile String[] pcLine = {"PC status", "down"};
    private long pcAskedAt;
    private boolean gamesAsked;
    private long stepStartedAt = SystemClock.uptimeMillis();
    private int step;
    private long stepMs = 20_000L;
    private boolean hasSlides;
    private boolean released;
    private final Runnable minute = new Runnable() {
        @Override
        public void run() {
            if (released) return;
            invalidate();
            main.postDelayed(this, 20_000L);
        }
    };
    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            if (released || !hasSlides) return;
            long now = SystemClock.uptimeMillis();
            if (now - stepStartedAt >= stepMs) {
                step++;
                stepStartedAt = now;
            }
            invalidate();
            main.postDelayed(this, 40);
        }
    };

    LayoutView(Context c) {
        super(c);
        setWillNotDraw(false);
    }

    /** Shows {@code next} with the wall's data (notes, album, reminders); safe to call again on every change. */
    void show(KynthosLayout next, KynthosWall w, long slideEveryMs) {
        layout = next;
        wall = w;
        fonts = Fonts.load(getContext());
        stepMs = KynthosLayout.stepMsFor(next, slideEveryMs);
        hasSlides = next.has("slides") && !TvMotion.reduced;
        main.removeCallbacks(frame);
        if (hasSlides) main.post(frame);
        if (next.has("pc")) askPc();
        if (next.has("weather")) FamilyWeather.refreshInBackground(getContext(), () -> main.post(this::invalidate));
        if (games.isEmpty()) games = GameList.load(getContext());
        askGames();
        invalidate();
    }

    void start() {
        released = false;
        if (worker.isShutdown()) worker = Executors.newSingleThreadExecutor();
        main.removeCallbacks(minute);
        main.postDelayed(minute, 20_000L);
    }

    void release() {
        released = true;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        pictures.clear();
        asked.clear();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        painter.paint(canvas, getWidth(), getHeight(), layout);
    }

    // ------------------------------------------------------------ the data the painter asks for

    @Override
    public String[] clock() {
        String t = KynthosClock.now();
        int sp = t.indexOf(' ');
        return sp < 0 ? new String[]{t, ""} : new String[]{t.substring(0, sp), t.substring(sp + 1).toLowerCase()};
    }

    @Override
    public String dateLine() {
        return KynthosClock.dateLine(System.currentTimeMillis(), TimeZone.getDefault());
    }

    @Override
    public String[] weather() {
        FamilyWeather.Today t = FamilyWeather.lastKnown(getContext());
        if (t == null) return null;
        List<String> out = new ArrayList<>();
        out.add(Math.round(t.high) + "°/" + Math.round(t.low) + "°");
        if (t.uv >= 0) out.add("UV " + t.uv);
        if (t.aqi >= 0) out.add("AQI " + t.aqi);
        return out.toArray(new String[0]);
    }

    @Override
    public String[] song() {
        MediaListener.Snapshot s = MediaListener.Store.current();
        return s == null ? null : new String[]{s.title, s.artist};
    }

    @Override
    public Drawable icon(String name) {
        Drawable d = icons.get(name);
        if (d != null) return d;
        int id = "prev".equals(name) ? R.drawable.kynthos_media_prev : "next".equals(name) ? R.drawable.kynthos_media_next
                : R.drawable.kynthos_media_pause;
        Drawable raw = ResourcesCompat.getDrawable(getResources(), id, null);
        if (raw == null) return null;
        d = raw.mutate();
        icons.put(name, d);
        return d;
    }

    @Override
    public String noteText(int index) {
        if (wall.notes.isEmpty()) return null;
        return wall.notes.get(Math.floorMod(index, wall.notes.size())).text;
    }

    @Override
    public String noteTextById(long id) {
        KynthosWall.Note n = wall.noteById(id);
        return n == null ? null : n.text;
    }

    @Override
    public String spotLine(int index) {
        if (games.isEmpty()) return null;
        return gameLines.get(games.get(Math.floorMod(index, games.size())).key);
    }

    @Override
    public String spotLineRef(String ref) {
        GameList.Game g = gameOf(ref);
        return g == null ? null : gameLines.get(g.key);
    }

    @Override
    public String spotTitle(String ref) {
        GameList.Game g = gameOf(ref);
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
        KynthosWall.Reminder r = wall.pickReminder(rem, hidePast, y, m, d);
        if (r == null) return null;
        String[] months = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
        return new String[]{Integer.toString(r.day), months[Math.max(1, Math.min(12, r.month)) - 1], r.title,
                KynthosWall.countdown(KynthosWall.daysUntil(r, y, m, d))};
    }

    @Override
    public String[] pcStatus() {
        askPc();
        return pcLine;
    }

    @Override
    public Typeface face(String widgetFont, boolean bold) {
        return Fonts.typeface(getContext(), fonts.widget(widgetFont), bold);
    }

    @Override
    public int accent() {
        return KynthosLook.load(getContext()).theme().accent;
    }

    @Override
    public int hour() {
        return Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
    }

    @Override
    public int tick() {
        return step;
    }

    @Override
    public float tickProgress() {
        return Math.max(0f, Math.min(1f, (SystemClock.uptimeMillis() - stepStartedAt) / (float) stepMs));
    }

    // ------------------------------------------------------------ what a slideshow cycles through

    /** The album's files in the order it was built, by ref, skipping refs whose file is missing. */
    private List<String> albumRefs() {
        List<String> out = new ArrayList<>();
        for (KynthosWall.Photo p : wall.album) {
            if (new File(WallStore.albumDir(getContext()), p.ref).isFile()) out.add(p.ref);
        }
        return out;
    }

    @Override
    public String[] slideKeys(String src, List<String> pick) {
        boolean gamesSrc = "games".equals(src);
        List<String> all = new ArrayList<>();
        if (gamesSrc) for (GameList.Game g : games) all.add(g.key);
        else all = albumRefs();
        List<String> use = KynthosLayout.slideRefs(pick, all);
        String prefix = gamesSrc ? "game:" : "album:";
        String[] keys = new String[use.size()];
        for (int i = 0; i < keys.length; i++) keys[i] = prefix + use.get(i);
        return keys;
    }

    // ------------------------------------------------------------ pictures

    @Override
    public Bitmap image(String key) {
        Bitmap b = pictures.get(key);
        if (b != null) return b;
        if (asked.add(key)) request(key);
        return null;
    }

    private void got(String key, Bitmap b) {
        if (b == null) return;
        main.post(() -> {
            if (released) return;
            pictures.put(key, b);
            invalidate();
        });
    }

    private void request(String key) {
        int c1 = key.indexOf(':');
        String kind = c1 < 0 ? key : key.substring(0, c1);
        String rest = c1 < 0 ? "" : key.substring(c1 + 1);
        switch (kind) {
            case "cover": {
                MediaListener.Snapshot s = MediaListener.Store.current();
                if (s != null && s.cover != null) pictures.put(key, s.cover);
                else asked.remove(key); // ask again next frame: the cover may arrive with the song
                break;
            }
            case "bg": {
                int c2 = rest.indexOf(':');
                requestBackground(key, c2 < 0 ? rest : rest.substring(0, c2), c2 < 0 ? null : rest.substring(c2 + 1));
                break;
            }
            case "album":
                requestAlbum(key, rest, false);
                break;
            case "sketch":
                requestSketch(key, rest);
                break;
            case "game":
                requestGame(key, rest, "hero", 960);
                break;
            case "spot": {
                int last = rest.lastIndexOf(':');
                if (last < 0) break;
                String shape = rest.substring(last + 1);
                requestGame(key, rest.substring(0, last), "hero".equals(shape) ? "hero" : "logo".equals(shape) ? "logo" : "portrait",
                        "hero".equals(shape) ? 1280 : 600);
                break;
            }
            default:
                break;
        }
    }

    private void requestBackground(String key, String kind, String ref) {
        if ("cover".equals(kind)) {
            MediaListener.Snapshot s = MediaListener.Store.current();
            if (s == null || s.cover == null) {
                asked.remove(key);
                return;
            }
            // Shrunk to a thumbnail: stretched back up by the painter it is a soft blur for free.
            pictures.put(key, Bitmap.createScaledBitmap(s.cover, 24, 24, true));
        } else if ("photo".equals(kind)) {
            requestAlbum(key, ref == null ? "" : ref, true);
        } else {
            requestGame(key, ref == null ? "" : ref, "hero", 960);
        }
    }

    /** What an album key names: a file name, or an old index. {@code newestWhenUnset} picks the last photo for "". */
    private void requestAlbum(String key, String ref, boolean newestWhenUnset) {
        List<File> files = new ArrayList<>();
        File chosen = null;
        for (KynthosWall.Photo ph : wall.album) {
            File f = new File(WallStore.albumDir(getContext()), ph.ref);
            if (!f.isFile()) continue;
            files.add(f);
            if (ph.ref.equals(ref)) chosen = f;
        }
        if (files.isEmpty()) return;
        if (chosen == null) {
            Integer index = indexOf(ref);
            if (index != null) {
                chosen = files.get(Math.floorMod(index, files.size()));
            } else {
                if (!ref.isEmpty()) warnOnce("album", ref);
                chosen = newestWhenUnset && ref.isEmpty() ? files.get(files.size() - 1) : files.get(0);
            }
        }
        File f = chosen;
        worker.execute(() -> got(key, decodeSmall(f)));
    }

    private void requestSketch(String key, String id) {
        File[] files = SketchStore.list(getContext());
        if (files.length == 0) return;
        File f = SketchStore.byId(getContext(), id);
        if (f == null) {
            Integer index = indexOf(id);
            if (index != null) {
                f = files[Math.floorMod(index, files.length)];
            } else {
                warnOnce("sketch", id);
                f = files[0];
            }
        }
        File pick = f;
        worker.execute(() -> got(key, SketchStore.load(pick)));
    }

    private static Integer indexOf(String text) {
        try {
            return text.isEmpty() ? null : Integer.valueOf(Integer.parseInt(text));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void warnOnce(String what, String ref) {
        if (warned.add(what + ":" + ref)) Log.w(TAG, what + " " + ref + " is gone: showing the first one");
    }

    private static Bitmap decodeSmall(File f) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= PIC_MAX_PX) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
    }

    /** The game a key (or an old index) names, or the first game when it is unknown; null while the list is empty. */
    private GameList.Game gameOf(String ref) {
        if (games.isEmpty()) return null;
        if (ref != null) {
            for (GameList.Game g : games) if (g.key.equals(ref)) return g;
            Integer index = indexOf(ref);
            if (index != null) return games.get(Math.floorMod(index, games.size()));
            if (!ref.isEmpty()) warnOnce("game", ref);
        }
        return games.get(0);
    }

    private void requestGame(String key, String ref, String shape, int width) {
        if (games.isEmpty()) {
            asked.remove(key); // the list is still loading: ask again on a later frame
            return;
        }
        String game = gameOf(ref).key;
        if (api == null) {
            asked.remove(key); // the PC is not known yet (or off): ask again later
            return;
        }
        String url = KynthosApi.artPath(game, shape, width);
        // KynthosImages loads into an ImageView; this one only hands the finished bitmap to the cache here.
        ImageView sink = new ImageView(getContext()) {
            @Override
            public void setImageBitmap(Bitmap bm) {
                if (bm != null) got(key, bm);
            }
        };
        main.post(() -> KynthosImages.load(getContext(), api, url, sink, width));
    }

    /** Asks the PC for the library once per start; the saved list keeps the pickers working while it is off. */
    private void askGames() {
        if (gamesAsked) return;
        gamesAsked = true;
        worker.execute(() -> {
            Map<String, String> lines = new HashMap<>();
            List<GameList.Game> found = new ArrayList<>();
            KynthosConfig config = KynthosConfig.load(getContext());
            KynthosApi client = FirstRun.needsSetup(config) ? null : new KynthosApi(config);
            if (client != null) {
                try {
                    List<KynthosApi.LibraryEntry> library = client.library();
                    KynthosApi.History history = null;
                    try {
                        history = client.history(20);
                    } catch (Exception ignored) {
                        // No history: the order is the library's own and the lines say "Not played yet".
                    }
                    for (KynthosApi.LibraryEntry g : Widgets.recentlyPlayed(history, new ArrayList<>(library))) {
                        if (g.game_key == null) continue;
                        String line = Widgets.statsLine(Widgets.stats(history, g));
                        found.add(new GameList.Game(g.game_key, g.title == null ? null : KynthosLaunch.cleanName(g), line));
                        lines.put(g.game_key, line);
                    }
                    GameList.save(getContext(), found);
                } catch (Exception ignored) {
                    found.clear();
                    lines.clear();
                }
            }
            // The PC did not answer: the last list of it is better than a black screen.
            List<GameList.Game> use = found.isEmpty() ? GameList.load(getContext()) : GameList.clean(found);
            main.post(() -> {
                api = client;
                games = use;
                gameLines.clear();
                gameLines.putAll(lines);
                if (!use.isEmpty()) {
                    asked.removeIf(k -> k.startsWith("game:") || k.startsWith("spot:") || k.startsWith("bg:game"));
                    invalidate();
                }
            });
        });
    }

    // ------------------------------------------------------------ the PC's status

    private void askPc() {
        long now = SystemClock.uptimeMillis();
        if (now - pcAskedAt < PC_EVERY_MS && pcAskedAt != 0) return;
        pcAskedAt = now;
        worker.execute(() -> {
            // The PC's own session query.
            boolean reached = false;
            String game = null;
            KynthosApi client = null;
            try {
                KynthosConfig config = KynthosConfig.load(getContext());
                if (!FirstRun.needsSetup(config)) client = new KynthosApi(config);
            } catch (RuntimeException ignored) {
                // Not set up: the line says the PC is asleep.
            }
            if (client != null) {
                try {
                    KynthosApi.CurrentSession s = client.session();
                    reached = true;
                    game = s == null ? null : s.app_name;
                } catch (Exception ignored) {
                    // The PC did not answer.
                }
            }
            String[] line = PcStatusLine.line(reached, reached ? game : null);
            final String[] result = line;
            main.post(() -> {
                pcLine = result;
                invalidate();
            });
        });
    }
}
