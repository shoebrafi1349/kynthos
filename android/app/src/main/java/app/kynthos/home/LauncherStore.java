package app.kynthos.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The TV launcher's layout: which rows the home screen shows and in what
 * order, which app sits in which row and where, renamed and hidden apps.
 * Kept on the TV (works offline) and backed up to the PC as one JSON
 * document ({@link #toJson()}).
 */
final class LauncherStore {
    private static final String PREFS = "kynthos_launcher";
    private static final String KEY_LAYOUT = "layout";
    /** The launchable apps as last read from the system, so a cold start need not ask it again. */
    private static final String KEY_APPS = "apps";

    static final String FAVORITES_ID = "favorites";
    /** The Kynthos tile's stand-in "package" in the Favorites row. Not an installed app. */
    static final String KYNTHOS_TILE = "@kynthos";

    /** A launchable app on this TV. */
    static final class App {
        final String pkg;
        final ComponentName component;
        final String systemLabel;
        final boolean tvApp;

        App(String pkg, ComponentName component, String systemLabel, boolean tvApp) {
            this.pkg = pkg;
            this.component = component;
            this.systemLabel = systemLabel;
            this.tvApp = tvApp;
        }
    }

    /** One row of the home screen. Kinds: hero, continue, apps. */
    static final class Row {
        static final String[] CARDS = {"banner", "icon"};
        static final String[] CARD_NAMES = {"Banner", "Icon"};
        static final String[] SIZES = {"S", "M", "L"};
        private static final float[] SIZE_SCALE = {0.8f, 1f, 1.25f};

        final String id;
        String title;
        final String kind;
        boolean visible;
        /** App rows: the app's banner, or its icon on its own colour. */
        String cards = "banner";
        String size = "M";
        boolean showTitle = true;

        /** Rows the user made can be renamed and deleted; the built-in ones only hidden. */
        boolean userMade() {
            return id.startsWith("row-");
        }

        float scale() {
            for (int i = 0; i < SIZES.length; i++) if (SIZES[i].equals(size)) return SIZE_SCALE[i];
            return 1f;
        }

        Row(String id, String title, String kind, boolean visible) {
            this.id = id;
            this.title = title;
            this.kind = kind;
            this.visible = visible;
        }
    }

    final List<Row> rows = new ArrayList<>();
    /** App rows' contents in order: row id to package names. */
    final Map<String, List<String>> placed = new LinkedHashMap<>();
    final Set<String> hidden = new HashSet<>();
    /** Where each hidden app sat ("row|index"), so Show puts it back there. */
    private final Map<String, String> hiddenFrom = new HashMap<>();
    /** True once the user removed the Kynthos tile from Favorites; the tile then stays out until added back. */
    boolean kynthosRemoved;
    final Map<String, String> labels = new HashMap<>();
    /** Installed apps, by package. Not saved; read from the system. */
    final Map<String, App> apps = new LinkedHashMap<>();

    private final Context c;

    private LauncherStore(Context c) {
        this.c = c.getApplicationContext();
    }

    static LauncherStore load(Context c) {
        return load(c, true);
    }

    /**
     * The layout and the apps. With fresh false the app list comes from the
     * copy saved last time (asking the system for every app's name takes
     * seconds right after the TV boots); load(c, true) later checks it.
     */
    static LauncherStore load(Context c, boolean fresh) {
        LauncherStore s = new LauncherStore(c);
        if (fresh || !s.readSavedApps()) {
            s.readApps();
            s.saveApps();
        }
        String json = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAYOUT, null);
        boolean ok = false;
        if (json != null) {
            try {
                s.fromJson(new JSONObject(json));
                ok = true;
            } catch (JSONException ignored) {
                // A damaged layout: start from the default one.
            }
        }
        if (!ok) s.defaults();
        s.placeNewApps();
        return s;
    }

    void save() {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAYOUT, toJson().toString()).apply();
    }

    // ---------------------------------------------------------------- Apps on the TV

    private void readApps() {
        PackageManager pm = c.getPackageManager();
        addResolved(pm, pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0), true);
        addResolved(pm, pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0), false);
        apps.remove(c.getPackageName());
    }

    /** True when the saved list was there and readable. */
    private boolean readSavedApps() {
        String json = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_APPS, null);
        if (json == null) return false;
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String pkg = o.getString("p");
                apps.put(pkg, new App(pkg, new ComponentName(pkg, o.getString("c")), o.getString("l"), o.getBoolean("t")));
            }
            return !apps.isEmpty();
        } catch (JSONException e) {
            apps.clear();
            return false;
        }
    }

    private void saveApps() {
        JSONArray a = new JSONArray();
        try {
            for (App x : apps.values()) {
                a.put(new JSONObject().put("p", x.pkg).put("c", x.component.getClassName()).put("l", x.systemLabel).put("t", x.tvApp));
            }
        } catch (JSONException e) {
            return;
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_APPS, a.toString()).apply();
    }

    /** What the home screen draws from: the layout plus the apps' names, to tell whether a fresh load changed anything. */
    String signature() {
        StringBuilder b = new StringBuilder(toJson().toString());
        for (App x : apps.values()) b.append('|').append(x.pkg).append('=').append(x.systemLabel);
        return b.toString();
    }

    private void addResolved(PackageManager pm, List<ResolveInfo> list, boolean tv) {
        for (ResolveInfo r : list) {
            String pkg = r.activityInfo.packageName;
            if (apps.containsKey(pkg)) continue;
            ComponentName cn = new ComponentName(pkg, r.activityInfo.name);
            apps.put(pkg, new App(pkg, cn, String.valueOf(r.loadLabel(pm)), tv));
        }
    }

    String label(String pkg) {
        String l = labels.get(pkg);
        App a = apps.get(pkg);
        // A blank saved name must not leave a tile without a label (N6).
        if (l != null && !l.trim().isEmpty()) return l;
        return a != null && !a.systemLabel.trim().isEmpty() ? a.systemLabel : pkg;
    }

    /** The app's TV banner when it has one, else null (a card is drawn from its icon). */
    Drawable banner(String pkg) {
        App a = apps.get(pkg);
        if (a == null) return null;
        PackageManager pm = c.getPackageManager();
        try {
            Drawable d = pm.getActivityBanner(a.component);
            return d != null ? d : pm.getApplicationBanner(pkg);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    Drawable icon(String pkg) {
        App a = apps.get(pkg);
        if (a == null) return null;
        try {
            return c.getPackageManager().getActivityIcon(a.component);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    Intent launchIntent(String pkg) {
        App a = apps.get(pkg);
        if (a == null) return null;
        return new Intent(Intent.ACTION_MAIN)
                .addCategory(a.tvApp ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER)
                .setComponent(a.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    // ---------------------------------------------------------------- Rows

    private static final String[] VIDEO_HINTS = {"netflix", "youtube", "smarttube", "hotstar", "primevideo", "amazonvideo",
            "stremio", "mxtech", "vlc", "plex", "jellyfin", "kodi", "anime", "cinema", "movie", "netfly", "netmirror",
            "bee", "player", "zee5", "sonyliv", "jiocinema", "disney", "hulu", "crunchyroll", "spotify", "music"};

    private void defaults() {
        rows.clear();
        rows.add(new Row("hero", "Games", "hero", true));
        rows.add(new Row(FAVORITES_ID, "Favorites", "apps", true));
        rows.add(new Row("continue", "Continue Watching", "continue", true));
        rows.add(new Row("video", "Video apps", "apps", true));
        rows.add(new Row("tv", "TV apps", "apps", true));
        rows.add(new Row("other", "Other apps", "apps", true));
        placed.clear();
        placed.put(FAVORITES_ID, new ArrayList<>());
        placed.put("video", new ArrayList<>());
        placed.put("tv", new ArrayList<>());
        placed.put("other", new ArrayList<>());
        ensureFavorites(rows, placed);
    }

    /**
     * Makes sure the Favorites row exists (right under the Games row) and that
     * the Kynthos tile is in it. Layouts saved before Favorites get the row added
     * without touching their other rows or placed apps. Safe to call twice.
     */
    static void ensureFavorites(List<Row> rows, Map<String, List<String>> placed) {
        ensureFavorites(rows, placed, false);
    }

    /** Same, but the Kynthos tile is only added when {@code kynthosRemoved} is false. */
    static void ensureFavorites(List<Row> rows, Map<String, List<String>> placed, boolean kynthosRemoved) {
        boolean has = false;
        for (Row r : rows) if (FAVORITES_ID.equals(r.id)) has = true;
        if (!has) {
            int at = 0;
            for (int i = 0; i < rows.size(); i++) {
                if ("hero".equals(rows.get(i).kind)) {
                    at = i + 1;
                    break;
                }
            }
            rows.add(at, new Row(FAVORITES_ID, "Favorites", "apps", true));
        }
        List<String> l = placed.get(FAVORITES_ID);
        if (l == null) {
            l = new ArrayList<>();
            placed.put(FAVORITES_ID, l);
        }
        if (!kynthosRemoved && !l.contains(KYNTHOS_TILE)) l.add(0, KYNTHOS_TILE);
    }

    /** New installs go to a sensible row: video, TV apps, or other (phone) apps. */
    private void placeNewApps() {
        Set<String> known = new HashSet<>(hidden);
        for (List<String> l : placed.values()) known.addAll(l);
        for (App a : apps.values()) {
            if (known.contains(a.pkg)) continue;
            String row = defaultRow(a);
            List<String> l = placed.get(row);
            if (l == null) {
                l = new ArrayList<>();
                placed.put(row, l);
            }
            l.add(a.pkg);
        }
        // Uninstalled apps drop out of every row.
        for (List<String> l : placed.values()) l.removeIf(p -> !KYNTHOS_TILE.equals(p) && !isGameTile(p) && !apps.containsKey(p));
        ensureFavorites(rows, placed, kynthosRemoved);
    }

    private String defaultRow(App a) {
        String p = a.pkg.toLowerCase(Locale.ROOT) + " " + a.systemLabel.toLowerCase(Locale.ROOT);
        try {
            ApplicationInfo info = c.getPackageManager().getApplicationInfo(a.pkg, 0);
            if (android.os.Build.VERSION.SDK_INT >= 26
                    && (info.category == ApplicationInfo.CATEGORY_VIDEO || info.category == ApplicationInfo.CATEGORY_AUDIO)) {
                return "video";
            }
            if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && !a.tvApp) return "other";
        } catch (PackageManager.NameNotFoundException ignored) {
            // Gone already; placeNewApps drops it.
        }
        for (String h : VIDEO_HINTS) {
            if (p.contains(h)) return "video";
        }
        return a.tvApp ? "tv" : "other";
    }

    /** A game pinned to Favorites sits in a row as "game:" + its library key (not an installed app). */
    static final String GAME_PREFIX = "game:";

    static boolean isGameTile(String pkg) {
        return pkg != null && pkg.startsWith(GAME_PREFIX);
    }

    /** Puts a game at the front of Favorites (or takes it out again). */
    void setGameFavorite(String gameKey, boolean on) {
        String tile = GAME_PREFIX + gameKey;
        List<String> l = placed.get(FAVORITES_ID);
        if (l == null) return;
        l.remove(tile);
        if (on) l.add(Math.min(1, l.size()), tile); // after the Kynthos tile
        save();
    }

    boolean isGameFavorite(String gameKey) {
        List<String> l = placed.get(FAVORITES_ID);
        return l != null && l.contains(GAME_PREFIX + gameKey);
    }

    /** The row an app sits in, or null when hidden. */
    String rowOf(String pkg) {
        for (Map.Entry<String, List<String>> e : placed.entrySet()) {
            if (e.getValue().contains(pkg)) return e.getKey();
        }
        return null;
    }

    void move(String pkg, int delta) {
        String row = rowOf(pkg);
        if (row == null) return;
        List<String> l = placed.get(row);
        int i = l.indexOf(pkg), j = i + delta;
        if (j < 0 || j >= l.size()) return;
        l.remove(i);
        l.add(j, pkg);
        save();
    }

    void moveToRow(String pkg, String rowId) {
        if (KYNTHOS_TILE.equals(pkg)) return;
        String from = rowOf(pkg);
        if (from != null) placed.get(from).remove(pkg);
        hidden.remove(pkg);
        List<String> l = placed.get(rowId);
        if (l == null) {
            l = new ArrayList<>();
            placed.put(rowId, l);
        }
        l.add(0, pkg);
        save();
    }

    /** Takes the Kynthos tile out of every row and keeps it out (survives restarts and updates). */
    void removeKynthos() {
        kynthosRemoved = true;
        for (List<String> l : placed.values()) l.remove(KYNTHOS_TILE);
        save();
    }

    /** Puts the Kynthos tile back at the start of Favorites. */
    void addKynthosBack() {
        kynthosRemoved = false;
        ensureFavorites(rows, placed, false);
        save();
    }

    void hide(String pkg) {
        if (KYNTHOS_TILE.equals(pkg)) return;
        String from = rowOf(pkg);
        if (from != null) {
            hiddenFrom.put(pkg, from + "|" + placed.get(from).indexOf(pkg));
            placed.get(from).remove(pkg);
        }
        hidden.add(pkg);
        save();
    }

    /** Shows a hidden app again where it was; in TV apps when that is unknown or its row is gone. */
    void showAgain(String pkg) {
        if (!hidden.remove(pkg)) return;
        String place = hiddenFrom.remove(pkg);
        String row = "tv";
        int at = 0;
        if (place != null) {
            int cut = place.lastIndexOf('|');
            String was = place.substring(0, cut);
            for (Row r : rows) {
                if (!r.id.equals(was)) continue;
                row = was;
                at = Integer.parseInt(place.substring(cut + 1));
            }
        }
        List<String> l = appsOf(row);
        l.add(Math.max(0, Math.min(at, l.size())), pkg);
        save();
    }

    void rename(String pkg, String label) {
        if (label == null || label.trim().isEmpty()) labels.remove(pkg);
        else labels.put(pkg, label.trim());
        save();
    }

    Row addAppRow(String title) {
        String id = "row-" + System.currentTimeMillis();
        Row r = new Row(id, title, "apps", true);
        rows.add(r);
        placed.put(id, new ArrayList<>());
        save();
        return r;
    }

    void moveRow(Row r, int delta) {
        int i = rows.indexOf(r), j = i + delta;
        if (i < 0 || j < 0 || j >= rows.size()) return;
        rows.remove(i);
        rows.add(j, r);
        save();
    }

    void renameRow(Row r, String title) {
        if (title == null || title.trim().isEmpty()) return;
        r.title = title.trim();
        save();
    }

    /** Deletes a row the user made; its apps go back to Other apps. */
    void deleteRow(Row r) {
        if (!r.userMade()) return;
        rows.remove(r);
        List<String> apps = placed.remove(r.id);
        if (apps != null && !apps.isEmpty()) appsOf("other").addAll(apps);
        save();
    }

    /**
     * Ticks or unticks an app for a row. Ticking moves it here from wherever
     * it was, at the end; unticking sends it to Other apps (or hides it when
     * this is Other apps).
     */
    void toggleInRow(String pkg, String rowId) {
        if (KYNTHOS_TILE.equals(pkg)) return;
        String from = rowOf(pkg);
        if (rowId.equals(from)) {
            placed.get(rowId).remove(pkg);
            if ("other".equals(rowId)) hidden.add(pkg);
            else appsOf("other").add(pkg);
        } else {
            if (from != null) placed.get(from).remove(pkg);
            hidden.remove(pkg);
            appsOf(rowId).add(pkg);
        }
        save();
    }

    int countIn(String rowId) {
        List<String> l = placed.get(rowId);
        if (l == null) return 0;
        return l.contains(KYNTHOS_TILE) ? l.size() - 1 : l.size();
    }

    private List<String> appsOf(String rowId) {
        List<String> l = placed.get(rowId);
        if (l == null) {
            l = new ArrayList<>();
            placed.put(rowId, l);
        }
        return l;
    }

    // ---------------------------------------------------------------- JSON (saved here, backed up on the PC)

    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("version", 1);
            JSONArray rs = new JSONArray();
            for (Row r : rows) {
                rs.put(new JSONObject().put("id", r.id).put("title", r.title).put("kind", r.kind).put("visible", r.visible)
                        .put("cards", r.cards).put("size", r.size).put("showTitle", r.showTitle));
            }
            o.put("rows", rs);
            JSONObject pl = new JSONObject();
            for (Map.Entry<String, List<String>> e : placed.entrySet()) pl.put(e.getKey(), new JSONArray(e.getValue()));
            o.put("placed", pl);
            o.put("hidden", new JSONArray(hidden));
            o.put("hiddenFrom", new JSONObject(hiddenFrom));
            o.put("kynthosRemoved", kynthosRemoved);
            o.put("labels", new JSONObject(labels));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    void fromJson(JSONObject o) throws JSONException {
        rows.clear();
        placed.clear();
        hidden.clear();
        hiddenFrom.clear();
        labels.clear();
        JSONArray rs = o.getJSONArray("rows");
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.getJSONObject(i);
            String kind = r.getString("kind");
            String id = r.getString("id");
            if ("popular".equals(kind) || "popular".equals(id)) continue;
            Row row = new Row(id, r.getString("title"), kind, r.optBoolean("visible", true));
            row.cards = r.optString("cards", "banner");
            row.size = r.optString("size", "M");
            row.showTitle = r.optBoolean("showTitle", true);
            rows.add(row);
        }
        JSONObject pl = o.getJSONObject("placed");
        for (java.util.Iterator<String> it = pl.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONArray a = pl.getJSONArray(k);
            List<String> l = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
            placed.put(k, l);
        }
        // Layouts saved before Continue Watching existed get it after the games block.
        boolean hasContinue = false;
        for (Row r : rows) if ("continue".equals(r.kind)) hasContinue = true;
        if (!hasContinue) {
            int at = 0;
            for (int i = 0; i < rows.size(); i++) if ("hero".equals(rows.get(i).kind)) at = i + 1;
            rows.add(at, new Row("continue", "Continue Watching", "continue", true));
        }
        kynthosRemoved = o.optBoolean("kynthosRemoved", false);
        ensureFavorites(rows, placed, kynthosRemoved);
        JSONArray h = o.optJSONArray("hidden");
        if (h != null) for (int i = 0; i < h.length(); i++) hidden.add(h.getString(i));
        JSONObject hf = o.optJSONObject("hiddenFrom");
        if (hf != null) for (java.util.Iterator<String> it = hf.keys(); it.hasNext(); ) {
            String k = it.next();
            if (hidden.contains(k) && hf.getString(k).matches(".+\\|\\d{1,4}")) hiddenFrom.put(k, hf.getString(k));
        }
        JSONObject lb = o.optJSONObject("labels");
        if (lb != null) for (java.util.Iterator<String> it = lb.keys(); it.hasNext(); ) {
            String k = it.next();
            labels.put(k, lb.getString(k));
        }
    }

    /** Replaces the layout with a backup (from the PC) and saves it. */
    void restore(JSONObject o) throws JSONException {
        fromJson(o);
        placeNewApps();
        save();
    }
}
