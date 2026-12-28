package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The choice of app icon (round 131): colour, design, and a launcher entry for each pair. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33})
public class IconChoiceTest {
    @Test
    public void followsTheColoursUnlessOneIsPicked() {
        String second = KynthosPalettes.PALETTES[1].key;
        String third = KynthosPalettes.PALETTES[2].key;
        assertEquals("Icon" + KynthosPalettes.iconKey(false, second), KynthosLook.iconAlias(false, second, "pad", ""));
        assertEquals("Icon" + KynthosPalettes.iconKey(false, third) + "Valley",
                KynthosLook.iconAlias(false, second, "valley", third));
    }

    @Test
    public void unknownDesignIsTheControllerAndATvNeverChanges() {
        String first = KynthosPalettes.PALETTES[0].key;
        assertEquals(KynthosLook.iconAlias(false, first, "pad", null), KynthosLook.iconAlias(false, first, "nonsense", null));
        assertEquals("IconE1", KynthosLook.iconAlias(true, KynthosPalettes.PALETTES[3].key, "world", ""));
    }

    @Test
    public void everyChoiceHasALauncherEntryAndOnlyTheFirstIsOn() throws Exception {
        String manifest = new String(Files.readAllBytes(new File("src/main/AndroidManifest.xml").toPath()), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("<activity-alias\\s+android:name=\"app\\.kynthos\\.home\\.(IconE\\w+)\".*?</activity-alias>", Pattern.DOTALL)
                .matcher(manifest);
        java.util.Set<String> names = new java.util.HashSet<>();
        int on = 0;
        while (m.find()) {
            names.add(m.group(1));
            if (m.group().contains("android:enabled=\"true\"")) on++;
        }
        for (KynthosPalettes.Palette p : KynthosPalettes.PALETTES) {
            for (String design : KynthosLook.ICON_DESIGNS) assertTrue(names.contains(KynthosLook.iconAlias(false, p.key, design, "")));
        }
        assertEquals(32, names.size());
        assertEquals(1, on);
    }
}
