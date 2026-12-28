package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;

public class KeepSettingsLogicTest {
    private static KynthosApi.SettingsQuestion q(String id, String key, String screen) {
        KynthosApi.SettingsQuestion q = new KynthosApi.SettingsQuestion();
        q.game_id = id;
        q.game_key = key;
        q.screen = screen;
        q.title = "Some Game";
        return q;
    }

    @Test
    public void homeShowsEveryQuestionAndAGamePageOnlyItsOwn() {
        java.util.List<KynthosApi.SettingsQuestion> all = Arrays.asList(q("1", "a", "tv"), q("2", "b", "phone"), null);
        assertEquals(2, KeepSettingsLogic.shown(all, null).size());
        assertEquals("2", KeepSettingsLogic.shown(all, "b").get(0).game_id);
        assertEquals(0, KeepSettingsLogic.shown(all, "c").size());
        assertEquals(0, KeepSettingsLogic.shown(null, null).size());
    }

    @Test
    public void theWordsNameTheScreen() {
        assertEquals("Keep your changes for TV?", KeepSettingsLogic.heading(q("1", "a", "tv")));
        assertEquals("The settings changed while you played Some Game on the Phone.",
                KeepSettingsLogic.detail(q("1", "a", "phone")));
    }
}
