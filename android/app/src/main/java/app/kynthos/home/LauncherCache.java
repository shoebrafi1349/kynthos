package app.kynthos.home;

import java.io.File;

/**
 * Where the TV launcher keeps its cached home screen: one file per PC ({@code launcher-home-<id>.json}),
 * so switching PCs never shows the other PC's games. The single file older versions wrote
 * ({@code launcher-home.json}) belongs to the PC that was in use, and is moved to it once.
 */
final class LauncherCache {
    static final String LEGACY_NAME = "launcher-home.json";
    private static final String PREFIX = "launcher-home-";
    private static final String SUFFIX = ".json";

    private LauncherCache() {}

    /** The cache file for {@code pcId}; migrates the old shared file to it the first time. */
    static File fileFor(File dir, String pcId) {
        String safe = KynthosPcs.sanitizeId(pcId);
        if (safe.isEmpty()) safe = "unknown";
        File f = new File(dir, PREFIX + safe + SUFFIX);
        File legacy = new File(dir, LEGACY_NAME);
        if (!f.exists() && legacy.exists()) {
            // If the move fails the PC's answer simply fills a fresh file.
            legacy.renameTo(f);
        }
        return f;
    }

    /** Removes a PC's cached home (forget). */
    static void delete(File dir, String pcId) {
        String safe = KynthosPcs.sanitizeId(pcId);
        if (!safe.isEmpty()) new File(dir, PREFIX + safe + SUFFIX).delete();
    }
}
