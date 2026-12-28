package app.kynthos.home;

/**
 * Sizing for the launcher's left status line (round 16, 3a): the weather, the network line and the
 * controller battery share one width that ends before the focused poster, so they never crowd it.
 * Everything is in percent of the screen's width (cq), like the rest of the launcher.
 */
final class StatusLayout {
    /** The launcher's side margin: where the status line and the carousel both start. */
    static final float EDGE_CQ = 4f;
    /** About 22 percent of the screen, the most the status line may use. */
    static final float MAX_LINE_CQ = 22f;
    /** Never narrower than this, whatever the carousel does. */
    static final float MIN_LINE_CQ = 10f;
    /** Clear space kept between the end of the line and the focused poster. */
    static final float POSTER_GAP_CQ = 1.5f;
    /** The weather's share of the line; the network line gets the rest. */
    static final float WEATHER_SHARE = 0.4f;

    private StatusLayout() {}

    /**
     * Left edge of the focused (centre) poster once it has grown by {@code scale}: the carousel starts
     * at {@code startCq}, each slot before the centre adds its width and one gap.
     */
    static float posterLeftCq(float[][] slot, int centre, float gap, float startCq, float scale) {
        float left = startCq;
        for (int s = 0; s < centre; s++) left += slot[s][0] + gap;
        return left - slot[centre][0] * (scale - 1f) / 2f;
    }

    /** Width of the status line: at most 22 percent, and short of the poster by {@link #POSTER_GAP_CQ}. */
    static float lineWidthCq(float posterLeftCq) {
        float room = posterLeftCq - EDGE_CQ - POSTER_GAP_CQ;
        return Math.max(MIN_LINE_CQ, Math.min(MAX_LINE_CQ, room));
    }

    /** The most the weather text may take of a line this wide. */
    static float weatherMaxCq(float lineCq) {
        return lineCq * WEATHER_SHARE;
    }
}
