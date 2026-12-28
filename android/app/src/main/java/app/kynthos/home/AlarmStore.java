package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Manages tv-alarms.json in app storage using an atomic .new file swap pattern.
 * Supports offline tagging (q = true) and queue flushing upon reconnect.
 */
public final class AlarmStore {
    public static final String FILE_NAME = "tv-alarms.json";
    private static final Object LOCK = new Object();
    private static volatile Runnable listener;

    private AlarmStore() {}

    public static File file(Context c) {
        return new File(c.getFilesDir(), FILE_NAME);
    }

    public static final class AlarmsState {
        public final List<Alarm> alarms;
        public final List<Alarm> missed;

        public AlarmsState(List<Alarm> alarms, List<Alarm> missed) {
            this.alarms = alarms != null ? alarms : new ArrayList<>();
            this.missed = missed != null ? missed : new ArrayList<>();
        }
    }

    /**
     * Loads the stored alarms state from file, or returns default alarms if missing or unreadable.
     */
    public static AlarmsState loadState(File f) {
        synchronized (LOCK) {
            if (f == null || !f.isFile()) {
                return new AlarmsState(Alarm.defaultAlarms(), new ArrayList<>());
            }
            try {
                String json = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                JsonElement elem = JsonParser.parseString(json);
                List<Alarm> alarms = new ArrayList<>();
                List<Alarm> missed = new ArrayList<>();

                if (elem.isJsonObject()) {
                    JsonObject obj = elem.getAsJsonObject();
                    if (obj.has("alarms") && obj.get("alarms").isJsonArray()) {
                        for (JsonElement item : obj.getAsJsonArray("alarms")) {
                            if (item.isJsonObject()) {
                                alarms.add(Alarm.fromJson(item.getAsJsonObject()));
                            }
                        }
                    }
                    if (obj.has("missed") && obj.get("missed").isJsonArray()) {
                        for (JsonElement item : obj.getAsJsonArray("missed")) {
                            if (item.isJsonObject()) {
                                missed.add(Alarm.fromJson(item.getAsJsonObject()));
                            }
                        }
                    }
                } else if (elem.isJsonArray()) {
                    for (JsonElement item : elem.getAsJsonArray()) {
                        if (item.isJsonObject()) {
                            alarms.add(Alarm.fromJson(item.getAsJsonObject()));
                        }
                    }
                }
                return new AlarmsState(alarms, missed);
            } catch (Exception e) {
                return new AlarmsState(Alarm.defaultAlarms(), new ArrayList<>());
            }
        }
    }

    public static AlarmsState loadState(Context c) {
        return loadState(file(c));
    }

    public static List<Alarm> load(File f) {
        return loadState(f).alarms;
    }

    public static List<Alarm> load(Context c) {
        return load(file(c));
    }

    public static List<Alarm> loadMissed(Context c) {
        return loadState(file(c)).missed;
    }

    /**
     * Serializes alarms and missed records to JSON text.
     */
    public static String toJson(List<Alarm> alarms, List<Alarm> missed) {
        JsonObject root = new JsonObject();
        JsonArray alarmsArr = new JsonArray();
        if (alarms != null) {
            for (Alarm a : alarms) {
                alarmsArr.add(a.toJson());
            }
        }
        root.add("alarms", alarmsArr);

        JsonArray missedArr = new JsonArray();
        if (missed != null) {
            for (Alarm m : missed) {
                missedArr.add(m.toJson());
            }
        }
        root.add("missed", missedArr);
        return root.toString();
    }

    /**
     * Writes alarms state using atomic .new swap.
     */
    public static boolean saveState(File f, List<Alarm> alarms, List<Alarm> missed) {
        synchronized (LOCK) {
            if (f == null) return false;
            File tmp = new File(f.getPath() + ".new");
            try (FileOutputStream os = new FileOutputStream(tmp)) {
                os.write(toJson(alarms, missed).getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return false;
            }
            try {
                Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return true;
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return false;
            }
        }
    }

    public static boolean save(File f, List<Alarm> alarms) {
        AlarmsState state = loadState(f);
        return saveState(f, alarms, state.missed);
    }

    public static boolean save(Context c, List<Alarm> alarms) {
        boolean ok = save(file(c), alarms);
        if (ok) notifyListener();
        return ok;
    }

    public static void saveAlarm(Context c, Alarm alarm, boolean isOffline) {
        synchronized (LOCK) {
            File f = file(c);
            AlarmsState state = loadState(f);
            List<Alarm> list = new ArrayList<>(state.alarms);

            if (isOffline) {
                alarm.q = true;
            }

            int foundIndex = -1;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).id == alarm.id) {
                    foundIndex = i;
                    break;
                }
            }

            if (foundIndex >= 0) {
                list.set(foundIndex, alarm);
            } else {
                list.add(alarm);
            }

            Collections.sort(list, Comparator.comparingInt(a -> a.t));
            saveState(f, list, state.missed);
        }
        notifyListener();
    }

    /** Notes when {@code alarm} rings if it rings only once, so {@link #clearRung} can tell that it is over. */
    static void noteOnce(Alarm alarm, long nowMs) {
        boolean repeats = false;
        for (int d : alarm.days) repeats |= d != 0;
        Integer in = repeats || !alarm.on ? null : alarm.untilMin();
        alarm.at = in == null ? 0L : (nowMs / 60_000L + in) * 60_000L;
    }

    /** The phone's list: naps that rang go away, one-time alarms that rang switch off. The TV does the same with its own. */
    static void clearRung(Context c, long nowMs) {
        for (Alarm a : load(c)) {
            if (a.on && !a.q && a.at > 0 && nowMs >= a.at + 60_000L) AlarmReceiver.finish(c, a);
        }
    }

    public static void deleteAlarm(Context c, long id) {
        synchronized (LOCK) {
            File f = file(c);
            AlarmsState state = loadState(f);
            List<Alarm> list = new ArrayList<>();
            for (Alarm a : state.alarms) {
                if (a.id != id) {
                    list.add(a);
                }
            }
            saveState(f, list, state.missed);
        }
        notifyListener();
    }

    public static void addMissed(Context c, Alarm alarm) {
        synchronized (LOCK) {
            File f = file(c);
            AlarmsState state = loadState(f);
            List<Alarm> missed = new ArrayList<>(state.missed);
            missed.add(0, alarm.copy());
            saveState(f, state.alarms, missed);
        }
        notifyListener();
    }

    public static void dismissMissed(Context c, int index) {
        synchronized (LOCK) {
            File f = file(c);
            AlarmsState state = loadState(f);
            List<Alarm> missed = new ArrayList<>(state.missed);
            if (index >= 0 && index < missed.size()) {
                missed.remove(index);
                saveState(f, state.alarms, missed);
            }
        }
        notifyListener();
    }

    public static void clearAllMissed(Context c) {
        synchronized (LOCK) {
            File f = file(c);
            AlarmsState state = loadState(f);
            saveState(f, state.alarms, new ArrayList<>());
        }
        notifyListener();
    }

    /**
     * Flushes queued items when connection is available.
     * Iterates queued items, dispatches via api.tvEvent(...), and clears q flag.
     * Returns the count of successfully flushed items.
     */
    public static int flushQueue(File f, KynthosApi api) {
        synchronized (LOCK) {
            if (f == null || api == null) return 0;
            AlarmsState state = loadState(f);
            int flushed = 0;
            List<Alarm> updated = new ArrayList<>();

            for (Alarm alarm : state.alarms) {
                if (alarm.q) {
                    try {
                        api.tvEvent(TvEvent.ALARM_SET, TvEvent.alarmSetData(alarm));
                        alarm.q = false;
                        flushed++;
                    } catch (Exception e) {
                        // Failed to dispatch; leave q = true for next flush attempt
                    }
                }
                updated.add(alarm);
            }

            if (flushed > 0) {
                saveState(f, updated, state.missed);
            }
            return flushed;
        }
    }

    public static int flushQueue(Context c, KynthosApi api) {
        int count = flushQueue(file(c), api);
        if (count > 0) notifyListener();
        return count;
    }

    public static void setListener(Runnable l) {
        listener = l;
    }

    public static void clearListener(Runnable l) {
        if (listener == l) {
            listener = null;
        }
    }

    private static void notifyListener() {
        Runnable l = listener;
        if (l != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                l.run();
            } else {
                new Handler(Looper.getMainLooper()).post(l);
            }
        }
    }
}
