package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HeroLookTest {
    @Test
    public void readsAccentAndScrim() {
        HeroLook l = HeroLook.parse("{\"accent\":\"#3fa0ff\",\"scrim\":0.2}");
        assertEquals("#3fa0ff", l.accentHex);
        assertEquals(0.2f, l.scrim, 0.0001f);
        assertEquals(0xFF3FA0FF, l.accent(0));
    }

    @Test
    public void aNullAccentFallsBackToTheGivenColour() {
        HeroLook l = HeroLook.parse("{\"accent\":null,\"scrim\":0.0}");
        assertNull(l.accentHex);
        assertEquals(0xFFE2263F, l.accent(0xFFE2263F));
    }

    @Test
    public void anAccentThatIsNotSixHexDigitsIsIgnored() {
        assertNull(HeroLook.parse("{\"accent\":\"red\",\"scrim\":0.1}").accentHex);
        assertNull(HeroLook.parse("{\"accent\":\"#12345\",\"scrim\":0.1}").accentHex);
        assertNull(HeroLook.parse("{\"accent\":\"#12345g\",\"scrim\":0.1}").accentHex);
        assertFalse(HeroLook.isHex(null));
        assertTrue(HeroLook.isHex("#AbCdEf"));
    }

    @Test
    public void theScrimIsClampedToTheAgreedRange() {
        assertEquals(0.6f, HeroLook.parse("{\"scrim\":0.9}").scrim, 0.0001f);
        assertEquals(0f, HeroLook.parse("{\"scrim\":-0.3}").scrim, 0.0001f);
        assertEquals(0f, HeroLook.clampScrim(Float.NaN), 0.0001f);
    }

    @Test
    public void theScrimBecomesAnAlphaByte() {
        assertEquals(0, new HeroLook(null, 0f).scrimAlpha());
        assertEquals(51, new HeroLook(null, 0.2f).scrimAlpha());
        assertEquals(153, new HeroLook(null, 0.6f).scrimAlpha());
        assertEquals(153, new HeroLook(null, 5f).scrimAlpha());
    }

    @Test
    public void unreadableAnswersGiveNone() {
        assertSame(HeroLook.NONE, HeroLook.parse(null));
        assertSame(HeroLook.NONE, HeroLook.parse(""));
        assertSame(HeroLook.NONE, HeroLook.parse("not json"));
        assertEquals(0f, HeroLook.NONE.scrim, 0f);
    }

    @Test
    public void twoBlackLayersStackLikeTheMockUp() {
        assertEquals(0.22f, HeroLook.stack(0.22f, 0f), 0.0001f);
        // 22 percent wash then 20 percent extra: 1 - 0.78 * 0.8 = 0.376
        assertEquals(0.376f, HeroLook.stack(0.22f, 0.2f), 0.0001f);
        assertEquals(1f, HeroLook.stack(2f, 0.5f), 0.0001f);
    }

    @Test
    public void withAlphaKeepsTheColour() {
        assertEquals(0x803FA0FF, HeroLook.withAlpha(0xFF3FA0FF, 0.5f));
        assertEquals(0x003FA0FF, HeroLook.withAlpha(0xFF3FA0FF, -1f));
        assertEquals(0xFF3FA0FF, HeroLook.withAlpha(0x003FA0FF, 4f));
    }
}
