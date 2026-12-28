package app.kynthos.home;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Deleting a note, a date or an album photo from the Wall Studio (round 68, prototype
 * round-68-delete-and-tv-card.html). The item is gone from the phone at once and the widgets that showed it move on
 * ({@link LayoutRemoval}); the notice offers Undo for six seconds and nothing is sent until then. The removal goes
 * to the TV after the six seconds, when another delete starts, or when the Studio is left. One delete waits at a time.
 */
final class StudioDelete {
    /** What the Studio screen gives this helper. */
    interface Env {
        Activity activity();

        KynthosLayout layout();

        TvSettingsState state();

        /** Shows a layout and state at once, without a history step; {@code widgetsChanged} also restarts the live preview. */
        void show(KynthosLayout layout, TvSettingsState state, boolean widgetsChanged);

        /** True when the Studio holds edits the TV has not saved yet (a layout save would carry them along). */
        boolean hasUnsavedEdits();

        /** Saves the current layout on the TV ({@code wall.layout.set}). */
        void saveLayout();

        void notice(String text, NoticeLogic.Kind kind, String actionLabel, Runnable action);
    }

    private static final class Pending {
        final String kind;
        final String json;
        final KynthosLayout layoutBefore;
        final KynthosLayout layoutAfter;
        final TvSettingsState stateBefore;
        final TvSettingsState stateAfter;
        final boolean widgetsChanged;
        final StudioAck.Check onTv;
        final UnaryOperator<StudioSnapshot> drop;
        long sentAt;

        Pending(String kind, String json, KynthosLayout layoutBefore, KynthosLayout layoutAfter, TvSettingsState stateBefore,
                TvSettingsState stateAfter, boolean widgetsChanged, StudioAck.Check onTv,
                UnaryOperator<StudioSnapshot> drop) {
            this.kind = kind;
            this.json = json;
            this.layoutBefore = layoutBefore;
            this.layoutAfter = layoutAfter;
            this.stateBefore = stateBefore;
            this.stateAfter = stateAfter;
            this.widgetsChanged = widgetsChanged;
            this.onTv = onTv;
            this.drop = drop;
        }
    }

    private static final long SENT_KEEP_MS = 60_000L;

    private final Env env;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable commit = this::flush;
    private Pending pending;
    /** Deletes already sent whose removal the TV has not shown yet: a state read in between must not bring them back. */
    private final List<Pending> sent = new ArrayList<>();

    StudioDelete(Env env) {
        this.env = env;
    }

    /** True while a delete waits for its six seconds. */
    boolean isPending() {
        return pending != null;
    }

    void deleteNote(long id) {
        StudioSnapshot snap = env.state().snap;
        KynthosWall.Note note = snap.note(id);
        if (note == null) return;
        List<Long> ids = new ArrayList<>();
        for (KynthosWall.Note n : snap.notes) ids.add(n.id);
        LayoutRemoval.Result r = LayoutRemoval.noteRemoved(env.layout(), id, ids);
        start(LayoutRemoval.NOTE_REMOVE, WallEvents.remove("id", id).toString(), note.text, r,
                sn -> sn.withoutNote(id), s -> s.snap.note(id) == null);
    }

    void deleteDate(long id) {
        StudioSnapshot snap = env.state().snap;
        KynthosWall.Reminder rem = null;
        for (KynthosWall.Reminder r : snap.reminders) if (r.id == id) rem = r;
        if (rem == null) return;
        LayoutRemoval.Result r = LayoutRemoval.reminderRemoved(env.layout(), id, snap.reminders.size() - 1);
        start(LayoutRemoval.REMINDER_REMOVE, WallEvents.remove("id", id).toString(), rem.title, r,
                sn -> sn.withoutReminder(id), s -> !hasReminder(s, id));
    }

    void deletePhoto(String ref) {
        StudioSnapshot snap = env.state().snap;
        if (snap.photo(ref) == null) return;
        List<String> refs = new ArrayList<>();
        for (StudioSnapshot.Photo p : snap.album) refs.add(p.ref);
        LayoutRemoval.Result r = LayoutRemoval.photoRemoved(env.layout(), ref, refs);
        start(LayoutRemoval.ALBUM_REMOVE, WallUi.one("ref", ref).toString(), null, r,
                sn -> sn.withoutPhoto(ref), s -> s.snap.photo(ref) == null);
    }

    private static boolean hasReminder(TvSettingsState s, long id) {
        for (KynthosWall.Reminder r : s.snap.reminders) if (r.id == id) return true;
        return false;
    }

    private void start(String kind, String json, String label, LayoutRemoval.Result r,
                       UnaryOperator<StudioSnapshot> drop, StudioAck.Check onTv) {
        flush();
        boolean widgetsChanged = r.layout != env.layout();
        Pending p = new Pending(kind, json, env.layout(), r.layout, env.state(), env.state().withSnap(drop.apply(env.state().snap)),
                widgetsChanged, onTv, drop);
        pending = p;
        env.show(p.layoutAfter, p.stateAfter, widgetsChanged);
        env.notice(LayoutRemoval.noticeText(label, r.moved, r.gone), NoticeLogic.Kind.OK, "Undo",
                () -> handler.post(() -> undo(p)));
        handler.removeCallbacks(commit);
        handler.postDelayed(commit, NoticeLogic.HIDE_WITH_ACTION_MS);
    }

    private void undo(Pending p) {
        if (pending != p) return;
        pending = null;
        handler.removeCallbacks(commit);
        KynthosLayout back = LayoutRemoval.undo(env.layout(), p.layoutBefore, p.layoutAfter);
        env.show(back, env.state().withSnap(p.stateBefore.snap), p.widgetsChanged);
    }

    /** A state read from the TV with the deletes it has not caught up with taken out again (and the waiting one). */
    TvSettingsState filter(TvSettingsState s) {
        long now = System.currentTimeMillis();
        sent.removeIf(p -> now - p.sentAt > SENT_KEEP_MS || (s.known && p.onTv.onTv(s)));
        TvSettingsState out = s;
        for (Pending p : sent) out = out.withSnap(p.drop.apply(out.snap));
        if (pending != null) out = out.withSnap(pending.drop.apply(out.snap));
        return out;
    }

    /** Sends the waiting removal (and the layout change) to the TV; does nothing when nothing waits. */
    void flush() {
        Pending p = pending;
        if (p == null) return;
        pending = null;
        handler.removeCallbacks(commit);
        p.sentAt = System.currentTimeMillis();
        sent.add(p);
        send(p);
        if (p.widgetsChanged && !env.hasUnsavedEdits()) env.saveLayout();
    }

    private void send(Pending p) {
        Activity a = env.activity();
        TvEvents.send(a, p.kind, p.json, () -> {
            if (pending != null) return; // another delete owns the notice bar now
            StudioAck.watch(a, s -> p.onTv.onTv(s), () -> {
                if (pending == null) env.notice(NoticeLogic.onTv("Delete"), NoticeLogic.Kind.OK, null, null);
            }, () -> {
                if (pending == null) env.notice(NoticeLogic.queued("Delete"), NoticeLogic.Kind.WAITING, null, null);
            });
        }, words -> {
            if (pending == null) StudioAck.failed(a, words, () -> send(p));
        });
    }
}
