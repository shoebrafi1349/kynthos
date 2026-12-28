package app.kynthos.home;

import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * One rule for every pop-up layer on the launcher's root (N5): while a layer is open, the layers under it are set
 * to FOCUS_BLOCK_DESCENDANTS, so the D-pad cannot walk out of the pop-up onto the dimmed home behind it. The
 * previous setting of each layer comes back when the pop-up closes, also when two pop-ups overlap.
 */
final class KynthosLayers {
    private static final Map<FrameLayout, KynthosLayers> BY_ROOT = new WeakHashMap<>();

    private static final class Saved {
        final int original;
        int depth;

        Saved(int original) {
            this.original = original;
        }
    }

    private final FrameLayout root;
    private final Map<View, Saved> saved = new HashMap<>();
    private final Map<View, List<View>> blockedBy = new HashMap<>();

    private KynthosLayers(FrameLayout root) {
        this.root = root;
    }

    static KynthosLayers of(FrameLayout root) {
        KynthosLayers l = BY_ROOT.get(root);
        if (l == null) {
            l = new KynthosLayers(root);
            BY_ROOT.put(root, l);
        }
        return l;
    }

    /** Blocks every layer on the root except {@code top}. A second call for the same layer does nothing. */
    void block(View top) {
        if (top == null || blockedBy.containsKey(top)) return;
        List<View> mine = new ArrayList<>();
        for (int i = 0; i < root.getChildCount(); i++) {
            View layer = root.getChildAt(i);
            if (layer != top && layer instanceof ViewGroup) cover((ViewGroup) layer, mine);
        }
        blockedBy.put(top, mine);
    }

    /** A layer drawn anew under open pop-ups (the home, redrawn on return) is blocked like the one it replaces. */
    void join(ViewGroup layer) {
        for (List<View> mine : blockedBy.values()) {
            if (!mine.contains(layer)) cover(layer, mine);
        }
    }

    private void cover(ViewGroup g, List<View> mine) {
        Saved s = saved.get(g);
        if (s == null) {
            s = new Saved(g.getDescendantFocusability());
            saved.put(g, s);
        }
        s.depth++;
        g.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        mine.add(g);
    }

    /** Gives the layers {@code top} blocked their old setting back (the last pop-up to close restores it). */
    void release(View top) {
        List<View> mine = blockedBy.remove(top);
        if (mine == null) return;
        for (View v : mine) {
            Saved s = saved.get(v);
            if (s == null) continue;
            if (--s.depth <= 0) {
                ((ViewGroup) v).setDescendantFocusability(s.original);
                saved.remove(v);
            }
        }
    }
}
