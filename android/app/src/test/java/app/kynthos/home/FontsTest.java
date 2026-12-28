package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class FontsTest {
    private static Map<String, String> fromPair() {
        Map<String, String> m = new HashMap<>();
        for (String r : Fonts.ROLES) m.put(r, Fonts.FROM_PAIR);
        return m;
    }

    @Test
    public void rolesFollowThePairWhenNothingIsOverridden() {
        assertEquals("Fraunces", Fonts.family("editorial", fromPair(), "clock"));
        assertEquals("Fraunces", Fonts.family("editorial", fromPair(), "title"));
        assertEquals("Outfit", Fonts.family("editorial", fromPair(), "body"));
        assertEquals("Fraunces", Fonts.family("editorial", fromPair(), "note"));
    }

    @Test
    public void anElementOverrideBeatsThePair() {
        Map<String, String> m = fromPair();
        m.put("clock", "Bebas Neue");
        assertEquals("Bebas Neue", Fonts.family("soft", m, "clock"));
        assertEquals("Nunito", Fonts.family("soft", m, "body"));
    }

    @Test
    public void anUnknownPairOrRoleFallsBackToBaiJamjuree() {
        assertEquals("Bai Jamjuree", Fonts.family("nope", fromPair(), "body"));
        assertEquals("Bai Jamjuree", Fonts.family("hand", fromPair(), "weird"));
        Map<String, String> m = fromPair();
        m.put("body", "Comic Sans");
        assertEquals("Nunito", Fonts.family("hand", m, "body"));
    }

    @Test
    public void aWidgetFontIsAFamilyARoleOrTheDefault() {
        Map<String, String> m = fromPair();
        assertEquals("Caveat", Fonts.widgetFamily("Caveat", "kynthos", m));
        assertEquals("Pixelify Sans", Fonts.widgetFamily("title", "retro", m));
        assertEquals("JetBrains Mono", Fonts.widgetFamily("body", "retro", m));
        assertEquals("Bai Jamjuree", Fonts.widgetFamily("Papyrus", "retro", m));
        assertEquals("Bai Jamjuree", Fonts.widgetFamily(null, "retro", m));
    }

    @Test
    public void thePrototypesEightFamiliesAndSixPairsAreHere() {
        assertEquals(8, Fonts.FAMILIES.size());
        assertEquals(6, Fonts.PAIRS.length);
        for (String[] p : Fonts.PAIRS) {
            assertTrue(Fonts.FAMILIES.contains(p[1]));
            assertTrue(Fonts.FAMILIES.contains(p[2]));
        }
    }

    @Test
    public void withChecksEveryValue() {
        Fonts.Choice c = Fonts.defaults();
        assertEquals("Caveat", c.family("note").equals("Bai Jamjuree") ? "Caveat" : c.overrides.get("note"));
        c = Fonts.with(c, "pair", "hand");
        assertEquals("hand", c.pair);
        c = Fonts.with(c, "pair", "bogus");
        assertEquals("hand", c.pair);
        c = Fonts.with(c, "fo_clock", "Outfit");
        assertEquals("Outfit", c.family("clock"));
        c = Fonts.with(c, "fo_clock", "Wingdings");
        assertEquals("Outfit", c.family("clock"));
        c = Fonts.with(c, "fo_other", "Outfit");
        assertEquals(4, c.overrides.size());
        c = Fonts.with(c, "fo_clock", "pair");
        assertEquals("Caveat", c.family("clock"));
    }

    @Test
    public void jsonRoundTrip() {
        Fonts.Choice c = Fonts.with(Fonts.defaults(), "pair", "retro");
        c = Fonts.with(c, "fo_body", "Nunito");
        JsonObject j = c.toJson();
        Fonts.Choice back = Fonts.fromJson(j);
        assertEquals("retro", back.pair);
        assertEquals("Nunito", back.family("body"));
    }
}
