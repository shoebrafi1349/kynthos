package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class AlarmStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void aNewPhoneStartsWithNoAlarms() {
        File file = new File(tmp.getRoot(), "missing-alarms.json");
        List<Alarm> list = AlarmStore.load(file);
        assertNotNull(list);
        assertEquals(0, list.size());
    }

    @Test
    public void roundTripSerializationPreservesAllFields() {
        File file = new File(tmp.getRoot(), "alarms.json");

        List<Alarm> original = new ArrayList<>();
        Alarm a1 = new Alarm(
                100L,
                450,
                "Early bird",
                new int[]{1, 1, 1, 1, 1, 0, 0},
                true,
                false,
                true,
                false,
                new AlarmSound("spotify", "Wake up gently", "spotify:playlist:123"),
                "Soft bells",
                60,
                15,
                5,
                10
        );
        original.add(a1);

        List<Alarm> missed = new ArrayList<>();
        Alarm m1 = a1.copy();
        m1.label = "Missed early bird";
        missed.add(m1);

        assertTrue(AlarmStore.saveState(file, original, missed));

        AlarmStore.AlarmsState loaded = AlarmStore.loadState(file);
        assertEquals(1, loaded.alarms.size());
        Alarm loadedA1 = loaded.alarms.get(0);
        assertEquals(100L, loadedA1.id);
        assertEquals(450, loadedA1.t);
        assertEquals("Early bird", loadedA1.label);
        assertTrue(loadedA1.on);
        assertFalse(loadedA1.nap);
        assertTrue(loadedA1.skip);
        assertFalse(loadedA1.q);
        assertEquals("spotify", loadedA1.snd.src);
        assertEquals("Wake up gently", loadedA1.snd.name);
        assertEquals("Soft bells", loadedA1.fb);
        assertEquals(60, loadedA1.gentle);
        assertEquals(15, loadedA1.snooze);
        assertEquals(5, loadedA1.maxSn);
        assertEquals(10, loadedA1.silence);

        assertEquals(1, loaded.missed.size());
        assertEquals("Missed early bird", loaded.missed.get(0).label);
    }

    @Test
    public void atomicRecoveryLeavesExistingFileIntactIfNewCorrupted() throws Exception {
        File file = new File(tmp.getRoot(), "stable-alarms.json");

        List<Alarm> stableList = new ArrayList<>();
        stableList.add(new Alarm(1L, 400, "Stable", new int[7], true, false, false, false, new AlarmSound(), "Morning light", 30, 10, 3, 10));
        assertTrue(AlarmStore.save(file, stableList));

        // Create a corrupted .new sibling file
        File newFile = new File(file.getPath() + ".new");
        try (FileOutputStream os = new FileOutputStream(newFile)) {
            os.write("{corrupt-json".getBytes(StandardCharsets.UTF_8));
        }

        // Reading file should safely read the stable file, ignoring or unaffected by corrupt .new
        List<Alarm> reloaded = AlarmStore.load(file);
        assertEquals(1, reloaded.size());
        assertEquals("Stable", reloaded.get(0).label);
    }

    @Test
    public void flushQueueDispatchesAndClearsQueueFlag() throws Exception {
        File file = new File(tmp.getRoot(), "queue-test.json");

        List<Alarm> list = new ArrayList<>();
        Alarm queued1 = new Alarm(101L, 360, "Q1", new int[7], true, false, false, true, new AlarmSound(), "Morning light", 15, 5, 1, 5);
        Alarm notQueued = new Alarm(102L, 420, "Q2", new int[7], true, false, false, false, new AlarmSound(), "Morning light", 15, 5, 1, 5);
        list.add(queued1);
        list.add(notQueued);
        assertTrue(AlarmStore.save(file, list));

        KynthosApi mockApi = mock(KynthosApi.class);
        doNothing().when(mockApi).tvEvent(anyString(), anyString());

        int flushed = AlarmStore.flushQueue(file, mockApi);
        assertEquals(1, flushed);

        List<Alarm> after = AlarmStore.load(file);
        assertEquals(2, after.size());
        assertFalse(after.get(0).q);
        assertFalse(after.get(1).q);
    }
}
