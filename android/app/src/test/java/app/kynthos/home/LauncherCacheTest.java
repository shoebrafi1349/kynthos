package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** The TV launcher's cached home is kept per PC; the old shared file moves to the PC in use once. */
public class LauncherCacheTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void eachPcHasItsOwnFile() throws IOException {
        File dir = tmp.getRoot();
        File a = LauncherCache.fileFor(dir, "aaaaaaaaaaaaaaaa");
        File b = LauncherCache.fileFor(dir, "bbbbbbbbbbbbbbbb");
        assertNotEquals(a, b);
        Files.write(a.toPath(), "laptop".getBytes(StandardCharsets.UTF_8));
        assertFalse(LauncherCache.fileFor(dir, "bbbbbbbbbbbbbbbb").exists());
        assertEquals("laptop", new String(Files.readAllBytes(LauncherCache.fileFor(dir, "aaaaaaaaaaaaaaaa").toPath()),
                StandardCharsets.UTF_8));
    }

    @Test
    public void oldSharedFileMovesToTheFirstPcOnly() throws IOException {
        File dir = tmp.getRoot();
        File legacy = new File(dir, LauncherCache.LEGACY_NAME);
        Files.write(legacy.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        File a = LauncherCache.fileFor(dir, "aaaaaaaaaaaaaaaa");
        assertTrue(a.exists());
        assertFalse(legacy.exists());
        // The second PC does not inherit it.
        assertFalse(LauncherCache.fileFor(dir, "bbbbbbbbbbbbbbbb").exists());
    }

    @Test
    public void forgetRemovesOnlyThatPcsCache() throws IOException {
        File dir = tmp.getRoot();
        File a = LauncherCache.fileFor(dir, "aaaaaaaaaaaaaaaa");
        File b = LauncherCache.fileFor(dir, "bbbbbbbbbbbbbbbb");
        assertTrue(a.createNewFile());
        assertTrue(b.createNewFile());
        LauncherCache.delete(dir, "aaaaaaaaaaaaaaaa");
        assertFalse(a.exists());
        assertTrue(b.exists());
    }

    @Test
    public void unsafeIdsCannotEscapeTheFolder() {
        File f = LauncherCache.fileFor(tmp.getRoot(), "../../etc/x");
        assertEquals(tmp.getRoot(), f.getParentFile());
    }
}
