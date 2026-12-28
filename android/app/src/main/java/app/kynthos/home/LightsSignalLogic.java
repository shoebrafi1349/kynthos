package app.kynthos.home;

import java.util.Locale;

/**
 * Pure helpers for Lights phase 2 active signal banners and first-load seen tracking.
 *
 * <p>Behaviour contract (phone only; TV never uses Lights+):
 * <ul>
 *   <li>When {@code active_signal} is present, the Now tab shows a banner with its colour dot,
 *       plain-words name, "Your lights are pulsing until you look", and a Dismiss button.</li>
 *   <li>Opening the Lights+ page sends {@code GET /pc/lights/state?seen=1} only on the first
 *       open load, never on SSE updates, manual refreshes, tab switches, or post-action reloads.</li>
 * </ul>
 */
final class LightsSignalLogic {
    static final String BANNER_SUBTITLE = "Your lights are pulsing until you look";
    private static final String DEFAULT_COLOR = "#7DD3FC";

    enum FetchReason {
        OPEN,
        REFRESH,
        SSE,
        TAB_SWITCH,
        ACTION
    }

    private LightsSignalLogic() {}

    /**
     * Returns true only for the initial load when opening the Lights+ page.
     */
    static boolean shouldSendSeen(FetchReason reason, boolean alreadyLoadedOnce) {
        return reason == FetchReason.OPEN && !alreadyLoadedOnce;
    }

    /** Path under {@code /api/v1} for fetching lights state, with {@code ?seen=1} only when requested. */
    static String statePath(boolean seen) {
        return seen ? "/pc/lights/state?seen=1" : "/pc/lights/state";
    }

    static boolean hasActiveSignal(LightsModels.LightsState state) {
        return state != null && isValidActiveSignal(state.active_signal);
    }

    static boolean isValidActiveSignal(LightsModels.ActiveSignal signal) {
        return signal != null
                && (!LightsPlusLogic.isBlank(signal.id) || !LightsPlusLogic.isBlank(signal.name));
    }

    /** Plain-words title for the active signal banner, falling back cleanly by signal id. */
    static String bannerTitle(LightsModels.ActiveSignal signal) {
        if (signal == null) return "";
        String name = signal.name == null ? "" : signal.name.trim();
        String id = signal.id == null ? "" : signal.id.trim().toLowerCase(Locale.US);
        if (!name.isEmpty() && !name.equalsIgnoreCase(id)) {
            return name;
        }
        switch (id) {
            case "download_done": return "Download finished";
            case "pc_hot": return "PC is running hot";
            case "stream_joined": return "Someone joined your stream";
            default: return !name.isEmpty() ? name : "Light alert";
        }
    }

    /** Normalized {@code #RRGGBB} colour for an active signal, falling back by signal id. */
    static String signalColorHex(LightsModels.ActiveSignal signal) {
        if (signal == null) return DEFAULT_COLOR;
        return LightsPlusLogic.normalizeHex(signal.color, defaultColorFor(signal.id));
    }

    /** Pure ARGB parser matching {@link KynthosHardware#colorOf} so colour handling is unit testable. */
    static int parseColorArgb(String hex, String fallbackHex) {
        String safeFallback = LightsPlusLogic.normalizeHex(fallbackHex, DEFAULT_COLOR);
        String norm = LightsPlusLogic.normalizeHex(hex, safeFallback);
        if (norm == null || !norm.matches("#[0-9A-F]{6}")) {
            norm = DEFAULT_COLOR;
        }
        return 0xFF000000 | Integer.parseInt(norm.substring(1), 16);
    }

    private static String defaultColorFor(String signalId) {
        if (signalId == null) return DEFAULT_COLOR;
        switch (signalId.trim().toLowerCase(Locale.US)) {
            case "download_done": return "#4CD6A0";
            case "pc_hot": return "#EF6B6B";
            case "stream_joined": return "#38BDF8";
            default: return DEFAULT_COLOR;
        }
    }
}
