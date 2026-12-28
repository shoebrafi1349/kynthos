package app.kynthos.home;

/** What a key does to the PC volume tile of the quick menu (pure, so it can be tested). */
final class VolumeStep {
    static final int STEP = 5;

    enum Key { LEFT, RIGHT, OK }

    final int level;
    final boolean muted;

    VolumeStep(int level, boolean muted) {
        this.level = level;
        this.muted = muted;
    }

    /**
     * The state after {@code key}: Left and Right change the level by 5 (kept 0 to 100) and also
     * unmute, so a muted tile never swallows a press; OK toggles mute and keeps the level.
     */
    static VolumeStep next(int level, boolean muted, Key key) {
        switch (key) {
            case RIGHT:
                return new VolumeStep(Math.min(100, level + STEP), false);
            case LEFT:
                return new VolumeStep(Math.max(0, level - STEP), false);
            default:
                return new VolumeStep(level, !muted);
        }
    }
}
