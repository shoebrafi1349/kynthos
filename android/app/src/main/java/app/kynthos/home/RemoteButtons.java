package app.kynthos.home;

/**
 * The Sharp remote's app buttons that Kynthos takes over (no Android classes, so it is unit tested).
 *
 * Mapped 2026-11-09 by recording a person pressing every button (docs/devices.md). The YouTube button sends Linux
 * KEY_BRIGHTNESS_MIN (HID usage 0x000c0073); Android hands apps the Linux code as the scan code, 592. The owner
 * disabled YouTube and wants that button to open SmartTube instead.
 */
final class RemoteButtons {
    /** Linux KEY_BRIGHTNESS_MIN, what the remote's YouTube button arrives as. */
    static final int SCAN_YOUTUBE_BUTTON = 592;
    /** SmartTube, which the YouTube button opens. */
    static final String SMARTTUBE_PKG = "org.smarttube.stable";

    /** KEYCODE_TV_INPUT: probably what the Input button arrives as (unconfirmed on the TV). */
    static final int KEYCODE_TV_INPUT = 178;
    /**
     * Linux KEY_CD (0x17f = 383): the Input button's scan code (HID usage 0x000c0091, getevent 2026-11-14). The TV's
     * Skyworth hot-key table maps scan 383 to its ShortCut panel, so the key arrives as a global key (ENDCALL).
     */
    static final int SCAN_INPUT_BUTTON = 383;
    /** Hold the Input button this long and the TV goes straight to HDMI 1; a shorter press stays the TV's own. */
    static final long INPUT_HOLD_MS = 500;

    private RemoteButtons() {
    }

    /** True for the remote's Input button, by its key code or its scan code. */
    static boolean isInputButton(int keyCode, int scanCode) {
        return keyCode == KEYCODE_TV_INPUT || scanCode == SCAN_INPUT_BUTTON;
    }

    /**
     * One press is handled by one place: the Home key service sees it first, the launcher screen second. The first
     * to claim a press (by its down time) owns it, so a hold never switches twice.
     */
    static final class Claim {
        private long downTime = Long.MIN_VALUE;
        private String owner = "";

        /** True when {@code who} owns the press that went down at {@code pressDownTime}. */
        synchronized boolean claim(long pressDownTime, String who) {
            if (pressDownTime != downTime) {
                downTime = pressDownTime;
                owner = who;
            }
            return owner.equals(who);
        }
    }

    /** True for the remote's YouTube button. */
    static boolean isYouTubeButton(int scanCode) {
        return scanCode == SCAN_YOUTUBE_BUTTON;
    }
}
