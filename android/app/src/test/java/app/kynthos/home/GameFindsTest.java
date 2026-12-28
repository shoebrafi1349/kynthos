package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Unit tests for GameFinds models, parsers, pure helpers and GameFindsClient outcomes. */
public class GameFindsTest {
    private static final String SAMPLE_FOUND_JSON = "{"
            + "\"host_ready\":true,"
            + "\"scanning\":false,"
            + "\"last_scan\":\"18:42\","
            + "\"unknown_top_field\":123,"
            + "\"finds\":["
            + "{\"id\":\"steam:1091500\",\"title\":\"Cyberpunk 2077\",\"store\":\"steam\","
            + "\"folder\":\"C:\\\\Program Files (x86)\\\\Steam\\\\steamapps\\\\common\\\\Cyberpunk 2077\","
            + "\"cover\":\"https://cdn.cloudflare.steamstatic.com/steam/apps/1091500/library_600x900_2x.jpg\","
            + "\"extra_find_field\":\"ignored\"},"
            + "{\"id\":\"folder:games_indie\",\"title\":\"Hollow Knight\",\"store\":\"folder\","
            + "\"folder\":\"D:\\\\Games\\\\Indie\\\\Hollow Knight\",\"cover\":null}"
            + "],"
            + "\"adding\":["
            + "{\"id\":\"epic:abc\",\"title\":\"Alan Wake 2\",\"step\":\"art\","
            + "\"message\":\"Fetching cover and banner\",\"game_key\":null,\"extra\":true},"
            + "{\"id\":\"gog:999\",\"title\":\"The Witcher 3\",\"step\":\"ready\","
            + "\"message\":\"Ready\",\"game_key\":\"witcher-3\"}"
            + "]"
            + "}";

    private static final String SAMPLE_SETTINGS_JSON = "{"
            + "\"unknown_settings\":\"ignored\","
            + "\"stores\":["
            + "{\"id\":\"steam\",\"name\":\"Steam\",\"installed\":true,\"enabled\":true,\"path\":\"C:\\\\Program Files (x86)\\\\Steam\",\"extra\":1},"
            + "{\"id\":\"epic\",\"name\":\"Epic Games\",\"installed\":true,\"enabled\":false,\"path\":null},"
            + "{\"id\":\"xbox\",\"name\":\"Xbox app\",\"installed\":false,\"enabled\":false,\"path\":null},"
            + "{\"id\":\"ea\",\"name\":\"EA app\",\"installed\":false,\"enabled\":false,\"path\":null},"
            + "{\"id\":\"gog\",\"name\":\"GOG Galaxy\",\"installed\":true,\"enabled\":true,\"path\":\"C:\\\\Program Files (x86)\\\\GOG Galaxy\"},"
            + "{\"id\":\"hoyoplay\",\"name\":\"HoYoPlay\",\"installed\":false,\"enabled\":false,\"path\":null}"
            + "],"
            + "\"folders\":[\"D:\\\\Games\\\\Indie\"],"
            + "\"hidden\":["
            + "{\"id\":\"steam:570\",\"title\":\"Dota 2\",\"store\":\"steam\",\"unknown\":\"x\"}"
            + "]"
            + "}";

    @Test
    public void parsesFoundStateWithUnknownFieldsAndNulls() {
        GameFinds.FoundState state = GameFinds.parseFoundState(SAMPLE_FOUND_JSON);
        assertNotNull(state);
        assertTrue(state.host_ready);
        assertFalse(state.scanning);
        assertEquals("18:42", state.last_scan);
        assertNotNull(state.finds);
        assertEquals(2, state.finds.size());

        GameFinds.Find first = state.finds.get(0);
        assertEquals("steam:1091500", first.id);
        assertEquals("Cyberpunk 2077", first.title);
        assertEquals("steam", first.store);
        assertTrue(GameFinds.isValidFoundCoverUrl(first.cover));

        GameFinds.Find second = state.finds.get(1);
        assertEquals("folder:games_indie", second.id);
        assertNull(second.cover);
        assertFalse(GameFinds.isValidFoundCoverUrl(second.cover));

        assertNotNull(state.adding);
        assertEquals(2, state.adding.size());
        assertEquals("art", state.adding.get(0).step);
        assertNull(state.adding.get(0).game_key);
        assertEquals("witcher-3", state.adding.get(1).game_key);
    }

    @Test
    public void parsesGamesSettingsWithUnknownFieldsAndNulls() {
        GameFinds.GamesSettings s = GameFinds.parseGamesSettings(SAMPLE_SETTINGS_JSON);
        assertNotNull(s);
        assertNotNull(s.stores);
        assertEquals(6, s.stores.size());
        assertEquals("steam", s.stores.get(0).id);
        assertTrue(s.stores.get(0).installed);
        assertTrue(s.stores.get(0).enabled);
        assertEquals("Epic Games", s.stores.get(1).name);
        assertNull(s.stores.get(1).path);
        assertFalse(s.stores.get(2).installed);

        assertEquals(Collections.singletonList("D:\\Games\\Indie"), s.folders);
        assertEquals(1, s.hidden.size());
        assertEquals("steam:570", s.hidden.get(0).id);
        assertEquals("Dota 2", s.hidden.get(0).title);
        assertEquals("steam", s.hidden.get(0).store);
    }

    @Test
    public void parsersReturnNullForBlankOrInvalidJson() {
        assertNull(GameFinds.parseFoundState(null));
        assertNull(GameFinds.parseFoundState("  "));
        assertNull(GameFinds.parseFoundState("{not-json"));
        assertNull(GameFinds.parseAddProgress(null));
        assertNull(GameFinds.parseAddProgress("{bad"));
        assertNull(GameFinds.parseGamesSettings(""));
        assertNull(GameFinds.parseGamesSettings("[invalid"));
    }

    @Test
    public void storeDisplayNamesAndSubtitles() {
        assertEquals("Steam", GameFinds.storeDisplayName("steam"));
        assertEquals("Epic Games", GameFinds.storeDisplayName("epic"));
        assertEquals("Xbox app", GameFinds.storeDisplayName("xbox"));
        assertEquals("EA app", GameFinds.storeDisplayName("ea"));
        assertEquals("GOG Galaxy", GameFinds.storeDisplayName("gog"));
        assertEquals("HoYoPlay", GameFinds.storeDisplayName("hoyoplay"));
        assertEquals("Custom folder", GameFinds.storeDisplayName("folder"));
        assertEquals("", GameFinds.storeDisplayName(null));
        assertEquals("other", GameFinds.storeDisplayName("other"));

        GameFinds.StoreRow uninstalled = new GameFinds.StoreRow();
        uninstalled.id = "xbox";
        uninstalled.installed = false;
        uninstalled.path = "C:\\XboxGames";
        assertEquals("Not installed", GameFinds.storeSubtitle(uninstalled));
        assertEquals("Xbox app", GameFinds.storeRowName(uninstalled));

        GameFinds.StoreRow installed = new GameFinds.StoreRow();
        installed.id = "steam";
        installed.name = "Steam";
        installed.installed = true;
        installed.path = " C:\\Steam ";
        assertEquals("C:\\Steam", GameFinds.storeSubtitle(installed));
    }

    @Test
    public void stepHelpersAndAddingState() {
        assertEquals("Adding to streaming host", GameFinds.stepLabel("host"));
        assertEquals("Getting cover and art", GameFinds.stepLabel("art"));
        assertEquals("Ready to play", GameFinds.stepLabel("ready"));
        assertEquals("Could not add", GameFinds.stepLabel("failed"));
        assertEquals("Adding...", GameFinds.stepLabel(null));

        assertEquals(0, GameFinds.stepIndex("host"));
        assertEquals(1, GameFinds.stepIndex("art"));
        assertEquals(2, GameFinds.stepIndex("ready"));
        assertEquals(-1, GameFinds.stepIndex("failed"));

        GameFinds.FoundState sample = GameFinds.parseFoundState(SAMPLE_FOUND_JSON);
        assertTrue(GameFinds.hasActiveAdds(sample));

        sample.adding.remove(0);
        assertFalse(GameFinds.hasActiveAdds(sample));
        assertTrue(GameFinds.isReady(sample.adding.get(0)));

        GameFinds.AddProgress failed = new GameFinds.AddProgress();
        failed.id = "x";
        failed.step = "failed";
        failed.message = "No exe found in that folder.";
        assertTrue(GameFinds.isFailed(failed));
        assertEquals("No exe found in that folder.", GameFinds.stepStatusText(failed));
        failed.message = "";
        assertEquals("Could not add", GameFinds.stepStatusText(failed));
    }

    @Test
    public void moreFindsTextAndCardVisibility() {
        assertEquals("", GameFinds.moreFindsText(0));
        assertEquals("+1 more", GameFinds.moreFindsText(1));
        assertEquals("+3 more", GameFinds.moreFindsText(3));

        GameFinds.FoundState state = GameFinds.parseFoundState(SAMPLE_FOUND_JSON);
        assertEquals(1, GameFinds.extraFindsCount(state));
        assertEquals("+1 more", GameFinds.moreFindsText(state));
        assertTrue(GameFinds.shouldShowCard(state));

        GameFinds.FoundState empty = new GameFinds.FoundState();
        assertFalse(GameFinds.shouldShowCard(empty));
        assertFalse(GameFinds.shouldShowCard(null));
    }

    @Test
    public void applyProgressMovesFindToAddingAndUpdatesExisting() {
        GameFinds.FoundState state = GameFinds.parseFoundState(SAMPLE_FOUND_JSON);
        assertEquals(2, state.finds.size());
        assertEquals(2, state.adding.size());

        GameFinds.AddProgress hostStep = new GameFinds.AddProgress();
        hostStep.id = "steam:1091500";
        hostStep.title = "Cyberpunk 2077";
        hostStep.step = "host";
        hostStep.message = "Adding to streaming host...";

        GameFinds.applyProgress(state, hostStep);
        assertEquals(1, state.finds.size());
        assertEquals("folder:games_indie", state.finds.get(0).id);
        assertEquals(3, state.adding.size());

        GameFinds.AddProgress readyStep = new GameFinds.AddProgress();
        readyStep.id = "steam:1091500";
        readyStep.title = "Cyberpunk 2077";
        readyStep.step = "ready";
        readyStep.message = "Ready";
        readyStep.game_key = "cyberpunk-2077";

        GameFinds.applyProgress(state, readyStep);
        assertEquals(3, state.adding.size());
        assertEquals("ready", state.adding.get(2).step);
        assertEquals("cyberpunk-2077", state.adding.get(2).game_key);
    }

    @Test
    public void missingGameHelpersAndHeroSelection() {
        KynthosApi.LibraryEntry installed = entry("elden", "Elden Ring", "uuid-1", true);
        KynthosApi.LibraryEntry missing = entry("cyber", "Cyberpunk 2077 - Deluxe Edition", "uuid-2", false);
        KynthosApi.LibraryEntry syntheticApp = entry(null, "Steam Big Picture", "uuid-3", false);

        assertFalse(GameFinds.isMissing(installed));
        assertTrue(GameFinds.isMissing(missing));
        assertFalse(GameFinds.isMissing(syntheticApp));
        assertFalse(GameFinds.isMissing(null));

        assertEquals("Cyberpunk 2077 is not on this PC. Reinstall it or remove it from Kynthos.",
                GameFinds.missingPlayMessage(missing.title));
        assertEquals("This game is not on this PC. Reinstall it or remove it from Kynthos.",
                GameFinds.missingPlayMessage(null));
        assertEquals("Remove Cyberpunk 2077 from Kynthos?",
                GameFinds.missingRemoveConfirmTitle(missing.title));
        assertEquals("Your play history is kept.", GameFinds.missingRemoveConfirmBody());

        // Prefers installed game over missing game when picking hero
        KynthosApi.LibraryEntry picked = GameFinds.pickHero(Arrays.asList(missing, installed), null);
        assertSame(installed, picked);

        // Running game still wins if running
        KynthosApi.LibraryEntry runningPicked = GameFinds.pickHero(Arrays.asList(missing, installed), "uuid-2");
        assertSame(missing, runningPicked);

        // Falls back to missing game when every game is missing
        KynthosApi.LibraryEntry fallbackPicked = GameFinds.pickHero(Collections.singletonList(missing), null);
        assertSame(missing, fallbackPicked);

        assertNull(GameFinds.pickHero(new ArrayList<KynthosApi.LibraryEntry>(), null));
    }

    @Test
    public void lastScanAndPathEncoding() {
        GameFinds.FoundState state = new GameFinds.FoundState();
        assertEquals("", GameFinds.lastScanText(state));
        state.last_scan = " 19:05 ";
        assertEquals("Last checked at 19:05", GameFinds.lastScanText(state));

        assertEquals("steam%3A1091500", GameFinds.encodePathSegment("steam:1091500"));
        assertEquals("folder%3AMy%20Game", GameFinds.encodePathSegment("folder:My Game"));
    }

    @Test
    public void clientOutcomeParsersDistinguishUnsupportedAndApiErrors() {
        GameFindsClient.AddOutcome addOk = GameFindsClient.parseAddOutcome(202, "{\"state\":\"adding\"}");
        assertNotNull(addOk);
        assertEquals(GameFindsClient.AddOutcome.Kind.ADDING, addOk.kind);

        GameFindsClient.AddOutcome noHost = GameFindsClient.parseAddOutcome(409,
                "{\"error\":\"no_host\",\"message\":\"Set up the streaming host first.\"}");
        assertNotNull(noHost);
        assertEquals(GameFindsClient.AddOutcome.Kind.NO_HOST, noHost.kind);
        assertEquals("Set up the streaming host first.", noHost.message);

        GameFindsClient.AddOutcome notFound = GameFindsClient.parseAddOutcome(404,
                "{\"error\":\"not_found\",\"message\":\"That game is no longer waiting.\"}");
        assertNotNull(notFound);
        assertEquals(GameFindsClient.AddOutcome.Kind.NOT_FOUND, notFound.kind);

        GameFindsClient.AddOutcome oldPc404 = GameFindsClient.parseAddOutcome(404, "");
        assertNotNull(oldPc404);
        assertEquals(GameFindsClient.AddOutcome.Kind.UNSUPPORTED, oldPc404.kind);

        GameFindsClient.PickerOutcome waiting = GameFindsClient.parsePickerOutcome(202,
                "{\"state\":\"waitingOnPc\",\"message\":\"Pick a folder on the PC.\"}");
        assertNotNull(waiting);
        assertEquals(GameFindsClient.PickerOutcome.Kind.WAITING_ON_PC, waiting.kind);
        assertEquals("Pick a folder on the PC.", waiting.message);

        GameFindsClient.ReinstallOutcome ok = GameFindsClient.parseReinstallOutcome(200,
                "{\"message\":\"Steam is opening the install on the PC.\"}");
        assertNotNull(ok);
        assertEquals(GameFindsClient.ReinstallOutcome.Kind.OK, ok.kind);
        assertEquals("Steam is opening the install on the PC.", ok.message);

        GameFindsClient.ReinstallOutcome noStore = GameFindsClient.parseReinstallOutcome(409,
                "{\"error\":\"no_store\",\"message\":\"No store link for this game.\"}");
        assertNotNull(noStore);
        assertEquals(GameFindsClient.ReinstallOutcome.Kind.NO_STORE, noStore.kind);

        GameFindsClient.ScanOutcome scan501 = GameFindsClient.parseScanOutcome(501, "");
        assertNotNull(scan501);
        assertEquals(GameFindsClient.ScanOutcome.Kind.UNSUPPORTED, scan501.kind);
    }

    private static KynthosApi.LibraryEntry entry(String key, String title, String uuid, boolean exeExists) {
        KynthosApi.LibraryEntry e = new KynthosApi.LibraryEntry();
        e.game_key = key;
        e.title = title;
        e.apollo_uuid = uuid;
        e.exe_exists = exeExists;
        return e;
    }
}
