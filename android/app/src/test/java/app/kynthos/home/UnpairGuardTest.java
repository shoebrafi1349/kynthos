package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class UnpairGuardTest {
    private static final String FP = "aa".repeat(32);
    private static final String LAN_FP = "bb".repeat(32);
    private static final String OTHER = "cc".repeat(32);

    @Test
    public void matchOnPinnedFingerprintConfirms() {
        assertEquals(UnpairGuard.Decision.CONFIRM, UnpairGuard.decide(FP, LAN_FP, false, FP));
    }

    @Test
    public void matchIsCaseAndColonInsensitive() {
        String colons = FP.toUpperCase().replaceAll("(..)(?!$)", "$1:");
        assertEquals(UnpairGuard.Decision.CONFIRM, UnpairGuard.decide(FP, "", false, colons));
    }

    @Test
    public void matchOnLanFingerprintConfirms() {
        assertEquals(UnpairGuard.Decision.CONFIRM, UnpairGuard.decide(FP, LAN_FP, false, LAN_FP));
    }

    @Test
    public void otherFingerprintIsIgnored() {
        assertEquals(UnpairGuard.Decision.IGNORE, UnpairGuard.decide(FP, LAN_FP, false, OTHER));
    }

    @Test
    public void missingFingerprintIsIgnored() {
        assertEquals(UnpairGuard.Decision.IGNORE, UnpairGuard.decide(FP, LAN_FP, false, null));
        assertEquals(UnpairGuard.Decision.IGNORE, UnpairGuard.decide(FP, LAN_FP, false, ""));
    }

    @Test
    public void emptySavedPinsNeverConfirm() {
        assertEquals(UnpairGuard.Decision.IGNORE, UnpairGuard.decide("", "", false, OTHER));
    }

    @Test
    public void helloFailureKeeps() {
        assertEquals(UnpairGuard.Decision.KEEP, UnpairGuard.decide(FP, LAN_FP, true, FP));
    }
}
