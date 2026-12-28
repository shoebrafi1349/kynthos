package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class TvAppIconsTest {
    @Test
    public void anIconIsSentOncePerPackageAndAgainWhenTheVersionChanges() {
        Map<String, String> sent = new HashMap<>();
        assertTrue(TvAppIcons.needsUpload(sent, "com.netflix.ninja", "5:1.0"));
        sent.put("com.netflix.ninja", "5:1.0");
        assertFalse(TvAppIcons.needsUpload(sent, "com.netflix.ninja", "5:1.0"));
        assertTrue(TvAppIcons.needsUpload(sent, "com.netflix.ninja", "6:1.1"));
        assertTrue(TvAppIcons.needsUpload(sent, "org.other", "5:1.0"));
    }

    @Test
    public void onlyPlainPackagesOfOtherAppsAreWanted() {
        assertTrue(TvAppIcons.wanted("com.google.android.youtube.tv", "app.kynthos.android"));
        assertFalse(TvAppIcons.wanted("app.kynthos.android", "app.kynthos.android"));
        assertFalse(TvAppIcons.wanted("android", "app.kynthos.android"));
        assertFalse(TvAppIcons.wanted("", "x"));
        assertFalse(TvAppIcons.wanted("a/b", "x"));
        assertFalse(TvAppIcons.wanted(null, "x"));
    }
}