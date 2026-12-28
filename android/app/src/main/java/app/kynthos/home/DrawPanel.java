package app.kynthos.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The drawing board (round-22; round-23 frame 5B in its reduced form; round 53 in its full form). A canvas, five
 * colours, Undo and Clear; the full form adds a pen and eraser, a size slider, Save, and (round 53,
 * 2026-11-08) the choice of how the TV gets it: "When I send" (the default: the TV sees nothing until Send to TV)
 * or "Live" (every stroke appears as it is drawn), and a background: a game picture, a photo from the phone, or
 * plain. Every sketch that reaches the TV is kept on the phone ({@link SketchHistory}) for the Sketches screen.
 * The reduced form (Only TV) stays Live, as before. If the TV cannot be reached the drawing stays on the phone
 * and Retry sends it again.
 */
final class DrawPanel implements DrawBoardView.Listener, DrawSender.Listener {
    /** Request code for the photo picker (DrawActivity passes the result to {@link #onPhotoPicked}). */
    static final int PICK_PHOTO = 5301;
    /** A batch goes out this often while a stroke is being drawn (under the PC's 30 a second). */
    private static final long TICK_MS = 50;
    private static final int DEFAULT_WIDTH = 90;
    private static final int[] COLORS = {0xFFE2263F, 0xFF1A1420, 0xFF3A7BD5, 0xFF2FA36B, 0xFFE9A23B};
    private static final int THUMB_W = 320;
    private static final int THUMB_H = 180;

    private final Activity a;
    private final boolean full;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<DrawStroke, DrawStroke.Batcher> open = new HashMap<>();
    private DrawBoardView board;
    private DrawSender sender;
    private TextView status;
    private TextView sizeChip;
    private TextView bgValue;
    private LinearLayout modeSeg;
    private LinearLayout problemBox;
    private TextView problemText;
    private View[] swatches;
    private TextView penChip;
    private TextView eraserChip;
    private TextView sendButton;
    private int color = COLORS[0];
    private int width = DEFAULT_WIDTH;
    private boolean erase;
    private boolean ticking;
    private boolean closed;
    /** Live: strokes go to the TV as they are drawn. The reduced form is always live. */
    private boolean live;
    /** The background as the TV gets it in board.clear (a game key, "photo:&lt;id&gt;" or "none"), and its name. */
    private String bg = DrawBackdrop.NONE;
    private String bgTitle = "Plain";

    DrawPanel(Activity activity, boolean full) {
        this.a = activity;
        this.full = full;
        this.live = !full;
    }

    View build() {
        sender = new DrawSender(TvEvents.api(a), this);
        sender.setBackdrop(bg);
        LinearLayout body = SubPage.body(a);
        problemBox = KynthosUi.banner(a, true);
        problemText = KynthosBlocks.text(a, "", 3.4f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        problemText.setPadding(0, 0, KynthosBlocks.cqw(a, 2), KynthosBlocks.cqw(a, 0.5f));
        problemBox.setGravity(Gravity.CENTER_VERTICAL);
        problemBox.addView(problemText, KynthosUi.grow());
        TextView retry = KynthosUi.button(a, "Retry", KynthosUi.Kind.OUTLINE);
        retry.setOnClickListener(v -> retry());
        problemBox.addView(retry);
        problemBox.setVisibility(View.GONE);
        body.addView(problemBox, SubPage.top(a, 0));
        board = new DrawBoardView(a);
        board.setListener(this);
        board.setPen(color, width, false);
        board.setClipToOutline(true);
        board.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), KynthosBlocks.cqw(a, 3));
            }
        });
        LinearLayout.LayoutParams boardLp = new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        boardLp.topMargin = KynthosBlocks.cqw(a, 1);
        body.addView(board, boardLp);
        status = KynthosBlocks.text(a, "", 3f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        status.setVisibility(View.GONE);
        body.addView(status, SubPage.top(a, 2));
        body.addView(tools(), SubPage.top(a, 2.6f));
        body.addView(swatchRow(), SubPage.top(a, 3));
        if (full) body.addView(options(), SubPage.top(a, 0));
        body.addView(actions(), SubPage.top(a, 4));
        paintMode();
        setErase(false);
        return body;
    }

    /** .tools: Pen, Eraser, Size n, Undo and Save as 9cqw pills; the chosen pen or eraser has the accent border. */
    private View tools() {
        LinearLayout row = KynthosUi.row(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (full) {
            penChip = toolButton("✎  Pen");
            eraserChip = toolButton("⌫  Eraser");
            penChip.setOnClickListener(v -> setErase(false));
            eraserChip.setOnClickListener(v -> setErase(true));
            sizeChip = toolButton("Size " + sizeNumber());
            sizeChip.setOnClickListener(v -> sizeSheet());
            row.addView(penChip);
            row.addView(eraserChip, toolLp());
            row.addView(sizeChip, toolLp());
        }
        TextView undo = toolButton("↶");
        undo.setContentDescription("Undo");
        undo.setOnClickListener(v -> {
            if (board.isEmpty()) return;
            board.undo();
            // The TV only adds; to take a stroke away it is wiped and the rest sent again.
            if (live) sender.resend(board.strokes());
        });
        row.addView(undo, toolLp());
        if (full) {
            TextView save = toolButton("⇩");
            save.setContentDescription("Save to Pictures");
            save.setOnClickListener(v -> save());
            row.addView(save, toolLp());
        } else {
            TextView clear = toolButton("Clear");
            clear.setOnClickListener(v -> clearBoard());
            row.addView(clear, toolLp());
        }
        return row;
    }

    private TextView toolButton(String label) {
        TextView b = KynthosBlocks.button(a, label, false);
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, KynthosBlocks.cqw(a, 3.2f));
        b.setMinHeight(KynthosBlocks.cqw(a, 9));
        b.setHeight(KynthosBlocks.cqw(a, 9));
        b.setPadding(KynthosBlocks.cqw(a, 3), 0, KynthosBlocks.cqw(a, 3), 0);
        return b;
    }

    private LinearLayout.LayoutParams toolLp() {
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.setMarginStart(KynthosBlocks.cqw(a, 2));
        return lp;
    }

    private int sizeNumber() {
        return Math.max(1, Math.round(width / (float) DrawStroke.MIN_WIDTH));
    }

    /** Size opens a small sheet with the slider. */
    private void sizeSheet() {
        LinearLayout body = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(a, body);
        body.addView(KynthosBlocks.text(a, "Pen size", 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        SeekBar bar = new SeekBar(a);
        bar.setMax(DrawStroke.MAX_WIDTH - DrawStroke.MIN_WIDTH);
        bar.setProgress(width - DrawStroke.MIN_WIDTH);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                width = DrawStroke.MIN_WIDTH + progress;
                board.setPen(color, width, erase);
                sizeChip.setText("Size " + sizeNumber());
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        body.addView(bar, SubPage.top(a, 4));
        d.show();
    }

    /** .swatches: five 7cqw circles 2.4cqw apart; the chosen one has a white ring. */
    private View swatchRow() {
        swatches = new View[COLORS.length];
        LinearLayout colors = KynthosUi.row(a);
        for (int i = 0; i < COLORS.length; i++) {
            final int c = COLORS[i];
            View dot = new View(a);
            KynthosViews.focusable(dot);
            dot.setContentDescription("Colour " + (i + 1));
            dot.setOnClickListener(v -> {
                color = c;
                setErase(false);
            });
            swatches[i] = dot;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 7), KynthosBlocks.cqw(a, 7));
            if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(a, 2.4f));
            colors.addView(dot, lp);
        }
        paintSwatches();
        return colors;
    }

    private void paintSwatches() {
        for (int i = 0; i < swatches.length; i++) {
            boolean on = !erase && COLORS[i] == color;
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(COLORS[i]);
            g.setStroke(Math.max(2, KynthosBlocks.cqw(a, 0.6f)), on ? Color.WHITE : Color.TRANSPARENT);
            swatches[i].setBackground(g);
        }
    }

    /** .rows: Send (When I send / Live), Background (value), Sketches (history, show timer, pictures). */
    private View options() {
        LinearLayout rows = KynthosBlocks.rows(a);
        modeSeg = KynthosBlocks.seg(a, new String[]{"When I send", "Live"}, live ? 1 : 0, i -> setLive(i == 1));
        KynthosBlocks.row(a, rows, "Send", null, modeSeg);
        bgValue = KynthosBlocks.value(a, bgTitle);
        KynthosBlocks.row(a, rows, "Background", null, bgValue).setOnClickListener(v -> backgroundSheet());
        KynthosBlocks.row(a, rows, "Sketches", null, KynthosBlocks.value(a, "history, show timer, pictures ›"))
                .setOnClickListener(v -> SketchesActivity.open(a));
        return rows;
    }

    private void backgroundSheet() {
        LinearLayout body = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(a, body);
        body.addView(KynthosBlocks.text(a, "Background", 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        LinearLayout rows = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, rows, "Plain", null, null).setOnClickListener(v -> {
            d.dismiss();
            setBackdrop(DrawBackdrop.NONE, "Plain", null);
        });
        KynthosBlocks.row(a, rows, "Game picture", null, KynthosBlocks.value(a, "pick a game")).setOnClickListener(v -> {
            d.dismiss();
            pickBackdrop();
        });
        KynthosBlocks.row(a, rows, "Upload a photo", null, null).setOnClickListener(v -> {
            d.dismiss();
            pickPhoto();
        });
        body.addView(rows, SubPage.top(a, 3));
        d.show();
    }

    /** .split: Clear, and Send to the TV (End live while live). */
    private View actions() {
        TextView clear = KynthosBlocks.button(a, "Clear", false);
        clear.setOnClickListener(v -> clearBoard());
        if (!full) return clear;
        sendButton = KynthosBlocks.button(a, "Send to the TV", true);
        sendButton.setOnClickListener(v -> sendToTv());
        return SubPage.split(a, clear, sendButton);
    }

    private void clearBoard() {
        board.clear();
        open.clear();
        if (live) sender.clear();
    }

    private void setErase(boolean on) {
        erase = on;
        board.setPen(color, width, on);
        paintSwatches();
        if (penChip != null) {
            tint(penChip, !on);
            tint(eraserChip, on);
        }
    }

    private void tint(TextView b, boolean on) {
        b.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, on ? KynthosUi.ACCENT : KynthosBlocks.LINE, 6, a));
        b.setTextColor(on ? KynthosUi.ACCENT : KynthosUi.TEXT);
    }

    private void paintMode() {
        if (!full) return;
        if (sendButton != null) sendButton.setText(live ? "End live" : "Send to the TV");
    }

    // ---- When I send or Live (round 53) ----

    private void setLive(boolean on) {
        if (on == live) return;
        if (on) {
            live = true;
            // The TV catches up with what is drawn so far, on the chosen background, then follows every stroke.
            sender.setBackdrop(bg);
            sender.resend(board.strokes());
            makeShown();
            KynthosTasks.toast(a, "Live: the TV follows your drawing");
        } else {
            endLive();
        }
        paintMode();
    }

    /** Live ends: the TV keeps the drawing as its newest sketch and the phone keeps it in its history. */
    private void endLive() {
        live = false;
        sender.finish();
        if (!board.isEmpty()) remember(true);
        KynthosTasks.toast(a, "Live ended, the drawing is saved");
    }

    private void sendToTv() {
        if (live) {
            endLive();
            paintMode();
            return;
        }
        if (board.isEmpty()) {
            KynthosTasks.toast(a, "Draw something first.");
            return;
        }
        sender.setBackdrop(bg);
        List<String> batches = batches(board.strokes());
        Bitmap thumb = thumbnail();
        status.setVisibility(View.VISIBLE);
        status.setText("Sending…");
        sender.sendWhole(batches, () -> {
            makeShown();
            KynthosTasks.toast(a, "Sent to the TV");
        });
        save(batches, thumb, true);
    }

    /** Retry after a failure: the whole drawing again, the way the current mode sends it. */
    private void retry() {
        if (live) sender.resend(board.strokes());
        else sendToTv();
    }

    /** Sending or picking a sketch means "show it": a hidden or ended setting becomes Always. */
    private void makeShown() {
        long now = System.currentTimeMillis();
        if (SketchHistory.show(a).showsAt(now)) return;
        SketchShow always = SketchShow.always();
        sender.visibility(always, () -> SketchHistory.setShow(a, always));
    }

    private void remember(boolean onTv) {
        save(batches(board.strokes()), thumbnail(), onTv);
    }

    private void save(List<String> batches, Bitmap thumb, boolean onTv) {
        String b = bg;
        String t = bgTitle;
        KynthosTasks.runQuiet(a, () -> SketchHistory.save(a, batches, b, t, thumb), id -> {
            if (onTv && id != null && id > 0) SketchHistory.setOnTv(a, id);
            if (thumb != null) thumb.recycle();
        }, null);
    }

    private static List<String> batches(List<DrawStroke> strokes) {
        List<String> out = new ArrayList<>();
        for (DrawStroke s : strokes) out.addAll(DrawStroke.allBatches(s));
        return out;
    }

    private Bitmap thumbnail() {
        Bitmap shot = board.snapshot();
        Bitmap small = Bitmap.createScaledBitmap(shot, THUMB_W, THUMB_H, true);
        if (small != shot) shot.recycle();
        return small;
    }

    // ---- Background: game picture, photo, plain (round 53) ----

    /** Asks the PC for the games, then lets the person pick one for behind the drawing. */
    private void pickBackdrop() {
        KynthosApi api = TvEvents.api(a);
        KynthosTasks.runQuietWith(a, api::library, this::showBackdropChoices,
                e -> KynthosTasks.toast(a, "Could not get your games. Check that the PC is on."));
    }

    private void showBackdropChoices(List<KynthosApi.LibraryEntry> games) {
        List<String> keys = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        for (KynthosApi.LibraryEntry g : games) {
            if (g.game_key == null || g.title == null) continue;
            keys.add(g.game_key);
            titles.add(KynthosText.cleanTitle(g.title));
        }
        if (keys.isEmpty()) {
            KynthosTasks.toast(a, "No games on the PC yet.");
            return;
        }
        new AlertDialog.Builder(a).setTitle("Game picture behind the drawing")
                .setItems(titles.toArray(new String[0]), (d, which) -> loadGameArt(keys.get(which), titles.get(which)))
                .show();
    }

    private void loadGameArt(String key, String title) {
        KynthosApi api = TvEvents.api(a);
        KynthosTasks.runQuietWith(a, () -> decode(api.cover(KynthosApi.artPath(key, "landscape", 1280))),
                art -> setBackdrop(key, title, art),
                e -> setBackdrop(key, title, null));
    }

    private void pickPhoto() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        try {
            a.startActivityForResult(Intent.createChooser(i, "Photo behind the drawing"), PICK_PHOTO);
        } catch (RuntimeException e) {
            KynthosTasks.toast(a, "No app on this phone can pick a photo.");
        }
    }

    /** The picked photo goes to the PC (the TV fetches it from there) and shows behind the drawing here too. */
    void onPhotoPicked(Uri uri) {
        if (uri == null) return;
        KynthosApi api = TvEvents.api(a);
        ContentResolver cr = a.getContentResolver();
        status.setVisibility(View.VISIBLE);
        status.setText("Uploading the photo…");
        KynthosTasks.runQuietWith(a, () -> {
            byte[] jpeg = PhotoPrep.prepare(cr, uri);
            long id = api.tvPhoto(jpeg, "image/jpeg");
            return new Object[]{id, decode(jpeg)};
        }, r -> setBackdrop(TvEventsLogic.PHOTO_BACKDROP + r[0], "Your photo", (Bitmap) r[1]),
                e -> {
                    status.setVisibility(View.GONE);
                    KynthosTasks.toast(a, e instanceof IOException && e.getMessage() != null ? e.getMessage() : "Could not upload the photo.");
                });
    }

    private static Bitmap decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        o.inJustDecodeBounds = false;
        o.inSampleSize = TvEventsLogic.sampleSize(o.outWidth, o.outHeight, 1280, 720);
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
    }

    /** In Live the TV's board is wiped and drawn again over the new picture, so the drawing is not lost. */
    private void setBackdrop(String choice, String title, Bitmap art) {
        bg = choice;
        bgTitle = title;
        board.setBackdrop(art);
        if (bgValue != null) bgValue.setText(title);
        sender.setBackdrop(choice);
        status.setVisibility(View.GONE);
        if (live) sender.resend(board.strokes());
    }

    // ---- Strokes to the TV (Live only) ----

    @Override
    public void onStrokeStart(DrawStroke stroke) {
        if (!live) return;
        open.put(stroke, new DrawStroke.Batcher(stroke));
        if (!ticking) {
            ticking = true;
            main.postDelayed(this::tick, TICK_MS);
        }
    }

    @Override
    public void onStrokeEnd(DrawStroke stroke) {
        DrawStroke.Batcher b = open.remove(stroke);
        String batch;
        while (b != null && (batch = b.next()) != null) sender.stroke(batch);
    }

    private void tick() {
        if (closed || open.isEmpty()) {
            ticking = false;
            return;
        }
        for (DrawStroke.Batcher b : open.values()) {
            String batch = b.next();
            if (batch != null) sender.stroke(batch);
        }
        main.postDelayed(this::tick, TICK_MS);
    }

    @Override
    public void onState(DrawSender.State state, String problem) {
        if (closed) return;
        boolean paused = state == DrawSender.State.PAUSED;
        problemBox.setVisibility(paused ? View.VISIBLE : View.GONE);
        if (paused) problemText.setText(problem == null ? "TV not reachable. Your drawing is kept here." : problem);
        status.setVisibility(state == DrawSender.State.READY ? View.GONE : View.VISIBLE);
        switch (state) {
            case LIVE:
                status.setText(live ? "Live" : "Sent");
                status.setTextColor(KynthosUi.OK);
                break;
            case SLOW:
                status.setText("Slow");
                status.setTextColor(KynthosUi.WARN);
                break;
            case PAUSED:
                status.setText("Paused");
                status.setTextColor(KynthosUi.WARN);
                break;
            default:
                status.setVisibility(View.GONE);
                status.setTextColor(KynthosUi.MUTED);
                break;
        }
    }

    /** The page is leaving: when it is being closed (not just hidden) a live drawing is kept and the TV's board closes. */
    void onPause() {
        if (!a.isFinishing() || closed) return;
        closed = true;
        if (live && full && !board.isEmpty()) remember(true);
        sender.close();
    }

    // ---- Save to the phone's pictures ----

    private void save() {
        if (board.isEmpty()) {
            KynthosTasks.toast(a, "Draw something first.");
            return;
        }
        if (Build.VERSION.SDK_INT < 29) {
            KynthosTasks.toast(a, "Saving needs Android 10 or newer.");
            return;
        }
        Bitmap bmp = board.snapshot();
        KynthosTasks.runQuietWith(a, () -> write(bmp), uri -> KynthosTasks.toast(a, "Saved. The picture is in your Pictures, folder Kynthos."),
                e -> KynthosTasks.toast(a, "Could not save the picture."));
    }

    private Uri write(Bitmap bmp) throws IOException {
        ContentResolver cr = a.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, "Kynthos board " + System.currentTimeMillis() + ".png");
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Kynthos");
        Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("No place to save");
        try (OutputStream out = cr.openOutputStream(uri)) {
            if (out == null || !bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("Could not write");
        }
        return uri;
    }

    private LinearLayout.LayoutParams top(int dp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = dp(dp);
        return lp;
    }

    private int dp(int v) {
        return KynthosUi.dp(a, v);
    }
}
