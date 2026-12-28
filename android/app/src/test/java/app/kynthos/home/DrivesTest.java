package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class DrivesTest {
    private static KynthosApi.Drive drive(String root, long free) {
        KynthosApi.Drive d = new KynthosApi.Drive();
        d.root = root;
        d.free_bytes = free;
        return d;
    }

    @Test
    public void noDrivesGivesNull() {
        assertNull(Drives.pick(new ArrayList<>()));
        assertNull(Drives.pick((List<KynthosApi.Drive>) null));
        assertNull(Drives.pick((KynthosApi.Health) null));
    }

    @Test
    public void aSingleDriveIsTheOneEvenWithNoFreeSpace() {
        KynthosApi.Drive only = drive("E:\\", 0);
        assertSame(only, Drives.pick(Arrays.asList(only)));
    }

    @Test
    public void prefersTheRoomiestNonSystemDriveWithoutAssumingLetters() {
        KynthosApi.Drive system = drive("C:\\", 900);
        KynthosApi.Drive small = drive("X:\\", 100);
        KynthosApi.Drive big = drive("Z:\\", 500);
        assertSame(big, Drives.pick(Arrays.asList(system, small, big)));
    }

    @Test
    public void aSystemDriveWithMoreRoomIsStillSkippedWhenAnotherDriveExists() {
        KynthosApi.Drive system = drive("C:\\", 9000);
        KynthosApi.Drive other = drive("D:\\", 10);
        assertEquals("D:\\", Drives.pick(Arrays.asList(system, other)).root);
    }

    @Test
    public void theNamedSystemDriveIsSkippedWhereverItIsListed() {
        KynthosApi.Drive games = drive("D:\\", 50);
        KynthosApi.Drive system = drive("C:\\", 9000);
        KynthosApi.Drive big = drive("E:\\", 800);
        // The system drive is last, not first: the old "skip the first" rule would skip D: instead.
        assertSame(big, Drives.pick(Arrays.asList(games, big, system), "C:"));
        assertSame(games, Drives.pick(Arrays.asList(games, system), "C:"));
    }

    @Test
    public void theNamedSystemDriveMatchesWithAnyCaseOrSlash() {
        KynthosApi.Drive other = drive("D:\\", 5);
        KynthosApi.Drive system = drive("c:\\", 9000);
        assertSame(other, Drives.pick(Arrays.asList(other, system), "C:\\"));
        assertSame(other, Drives.pick(Arrays.asList(other, system), "c:"));
    }

    @Test
    public void aNamedSystemDriveWithNoFreeSpaceElsewhereGivesTheFirstOtherDrive() {
        KynthosApi.Drive a = drive("D:\\", 0);
        KynthosApi.Drive system = drive("C:\\", 9000);
        assertSame(a, Drives.pick(Arrays.asList(system, a, drive("E:\\", 0)), "C:"));
    }

    @Test
    public void aSystemDriveThatIsNotReportedFallsBackToSkippingTheFirst() {
        KynthosApi.Drive first = drive("C:\\", 9000);
        KynthosApi.Drive second = drive("D:\\", 10);
        assertSame(second, Drives.pick(Arrays.asList(first, second), "Q:"));
        assertSame(second, Drives.pick(Arrays.asList(first, second), null));
        assertSame(second, Drives.pick(Arrays.asList(first, second), "not a drive"));
    }

    @Test
    public void aLoneDriveIsKeptEvenWhenItIsTheNamedSystemDrive() {
        KynthosApi.Drive only = drive("C:\\", 10);
        assertSame(only, Drives.pick(Arrays.asList(only), "C:"));
    }

    @Test
    public void theHealthAnswerCarriesTheSystemDrive() {
        KynthosApi.Health h = new KynthosApi.Health();
        KynthosApi.Drive games = drive("D:\\", 50);
        KynthosApi.Drive system = drive("C:\\", 9000);
        h.drives = Arrays.asList(games, system);
        h.systemDrive = "C:";
        assertSame(games, Drives.pick(h));
        h.systemDrive = null; // an older PC: the first is skipped
        assertSame(system, Drives.pick(h));
    }

    @Test
    public void theDriveLetterIsReadFromAnyRootSpelling() {
        assertEquals("C:", Drives.letterOf("C:"));
        assertEquals("C:", Drives.letterOf("c:\\"));
        assertNull(Drives.letterOf("\\\\server\\share"));
        assertNull(Drives.letterOf(null));
        assertNull(Drives.letterOf(""));
    }

    @Test
    public void withNoFreeSpaceReportedItIsTheFirstDrive() {
        KynthosApi.Drive a = drive("C:\\", 0);
        KynthosApi.Drive b = drive("D:\\", 0);
        assertSame(a, Drives.pick(Arrays.asList(a, b)));
    }
}
