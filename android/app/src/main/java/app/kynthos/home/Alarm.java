package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Objects;

/**
 * Kynthos TV alarm model.
 * Alarms are managed on the phone and ring on the TV when the TV is on.
 */
public final class Alarm {
    public static final String[] DAY_NAMES = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    public static final String[] DAY_LETTERS = {"M", "T", "W", "T", "F", "S", "S"};
    public static final String[] TONES = {"Morning light", "Soft bells", "Birdsong", "Classic beep"};

    public long id;
    public int t; // Minutes from midnight (0 to 1439)
    public String label;
    public int[] days; // 7 entries: index 0 is Monday, index 6 is Sunday
    public boolean on;
    public boolean nap;
    public boolean skip;
    public boolean q; // WAITING TO SEND indicator
    public AlarmSound snd;
    public String fb; // Fallback tone
    public int gentle; // Gentle wake duration in seconds (0, 15, 30, 60)
    public int snooze; // Snooze duration in minutes (5, 10, 15)
    public int maxSn; // Maximum snoozes allowed (0, 1, 3, 5)
    public int silence; // Auto-silence duration in minutes (1, 5, 10)
    long at; // When a nap or one-time alarm rings (epoch ms), 0 for repeating ones; the phone clears it up afterwards

    public Alarm() {
        this.id = System.currentTimeMillis();
        this.t = 7 * 60;
        this.label = "";
        this.days = new int[]{1, 1, 1, 1, 1, 0, 0};
        this.on = true;
        this.nap = false;
        this.skip = false;
        this.q = false;
        this.snd = new AlarmSound(AlarmSound.SRC_TONE, "Morning light");
        this.fb = "Morning light";
        this.gentle = 30;
        this.snooze = 10;
        this.maxSn = 3;
        this.silence = 10;
    }

    public Alarm(long id, int t, String label, int[] days, boolean on, boolean nap, boolean skip,
                    boolean q, AlarmSound snd, String fb, int gentle, int snooze, int maxSn, int silence) {
        this.id = id;
        this.t = t;
        this.label = label != null ? label : "";
        this.days = days != null ? Arrays.copyOf(days, 7) : new int[7];
        this.on = on;
        this.nap = nap;
        this.skip = skip;
        this.q = q;
        this.snd = snd != null ? snd : new AlarmSound();
        this.fb = fb != null ? fb : "Morning light";
        this.gentle = gentle;
        this.snooze = snooze;
        this.maxSn = maxSn;
        this.silence = silence;
    }

    public static final class Time12 {
        public final int h;
        public final String m;
        public final String ap;
        public final String s;

        public Time12(int h, String m, String ap, String s) {
            this.h = h;
            this.m = m;
            this.ap = ap;
            this.s = s;
        }
    }

    public static Time12 splitTime12(int tMinutes) {
        int total = (tMinutes % 1440 + 1440) % 1440;
        int h24 = total / 60;
        int min = total % 60;
        String ap = h24 >= 12 ? "PM" : "AM";
        int h12 = h24 % 12;
        if (h12 == 0) h12 = 12;
        String mStr = (min < 10 ? "0" : "") + min;
        String s = h12 + ":" + mStr + " " + ap;
        return new Time12(h12, mStr, ap, s);
    }

    public static String formatTime12(int tMinutes) {
        return splitTime12(tMinutes).s;
    }

    public String formatTime12() {
        return formatTime12(this.t);
    }

    public String daysSummary() {
        int n = 0;
        if (days != null) {
            for (int v : days) {
                if (v != 0) n++;
            }
        }
        if (n == 0) {
            return nap ? "Nap timer" : "Once";
        }
        if (n == 7) {
            return "Every day";
        }
        if (n == 5 && days[5] == 0 && days[6] == 0) {
            return "Weekdays";
        }
        if (n == 2 && days[5] != 0 && days[6] != 0) {
            return "Weekends";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            if (days != null && days[i] != 0) {
                if (sb.length() > 0) sb.append(" ");
                sb.append(DAY_NAMES[i]);
            }
        }
        return sb.toString();
    }

    public static int currentDayIndex(Calendar cal) {
        return (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7;
    }

    public static int currentNowMinutes(Calendar cal) {
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
    }

    /** Minutes from midnight, from "390" (saved here) or "06:30" (sent through the PC). */
    static int minutesOf(String t) {
        int colon = t.indexOf(':');
        int m = colon < 0 ? Integer.parseInt(t) : Integer.parseInt(t.substring(0, colon)) * 60 + Integer.parseInt(t.substring(colon + 1));
        if (m < 0 || m > 1439) throw new IllegalArgumentException("not a time of day: " + t);
        return m;
    }

    public Integer untilMin() {
        Calendar cal = Calendar.getInstance();
        return untilMin(currentNowMinutes(cal), currentDayIndex(cal));
    }

    public Integer untilMin(int nowMinutes, int todayDayIndex) {
        int count = 0;
        if (days != null) {
            for (int d : days) {
                if (d != 0) count++;
            }
        }
        int skipped = skip ? 1 : 0;
        int normT = (t % 1440 + 1440) % 1440;
        for (int d = 0; d < 14; d++) {
            int day = (todayDayIndex + d) % 7;
            if (count > 0 && (days == null || days[day] == 0)) {
                continue;
            }
            int diff = d * 1440 + normT - nowMinutes;
            if (diff <= 0) {
                continue;
            }
            if (skipped > 0) {
                skipped--;
                continue;
            }
            return diff;
        }
        return null;
    }

    public static String untilText(Integer m, int nowMinutes, int todayDayIndex) {
        if (m == null) return "No upcoming alarm";
        if (m < 60) return "in " + m + " min";
        if (m < 1440) {
            int hours = m / 60;
            int mins = m % 60;
            return "in " + hours + " h" + (mins > 0 ? " " + mins + " min" : "");
        }
        int futureMinutes = (nowMinutes + m) % 1440;
        int futureDay = (todayDayIndex + (nowMinutes + m) / 1440) % 7;
        return DAY_NAMES[futureDay] + " " + formatTime12(futureMinutes);
    }

    public Alarm copy() {
        Alarm copy = new Alarm(
                this.id,
                this.t,
                this.label,
                this.days != null ? Arrays.copyOf(this.days, 7) : new int[7],
                this.on,
                this.nap,
                this.skip,
                this.q,
                this.snd != null ? this.snd.copy() : new AlarmSound(),
                this.fb,
                this.gentle,
                this.snooze,
                this.maxSn,
                this.silence
        );
        copy.at = this.at;
        return copy;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("t", t);
        o.addProperty("label", label != null ? label : "");
        JsonArray da = new JsonArray();
        if (days != null) {
            for (int d : days) da.add(d);
        }
        o.add("days", da);
        o.addProperty("on", on);
        o.addProperty("nap", nap);
        o.addProperty("skip", skip);
        o.addProperty("q", q);
        o.add("snd", snd != null ? snd.toJson() : new AlarmSound().toJson());
        o.addProperty("fb", fb != null ? fb : "Morning light");
        o.addProperty("gentle", gentle);
        o.addProperty("snooze", snooze);
        o.addProperty("maxSn", maxSn);
        o.addProperty("silence", silence);
        if (at > 0) o.addProperty("at", at);
        return o;
    }

    public static Alarm fromJson(JsonObject o) {
        if (o == null) return new Alarm();
        long id = o.has("id") ? o.get("id").getAsLong() : System.currentTimeMillis();
        int t = o.has("t") ? minutesOf(o.get("t").getAsString()) : 420;
        String label = o.has("label") && !o.get("label").isJsonNull() ? o.get("label").getAsString() : "";
        int[] days = new int[7];
        if (o.has("days") && o.get("days").isJsonArray()) {
            JsonArray arr = o.getAsJsonArray("days");
            for (int i = 0; i < Math.min(arr.size(), 7); i++) {
                days[i] = arr.get(i).getAsInt();
            }
        }
        boolean on = !o.has("on") || o.get("on").getAsBoolean();
        boolean nap = o.has("nap") && o.get("nap").getAsBoolean();
        boolean skip = o.has("skip") && o.get("skip").getAsBoolean();
        boolean q = o.has("q") && o.get("q").getAsBoolean();
        AlarmSound snd = o.has("snd") && o.get("snd").isJsonObject()
                ? AlarmSound.fromJson(o.getAsJsonObject("snd"))
                : new AlarmSound();
        String fb = o.has("fb") && !o.get("fb").isJsonNull() ? o.get("fb").getAsString() : "Morning light";
        int gentle = o.has("gentle") ? o.get("gentle").getAsInt() : 30;
        int snooze = o.has("snooze") ? o.get("snooze").getAsInt() : 10;
        int maxSn = o.has("maxSn") ? o.get("maxSn").getAsInt() : 3;
        int silence = o.has("silence") ? o.get("silence").getAsInt() : 10;

        Alarm alarm = new Alarm(id, t, label, days, on, nap, skip, q, snd, fb, gentle, snooze, maxSn, silence);
        alarm.at = o.has("at") ? o.get("at").getAsLong() : 0L;
        return alarm;
    }

    /** A new phone has no alarms: nothing may ring on the TV that the person did not make. */
    public static List<Alarm> defaultAlarms() {
        return new ArrayList<>();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Alarm kynthosAlarm = (Alarm) o;
        return id == kynthosAlarm.id
                && t == kynthosAlarm.t
                && on == kynthosAlarm.on
                && nap == kynthosAlarm.nap
                && skip == kynthosAlarm.skip
                && q == kynthosAlarm.q
                && gentle == kynthosAlarm.gentle
                && snooze == kynthosAlarm.snooze
                && maxSn == kynthosAlarm.maxSn
                && silence == kynthosAlarm.silence
                && Objects.equals(label, kynthosAlarm.label)
                && Arrays.equals(days, kynthosAlarm.days)
                && Objects.equals(snd, kynthosAlarm.snd)
                && Objects.equals(fb, kynthosAlarm.fb);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(id, t, label, on, nap, skip, q, snd, fb, gentle, snooze, maxSn, silence);
        result = 31 * result + Arrays.hashCode(days);
        return result;
    }
}
