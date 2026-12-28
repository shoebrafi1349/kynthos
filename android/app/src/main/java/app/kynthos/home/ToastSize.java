package app.kynthos.home;

/** Which toast a build shows and how big the phone's pill is (plain numbers, no Android classes). */
final class ToastSize {
    private ToastSize() {}

    /** The TV keeps the system toast (its own size); a pill sized in cqw of 1920 px would be huge. */
    static boolean useSystemToast(boolean isTv) {
        return isTv;
    }

    /** The pill toast's text size and bottom gap in px for a screen width: 3.4cqw and 22cqw. */
    static int[] pillToastPx(int screenWidthPx) {
        return new int[]{Math.round(3.4f * screenWidthPx / 100f), Math.round(22f * screenWidthPx / 100f)};
    }
}
