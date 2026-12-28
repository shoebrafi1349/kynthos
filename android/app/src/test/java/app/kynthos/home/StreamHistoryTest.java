package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

public class StreamHistoryTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");

    private static StreamHistory.Tally seconds(int n, float mbps, int rtt, float loss) {
        StreamHistory.Tally t = StreamHistory.Tally.EMPTY;
        for (int i = 0; i < n; i++) t = t.add(mbps, rtt, loss);
        return t;
    }

    private static StreamHistory.Entry entry(String net, float rate, float rtt, float loss, int seconds) {
        return new StreamHistory.Entry(1000L, net, "1080p60", rate, rtt, loss, seconds);
    }

    @Test
    public void tallyAveragesWhatWasMeasured() {
        StreamHistory.Tally t = seconds(10, 20f, 6, 0.5f).add(-1f, 6, 0.5f);
        assertEquals(11, t.seconds);
        assertEquals(20f, t.avgRate(), 0.001f);
        assertEquals(6f, t.avgRtt(), 0.001f);
        assertEquals(0.5f, t.avgLoss(), 0.001f);
    }

    @Test
    public void aValueNeverMeasuredStaysMinusOne() {
        StreamHistory.Tally t = seconds(12, -1f, -1, 0f);
        assertEquals(-1f, t.avgRate(), 0f);
        assertEquals(-1f, t.avgRtt(), 0f);
        assertEquals(-1f, t.avgLoss(), 0f);
    }

    @Test
    public void aTooShortStreamMakesNoEntry() {
        assertNull(seconds(StreamHistory.MIN_SECONDS - 1, 10f, 5, 0f).toEntry(1L, "home", "720p30"));
        assertNotNull(seconds(StreamHistory.MIN_SECONDS, 10f, 5, 0f).toEntry(1L, "home", "720p30"));
    }

    @Test
    public void anEntryRoundTripsThroughItsLineAndMapsHaloToHome() {
        StreamHistory.Entry e = entry("home", 38.25f, 6f, 0.1f, 600);
        StreamHistory.Entry back = StreamHistory.Entry.parse(e.serialize());
        assertNotNull(back);
        assertEquals("home", back.net);
        assertEquals("1080p60", back.picture);
        assertEquals(38.25f, back.rate, 0.01f);
        assertEquals(600, back.seconds);

        StreamHistory.Entry legacyHalo = StreamHistory.Entry.parse(entry("halo", 24f, 8f, 0.2f, 120).serialize());
        assertNotNull(legacyHalo);
        assertEquals("home", legacyHalo.net);
    }

    @Test
    public void damagedLinesAreSkipped() {
        assertNull(StreamHistory.Entry.parse(""));
        assertNull(StreamHistory.Entry.parse("1|home|x|a|b|c|d"));
        assertNull(StreamHistory.Entry.parse(null));
    }

    @Test
    public void theListKeepsTheNewestFirstAndCapsIt() {
        List<StreamHistory.Entry> list = new ArrayList<>();
        for (int i = 0; i < StreamHistory.KEEP + 5; i++) list = StreamHistory.with(list, entry("home", i, 5, 0, 20));
        assertEquals(StreamHistory.KEEP, list.size());
        assertEquals(StreamHistory.KEEP + 4, list.get(0).rate, 0.001f);
        assertEquals(list, StreamHistory.with(list, null));
    }

    @Test
    public void theSummaryWeighsByDurationAndCountsLegacyHaloAsHome() {
        List<StreamHistory.Entry> list = new ArrayList<>();
        list.add(entry("halo", 100f, 4f, 0f, 100));
        list.add(entry("away", 5f, 90f, 4f, 100));
        list.add(entry("home", 40f, 6f, 1f, 300));
        StreamHistory.Summary s = StreamHistory.summary(list, "home");
        assertEquals(2, s.streams);
        assertEquals(55f, s.rate, 0.01f);
        assertEquals(5.5f, s.rtt, 0.01f);
        assertEquals(0.75f, s.loss, 0.01f);
        assertEquals(2, StreamHistory.forNet(list, "home", 10).size());
    }

    @Test
    public void aNetworkWithNoStreamsHasNoNumbers() {
        StreamHistory.Summary s = StreamHistory.summary(new ArrayList<StreamHistory.Entry>(), "mobile");
        assertEquals(0, s.streams);
        assertEquals(-1f, s.rate, 0f);
        assertEquals("-", StreamHistory.speedText(s.rate));
        assertEquals("-", StreamHistory.delayText(s.rtt));
        assertEquals("-", StreamHistory.lossText(s.loss));
    }

    @Test
    public void numbersReadInPlainWords() {
        assertEquals("120 Mb/s", StreamHistory.speedText(119.6f));
        assertEquals("4.5 Mb/s", StreamHistory.speedText(4.5f));
        assertEquals("6 ms", StreamHistory.delayText(5.6f));
        assertEquals("0.1%", StreamHistory.lossText(0.1f));
        assertEquals("1080p60", StreamHistory.pictureText(1080, 60));
    }

    @Test
    public void whenSaysTodayYesterdayOrTheDate() {
        Calendar c = Calendar.getInstance(IST);
        c.clear();
        c.set(2026, Calendar.NOVEMBER, 30, 21, 10);
        long now = c.getTimeInMillis();
        c.set(2026, Calendar.NOVEMBER, 30, 18, 2);
        assertEquals("Today 18:02", StreamHistory.whenText(c.getTimeInMillis(), now, IST));
        c.set(2026, Calendar.NOVEMBER, 29, 23, 59);
        assertEquals("Yesterday", StreamHistory.whenText(c.getTimeInMillis(), now, IST));
        c.set(2026, Calendar.NOVEMBER, 20, 9, 0);
        assertEquals("20 Nov", StreamHistory.whenText(c.getTimeInMillis(), now, IST));
    }
}
