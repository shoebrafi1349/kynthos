package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.HashSet;
import java.util.Set;

/**
 * The Wall Studio (round 65, 67): the TV's screensaver as a canvas in the TV's own 16:9 shape, laid out from the
 * phone. Add widgets, drag to move, drag the dot to resize, change each widget's content and look in the inspector,
 * undo and redo up to 50 steps. The canvas shows the TV's real pictures and values. "Live on TV" sends the layout
 * as a preview while you work (3 a second at most, paused while saving); Preview starts the screensaver on the TV;
 * Save keeps the layout on the TV ({@code wall.layout.set}) and says honestly whether it is on the TV yet or queued
 * until it wakes. If the TV's layout cannot be read the Studio says so and Save stays off, so nothing overwrites it.
 * The side panel is {@link StudioInspector}; the open deep link {@code kynthos://tv/wall} lands here.
 */
public class WallStudioActivity extends Activity implements StudioCanvas.Listener, StudioHost {
    private static final long PREVIEW_RESTART_MS = 50_000L;
    private static final int LIVE_PER_SECOND = 3;
    private static final int PANEL_DP = 272;
    private static final long PREVIEW_POLL_MS = 3_000L;
    private static final long PREVIEW_WATCH_MS = 120_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final StudioHistory history = new StudioHistory();
    private final SendThrottle throttle = new SendThrottle(LIVE_PER_SECOND);
    private TvSettingsState state = TvSettingsState.unknown();
    private StudioLive liveValues = StudioLive.none();
    private StudioThumbs thumbs;
    private StudioData data;
    private KynthosLayout layout = new KynthosLayout("black", new java.util.ArrayList<>());
    private String selected;
    private boolean snap = true;
    private boolean live = true;
    private boolean dirty;
    private boolean saving;
    private boolean loading = true;
    /** True until the TV's layout has been read: Save and Live stay off, so nothing can overwrite the TV's wall. */
    private boolean unreadable = true;
    private String templateFrom;
    private long previewStartedAt;
    private String pendingPhotoWidget;
    private boolean pendingPhoto;
    private String pendingSketchWidget;
    private Set<String> sketchesBefore = new HashSet<>();
    private StudioCanvas canvas;
    private StudioInspector inspector;
    private LinearLayout panel;
    private LinearLayout bar;
    private FrameLayout left;
    private boolean pendingLive;
    private final StudioDelete deleter = new StudioDelete(new StudioDelete.Env() {
        @Override public Activity activity() { return WallStudioActivity.this; }
        @Override public KynthosLayout layout() { return layout; }
        @Override public TvSettingsState state() { return state; }
        @Override public boolean hasUnsavedEdits() { return dirty; }

        @Override
        public void show(KynthosLayout next, TvSettingsState nextState, boolean widgetsChanged) {
            showDeleted(next, nextState, widgetsChanged);
        }

        @Override
        public void saveLayout() {
            if (unreadable || saving) return;
            sendLayout(KynthosWall.LAYOUT_SET, null, words -> StudioAck.failed(WallStudioActivity.this, words, null));
        }

        @Override
        public void notice(String text, NoticeLogic.Kind kind, String actionLabel, Runnable action) {
            KynthosBlocks.toast(WallStudioActivity.this, text, kind, actionLabel, action);
        }
    });
    private final Runnable sendLive = () -> {
        pendingLive = false;
        if (saving) return;
        throttle.sent(SystemClock.uptimeMillis());
        sendLayout(KynthosWall.LAYOUT_PREVIEW, null, null);
    };

    public static void open(Context c) {
        c.startActivity(new Intent(c, WallStudioActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        thumbs = new StudioThumbs(this, TvEvents.api(this), this::thumbsReady);
        rebuildData();
        build();
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingSketchWidget != null) awaitSketch(pendingSketchWidget);
    }

    @Override
    protected void onPause() {
        deleter.flush(); // a delete waiting for Undo goes to the TV when the Studio is left
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        deleter.flush();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(float v) {
        return KynthosUi.dp(this, v);
    }

    // ------------------------------------------------------------ loading the TV's wall

    private void reload() {
        loading = true;
        StudioThumbs.retryFailed();
        TvSettingsState.load(this, s -> {
            loading = false;
            applyState(s, !dirty);
        });
        StudioLive.load(this, v -> {
            liveValues = v;
            rebuildData();
            canvas.setData(data);
        });
    }

    /** Takes a freshly read state; {@code takeLayout} says whether its layout replaces what is on the canvas. */
    private void applyState(TvSettingsState s, boolean takeLayout) {
        state = deleter.filter(s); // a delete the TV has not caught up with stays gone
        unreadable = !s.layoutKnown();
        if (takeLayout && !deleter.isPending()) {
            layout = unreadable ? new KynthosLayout("black", new java.util.ArrayList<>()) : s.wall.layout;
            templateFrom = null;
        }
        rebuildData();
        build();
        if (unreadable) KynthosBlocks.toast(this, "Couldn't read the TV's layout.", NoticeLogic.Kind.ERROR, "Retry", this::reload);
    }

    private void rebuildData() {
        data = new StudioData(this, state, liveValues, thumbs);
    }

    private void thumbsReady() {
        if (canvas != null) canvas.invalidate();
        if (inspector != null) inspector.refreshThumbs();
    }

    // ------------------------------------------------------------ layout of the screen

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(KynthosUi.PAGE);
        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(6), dp(10), dp(6));
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout main = new LinearLayout(this);
        left = new FrameLayout(this);
        left.setBackgroundColor(0xFF050407);
        left.setPadding(dp(8), dp(8), dp(8), dp(8));
        canvas = new StudioCanvas(this, data, layout);
        canvas.setListener(this);
        canvas.setSnap(snap);
        canvas.setSelected(selected);
        left.addView(canvas, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        if (unreadable && !loading) left.addView(banner(), new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        main.addView(left, new LinearLayout.LayoutParams(0, -1, 1f));
        ScrollView scroll = new ScrollView(this);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(10), dp(10), dp(10));
        scroll.addView(panel);
        main.addView(scroll, new LinearLayout.LayoutParams(dp(PANEL_DP), -1));
        root.addView(main, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        inspector = new StudioInspector(this, panel);
        drawBar();
        drawPanel();
    }

    /** The "Couldn't read the TV's layout" banner (prototype .banner): nothing is shown that Save could overwrite. */
    private View banner() {
        LinearLayout b = new LinearLayout(this);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(12), dp(9), dp(12), dp(9));
        b.setBackground(KynthosBlocks.shape(Color.argb(242, 40, 20, 10), KynthosUi.WARN, 3, this));
        TextView t = KynthosUi.text(this, "Couldn't read the TV's layout. Showing nothing until it loads, so Save can't overwrite it.",
                13, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 3);
        b.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView retry = tool("Retry", false, true, v -> reload());
        b.addView(retry);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        lp.setMargins(dp(8), dp(8), dp(8), 0);
        b.setLayoutParams(lp);
        b.setContentDescription("Couldn't read the TV's layout. Retry");
        return b;
    }

    private TextView tool(String label, boolean on, boolean enabled, View.OnClickListener l) {
        TextView t = KynthosUi.text(this, label, 12, on ? Color.WHITE : KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10), dp(6), dp(10), dp(6));
        t.setBackground(KynthosBlocks.shape(on ? Color.argb(40, 255, 45, 85) : KynthosUi.SURFACE, on ? KynthosUi.ACCENT : KynthosBlocks.LINE, 2, this));
        t.setAlpha(enabled ? 1f : 0.35f);
        t.setEnabled(enabled);
        if (enabled) t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(6);
        t.setLayoutParams(lp);
        return t;
    }

    private void drawBar() {
        bar.removeAllViews();
        TextView back = tool("‹", false, true, v -> finish());
        back.setContentDescription("Back");
        ((LinearLayout.LayoutParams) back.getLayoutParams()).leftMargin = 0;
        bar.addView(back);
        TextView title = KynthosUi.text(this, "Wall Studio", 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
        tp.leftMargin = dp(10);
        bar.addView(title, tp);
        bar.addView(tool("Undo", false, history.canUndo(), v -> {
            layout = history.undo(layout);
            changed(true);
        }));
        bar.addView(tool("Redo", false, history.canRedo(), v -> {
            layout = history.redo(layout);
            changed(true);
        }));
        bar.addView(tool("Grid", snap, true, v -> {
            snap = !snap;
            canvas.setSnap(snap);
            drawBar();
        }));
        bar.addView(tool("Live on TV", live, !unreadable, v -> {
            live = !live;
            if (live) queueLive();
            drawBar();
        }));
        bar.addView(tool("Preview", false, !unreadable, v -> previewOnTv()));
        boolean canSave = !unreadable && !saving;
        TextView save = tool(saving ? "Saving…" : dirty ? "Save" : "Saved", true, canSave, v -> save());
        if (canSave) save.setBackground(KynthosBlocks.shape(KynthosUi.ACCENT, KynthosUi.ACCENT, 2, this));
        bar.addView(save);
    }

    private void drawPanel() {
        inspector.draw(selected);
    }

    // ------------------------------------------------------------ canvas callbacks and history

    @Override
    public void onSelect(String id) {
        selected = id;
        drawPanel();
    }

    @Override
    public void onDragStart(KynthosLayout before) {
        history.push(before);
        drawBar();
    }

    @Override
    public void onChange(KynthosLayout next, boolean done) {
        layout = next;
        dirty = true;
        queueLive();
        if (done) {
            drawBar();
            drawPanel();
        }
    }

    @Override
    public void edit(KynthosLayout next) {
        history.push(layout);
        layout = next;
        changed(false);
    }

    private void changed(boolean fromHistory) {
        dirty = true;
        if (fromHistory && selected != null && layout.find(selected) == null) selected = null;
        canvas.setLayout(layout);
        canvas.setSelected(selected);
        queueLive();
        drawBar();
        drawPanel();
    }

    // ------------------------------------------------------------ sending

    private void queueLive() {
        if (!live || pendingLive || unreadable || saving) return;
        pendingLive = true;
        handler.postDelayed(sendLive, throttle.waitMs(SystemClock.uptimeMillis()));
        ensureTvSaver();
    }

    /** The preview only shows while the TV is on its screensaver, so it is started (again) about every 50 seconds. */
    private void ensureTvSaver() {
        long now = SystemClock.uptimeMillis();
        if (previewStartedAt != 0 && now - previewStartedAt < PREVIEW_RESTART_MS) return;
        previewStartedAt = now;
        TvEvents.send(this, TvEvent.SCREENSAVER_PREVIEW, null, null, words -> {
            previewStartedAt = 0;
            KynthosBlocks.toast(this, words == null ? "The TV could not be reached." : words, NoticeLogic.Kind.ERROR, null, null);
        });
    }

    private void sendLayout(String kind, Runnable ok, java.util.function.Consumer<String> failed) {
        JsonObject d = layout.toJson();
        if (templateFrom != null && KynthosWall.LAYOUT_SET.equals(kind)) d.addProperty("from", templateFrom);
        TvEvents.send(this, kind, d.toString(), ok, words -> {
            if (failed != null) failed.accept(words);
            else KynthosBlocks.toast(this, words == null ? "The TV could not be reached." : words, NoticeLogic.Kind.ERROR, null, null);
        });
    }

    private void previewOnTv() {
        previewStartedAt = SystemClock.uptimeMillis();
        sendLayout(KynthosWall.LAYOUT_PREVIEW, null, null);
        TvEvents.send(this, TvEvent.SCREENSAVER_PREVIEW, null,
                () -> {
                    notice("The TV is showing the preview for a minute. Press any key on the TV to stop.",
                            NoticeLogic.Kind.OK, null, null);
                    watchPreviewEnd();
                },
                words -> notice(words == null ? "Switch the screensaver on first." : words, NoticeLogic.Kind.ERROR, null, null));
    }

    /** Says "Preview ended" when the TV stops showing the preview (audit E6): it reports {@code tv.preview}. */
    private void watchPreviewEnd() {
        boolean[] seen = new boolean[1];
        long started = SystemClock.uptimeMillis();
        Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (isFinishing() || isDestroyed() || SystemClock.uptimeMillis() - started > PREVIEW_WATCH_MS) return;
            TvSettingsState.load(this, s -> {
                if (s.snap.previewActive) seen[0] = true;
                else if (seen[0]) {
                    notice("Preview ended.", NoticeLogic.Kind.OK, null, null);
                    return;
                }
                handler.postDelayed(step[0], PREVIEW_POLL_MS);
            });
        };
        handler.postDelayed(step[0], PREVIEW_POLL_MS);
    }

    /** Puts back the layout "Start from" replaced; the TV keeps it for 10 minutes ({@code wall.layout.undo}). */
    @Override
    public void undoTemplate() {
        TvEvents.send(this, LayoutUndo.KIND, "{}", () -> {
            dirty = false;
            history.clear();
            StudioAck.await(this, s -> s.wall.layout, (l, fresh) -> {
                applyState(fresh, true);
                notice("Your wall is back as it was.", NoticeLogic.Kind.OK, null, null);
            }, () -> notice(NoticeLogic.queued("Undo"), NoticeLogic.Kind.WAITING, null, null));
        }, words -> StudioAck.failed(this, words, this::undoTemplate));
    }

    private void save() {
        if (unreadable || saving) return;
        saving = true;
        handler.removeCallbacks(sendLive);
        pendingLive = false;
        drawBar();
        KynthosLayout sent = layout;
        sendLayout(KynthosWall.LAYOUT_SET, () -> {
            saving = false;
            dirty = false;
            history.clear();
            drawBar();
            // A saved template replaces the old wall: the TV keeps it for 10 minutes, so the notice offers Undo.
            boolean fromTemplate = templateFrom != null;
            StudioAck.announce(this, "Saved",
                    s -> StudioLogic.sameLayout(KynthosLayout.parse(sent.toJson()), s.wall.layout),
                    fromTemplate ? "Undo" : "Preview", fromTemplate ? this::undoTemplate : this::previewOnTv);
        }, words -> {
            saving = false;
            drawBar();
            StudioAck.failed(this, words, this::save);
        });
    }

    // ------------------------------------------------------------ StudioHost

    @Override public Activity activity() { return this; }
    @Override public KynthosLayout layout() { return layout; }
    @Override public TvSettingsState state() { return state; }
    @Override public StudioThumbs thumbs() { return thumbs; }
    @Override public StudioLive live() { return liveValues; }
    @Override public String bgPhoto() { return layout.bgPhoto == null ? "" : layout.bgPhoto; }
    @Override public String bgGame() { return layout.bgGame == null ? "" : layout.bgGame; }

    @Override
    public void select(String id) {
        selected = id;
        canvas.setSelected(id);
        drawPanel();
    }

    @Override
    public void redrawPanel() {
        drawPanel();
    }

    @Override
    public void notice(String text, NoticeLogic.Kind kind, String actionLabel, Runnable action) {
        KynthosBlocks.toast(this, text, kind, actionLabel, action);
    }

    @Override
    public void setBackground(String photoRef, String gameKey) {
        // The background's photo and game are part of the layout now: Undo, Save and the preview carry them.
        edit(layout.withBgPhoto(photoRef == null || photoRef.isEmpty() ? null : photoRef)
                .withBgGame(gameKey == null || gameKey.isEmpty() ? null : gameKey));
    }

    @Override
    public void typed(String widgetId, String text) {
        KynthosLayout.Widget cur = layout.find(widgetId);
        if (cur == null || text.equals(cur.str("text", ""))) return;
        layout = layout.replace(cur.with("text", new JsonPrimitive(text)));
        boolean wasDirty = dirty;
        dirty = true;
        if (!wasDirty) drawBar();
        canvas.setLayout(layout);
        queueLive();
    }

    @Override
    public void remove(KynthosLayout.Widget w) {
        KynthosLayout before = layout;
        KynthosLayout after = layout.remove(w.id);
        selected = null;
        canvas.setSelected(null);
        edit(after);
        KynthosBlocks.toast(this, "Removed: " + StudioInspector.typeName(w.type) + ".", NoticeLogic.Kind.OK, "Undo",
                () -> runOnUiThread(() -> {
                    // Straight back if nothing happened since; otherwise the widget is put back on top of today's wall.
                    KynthosLayout back = StudioLogic.restoreRemoved(layout, before, after, w);
                    if (back != layout) edit(back);
                }));
    }

    @Override public void deleteNote(long id) { deleter.deleteNote(id); }
    @Override public void deleteDate(long id) { deleter.deleteDate(id); }
    @Override public void deletePhoto(String ref) { deleter.deletePhoto(ref); }

    /** A delete (or its Undo) shown at once: no history step, and the Save state stays as it was. */
    private void showDeleted(KynthosLayout next, TvSettingsState nextState, boolean widgetsChanged) {
        layout = next;
        state = nextState;
        // History entries from before still point at the deleted item, so the toolbar Undo would bring back stale widgets.
        if (widgetsChanged) history.clear();
        if (selected != null && layout.find(selected) == null) selected = null;
        rebuildData();
        canvas.setData(data);
        canvas.setLayout(layout);
        canvas.setSelected(selected);
        if (widgetsChanged) queueLive();
        drawBar();
        drawPanel();
    }

    @Override
    public void duplicate(KynthosLayout.Widget w) {
        if (layout.widgets.size() >= KynthosLayout.MAX_WIDGETS) {
            notice("The wall holds up to " + KynthosLayout.MAX_WIDGETS + " widgets.", NoticeLogic.Kind.ERROR, null, null);
            return;
        }
        KynthosLayout.Widget copy = w.withId(layout.nextId()).withBox(w.x + 3, w.y + 4, w.w, w.h);
        selected = copy.id;
        edit(layout.add(copy));
    }

    @Override
    public void startFromTemplate(String template) {
        String name = StudioData.shortName(template);
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Start from " + name + "?")
                .setMessage("Your wall is replaced by the " + name + " layout. You can still Undo it here before you save.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Replace", (d, i) -> {
                    templateFrom = template;
                    selected = null;
                    canvas.setSelected(null);
                    edit(KynthosLayout.template(template));
                }).show();
    }

    @Override
    public void setTv(String key, String value) {
        String old = state.get(key);
        state.values.put(key, value);
        rebuildData();
        canvas.setData(data);
        drawPanel();
        TvSettingsState.send(this, key, value, () -> StudioAck.announce(this, "Fonts", s -> s.holds(key, value), null, null),
                words -> {
                    state.values.put(key, old);
                    rebuildData();
                    canvas.setData(data);
                    drawPanel();
                    StudioAck.failed(this, words, () -> setTv(key, value));
                });
    }

    // ------------------------------------------------------------ making things on the TV

    @Override
    public void addPhotoFor(String widgetId) {
        pendingPhotoWidget = widgetId;
        pendingPhoto = true;
        StudioPhoto.pick(this);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if (request != StudioPhoto.PICK_REQUEST || !pendingPhoto) return;
        pendingPhoto = false;
        if (result != RESULT_OK || intent == null || intent.getData() == null) return;
        uploadPhoto(intent.getData(), pendingPhotoWidget);
    }

    private void uploadPhoto(Uri uri, String widgetId) {
        Set<String> before = new HashSet<>();
        for (StudioSnapshot.Photo p : state.snap.album) before.add(p.ref);
        KynthosLayout beforeLayout = layout;
        notice("Sending the photo…", NoticeLogic.Kind.WAITING, null, null);
        StudioPhoto.upload(this, uri, () -> StudioAck.await(this, s -> {
            for (StudioSnapshot.Photo p : s.snap.album) if (!before.contains(p.ref)) return p.ref;
            return null;
        }, (ref, fresh) -> {
            applyState(fresh, false);
            placePhoto(widgetId, ref, beforeLayout);
        }, () -> notice("Photo sent · queued, it appears when the TV wakes.", NoticeLogic.Kind.WAITING, null, null)),
                words -> StudioAck.failed(this, words, () -> uploadPhoto(uri, widgetId)));
    }

    private void placePhoto(String widgetId, String ref, KynthosLayout beforeLayout) {
        KynthosLayout.Widget w = widgetId == null ? null : layout.find(widgetId);
        if (widgetId == null) {
            setBackground(ref, bgGame());
        } else if (w != null && "photo".equals(w.type)) {
            edit(w.with("ref", new JsonPrimitive(ref)));
        } else if (w != null && "slides".equals(w.type)) {
            com.google.gson.JsonElement pick = w.extra.get("pick");
            boolean chosen = pick != null && pick.isJsonArray() && pick.getAsJsonArray().size() > 0;
            if (chosen) edit(w.with("pick", StudioLogic.togglePick(pick, ref)));
        }
        notice(widgetId == null ? "Photo added to the album." : "Photo added to the album and to this widget.",
                NoticeLogic.Kind.OK, "Undo", () -> {
                    TvEvents.send(this, "wall.album.remove", WallUi.one("ref", ref).toString(), null, null);
                    if (layout != beforeLayout) edit(beforeLayout);
                });
    }

    @Override
    public void drawSketchFor(String widgetId) {
        pendingSketchWidget = widgetId;
        sketchesBefore = new HashSet<>();
        for (StudioSnapshot.Sketch s : state.snap.sketches) sketchesBefore.add(s.id);
        notice("Opened Draw. Your sketch is placed here when you send it.", NoticeLogic.Kind.OK, null, null);
        DrawActivity.open(this);
    }

    private void awaitSketch(String widgetId) {
        pendingSketchWidget = null;
        Set<String> before = sketchesBefore;
        StudioAck.await(this, s -> {
            for (StudioSnapshot.Sketch k : s.snap.sketches) if (!before.contains(k.id)) return k.id;
            return null;
        }, (id, fresh) -> {
            applyState(fresh, false);
            KynthosLayout.Widget w = layout.find(widgetId);
            if (w != null) {
                edit(w.with("sk", new JsonPrimitive(id)));
                notice("Sketch placed in this widget.", NoticeLogic.Kind.OK, null, null);
            }
        }, () -> notice("No new sketch yet. Pick it from the list once the TV has saved it.", NoticeLogic.Kind.WAITING, null, null));
    }

    @Override
    public void createNoteFor(String widgetId, String text) {
        Set<Long> before = new HashSet<>();
        for (KynthosWall.Note n : state.snap.notes) before.add(n.id);
        String cleaned = TvEventsLogic.capText(text, KynthosWall.NOTE_MAX);
        if (cleaned == null) return;
        TvEvents.send(this, "wall.note.add", WallEvents.addNote(cleaned, StudioPhoto.me()).toString(), () -> {
            notice("Note pinned · sent", NoticeLogic.Kind.OK, null, null);
            StudioAck.await(this, s -> {
                for (KynthosWall.Note n : s.snap.notes) if (!before.contains(n.id) && n.text.equals(cleaned)) return n;
                return null;
            }, (n, fresh) -> {
                applyState(fresh, false);
                KynthosLayout.Widget w = layout.find(widgetId);
                if (w != null) edit(w.with("noteId", new JsonPrimitive(n.id)));
                notice("Note pinned to the wall · on the TV", NoticeLogic.Kind.OK, "Undo",
                        () -> TvEvents.send(this, "wall.note.remove", WallEvents.remove("id", n.id).toString(), null, null));
            }, () -> notice(NoticeLogic.queued("Note"), NoticeLogic.Kind.WAITING, null, null));
        }, words -> StudioAck.failed(this, words, () -> createNoteFor(widgetId, text)));
    }

    @Override
    public void editNote(long id, String text) {
        String cleaned = TvEventsLogic.capText(text, KynthosWall.NOTE_MAX);
        if (cleaned == null) return;
        JsonObject d = new JsonObject();
        d.addProperty("id", id);
        d.addProperty("text", cleaned);
        TvEvents.send(this, "wall.note.edit", d.toString(),
                () -> StudioAck.announce(this, "Note", s -> {
                    KynthosWall.Note n = s.snap.note(id);
                    return n != null && n.text.equals(cleaned);
                }, null, null),
                words -> StudioAck.failed(this, words, () -> editNote(id, text)));
    }

    @Override
    public void createDateFor(String widgetId, boolean pointAtIt, String title, int year, int month, int day) {
        Set<Long> before = new HashSet<>();
        for (KynthosWall.Reminder r : state.snap.reminders) before.add(r.id);
        TvEvents.send(this, "wall.reminder.add",
                WallEvents.addReminder(title, year, month, day, StudioPhoto.me()).toString(), () -> {
                    notice("Date added · sent", NoticeLogic.Kind.OK, null, null);
                    StudioAck.await(this, s -> {
                        for (KynthosWall.Reminder r : s.snap.reminders) if (!before.contains(r.id)) return r;
                        return null;
                    }, (r, fresh) -> {
                        applyState(fresh, false);
                        KynthosLayout.Widget w = layout.find(widgetId);
                        if (w != null && pointAtIt) edit(w.with("rem", new JsonPrimitive(r.id)));
                        notice("Date added to the wall · on the TV", NoticeLogic.Kind.OK, "Undo",
                                () -> TvEvents.send(this, "wall.reminder.remove", WallEvents.remove("id", r.id).toString(), null, null));
                    }, () -> notice(NoticeLogic.queued("Date"), NoticeLogic.Kind.WAITING, null, null));
                }, words -> StudioAck.failed(this, words, () -> createDateFor(widgetId, pointAtIt, title, year, month, day)));
    }
}
