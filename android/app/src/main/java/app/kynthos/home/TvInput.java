package app.kynthos.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.tv.TvInputInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The TV's input switch (round 66): HDMI 1 in one press and back to the Kynthos home. The rules (names, which input
 * is HDMI 1, when the TV has left HDMI) are in {@link TvInputLogic}; this class does the Android parts. HDMI 1
 * is tuned the way the quick panel's Inputs list does it, with the pass-through channel URI. The custom name lives
 * in the TV's own preferences and goes out with the TV state, so every phone shows it.
 */
final class TvInput {
    private static final String TAG = "TvInput";
    private static final String PREFS = "kynthos_tv";
    private static final String KEY_NAME = "hdmi1_name";

    private static volatile boolean onHdmi;
    private static volatile long switchedAt;
    /** The input the TV was last tuned to, as it is called on this TV ("HDMI 2"), and whether it is "HDMI 1" (round 67). */
    private static volatile String currentId = "";
    private static volatile String currentLabel = "";
    private static volatile boolean currentIsHdmi1;

    private TvInput() {}

    /** True while the TV is thought to be showing an HDMI input (set by our switch, cleared when Kynthos or an app comes up). */
    static boolean onHdmi() {
        return onHdmi;
    }

    static String name(Context c) {
        return TvInputLogic.cleanName(prefs(c).getString(KEY_NAME, ""));
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Handles a tv.input event: an optional rename and an optional switch. Never throws. */
    static void apply(Context c, JsonObject data) {
        try {
            if (data == null) return;
            if (data.has("name") && data.get("name").isJsonPrimitive()) {
                prefs(c).edit().putString(KEY_NAME, TvInputLogic.cleanName(data.get("name").getAsString())).apply();
                TvStateSync.refresh();
            }
            String to = data.has("to") && data.get("to").isJsonPrimitive() ? data.get("to").getAsString() : null;
            if (TvInputLogic.TO_HDMI1.equals(to)) toHdmi1(c);
            else if (TvInputLogic.TO_KYNTHOS.equals(to)) toKynthos(c);
            else if (to != null) toInputId(c, to);
        } catch (RuntimeException ex) {
            Log.w(TAG, "tv.input failed: " + ex.getClass().getSimpleName());
        }
    }

    /** Tunes to the input with this id when the TV lists it (round 67: HDMI 2 from the phone); never an unknown id. */
    static boolean toInputId(Context c, String id) {
        for (TvInputInfo i : QuickPanelActions.inputs(c)) {
            if (!i.getId().equals(id)) continue;
            QuickPanelActions.switchTo(c, i);
            toast(c, String.valueOf(i.loadLabel(c)));
            TvStateSync.refresh();
            return true;
        }
        toast(c, "This TV does not list that input");
        return false;
    }

    /** Index of the TV's "HDMI 1" among {@code inputs}, or -1 when the TV lists no HDMI input. */
    private static int hdmi1Index(Context c, List<TvInputInfo> inputs) {
        List<String> labels = new ArrayList<>();
        List<Boolean> hdmi = new ArrayList<>();
        for (TvInputInfo i : inputs) {
            labels.add(String.valueOf(i.loadLabel(c)));
            hdmi.add(i.getType() == TvInputInfo.TYPE_HDMI);
        }
        return TvInputLogic.pickHdmi1(labels, hdmi);
    }

    /** Tunes to the first visible HDMI input and shows its label for 2 seconds. False when the TV has none. */
    static boolean toHdmi1(Context c) {
        List<TvInputInfo> inputs = QuickPanelActions.inputs(c);
        int at = hdmi1Index(c, inputs);
        if (at < 0) {
            toast(c, "This TV lists no HDMI input");
            WallSync.push(c); // the phone greys its HDMI tile when the TV says it has none
            return false;
        }
        QuickPanelActions.switchTo(c, inputs.get(at));
        toast(c, TvInputLogic.osdText(name(c)));
        TvStateSync.refresh();
        return true;
    }

    /**
     * The hold on the remote's Input button (round 67): from Kynthos or an app it goes to HDMI 1, and while the TV is on
     * an HDMI input it goes back to the Kynthos home.
     */
    static void toggle(Context c) {
        if (onHdmi) toKynthos(c);
        else toHdmi1(c);
    }

    /** Something tuned the TV to a pass-through input without us knowing which (older callers). */
    static void noteTuned() {
        onHdmi = true;
        switchedAt = SystemClock.elapsedRealtime();
    }

    /** The TV was tuned to {@code input}: remember its real id and label, and whether it is the TV's "HDMI 1". */
    static void noteTuned(Context c, TvInputInfo input) {
        noteTuned();
        currentId = input.getId();
        currentLabel = String.valueOf(input.loadLabel(c));
        currentIsHdmi1 = hdmi1Index(c, QuickPanelActions.inputs(c)) == indexOf(c, input.getId());
        WallSync.push(c);
    }

    private static int indexOf(Context c, String id) {
        List<TvInputInfo> all = QuickPanelActions.inputs(c);
        for (int i = 0; i < all.size(); i++) if (all.get(i).getId().equals(id)) return i;
        return -1;
    }

    /** {"id","label","isHdmi1"}: what the TV shows now. On Kynthos or an app it is the Kynthos home. */
    static JsonObject currentJson(Context c) {
        JsonObject o = new JsonObject();
        if (onHdmi && !currentId.isEmpty()) {
            o.addProperty("id", currentId);
            o.addProperty("label", currentIsHdmi1 ? TvInputLogic.label(name(c)) : currentLabel);
            o.addProperty("isHdmi1", currentIsHdmi1);
        } else if (onHdmi) {
            // Tuned by something that did not tell us which input (an older path): it is HDMI by our own switch.
            o.addProperty("id", "hdmi1");
            o.addProperty("label", TvInputLogic.label(name(c)));
            o.addProperty("isHdmi1", true);
        } else {
            o.addProperty("id", "kynthos");
            o.addProperty("label", "Kynthos");
            o.addProperty("isHdmi1", false);
        }
        return o;
    }

    /** Every input the TV lists (without hidden ones): [{id,label,type}], type "hdmi" or "other"; empty when none. */
    static JsonArray listJson(Context c) {
        JsonArray a = new JsonArray();
        try {
            for (TvInputInfo i : QuickPanelActions.inputs(c)) {
                JsonObject o = new JsonObject();
                o.addProperty("id", i.getId());
                o.addProperty("label", String.valueOf(i.loadLabel(c)));
                o.addProperty("type", i.getType() == TvInputInfo.TYPE_HDMI ? "hdmi" : "other");
                a.add(o);
            }
        } catch (RuntimeException ex) {
            Log.w(TAG, "inputs not listed: " + ex.getClass().getSimpleName());
        }
        return a;
    }

    /** Leaves HDMI for the Kynthos home. */
    static void toKynthos(Context c) {
        onHdmi = false;
        currentId = "";
        currentLabel = "";
        currentIsHdmi1 = false;
        try {
            c.startActivity(new Intent(c, KynthosLauncherActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (RuntimeException ex) {
            Log.w(TAG, "home did not open: " + ex.getClass().getSimpleName());
        }
        TvStateSync.refresh();
    }

    /** An app or Kynthos came to the front: the TV may have left HDMI (see {@link TvInputLogic#stillOnHdmi}). */
    static void noteScreen(Context c, String pkg) {
        if (!onHdmi) return;
        boolean isSystem = pkg.equals("android") || pkg.startsWith("com.android.systemui");
        boolean still = TvInputLogic.stillOnHdmi(true, switchedAt, SystemClock.elapsedRealtime(),
                pkg.equals(c.getPackageName()), isSystem);
        if (!still) {
            onHdmi = false;
            currentId = "";
            currentLabel = "";
            currentIsHdmi1 = false;
            TvStateSync.refresh();
            WallSync.push(c);
        }
    }

    /** The small label, about 2 seconds (a short toast), above whatever is on screen. */
    private static void toast(Context c, String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, text, Toast.LENGTH_SHORT).show());
    }
}
