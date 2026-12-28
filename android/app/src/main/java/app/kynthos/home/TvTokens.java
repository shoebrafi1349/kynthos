package app.kynthos.home;

/**
 * The TV design system's numbers (docs/tv-design-system.md), in one place so every TV screen uses the
 * same scale, timing and budget. Sizes are percent of the screen's width (cqw, 19.2 px at 1080p), like
 * everything in TvUi. Pure constants and two small helpers, so the rules are unit tested.
 */
final class TvTokens {
    private TvTokens() {}

    // ---- Layout (section 2) ----

    /** Safe margin on every side: 5 percent (the prototypes used 4). */
    static final float SAFE_MARGIN_CQ = 5f;

    // ---- Type scale (section 3), sizes in cq ----

    static final float HERO_TITLE_CQ = 5.4f;
    static final float CLOCK_GAMES_CQ = 4.6f;
    static final float CLOCK_FAMILY_CQ = 6.2f;
    static final float ROW_LABEL_CQ = 1.8f;
    /** Card name, button, pill, hint: 26 to 29 px. */
    static final float CARD_NAME_CQ = 1.4f;
    /** Nothing that carries information goes below this: 24 px at 1080p. */
    static final float INFO_MIN_CQ = 1.25f;
    /** Decorative badge only (a count or tag on a card): 20 px. */
    static final float BADGE_CQ = 1.05f;

    /** A text size for information, never under the 24 px floor. */
    static float info(float cq) {
        return Math.max(cq, INFO_MIN_CQ);
    }

    // ---- Motion (section 4), milliseconds ----

    /** Focus move (slab, scale, ring): interruptible, ease-out. */
    static final long FOCUS_MS = 150;
    static final long SHELF_UNFOLD_MS = 240;
    static final long HERO_WAIT_MS = 170;
    static final long HERO_FADE_MS = 350;
    static final long ROW_SCROLL_MS = 350;
    static final long HOME_HOLD_MS = 700;
    static final long HOME_SWAP_MS = 220;
    static final long TOAST_IN_MS = 350;
    static final long TOAST_SHOWN_MS = 1700;

    // ---- Memory (sections 6 and 7) ----

    /** The launcher keeps the current and the next hero, no more. */
    static final int HERO_KEEP = 2;
    /** Hero art is a 1920 x 620 banner. */
    static final int HERO_W_PX = 1920;
    static final int HERO_H_PX = 620;
}
