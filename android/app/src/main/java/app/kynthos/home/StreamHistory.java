package app.kynthos.home;

import android.content.Context;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * A short local history of what each stream really measured (round 81, Settings > Stream quality > Connection, and
 * round 80, Connection details). One entry per stream: the network it ran on, the picture, and the average speed,
 * delay and loss over the seconds the stream measured them. Nothing is estimated: a number that was never measured
 * stays -1 and the screens say "Not measured yet". The pure parts (tally, entries, averages, words) are unit
 * tested; only {@link #load} and {@link #record} touch Android.
 */
final class StreamHistory {
    /** Streams kept. */
    static final int KEEP = 30;
    /** Streams shorter than this are not worth a row. */
    static final int MIN_SECONDS = 10;
    /** The most recent streams on one network that its averages come from. */
    static final int AVERAGE_OVER = 10;
    /** A dash: the page's own line says the numbers appear after a stream. */
    static final String NOT_MEASURED = "-";

    private static final String PREFS = "kynthos_stream_history";
    private static final String KEY = "entries";

    private StreamHistory() {}

    /** One stream's running totals; a second with no measurement for a value does not count towards it. Immutable. */
    static final class Tally {
        static final Tally EMPTY = new Tally(0, 0, 0, 0, 0, 0, 0);

        final int seconds;
        private final float rateSum;
        private final int rateN;
        private final float rttSum;
        private final int rttN;
        private final float lossSum;
        private final int lossN;

        private Tally(int seconds, float rateSum, int rateN, float rttSum, int rttN, float lossSum, int lossN) {
            this.seconds = seconds;
            this.rateSum = rateSum;
            this.rateN = rateN;
            this.rttSum = rttSum;
            this.rttN = rttN;
            this.lossSum = lossSum;
            this.lossN = lossN;
        }

        /** One more second. Speed and delay below zero were not measured; loss counts once a delay exists. */
        Tally add(float mbps, int rttMs, float lossPercent) {
            boolean hasRate = mbps >= 0;
            boolean hasRtt = rttMs >= 0;
            return new Tally(seconds + 1,
                    rateSum + (hasRate ? mbps : 0), rateN + (hasRate ? 1 : 0),
                    rttSum + (hasRtt ? rttMs : 0), rttN + (hasRtt ? 1 : 0),
                    lossSum + (hasRtt ? lossPercent : 0), lossN + (hasRtt ? 1 : 0));
        }

        float avgRate() {
            return rateN == 0 ? -1f : rateSum / rateN;
        }

        float avgRtt() {
            return rttN == 0 ? -1f : rttSum / rttN;
        }

        float avgLoss() {
            return lossN == 0 ? -1f : lossSum / lossN;
        }

        /** The row for a finished stream, or null when it was too short to say anything. */
        Entry toEntry(long whenMs, String net, String picture) {
            if (seconds < MIN_SECONDS) return null;
            return new Entry(whenMs, net, picture, avgRate(), avgRtt(), avgLoss(), seconds);
        }
    }

    /** One finished stream. */
    static final class Entry {
        final long whenMs;
        final String net;
        final String picture;
        final float rate;
        final float rtt;
        final float loss;
        final int seconds;

        Entry(long whenMs, String net, String picture, float rate, float rtt, float loss, int seconds) {
            this.whenMs = whenMs;
            this.net = net;
            this.picture = picture;
            this.rate = rate;
            this.rtt = rtt;
            this.loss = loss;
            this.seconds = seconds;
        }

        String serialize() {
            return String.format(Locale.US, "%d|%s|%s|%.2f|%.1f|%.2f|%d", whenMs, net, picture, rate, rtt, loss, seconds);
        }

        /** Legacy "halo" repeater entries load and count as "home". */
        static String normalizeNet(String net) {
            return "halo".equals(net) ? "home" : net;
        }

        /** The entry {@link #serialize} wrote, or null when the line is damaged. */
        static Entry parse(String line) {
            if (line == null) return null;
            String[] p = line.split("\\|", -1);
            if (p.length != 7) return null;
            try {
                return new Entry(Long.parseLong(p[0]), normalizeNet(p[1]), p[2], Float.parseFloat(p[3]), Float.parseFloat(p[4]),
                        Float.parseFloat(p[5]), Integer.parseInt(p[6]));
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    /** Averages for one network; each is -1 when no stream there measured it. */
    static final class Summary {
        final float rate;
        final float rtt;
        final float loss;
        final int streams;

        Summary(float rate, float rtt, float loss, int streams) {
            this.rate = rate;
            this.rtt = rtt;
            this.loss = loss;
            this.streams = streams;
        }
    }

    /** {@code entries} (newest first) with {@code entry} on top, at most {@link #KEEP}. A null entry changes nothing. */
    static List<Entry> with(List<Entry> entries, Entry entry) {
        List<Entry> next = new ArrayList<>();
        if (entry != null) next.add(entry);
        next.addAll(entries);
        return Collections.unmodifiableList(next.size() > KEEP ? new ArrayList<>(next.subList(0, KEEP)) : next);
    }

    /** The streams on one network, newest first, at most {@code limit}. */
    static List<Entry> forNet(List<Entry> entries, String net, int limit) {
        String want = Entry.normalizeNet(net);
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (out.size() >= limit) break;
            if (Entry.normalizeNet(e.net).equals(want)) out.add(e);
        }
        return out;
    }

    /** The average over the latest {@link #AVERAGE_OVER} streams on a network, weighted by how long each ran. */
    static Summary summary(List<Entry> entries, String net) {
        float[] sum = new float[3];
        int[] weight = new int[3];
        List<Entry> used = forNet(entries, net, AVERAGE_OVER);
        for (Entry e : used) {
            float[] v = {e.rate, e.rtt, e.loss};
            for (int i = 0; i < 3; i++) {
                if (v[i] < 0) continue;
                sum[i] += v[i] * e.seconds;
                weight[i] += e.seconds;
            }
        }
        float[] avg = new float[3];
        for (int i = 0; i < 3; i++) avg[i] = weight[i] == 0 ? -1f : sum[i] / weight[i];
        return new Summary(avg[0], avg[1], avg[2], used.size());
    }

    // ------------------------------------------------------------------ words

    /** "38 Mb/s" or "4.5 Mb/s"; "Not measured yet" when negative. */
    static String speedText(float mbps) {
        if (mbps < 0) return NOT_MEASURED;
        return mbps >= 10 ? Math.round(mbps) + " Mb/s" : String.format(Locale.US, "%.1f Mb/s", mbps);
    }

    static String delayText(float ms) {
        return ms < 0 ? NOT_MEASURED : Math.round(ms) + " ms";
    }

    static String lossText(float percent) {
        return percent < 0 ? NOT_MEASURED : String.format(Locale.US, "%.1f%%", percent);
    }

    /** "Today 21:10", "Yesterday", or "28 Nov" for anything older. */
    static String whenText(long whenMs, long nowMs, TimeZone zone) {
        Calendar then = Calendar.getInstance(zone, Locale.US);
        then.setTimeInMillis(whenMs);
        Calendar now = Calendar.getInstance(zone, Locale.US);
        now.setTimeInMillis(nowMs);
        int dayGap = dayNumber(now) - dayNumber(then);
        if (dayGap == 0) return String.format(Locale.US, "Today %02d:%02d", then.get(Calendar.HOUR_OF_DAY), then.get(Calendar.MINUTE));
        if (dayGap == 1) return "Yesterday";
        String[] months = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
        return then.get(Calendar.DAY_OF_MONTH) + " " + months[then.get(Calendar.MONTH)];
    }

    private static int dayNumber(Calendar c) {
        return c.get(Calendar.YEAR) * 366 + c.get(Calendar.DAY_OF_YEAR);
    }

    /** "1080p60": the picture a stream ran at, short enough for a table cell. */
    static String pictureText(int height, int fps) {
        return height + "p" + fps;
    }

    // ------------------------------------------------------------------ storage

    static List<Entry> load(Context c) {
        String raw = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "");
        List<Entry> out = new ArrayList<>();
        for (String line : raw.split("\n")) {
            Entry e = Entry.parse(line);
            if (e != null) out.add(e);
        }
        return out;
    }

    /** Adds a finished stream (null: too short, nothing is saved). */
    static void record(Context c, Entry entry) {
        if (entry == null) return;
        StringBuilder sb = new StringBuilder();
        for (Entry e : with(load(c), entry)) sb.append(e.serialize()).append('\n');
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, sb.toString()).apply();
    }
}
