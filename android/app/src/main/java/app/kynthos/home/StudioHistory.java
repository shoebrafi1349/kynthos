package app.kynthos.home;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Undo and redo for the Wall Studio (round 65): the last {@link #MAX_STEPS} layouts. A layout is immutable, so a
 * step is just the layout before the change. Any new change forgets what could still be redone.
 */
final class StudioHistory {
    static final int MAX_STEPS = 50;

    private final Deque<KynthosLayout> undo = new ArrayDeque<>();
    private final Deque<KynthosLayout> redo = new ArrayDeque<>();

    /** Remembers {@code before}, the layout as it was just before a change. */
    void push(KynthosLayout before) {
        undo.addLast(before);
        while (undo.size() > MAX_STEPS) undo.removeFirst();
        redo.clear();
    }

    boolean canUndo() {
        return !undo.isEmpty();
    }

    boolean canRedo() {
        return !redo.isEmpty();
    }

    /** The layout one step back (the current one goes to Redo), or {@code current} when there is none. */
    KynthosLayout undo(KynthosLayout current) {
        if (undo.isEmpty()) return current;
        redo.addLast(current);
        return undo.removeLast();
    }

    KynthosLayout redo(KynthosLayout current) {
        if (redo.isEmpty()) return current;
        undo.addLast(current);
        return redo.removeLast();
    }

    void clear() {
        undo.clear();
        redo.clear();
    }

    int size() {
        return undo.size();
    }
}
