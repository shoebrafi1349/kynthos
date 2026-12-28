package app.kynthos.home;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Pure logic and numerical calculations for TV Game page (round 44 frame A)
 * and Game details (round 40 frame B1).
 */
final class GamePageLogic {
    static final float WHEEL_X_CQ = -3.0f;
    static final float WHEEL_Y_CQ = 0.0f;
    static final float COVER_SCALE = 1.06f;
    static final float SQUARES_SCALE = 1.22f;
    static final float LOGO_SCALE = 0.94f;
    static final float BUTTONS_SCALE = 0.68f;
    static final float TEXT_SCALE = 0.76f;
    static final float CLOCK_SCALE = 0.74f;
    static final float VIGNETTE_STRENGTH = 0.58f;
    static final float VIGNETTE_SPREAD = 0.0f;

    static final float DETAILS_COVER_SCALE = 1.6f;
    static final float DETAILS_LOGO_SCALE = 1.02f;
    static final float DETAILS_BUTTONS_SCALE = 1.0f;
    static final float DETAILS_TEXT_SCALE = 0.88f;
    static final float DETAILS_LEFT_SHADE = 0.90f;
    static final float DETAILS_LEFT_SHADE_STOP = 0.58f;

    static final float TEXT_MIN_CQ = 1.25f;
    static final long TWO_DAYS_MS = 2L * 24L * 3600L * 1000L;
    static final float ASPECT_LANDSCAPE = 430f / 920f;

    /** Approved label for switching home toast (requirement A.7). */
    static final String TOAST_GAME_PAGE_LABEL = "Game page";

    private GamePageLogic() {}

    static float focusedCoverWidthCq() {
        return 20f * COVER_SCALE;
    }

    static float focusedCoverHeightCq() {
        return focusedCoverWidthCq() * ASPECT_LANDSCAPE;
    }

    static float squareSizeCq(int distance) {
        int d = Math.abs(distance);
        float base = (d <= 1) ? 5.4f : 3.6f;
        return base * SQUARES_SCALE;
    }

    static float squareOpacity(int distance) {
        int d = Math.abs(distance);
        return (d <= 1) ? 0.90f : 0.55f;
    }

    static boolean isMiniSquare(float widthCq) {
        return widthCq < 5.4f;
    }

    static float clampTextMin(float cq) {
        return Math.max(TEXT_MIN_CQ, cq);
    }

    static float detailsCoverWidthCq() {
        return 17f * DETAILS_COVER_SCALE;
    }

    static float detailsCoverHeightCq() {
        return detailsCoverWidthCq() * ASPECT_LANDSCAPE;
    }

    static float slotWidthCq(int distance) {
        switch (Math.abs(distance)) {
            case 0: return focusedCoverWidthCq();
            case 1: return 6.2f;
            case 2: return 4.4f;
            case 3: return 3.4f;
            default: return 3.4f;
        }
    }

    static float slotHeightCq(int distance) {
        if (distance == 0) {
            return focusedCoverHeightCq();
        }
        return slotWidthCq(distance);
    }

    static float slotOpacity(int distance) {
        switch (Math.abs(distance)) {
            case 0: return 1.0f;
            case 1: return 0.72f;
            case 2: return 0.45f;
            case 3: return 0.20f;
            default: return 0.0f;
        }
    }

    static float slotTopCq(int distance) {
        switch (distance) {
            case -3: return 6.1f;
            case -2: return 10.5f;
            case -1: return 15.9f;
            case 0:  return 23.1f;
            case 1:  return 34.0f;
            case 2:  return 41.2f;
            case 3:  return 46.6f;
            default: return distance < 0 ? 2.0f : 52.0f;
        }
    }

    /** Round 50: the wheel loops only when a cover could not show twice (one parked slot plus seven visible). */
    static final int WRAP_MIN_GAMES = 8;
    static final String TOAST_WRAPPED_FORWARD = "Back to the first game";
    static final String TOAST_WRAPPED_BACK = "Last game";

    static boolean canWrap(int count) {
        return count >= WRAP_MIN_GAMES;
    }

    /**
     * Signed slot of a cover relative to the focused one. With a wrapping list this is the short way
     * round the loop, in -4..count-5 so exactly one cover sits at -4, parked out of sight above the wheel.
     */
    static int distance(int index, int selected, int count) {
        if (!canWrap(count)) return index - selected;
        return Math.floorMod(index - selected + 4, count) - 4;
    }

    /** The game one step in dir (1 or -1) away, or -1 when the list does not wrap and this is its end. */
    static int nextIndex(int selected, int dir, int count) {
        int next = selected + dir;
        if (next >= 0 && next < count) return next;
        if (!canWrap(count)) return -1;
        return Math.floorMod(next, count);
    }

    /** True when a step from selected in dir goes round the end of the list. */
    static boolean stepWraps(int selected, int dir, int count) {
        int next = selected + dir;
        return canWrap(count) && (next < 0 || next >= count);
    }

    /**
     * A cover that goes round the back of the loop (from one end of the wheel to the other) is moved
     * without animation. A step of a few places, such as OK on a cover three slots away, still glides.
     */
    static boolean jumpedRoundBack(int previousDistance, int distance, int count) {
        return canWrap(count) && previousDistance != Integer.MAX_VALUE
                && Math.abs(distance - previousDistance) > count / 2;
    }

    enum CoverState {
        RUNNING,
        NOT_INSTALLED,
        RECENT,
        NEW_GAME,
        NONE
    }

    static CoverState determineState(boolean isRunning, boolean isInstalled, boolean hasHistory, boolean isRecent) {
        if (isRunning) return CoverState.RUNNING;
        if (!isInstalled) return CoverState.NOT_INSTALLED;
        if (isRecent) return CoverState.RECENT;
        if (!hasHistory) return CoverState.NEW_GAME;
        return CoverState.NONE;
    }

    /** The PC sends its times in UTC; read as local time, "2h ago" said "7h ago" in India. */
    static long parseIsoTimestamp(String iso) {
        if (iso == null || iso.isEmpty()) return 0L;
        try {
            if (iso.matches("^\\d+$")) {
                return Long.parseLong(iso);
            }
            String clean = iso.replace('Z', ' ').trim();
            if (clean.length() > 19) clean = clean.substring(0, 19);
            SimpleDateFormat sdf;
            if (clean.contains("T")) {
                sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            } else {
                sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
            }
            sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            Date d = sdf.parse(clean);
            return d != null ? d.getTime() : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    static boolean isRecent(long nowMs, long lastPlayedMs) {
        if (lastPlayedMs <= 0L || nowMs < lastPlayedMs) return false;
        long diff = nowMs - lastPlayedMs;
        return diff < TWO_DAYS_MS;
    }

    static String recentFooter(long nowMs, long lastPlayedMs) {
        if (!isRecent(nowMs, lastPlayedMs)) return null;
        long diff = nowMs - lastPlayedMs;
        long hourMs = 3600L * 1000L;
        long dayMs = 24L * hourMs;
        if (diff < hourMs) {
            long mins = Math.max(1L, diff / (60L * 1000L));
            return mins + "m ago";
        }
        if (diff < dayMs) {
            long hours = diff / hourMs;
            return hours + "h ago";
        }
        long days = diff / dayMs;
        return days + "d ago";
    }

    static String hoursPlayed(long totalSeconds) {
        if (totalSeconds <= 0L) return "";
        long hours = PlaytimeFormat.wholeHours(totalSeconds);
        if (hours >= 1L) return hours + " h";
        long mins = totalSeconds / 60L;
        return mins > 0L ? mins + " min" : "";
    }
}
