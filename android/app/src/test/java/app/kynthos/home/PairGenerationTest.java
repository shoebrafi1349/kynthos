package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PairGenerationTest {
    @Test
    public void aFinishedPairingMakesEarlierScreensRebuildTheirClient() {
        int seen = PairGeneration.current();
        assertFalse(PairGeneration.changedSince(seen));
        PairGeneration.bump();
        assertTrue(PairGeneration.changedSince(seen));
        assertFalse(PairGeneration.changedSince(PairGeneration.current()));
    }

    @Test
    public void aPairingResetsThatPcsRoutePicks() {
        KynthosRoute.forPc("pc-gen-test");
        KynthosRoute.reset("pc-gen-test");
        KynthosRoute.reset(null);
        KynthosRoute.reset("");
    }
}
