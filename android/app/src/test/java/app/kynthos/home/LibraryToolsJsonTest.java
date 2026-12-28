package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** JSON parsing of the Library tools fields (present and absent) and /library/collections. */
public class LibraryToolsJsonTest {
    @Test
    public void parsesLibraryEntryWithNewFieldsPresent() {
        String json = "[{"
                + "\"game_key\":\"elden\","
                + "\"title\":\"Elden Ring\","
                + "\"apollo_uuid\":\"uuid-1\","
                + "\"orientation\":\"landscape\","
                + "\"exe_exists\":true,"
                + "\"collections\":[\"coop\",\"backlog\"],"
                + "\"stream_profile\":\"poor\","
                + "\"focus\":[0.25,0.75],"
                + "\"logo_style\":\"glow\""
                + "}]";
        List<KynthosApi.LibraryEntry> entries = KynthosApi.parseLibrary(json);
        assertEquals(1, entries.size());
        KynthosApi.LibraryEntry g = entries.get(0);
        assertEquals("elden", g.game_key);
        assertEquals(Arrays.asList("coop", "backlog"), g.collections);
        assertEquals("poor", g.stream_profile);
        assertNotNull(g.focus);
        assertEquals(2, g.focus.length);
        assertArrayEquals(new float[]{0.25f, 0.75f}, g.focus, 0.0001f);
        assertEquals("glow", g.logo_style);
    }

    @Test
    public void parsesOlderPcLibraryEntryWithoutNewFields() {
        String json = "[{"
                + "\"game_key\":\"sekiro\","
                + "\"title\":\"Sekiro\","
                + "\"apollo_uuid\":\"uuid-2\","
                + "\"orientation\":\"landscape\","
                + "\"exe_exists\":true,"
                + "\"future_field\":123"
                + "}]";
        List<KynthosApi.LibraryEntry> entries = KynthosApi.parseLibrary(json);
        assertEquals(1, entries.size());
        KynthosApi.LibraryEntry g = entries.get(0);
        assertEquals("sekiro", g.game_key);
        assertNull(g.collections);
        assertNull(g.stream_profile);
        assertNull(g.focus);
        assertNull(g.logo_style);
    }

    @Test
    public void parsesCollectionsResponse() {
        String json = "["
                + "{\"id\":\"coop\",\"name\":\"Co-op\",\"color\":\"#7dd3fc\",\"show_on_phone\":true,\"count\":3},"
                + "{\"id\":\"hidden\",\"name\":\"Backlog\",\"color\":\"#fbbf24\",\"show_on_phone\":false,\"count\":5}"
                + "]";
        List<KynthosApi.LibraryCollection> colls = KynthosApi.parseCollections(json);
        assertEquals(2, colls.size());
        assertEquals("coop", colls.get(0).id);
        assertEquals("Co-op", colls.get(0).name);
        assertEquals("#7dd3fc", colls.get(0).color);
        assertTrue(colls.get(0).show_on_phone);
        assertEquals(3, colls.get(0).count);
        assertFalse(colls.get(1).show_on_phone);
    }

    @Test
    public void mergedLibraryCopiesNewFields() {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = "elden";
        g.title = "Elden Ring";
        g.collections = Collections.singletonList("coop");
        g.stream_profile = "ok";
        g.focus = new float[]{0.3f, 0.4f};
        g.logo_style = "shadow";

        List<KynthosApi.LibraryEntry> merged = MergedLibrary.merge(
                Collections.singletonList(new MergedLibrary.PcGames("pc1", Collections.singletonList(g))));
        assertEquals(1, merged.size());
        KynthosApi.LibraryEntry copy = merged.get(0);
        assertEquals(Collections.singletonList("coop"), copy.collections);
        assertEquals("ok", copy.stream_profile);
        assertArrayEquals(new float[]{0.3f, 0.4f}, copy.focus, 0.0001f);
        assertEquals("shadow", copy.logo_style);
    }
}
