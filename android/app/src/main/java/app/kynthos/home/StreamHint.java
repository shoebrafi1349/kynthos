package app.kynthos.home;

/** The one-time hint of round-9-stream-tools.html, frame 6: how to open the in-stream tools. */
final class StreamHint {
    private StreamHint() {}

    /**
     * What to tell the person on their first stream. A touchscreen gets the finger gestures; a TV
     * (no touch) gets the remote and gamepad ways only.
     */
    /** The TV hint of round-13: the remote first, the gamepad second. Shown as "Stream tools: [BACK] ...". */
    static final String TV_LABEL = "Stream tools:";
    static final String TV_KEY = "BACK";
    static final String TV_REST = "on your remote";

    static String tvText() {
        return TV_LABEL + " " + TV_KEY + " " + TV_REST;
    }

    static String text(boolean hasTouchscreen) {
        if (!hasTouchscreen) {
            return "Back or hold Select: quick panel";
        }
        return "Five fingers, Back or hold Select: quick panel · three fingers: phone keyboard · four: PC keyboard";
    }
}
