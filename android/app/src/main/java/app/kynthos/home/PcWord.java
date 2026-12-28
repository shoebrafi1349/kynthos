package app.kynthos.home;

import android.content.Context;

/**
 * "Laptop" or "PC" in screen text (docs/connection-core-spec.md section 1, kind). Copy is written once with
 * the word "laptop" and passes through {@link #apply}, which turns it into "PC" for a desktop.
 */
public final class PcWord {
    private PcWord() {}

    /** The text for a PC of this kind: unchanged for a laptop, "laptop" and "Laptop" replaced by "PC" otherwise. */
    public static String apply(String text, boolean laptop) {
        if (text == null || laptop) return text;
        return text.replace("laptop", "PC").replace("Laptop", "PC");
    }

    /** True when the PC is a laptop: marked so in the PC list, or its saved kind says so. */
    public static boolean isLaptop(Context c, String pcId) {
        KynthosPcs.Pc pc = KynthosPcs.find(c, pcId);
        if (pc == null) return false;
        return pc.laptop || "laptop".equals(EndpointStore.kind(c, pcId));
    }

    /** {@link #isLaptop} for the PC in use (screens that show the PC in use). */
    public static boolean isLaptopInUse(Context c) {
        return isLaptop(c, KynthosPcs.inUseId(c));
    }

    /** {@code text} worded for the PC in use. */
    public static String word(Context c, String text) {
        return apply(text, isLaptopInUse(c));
    }

    /** The icon for the PC in use: a laptop, a desktop screen, or two screens while Play shows every PC. */
    static KynthosBlocks.Icon kindIcon(Context c) {
        if (KynthosPcs.allPcs(c)) return KynthosBlocks.Icon.STACK;
        String id = KynthosPcs.inUseId(c);
        KynthosHardware.Hardware hw = HardwareClient.last(id);
        boolean laptop = hw != null ? hw.is_laptop : isLaptop(c, id);
        return laptop ? KynthosBlocks.Icon.LAPTOP : KynthosBlocks.Icon.MONITOR;
    }
}
