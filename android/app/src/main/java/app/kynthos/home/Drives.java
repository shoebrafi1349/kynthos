package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Which of the PC's reported drives the screens treat as "the games drive". One rule everywhere. */
final class Drives {
    private Drives() {}

    /**
     * The games drive, when the PC does not say which drive is the system drive: the first drive is
     * taken as the system one and skipped. See {@link #pick(List, String)}.
     */
    static KynthosApi.Drive pick(List<KynthosApi.Drive> drives) {
        return pick(drives, null);
    }

    /**
     * The games drive: when the PC reports free space, the non-system drive with the most free space;
     * otherwise the first non-system drive reported. The system drive is exactly the one the PC names
     * in {@code systemDrive} ("C:"); only when that is absent (an older PC) or matches no reported
     * drive is the first reported drive assumed to be it. A lone drive is always the answer. No drive
     * letter is ever assumed. Null for none.
     */
    static KynthosApi.Drive pick(List<KynthosApi.Drive> drives, String systemDrive) {
        if (drives == null || drives.isEmpty()) return null;
        if (drives.size() == 1) return drives.get(0);
        boolean named = isReported(drives, systemDrive);
        List<KynthosApi.Drive> others = withoutSystem(drives, named ? letterOf(systemDrive) : null);
        KynthosApi.Drive best = null;
        for (KynthosApi.Drive d : others) {
            if (d == null || d.free_bytes <= 0) continue;
            if (best == null || d.free_bytes > best.free_bytes) best = d;
        }
        if (best != null) return best;
        // No free space reported: the first non-system drive when the PC named its system drive,
        // else (an older PC) the first drive reported, as before.
        return named ? others.get(0) : drives.get(0);
    }

    private static boolean isReported(List<KynthosApi.Drive> drives, String systemDrive) {
        String letter = letterOf(systemDrive);
        if (letter == null) return false;
        for (KynthosApi.Drive d : drives) {
            if (d != null && letter.equals(letterOf(d.root))) return true;
        }
        return false;
    }

    /** As {@link #pick(List, String)} for a health answer. */
    static KynthosApi.Drive pick(KynthosApi.Health health) {
        return health == null ? null : pick(health.drives, health.systemDrive);
    }

    /** The drives minus the system one: the one with this letter, or the first reported when the letter is null. */
    private static List<KynthosApi.Drive> withoutSystem(List<KynthosApi.Drive> drives, String letter) {
        List<KynthosApi.Drive> others = new ArrayList<>();
        for (int i = 0; i < drives.size(); i++) {
            KynthosApi.Drive d = drives.get(i);
            boolean isSystem = letter != null ? d != null && letter.equals(letterOf(d.root)) : i == 0;
            if (!isSystem) others.add(d);
        }
        return others.isEmpty() ? drives.subList(0, 1) : others;
    }

    /** "C:", "c:\" and "C:\" all give "C:"; null for text that is not a drive. */
    static String letterOf(String root) {
        if (root == null) return null;
        String s = root.trim();
        if (s.length() < 2 || s.charAt(1) != ':' || !Character.isLetter(s.charAt(0))) return null;
        return s.substring(0, 2).toUpperCase(Locale.ROOT);
    }
}
