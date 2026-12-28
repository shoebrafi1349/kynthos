package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** "This PC has a new security key": when the page shows, and what it says. */
public class KeyChangeTest {
    private static final String ID = "0123456789abcdef";
    private static final String OLD_FP = "a".repeat(64);
    private static final String NEW_FP = "b".repeat(64);

    @Test
    public void samePcWithADifferentCertificateIsANewKey() {
        assertTrue(KeyChange.isNewKey(ID, OLD_FP, "", ID, NEW_FP));
        assertTrue(KeyChange.isNewKey(ID.toUpperCase(), OLD_FP, "", ID, NEW_FP));
    }

    @Test
    public void theSameCertificateIsNotANewKey() {
        assertFalse(KeyChange.isNewKey(ID, OLD_FP, "", ID, OLD_FP));
        assertFalse(KeyChange.isNewKey(ID, "", OLD_FP, ID, OLD_FP));
        assertFalse(KeyChange.isNewKey(ID, OLD_FP, NEW_FP, ID, NEW_FP));
    }

    @Test
    public void aDifferentPcIsNeverANewKey() {
        assertFalse(KeyChange.isNewKey(ID, OLD_FP, "", "fedcba9876543210", NEW_FP));
    }

    @Test
    public void missingOrBrokenPiecesNeverShowThePage() {
        assertFalse(KeyChange.isNewKey("", OLD_FP, "", ID, NEW_FP));
        assertFalse(KeyChange.isNewKey(ID, "", "", ID, NEW_FP));
        assertFalse(KeyChange.isNewKey(ID, OLD_FP, "", "", NEW_FP));
        assertFalse(KeyChange.isNewKey(ID, OLD_FP, "", ID, ""));
        assertFalse(KeyChange.isNewKey(ID, OLD_FP, "", ID, "not a fingerprint"));
        assertFalse(KeyChange.isNewKey(ID, OLD_FP, "", "zz", NEW_FP));
        assertFalse(KeyChange.isNewKey(null, null, null, null, null));
    }

    @Test
    public void thePageSaysItInPlainWordsAndOffersPairAgain() {
        KynthosPcState.Page p = KynthosPcState.keyChanged("MY-LAPTOP");
        assertEquals("MY-LAPTOP has a new security key", p.title);
        assertEquals("Pair it again to keep using it. You will confirm on the PC.", p.body);
        assertEquals(1, p.acts.size());
        assertEquals("Pair again", p.acts.get(0).label);
        assertEquals("Your PC has a new security key", KynthosPcState.keyChanged("").title);
        assertFalse((p.title + p.body).contains("—"));
    }

    @Test
    public void aNewKeyWinsOverNotAnswering() {
        assertEquals(KynthosPcState.Library.KEY_CHANGED, KynthosPcState.library(true, false, false, true, 3, 0));
        assertEquals(KynthosPcState.Library.UNREACHABLE, KynthosPcState.library(true, false, false, false, 3, 0));
        assertEquals(KynthosPcState.Library.LOADING, KynthosPcState.library(false, false, false, true, 0, 0));
    }
}
