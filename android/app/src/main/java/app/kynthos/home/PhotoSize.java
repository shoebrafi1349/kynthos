package app.kynthos.home;

/**
 * The size maths for a photo going to the TV (POST /tv/photo takes a JPEG or PNG up to 2 MB): shrink to
 * 1920 px on the longest edge, then lower the JPEG quality, then shrink further, until it fits. Kept apart
 * from Android so it can be tested; PhotoPrep does the decoding and compressing.
 */
final class PhotoSize {
    /** The TV shows 1920 px at most. */
    static final int MAX_EDGE = 1920;
    /** The PC's limit is 2 MB; stay a little under it. */
    static final int MAX_BYTES = 2 * 1024 * 1024 - 64 * 1024;
    /** JPEG qualities to try, best first. */
    static final int[] QUALITIES = {88, 80, 70, 60, 50};
    /** Each further shrink keeps this share of the edge. */
    private static final float SHRINK = 0.75f;
    private static final int MIN_EDGE = 640;

    private PhotoSize() {}

    /** The size after scaling the longest edge down to {@code maxEdge}; never larger than the original, never below 1 px. */
    static int[] scaledSize(int width, int height, int maxEdge) {
        if (width <= 0 || height <= 0) return new int[]{1, 1};
        int longest = Math.max(width, height);
        if (longest <= maxEdge) return new int[]{width, height};
        double scale = (double) maxEdge / longest;
        return new int[]{Math.max(1, (int) Math.round(width * scale)), Math.max(1, (int) Math.round(height * scale))};
    }

    /** The biggest power of two to divide by while decoding that still leaves both sides at or above the target. */
    static int sampleSize(int width, int height, int maxEdge) {
        int[] target = scaledSize(width, height, maxEdge);
        int sample = 1;
        while (width / (sample * 2) >= target[0] && height / (sample * 2) >= target[1]) sample *= 2;
        return sample;
    }

    /** True when {@code bytes} is something the PC will take. */
    static boolean fits(long bytes) {
        return bytes > 0 && bytes <= MAX_BYTES;
    }

    /** The edge to try after {@code edge} did not fit at the lowest quality, or 0 when it is already as small as it goes. */
    static int shrinkEdge(int edge) {
        int next = Math.round(edge * SHRINK);
        return edge <= MIN_EDGE || next < MIN_EDGE ? 0 : next;
    }
}
