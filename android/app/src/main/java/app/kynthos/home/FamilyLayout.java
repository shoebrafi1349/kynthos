package app.kynthos.home;

/**
 * Where everything on the round 53 Family home sits, from the slider values settled on
 * 2026-11-08 ({@code pc/doc/mockups/round-53-approved-values.json}). Units are hundredths of the screen width
 * (the TV's "cq", see {@link TvUi#cq}).
 *
 * The mock-up places each element at a base position, moves it by its own offset, scales it by its own size
 * about its anchor, and then scales its corner group (layout size, or the clock's own scale) about the group's
 * corner. This class does the same sums, so the TV matches the approved page exactly. Pure maths, unit tested.
 */
final class FamilyLayout {
    /** Whole screen: every corner group at 70 percent; the clock group at 60 percent. */
    static final float LAYOUT = 0.7f;
    static final float CLOCK_SCALE = 0.6f;

    /** Row spacing inside the rows container, and where the first row starts (before scaling). */
    static final float ROW_TOP = 30.8f;
    static final float ROW_STEP = 17.6f;
    /** Round 64 (N2, "Lower, no title"): the peeking row sits this much lower (row units) so the focused row's names have a clear line. */
    static final float PEEK_DROP = 3f;

    enum El {
        // base x (left, or right edge when fromRight), base y (top), group origin x/y, group scale, size, offset x, offset y
        BAR(6f, 4f, false, 6f, 4f, LAYOUT, 0.7f, -4f, 0f),
        WEATHER(6f, 11.4f, false, 6f, 4f, LAYOUT, 1f, -4f, 0f),
        GREETING(6f, 16.4f, false, 6f, 4f, LAYOUT, 1f, -4f, 0f),
        PLAYER(6f, 22.4f, false, 6f, 4f, LAYOUT, 1f, -4f, 0f),
        SKETCH(94f, 17f, true, 94f, 17f, LAYOUT, 1.61f, 3f, 0f),
        CLOCK(94f, 3.6f, true, 94f, 3.6f, CLOCK_SCALE, 0.75f, 4f, 0f),
        ROWS(6f, 0f, false, 6f, 53f, LAYOUT, 1f, -4f, 0f),
        HINTS(6f, 50.8f, false, 6f, 53f, LAYOUT, 0.89f, -4f, 4f),
        // The Games home hint mirrors the key hints' left-right offset, so both move toward or away from the edges.
        GAMES_HINT(94f, 50.8f, true, 94f, 53f, LAYOUT, 0.89f, 4f, 4f);

        final float baseX;
        final float baseY;
        final boolean fromRight;
        final float originX;
        final float originY;
        final float group;
        final float size;
        final float offX;
        final float offY;

        El(float baseX, float baseY, boolean fromRight, float originX, float originY, float group, float size, float offX, float offY) {
            this.baseX = baseX;
            this.baseY = baseY;
            this.fromRight = fromRight;
            this.originX = originX;
            this.originY = originY;
            this.group = group;
            this.size = size;
            this.offX = offX;
            this.offY = offY;
        }
    }

    /** A placed element: its anchor (left edge, or right edge when {@link #fromRight}) and top, and its scale. */
    static final class Place {
        final float x;
        final float y;
        final float scale;
        final boolean fromRight;

        Place(float x, float y, float scale, boolean fromRight) {
            this.x = x;
            this.y = y;
            this.scale = scale;
            this.fromRight = fromRight;
        }

        /** Distance from the right edge of the screen (100 wide), for an element anchored on the right. */
        float right() {
            return 100f - x;
        }
    }

    private FamilyLayout() {}

    static Place place(El e) {
        float x = e.originX + (e.baseX + e.offX - e.originX) * e.group;
        float y = e.originY + (e.baseY + e.offY - e.originY) * e.group;
        return new Place(x, y, e.size * e.group, e.fromRight);
    }

    /** Extra inset on every side when Safe margins is on, in cq (the page's 2.8); nothing when it is off. */
    static final float SAFE_INSET_CQ = 2.8f;

    static float safeInsetCq(boolean safeMargins) {
        return safeMargins ? SAFE_INSET_CQ : 0f;
    }

    /** Top edge of {@code e} on the TV screen, in cq: its approved place plus the Safe margins inset (if on). */
    static float topOnScreen(El e, boolean safeMargins) {
        return place(e).y + safeInsetCq(safeMargins);
    }

    /** Left edge (or right gap when anchored right) of {@code e} on screen, in cq, with the Safe margins inset. */
    static float sideOnScreen(El e, boolean safeMargins) {
        Place p = place(e);
        return (p.fromRight ? p.right() : p.x) + safeInsetCq(safeMargins);
    }

    /** Top of row {@code index} on screen, when the row at {@code focusedRow} is the one in full view. */
    static float rowTop(int index, int focusedRow) {
        El e = El.ROWS;
        float local = ROW_TOP + (index - Math.max(0, focusedRow)) * ROW_STEP;
        if (rowState(index, focusedRow) == RowState.PEEK) local += PEEK_DROP;
        float base = e.baseY + e.offY + local * e.size;
        return e.originY + (base - e.originY) * e.group;
    }

    /** Scale of everything inside the rows (cards, names, row titles). */
    static float rowScale() {
        return El.ROWS.size * El.ROWS.group;
    }

    /** Left edge of the rows on screen. */
    static float rowsLeft() {
        return place(El.ROWS).x;
    }

    /** Where the Tonight row goes among {@code count} app rows: second, under the first apps row (round 64). */
    static int tonightIndex(int count) {
        return Math.min(1, Math.max(0, count));
    }

    /** How a row shows: the focused one in full, the next one peeking from below, the others gone. */
    enum RowState { FULL, PEEK, GONE }

    static RowState rowState(int index, int focusedRow) {
        int f = Math.max(0, focusedRow);
        if (index == f) return RowState.FULL;
        return index == f + 1 ? RowState.PEEK : RowState.GONE;
    }

    /** True when the top part (weather, greeting, player, sketch) steps aside: a row below the first is focused. */
    static boolean topPartAside(int focusedRow) {
        return focusedRow > 0;
    }
}
