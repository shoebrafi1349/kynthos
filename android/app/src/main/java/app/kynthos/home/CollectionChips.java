package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Collection filter chip bar above "Your games" on the phone Play screen:
 * "All (N)" plus each collection with show_on_phone enabled and at least one game.
 * Pure filtering helpers stay independent of Android views so they are unit tested.
 */
final class CollectionChips {
    interface OnSelect {
        void select(String collectionId);
    }

    static final class Chip {
        final String id;
        final String name;
        final String color;
        final int count;

        Chip(String id, String name, String color, int count) {
            this.id = id;
            this.name = name;
            this.color = color;
            this.count = count;
        }
    }

    private static final int HEIGHT_DP = 34;
    private static final int GAP_DP = 6;
    private static final int DOT_DP = 7;

    private CollectionChips() {}

    /** Collections visible on the phone: show_on_phone is true and at least one game belongs to it. */
    static List<Chip> visibleCollections(List<KynthosApi.LibraryCollection> collections, List<KynthosApi.LibraryEntry> games) {
        List<Chip> out = new ArrayList<>();
        if (collections == null || collections.isEmpty() || games == null || games.isEmpty()) {
            return out;
        }
        for (KynthosApi.LibraryCollection c : collections) {
            if (c == null || !c.show_on_phone || c.id == null || c.id.isEmpty()) {
                continue;
            }
            int count = 0;
            for (KynthosApi.LibraryEntry g : games) {
                if (g != null && g.collections != null && g.collections.contains(c.id)) {
                    count++;
                }
            }
            if (count > 0) {
                out.add(new Chip(c.id, c.name == null ? "" : c.name, c.color, count));
            }
        }
        return out;
    }

    /** Keeps the current collection id if still visible, otherwise resets to null ("All"). */
    static String resolveSelection(String selectedId, List<Chip> visible) {
        if (selectedId == null || visible == null) {
            return null;
        }
        for (Chip c : visible) {
            if (selectedId.equals(c.id)) {
                return selectedId;
            }
        }
        return null;
    }

    /** Filters games by collection id, or returns all games when selectedId is null. Preserves input order. */
    static List<KynthosApi.LibraryEntry> filterGames(List<KynthosApi.LibraryEntry> games, String selectedId) {
        List<KynthosApi.LibraryEntry> out = new ArrayList<>();
        if (games == null) {
            return out;
        }
        if (selectedId == null) {
            out.addAll(games);
            return out;
        }
        for (KynthosApi.LibraryEntry g : games) {
            if (g != null && g.collections != null && g.collections.contains(selectedId)) {
                out.add(g);
            }
        }
        return out;
    }

    /** Parses #RRGGBB or #AARRGGBB safely without Android Color dependency. */
    static int parseColor(String hex, int fallback) {
        if (hex == null) return fallback;
        String t = hex.trim();
        if (!t.startsWith("#")) return fallback;
        String digits = t.substring(1);
        if (digits.length() == 6) {
            try {
                return 0xFF000000 | Integer.parseInt(digits, 16);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        if (digits.length() == 8) {
            try {
                return (int) Long.parseLong(digits, 16);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    /** Horizontal pill bar for phone only; hidden on TV or when there are no visible collections. */
    static View row(Activity a, int totalGames, List<Chip> visible, String selectedId, OnSelect onSelect) {
        if (KynthosTv.isTv(a) || visible == null || visible.isEmpty()) {
            View empty = new View(a);
            empty.setVisibility(View.GONE);
            return empty;
        }
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        int side = KynthosUi.dp(a, 16);
        scroll.setPadding(side, 0, side, 0);

        LinearLayout line = new LinearLayout(a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(chipView(a, "All (" + Math.max(0, totalGames) + ")", null, selectedId == null,
                v -> {
                    if (onSelect != null) onSelect.select(null);
                }));
        for (Chip c : visible) {
            boolean selected = c.id.equals(selectedId);
            String label = c.name + " (" + c.count + ")";
            line.addView(chipView(a, label, c.color, selected, v -> {
                if (onSelect != null) onSelect.select(c.id);
            }));
        }
        scroll.addView(line);
        return scroll;
    }

    private static View chipView(Activity a, String label, String colorHex, boolean selected, View.OnClickListener onClick) {
        LinearLayout c = new LinearLayout(a);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setMinimumHeight(KynthosUi.dp(a, HEIGHT_DP));
        c.setPadding(KynthosUi.dp(a, 12), 0, KynthosUi.dp(a, 12), 0);
        int fill = selected ? KynthosUi.ACCENT_DIM : KynthosBlocks.GLASS;
        int edge = selected ? KynthosUi.ACCENT : KynthosBlocks.LINE;
        c.setBackground(PhoneTheme.isV79(a) ? KynthosUi.glass(fill, edge, 99, a) : KynthosUi.rounded(fill, edge, 99, a));

        if (colorHex != null) {
            View dot = new View(a);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(parseColor(colorHex, KynthosUi.ACCENT));
            dot.setBackground(dotBg);
            int dotPx = KynthosUi.dp(a, DOT_DP);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(dotPx, dotPx);
            dp.setMarginEnd(KynthosUi.dp(a, 6));
            c.addView(dot, dp);
        }

        c.addView(KynthosUi.text(a, label, 12.5f, selected ? Color.WHITE : KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(KynthosUi.dp(a, GAP_DP));
        c.setLayoutParams(lp);
        c.setContentDescription(label);
        c.setOnClickListener(onClick);
        KynthosViews.focusable(c);
        KynthosMotion.press(c);
        return c;
    }
}
