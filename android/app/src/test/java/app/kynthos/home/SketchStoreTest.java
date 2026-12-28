package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public class SketchStoreTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File write(String name, String body) throws IOException {
        File f = tmp.newFile(name);
        Files.write(f.toPath(), body.getBytes("UTF-8"));
        return f;
    }

    @Test
    public void theSameDrawingSavedTwiceShowsOnce() throws IOException {
        File newer = write("200.png", "same-bytes");
        File older = write("100.png", "same-bytes");
        File other = write("50.png", "different");
        File[] out = SketchStore.distinct(new File[]{newer, older, other});
        assertEquals(2, out.length);
        assertEquals("200.png", out[0].getName());
        assertEquals("50.png", out[1].getName());
    }

    @Test
    public void anEmptyFileIsLeftOut() throws IOException {
        File empty = write("300.png", "");
        File real = write("250.png", "picture");
        File[] out = SketchStore.distinct(new File[]{empty, real});
        assertEquals(1, out.length);
        assertEquals("250.png", out[0].getName());
    }
}
