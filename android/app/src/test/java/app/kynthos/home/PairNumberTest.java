package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The matching number must equal the one the PC works out (vectors from pair_number.rs). */
public class PairNumberTest {
    private static final String FP = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";

    @Test
    public void matchesThePcVectorForACodeOnTheHomeNetwork() {
        assertEquals("8294", PairNumber.compute(FP, "482917"));
    }

    @Test
    public void matchesThePcVectorForANonceWithoutACertificate() {
        assertEquals("0881", PairNumber.compute("", "k3J9x2Qw7Lm1"));
    }

    @Test
    public void theCertificateFingerprintIsReadInLowerCase() {
        assertEquals(PairNumber.compute(FP, "482917"), PairNumber.compute(FP.toUpperCase(), "482917"));
    }

    @Test
    public void aDifferentCertificateOrSecretChangesTheNumber() {
        int same = 0;
        for (int i = 1; i <= 200; i++) {
            String other = String.format("%064x", i);
            if (PairNumber.compute(other, "482917").equals(PairNumber.compute(FP, "482917"))) same++;
        }
        assertTrue(same <= 2);
        assertNotEquals(PairNumber.compute(FP, "482917"), PairNumber.compute(FP, "482918"));
    }

    private static final String RANDOM = "00112233445566778899aabbccddeeff";

    @Test
    public void v21MatchesTheFourSpecVectors() {
        String nonce = "k3J9x2Qw7Lm1Rt5Yp8Vb4Nc6";
        assertEquals("317076", PairNumber.computeV2(FP, nonce, RANDOM));
        assertEquals("387516", PairNumber.computeV2(FP, "Zq81_mP4-aa7Xw0LkN3d2Rtv", RANDOM));
        assertEquals("533943", PairNumber.computeV2("", nonce, RANDOM));
        assertEquals("897579", PairNumber.computeV2(FP, nonce, "ffeeddccbbaa99887766554433221100"));
    }

    @Test
    public void v21NumberIsAlwaysSixDigitsWithLeadingZeros() {
        for (int i = 0; i < 300; i++) {
            String n = PairNumber.computeV2(FP, "nonce-number-" + i + "-abcdefghij", RANDOM);
            assertTrue(n, n.matches("\\d{6}"));
        }
    }

    @Test
    public void aSixDigitNumberIsGroupedAsTwoThrees() {
        assertEquals("317 076", PairNumber.grouped("317076"));
        assertEquals("000 042", PairNumber.grouped("000042"));
    }

    @Test
    public void theFourDigitCodeFlowNumberIsGroupedAsTwoPairs() {
        assertEquals("82 94", PairNumber.grouped("8294"));
    }

    @Test
    public void groupingLeavesOddInputAlone() {
        assertEquals("", PairNumber.grouped(null));
        assertEquals("12345", PairNumber.grouped("12345"));
    }

    @Test
    public void commitMatchesTheSpecVectors() {
        assertEquals("b1668e272ff7149f70355fc037e98b254176e7e37d31037d486b34a23d23fec5",
                PairNumber.commit("k3J9x2Qw7Lm1Rt5Yp8Vb4Nc6"));
        assertEquals("3b8ea535255015d7ba84116e45aab9a65862770168d28151db707899cb8749a2",
                PairNumber.commit("k3J9x2Qw7Lm1"));
        assertEquals("431f946ca7e18078d5942a4387f6fc7a62d4a661cbc08ef6bb1b63f4f2795459",
                PairNumber.commit("Zq81_mP4-aa7Xw0LkN3d2Rtv"));
    }

    @Test
    public void alwaysFourDigits() {
        for (int i = 0; i < 300; i++) {
            String n = PairNumber.compute("", "secret" + i);
            assertEquals(4, n.length());
            assertTrue(n.matches("\\d{4}"));
        }
    }
}
