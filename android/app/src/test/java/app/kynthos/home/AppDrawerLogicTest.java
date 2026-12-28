package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AppDrawerLogicTest {
    @Test
    public void favoritesComeFirstFollowedByAlphabetical() {
        List<String> all = Arrays.asList("com.youtube", "com.netflix", "com.spotify", "com.amazon", "com.plex");
        List<String> favs = Arrays.asList("com.spotify", "com.youtube");
        Map<String, String> labels = new HashMap<>();
        labels.put("com.youtube", "YouTube");
        labels.put("com.netflix", "Netflix");
        labels.put("com.spotify", "Spotify");
        labels.put("com.amazon", "Amazon Prime");
        labels.put("com.plex", "Plex");

        List<String> sorted = AppDrawerLogic.sortApps(all, favs, Collections.emptySet(), labels);
        // Favorites first: Spotify, YouTube
        assertEquals("com.spotify", sorted.get(0));
        assertEquals("com.youtube", sorted.get(1));
        // Remaining alphabetical by label: Amazon Prime, Netflix, Plex
        assertEquals("com.amazon", sorted.get(2));
        assertEquals("com.netflix", sorted.get(3));
        assertEquals("com.plex", sorted.get(4));
    }

    @Test
    public void hiddenAppsAreExcluded() {
        List<String> all = Arrays.asList("com.youtube", "com.netflix", "com.secret");
        List<String> favs = Arrays.asList("com.secret", "com.youtube");
        Set<String> hidden = new HashSet<>(Collections.singletonList("com.secret"));

        List<String> sorted = AppDrawerLogic.sortApps(all, favs, hidden, Collections.emptyMap());
        assertFalse(sorted.contains("com.secret"));
        assertEquals(2, sorted.size());
        assertEquals("com.youtube", sorted.get(0));
        assertEquals("com.netflix", sorted.get(1));
    }

    @Test
    public void subtitleMatchesMockupStyle() {
        assertEquals("21 apps · favorites first", AppDrawerLogic.subtitle(21));
        assertEquals("1 app · favorites first", AppDrawerLogic.subtitle(1));
        assertFalse(AppDrawerLogic.subtitle(21).contains("—"));
    }

    @Test
    public void dropHelpersRemovesDisabledHelperAndRepeatedLabels() {
        java.util.Map<String, String> labels = new java.util.HashMap<>();
        labels.put("a", "YouTube");
        labels.put("b", "SystemUpdater");
        labels.put("c", "Files");
        labels.put("d", "Files");
        labels.put("e", "Netflix");
        java.util.List<String> out = AppDrawerLogic.dropHelpers(
                java.util.Arrays.asList("a", "b", "c", "d", "e"), labels, "a"::equals);
        org.junit.Assert.assertEquals(java.util.Arrays.asList("c", "e"), out);
    }
}
