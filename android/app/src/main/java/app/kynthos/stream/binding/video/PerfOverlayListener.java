package app.kynthos.stream.binding.video;

import app.kynthos.home.StreamStats;

public interface PerfOverlayListener {
    void onPerfUpdate(final String text);

    /** The same second as numbers, for the Kynthos stats pill and Auto quality. Called when asked for. */
    default void onPerfStats(final StreamStats.Snapshot stats) {
    }
}
