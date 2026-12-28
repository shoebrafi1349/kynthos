package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import java.util.Calendar;
import java.util.TimeZone;
import org.junit.Test;

public class GameBackupTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");

    /** An epoch-millisecond string for a local day and hour in IST (the parser takes plain digits as epoch ms). */
    private static String at(int day, int hour) {
        Calendar c = Calendar.getInstance(IST);
        c.clear();
        c.set(2026, Calendar.NOVEMBER, day, hour, 0, 0);
        return String.valueOf(c.getTimeInMillis());
    }

    private static long now() {
        return Long.parseLong(at(12, 21)); // Thursday 12 Nov 2026, 21:00
    }

    @Test
    public void todayAndYesterdayAreNamedAsSuch() {
        assertEquals("last backup today", GameBackup.line(at(12, 1), now(), IST));
        assertEquals("last backup yesterday", GameBackup.line(at(11, 23), now(), IST));
    }

    @Test
    public void withinTheWeekItIsTheWeekday() {
        assertEquals("last backup Saturday", GameBackup.line(at(7, 10), now(), IST));
    }

    @Test
    public void olderThanAWeekIsTheDate() {
        assertEquals("last backup 3 Nov", GameBackup.line(at(3, 10), now(), IST));
    }

    @Test
    public void noBackupOrAFutureTimeSaysNoBackupYet() {
        assertEquals("no backup yet", GameBackup.line(null, now(), IST));
        assertEquals("no backup yet", GameBackup.line(at(20, 10), now(), IST));
    }
}
