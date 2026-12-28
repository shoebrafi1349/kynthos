package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class MemoryTrimTest {
    @Test
    public void trimLevelsMapToWhatIsReleased() {
        assertEquals(MemoryTrim.Level.NONE, MemoryTrim.forTrimLevel(5));
        assertEquals(MemoryTrim.Level.SOME, MemoryTrim.forTrimLevel(10));
        assertEquals(MemoryTrim.Level.SOME, MemoryTrim.forTrimLevel(15));
        assertEquals(MemoryTrim.Level.ALL, MemoryTrim.forTrimLevel(20));
        assertEquals(MemoryTrim.Level.ALL, MemoryTrim.forTrimLevel(80));
    }

    @Test
    public void onlyTwoHeroesAreKeptAndTheOldestGoesFirst() {
        List<String> held = Collections.emptyList();
        held = MemoryTrim.after(held, "a", 2);
        held = MemoryTrim.after(held, "b", 2);
        assertEquals(Arrays.asList("a", "b"), held);
        assertEquals(Collections.singletonList("a"), MemoryTrim.evictions(held, "c", 2));
        assertEquals(Arrays.asList("b", "c"), MemoryTrim.after(held, "c", 2));
    }

    @Test
    public void wantingAHeroAlreadyHeldEvictsNothingAndMakesItNewest() {
        List<String> held = Arrays.asList("a", "b");
        assertEquals(Collections.emptyList(), MemoryTrim.evictions(held, "a", 2));
        assertEquals(Arrays.asList("b", "a"), MemoryTrim.after(held, "a", 2));
    }

    @Test
    public void theCallersListIsNeverChanged() {
        List<String> held = Arrays.asList("a", "b");
        MemoryTrim.evictions(held, "c", 2);
        MemoryTrim.after(held, "c", 2);
        assertEquals(Arrays.asList("a", "b"), held);
    }
}
