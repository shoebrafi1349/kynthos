package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Paired Kynthos PCs. Each PC keeps its own pairing and wake data in {@code kynthos_remote_<id>} and
 * {@code kynthos_wake_<id>}, while {@code kynthos_pcs} holds the list of PCs, which one is in use, and
 * which one is the default.
 */
public final class KynthosPcs {
    static final String PREFS = "kynthos_pcs";
    private static final String REMOTE_PREFIX = "kynthos_remote_";
    private static final String WAKE_PREFIX = "kynthos_wake_";
    private static final String KEY_PCS = "pcs";
    private static final String KEY_IN_USE = "in_use";
    private static final String KEY_DEFAULT = "default_id";
    private static final String KEY_MIGRATED = "migrated";
    static final String DEFAULT_NAME = "Your PC";

    private static final Object LOCK = new Object();
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private KynthosPcs() {}

    /** Summary of one paired PC kept in {@code kynthos_pcs}. */
    public static final class Pc {
        public final String id;
        public final String name;
        public final boolean laptop;

        public Pc(String id, String name, boolean laptop) {
            this.id = id;
            this.name = name;
            this.laptop = laptop;
        }
    }

    private static final class State {
        final List<Pc> pcs = new ArrayList<>();
        String inUseId;
        String defaultId;
    }

    /** Notified on the calling thread whenever the in-use PC changes. */
    public static void addListener(Runnable listener) {
        if (listener != null && !LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    public static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
    }

    private static void fireInUseChanged() {
        for (Runnable listener : LISTENERS) {
            listener.run();
        }
    }

    /** All paired PCs, in saved order. */
    public static List<Pc> list(Context context) {
        migrate(context);
        synchronized (LOCK) {
            SharedPreferences index = indexPrefs(context);
            return Collections.unmodifiableList(new ArrayList<>(loadState(index).pcs));
        }
    }

    /** The PC currently in use, or null when no PC is paired. */
    public static Pc inUse(Context context) {
        migrate(context);
        synchronized (LOCK) {
            State s = loadState(indexPrefs(context));
            return findById(s.pcs, s.inUseId);
        }
    }

    /** Local id of the PC currently in use, or null when none is paired. */
    public static String inUseId(Context context) {
        migrate(context);
        synchronized (LOCK) {
            return loadState(indexPrefs(context)).inUseId;
        }
    }

    private static final String KEY_ALL_PCS = "all_pcs";

    /** True when Play shows the games of every PC (needs 2 or more PCs paired). */
    public static boolean allPcs(Context context) {
        migrate(context);
        synchronized (LOCK) {
            SharedPreferences index = indexPrefs(context);
            return index.getBoolean(KEY_ALL_PCS, false) && loadState(index).pcs.size() >= 2;
        }
    }

    public static void setAllPcs(Context context, boolean on) {
        synchronized (LOCK) {
            indexPrefs(context).edit().putBoolean(KEY_ALL_PCS, on).apply();
        }
    }

    /** Local id of the default PC, or null when none is paired. */
    public static String defaultId(Context context) {
        migrate(context);
        synchronized (LOCK) {
            return loadState(indexPrefs(context)).defaultId;
        }
    }

    public static Pc find(Context context, String id) {
        if (id == null || id.isEmpty()) return null;
        migrate(context);
        synchronized (LOCK) {
            return findById(loadState(indexPrefs(context)).pcs, id);
        }
    }

    /** Switches the in-use PC to {@code id}. Returns false when {@code id} is unknown. */
    public static boolean use(Context context, String id) {
        if (id == null || id.isEmpty()) return false;
        migrate(context);
        boolean changed;
        synchronized (LOCK) {
            SharedPreferences index = indexPrefs(context);
            State s = loadState(index);
            if (findById(s.pcs, id) == null) return false;
            changed = !id.equals(s.inUseId);
            if (changed) {
                s.inUseId = id;
                saveState(index, s);
            }
        }
        if (changed) {
            fireInUseChanged();
        }
        return true;
    }

    /**
     * Adds a newly paired PC (or replaces that PC's data if the same host id pairs again) and
     * marks it in use. Other paired PCs are kept untouched.
     */
    public static Pc add(Context context, KynthosConfig config) {
        return addInternal(context, config, null, null, true);
    }

    public static Pc add(Context context, KynthosConfig config, boolean laptop) {
        return addInternal(context, config, null, Boolean.valueOf(laptop), true);
    }

    /**
     * Adds a newly paired PC without changing which PC is in use (no flip and no listener call), unless no
     * valid PC was in use yet, in which case the new one becomes it.
     */
    public static Pc addKeepingInUse(Context context, KynthosConfig config) {
        return addInternal(context, config, null, null, false);
    }

    public static Pc add(Context context, KynthosConfig config, String name, boolean laptop) {
        return addInternal(context, config, name, Boolean.valueOf(laptop), true);
    }

    private static Pc addInternal(Context context, KynthosConfig config, String explicitName, Boolean explicitLaptop,
                                  boolean makeInUse) {
        if (config == null) return null;
        migrate(context);
        Pc added;
        boolean inUseChanged;
        synchronized (LOCK) {
            Context app = appContext(context);
            SharedPreferences index = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            State s = loadState(index);
            String id = localIdFor(config);
            String prevInUse = s.inUseId;
            int idx = indexOf(s.pcs, id);

            String name;
            if (explicitName != null && !cleanDisplayName(explicitName).isEmpty()) {
                name = cleanDisplayName(explicitName);
            } else if (config.name != null && !cleanDisplayName(config.name).isEmpty()) {
                name = cleanDisplayName(config.name);
            } else if (idx >= 0) {
                name = s.pcs.get(idx).name;
            } else {
                name = DEFAULT_NAME;
            }

            boolean laptop = explicitLaptop != null ? explicitLaptop.booleanValue()
                    : (idx >= 0 && s.pcs.get(idx).laptop);

            SharedPreferences remote = app.getSharedPreferences(remotePrefsName(id), Context.MODE_PRIVATE);
            config.writeTo(remote, true);
            app.getSharedPreferences(wakePrefsName(id), Context.MODE_PRIVATE).edit().clear().apply();
            EndpointStore.clear(app, id);
            KynthosRoute.reset(id);

            added = new Pc(id, name, laptop);
            if (idx >= 0) {
                s.pcs.set(idx, added);
            } else {
                s.pcs.add(added);
            }
            if (makeInUse || findById(s.pcs, prevInUse) == null) {
                s.inUseId = id;
            }
            if (s.defaultId == null || findById(s.pcs, s.defaultId) == null) {
                s.defaultId = id;
            }
            saveState(index, s);
            inUseChanged = !Objects.equals(s.inUseId, prevInUse);
        }
        if (inUseChanged) {
            fireInUseChanged();
        }
        return added;
    }

    /**
     * Removes only the named PC. If it was in use, the default PC (or the first remaining PC)
     * becomes in use.
     */
    public static boolean forget(Context context, String id) {
        if (id == null || id.isEmpty()) return false;
        migrate(context);
        boolean inUseChanged = false;
        synchronized (LOCK) {
            Context app = appContext(context);
            SharedPreferences index = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            State s = loadState(index);
            int idx = indexOf(s.pcs, id);
            if (idx < 0) return false;

            s.pcs.remove(idx);
            app.getSharedPreferences(remotePrefsName(id), Context.MODE_PRIVATE).edit().clear().apply();
            app.getSharedPreferences(wakePrefsName(id), Context.MODE_PRIVATE).edit().clear().apply();
            EndpointStore.clear(app, id);
            KynthosRoute.reset(id);
            LauncherCache.delete(app.getFilesDir(), id);

            String prevInUse = s.inUseId;
            if (id.equals(s.defaultId)) {
                s.defaultId = s.pcs.isEmpty() ? null : s.pcs.get(0).id;
            }
            if (id.equals(s.inUseId)) {
                if (s.defaultId != null && findById(s.pcs, s.defaultId) != null) {
                    s.inUseId = s.defaultId;
                } else {
                    s.inUseId = s.pcs.isEmpty() ? null : s.pcs.get(0).id;
                }
                inUseChanged = !Objects.equals(prevInUse, s.inUseId);
            }
            saveState(index, s);
        }
        if (inUseChanged) {
            fireInUseChanged();
        }
        return true;
    }

    public static boolean rename(Context context, String id, String name) {
        if (id == null || id.isEmpty() || name == null) return false;
        String cleaned = cleanDisplayName(name);
        if (cleaned.isEmpty()) return false;
        migrate(context);
        synchronized (LOCK) {
            Context app = appContext(context);
            SharedPreferences index = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            State s = loadState(index);
            int idx = indexOf(s.pcs, id);
            if (idx < 0) return false;
            Pc old = s.pcs.get(idx);
            s.pcs.set(idx, new Pc(old.id, cleaned, old.laptop));
            saveState(index, s);
            SharedPreferences remote = app.getSharedPreferences(remotePrefsName(id), Context.MODE_PRIVATE);
            if (remote.contains(KynthosConfig.KEY_HOST)) {
                remote.edit().putString(KynthosConfig.KEY_NAME, cleaned).apply();
            }
            return true;
        }
    }

    /** "Use by default": this PC becomes the default and the one in use right away. */
    public static boolean useByDefault(Context context, String id) {
        if (!setDefault(context, id)) return false;
        setAllPcs(context, false);
        return use(context, id);
    }

    public static boolean setDefault(Context context, String id) {
        if (id == null || id.isEmpty()) return false;
        migrate(context);
        synchronized (LOCK) {
            SharedPreferences index = indexPrefs(context);
            State s = loadState(index);
            if (findById(s.pcs, id) == null) return false;
            s.defaultId = id;
            saveState(index, s);
            return true;
        }
    }

    public static boolean setLaptop(Context context, String id, boolean laptop) {
        if (id == null || id.isEmpty()) return false;
        migrate(context);
        synchronized (LOCK) {
            SharedPreferences index = indexPrefs(context);
            State s = loadState(index);
            int idx = indexOf(s.pcs, id);
            if (idx < 0) return false;
            Pc old = s.pcs.get(idx);
            s.pcs.set(idx, new Pc(old.id, old.name, laptop));
            saveState(index, s);
            return true;
        }
    }

    /**
     * One-time migration from the single {@code kynthos_remote} / {@code kynthos_wake} files into per-PC
     * files. Safe to call on every start: does nothing once {@code kynthos_pcs} exists.
     */
    static void migrate(Context context) {
        synchronized (LOCK) {
            Context app = appContext(context);
            SharedPreferences index = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!index.getAll().isEmpty()) {
                return;
            }
            SharedPreferences legacyRemote = app.getSharedPreferences(KynthosConfig.LEGACY_PREFS, Context.MODE_PRIVATE);
            String host = legacyRemote.getString(KynthosConfig.KEY_HOST, null);
            String token = legacyRemote.getString(KynthosConfig.KEY_TOKEN, null);
            if (host == null || token == null) {
                return;
            }
            String hostId = legacyRemote.getString(KynthosConfig.KEY_HOST_ID, "");
            int port = legacyRemote.getInt(KynthosConfig.KEY_PORT, PairLink.DEFAULT_PORT);
            String rawName = legacyRemote.getString(KynthosConfig.KEY_NAME, "");
            String id = sanitizeId(hostId);
            if (id.isEmpty()) {
                id = fallbackLocalId(host, port);
            }
            String name = displayName(rawName);

            SharedPreferences newRemote = app.getSharedPreferences(remotePrefsName(id), Context.MODE_PRIVATE);
            copyPrefs(legacyRemote, newRemote);

            SharedPreferences legacyWake = app.getSharedPreferences(KynthosWake.LEGACY_PREFS, Context.MODE_PRIVATE);
            if (!legacyWake.getAll().isEmpty()) {
                SharedPreferences newWake = app.getSharedPreferences(wakePrefsName(id), Context.MODE_PRIVATE);
                copyPrefs(legacyWake, newWake);
            }

            State state = new State();
            state.pcs.add(new Pc(id, name, false));
            state.inUseId = id;
            state.defaultId = id;
            saveState(index, state);
        }
    }

    // ---- Helpers for KynthosConfig and KynthosWake ----

    static String remotePrefsName(String id) {
        return REMOTE_PREFIX + id;
    }

    static String wakePrefsName(String id) {
        return WAKE_PREFIX + id;
    }

    static String inUseRemotePrefsName(Context context) {
        String id = inUseId(context);
        return id == null ? null : remotePrefsName(id);
    }

    static String inUseWakePrefsName(Context context) {
        String id = inUseId(context);
        return id == null ? null : wakePrefsName(id);
    }

    static String remotePrefsNameFor(Context context, KynthosConfig config) {
        if (config != null && config.hostId != null && !config.hostId.isEmpty()) {
            String candidate = sanitizeId(config.hostId);
            if (!candidate.isEmpty() && find(context, candidate) != null) {
                return remotePrefsName(candidate);
            }
        }
        return inUseRemotePrefsName(context);
    }

    static String localIdFor(KynthosConfig config) {
        String id = sanitizeId(config.hostId);
        if (!id.isEmpty()) return id;
        return fallbackLocalId(config.host, config.port);
    }

    private static String fallbackLocalId(String host, int port) {
        return "pc_" + WidgetCache.hash((host == null ? "" : host) + ":" + port);
    }

    static String sanitizeId(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String displayName(String raw) {
        String cleaned = cleanDisplayName(raw);
        return cleaned.isEmpty() ? DEFAULT_NAME : cleaned;
    }

    private static String cleanDisplayName(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    private static Context appContext(Context context) {
        Context app = context.getApplicationContext();
        return app == null ? context : app;
    }

    private static SharedPreferences indexPrefs(Context context) {
        return appContext(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static State loadState(SharedPreferences index) {
        State s = new State();
        String raw = index.getString(KEY_PCS, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isEmpty()) continue;
                String name = displayName(o.optString("name", ""));
                boolean laptop = o.optBoolean("laptop", false);
                s.pcs.add(new Pc(id, name, laptop));
            }
        } catch (JSONException ignored) {
            // Damaged index: start empty rather than crash.
        }
        String inUse = index.getString(KEY_IN_USE, "");
        String def = index.getString(KEY_DEFAULT, "");
        s.defaultId = findById(s.pcs, def) != null ? def : (s.pcs.isEmpty() ? null : s.pcs.get(0).id);
        s.inUseId = findById(s.pcs, inUse) != null ? inUse : s.defaultId;
        return s;
    }

    private static void saveState(SharedPreferences index, State s) {
        JSONArray arr = new JSONArray();
        for (Pc pc : s.pcs) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", pc.id);
                o.put("name", pc.name);
                o.put("laptop", pc.laptop);
                arr.put(o);
            } catch (JSONException ignored) {
                // Plain strings and boolean never fail JSON encoding.
            }
        }
        index.edit()
                .putBoolean(KEY_MIGRATED, true)
                .putString(KEY_PCS, arr.toString())
                .putString(KEY_IN_USE, s.inUseId == null ? "" : s.inUseId)
                .putString(KEY_DEFAULT, s.defaultId == null ? "" : s.defaultId)
                .apply();
    }

    private static Pc findById(List<Pc> pcs, String id) {
        if (id == null || id.isEmpty()) return null;
        for (Pc pc : pcs) {
            if (id.equals(pc.id)) return pc;
        }
        return null;
    }

    private static int indexOf(List<Pc> pcs, String id) {
        if (id == null || id.isEmpty()) return -1;
        for (int i = 0; i < pcs.size(); i++) {
            if (id.equals(pcs.get(i).id)) return i;
        }
        return -1;
    }

    private static void copyPrefs(SharedPreferences from, SharedPreferences to) {
        Map<String, ?> all = from.getAll();
        SharedPreferences.Editor e = to.edit().clear();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            putTyped(e, entry.getKey(), entry.getValue());
        }
        e.apply();
    }

    private static void putTyped(SharedPreferences.Editor e, String key, Object value) {
        if (value instanceof String) {
            e.putString(key, (String) value);
        } else if (value instanceof Boolean) {
            e.putBoolean(key, (Boolean) value);
        } else if (value instanceof Integer) {
            e.putInt(key, (Integer) value);
        } else if (value instanceof Long) {
            e.putLong(key, (Long) value);
        } else if (value instanceof Float) {
            e.putFloat(key, (Float) value);
        } else if (value instanceof Set<?>) {
            Set<String> copy = new HashSet<>();
            for (Object item : (Set<?>) value) {
                if (item instanceof String) copy.add((String) item);
            }
            e.putStringSet(key, copy);
        }
    }
}
