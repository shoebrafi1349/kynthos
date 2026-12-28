package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The PC's test (wake_unlock/proof.rs) has the same key, number and text: both sides must change together. */
public class UnlockProofTest {
    @Test
    public void theNumberAndTextMatchThePc() {
        byte[] exported = new byte[26 + 65];
        exported[26] = 4;
        java.util.Arrays.fill(exported, 27, 59, (byte) 0x11);
        java.util.Arrays.fill(exported, 59, 91, (byte) 0x22);
        assertEquals("2036 5226 5746 3404 3913", UnlockProof.checkNumber(exported));
        assertEquals("", UnlockProof.checkNumber(new byte[3]));
        assertEquals("kynthos-unlock-v1\npc=pc\nphone=phone\npurpose=press\nchallenge=c0",
                UnlockProof.message("pc", "phone", UnlockProof.PRESS, "c0"));
        assertEquals("00ff7f80", UnlockProof.hex(new byte[]{0, -1, 127, -128}));
    }
}
