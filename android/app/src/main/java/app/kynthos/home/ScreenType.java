package app.kynthos.home;

import android.content.Context;

import app.kynthos.home.StreamPlan.Shape;

/**
 * Device screen category used to pick and edit stream profiles (Very good, Good, OK, Poor, Very poor):
 * TV when running on Android TV, Tablet when smallestScreenWidthDp >= 600, otherwise Phone.
 */
final class ScreenType {
    enum Type {
        PHONE("phone", "Phone", "1080p fit", Shape.NATIVE, new int[]{1440, 1080, 900, 720, 360}),
        TV("tv", "TV", "4K big screen", Shape.STANDARD, new int[]{2160, 1440, 1080, 720, 480}),
        TABLET("tablet", "Tablet", "1440p tablet", Shape.NATIVE, new int[]{1440, 1080, 900, 720, 360});

        final String key;
        final String label;
        final String subtitle;
        final Shape shape;
        final int[] resolutions;

        Type(String key, String label, String subtitle, Shape shape, int[] resolutions) {
            this.key = key;
            this.label = label;
            this.subtitle = subtitle;
            this.shape = shape;
            this.resolutions = resolutions;
        }

        static Type fromKey(String key) {
            if (key == null) return PHONE;
            for (Type t : values()) {
                if (t.key.equalsIgnoreCase(key)) return t;
            }
            return PHONE;
        }
    }

    static final int TABLET_MIN_DP = 600;
    static final int[] PROFILE_FPS_CHOICES = {30, 60, 120};
    static final int MIN_PROFILE_KBPS = 800;
    static final int MAX_PROFILE_KBPS = 60_000;

    private ScreenType() {}

    /** Pure rule: TV first, then smallestScreenWidthDp >= 600 -> Tablet, else Phone. */
    static Type detect(boolean isTv, int smallestScreenWidthDp) {
        if (isTv) return Type.TV;
        if (smallestScreenWidthDp >= TABLET_MIN_DP) return Type.TABLET;
        return Type.PHONE;
    }

    static Type detect(Context c) {
        if (c == null) return Type.PHONE;
        if (KynthosTv.isTv(c)) return Type.TV;
        int sw = c.getResources().getConfiguration().smallestScreenWidthDp;
        return detect(false, sw);
    }

    /** The heights to offer: none taller than the panel ({@code panelShortEdge} 0 = no limit). */
    static int[] heightsFor(Type t, int panelShortEdge) {
        if (panelShortEdge <= 0) return t.resolutions;
        return java.util.Arrays.stream(t.resolutions).filter(h -> h <= panelShortEdge).toArray();
    }

    static String resLabel(int height) {
        return height >= 2160 ? "4K (2160p)" : height + "p";
    }

    static String resShortLabel(int height) {
        return height >= 2160 ? "4K" : height + "p";
    }
}
