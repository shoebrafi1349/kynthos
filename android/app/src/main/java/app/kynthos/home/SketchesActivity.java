package app.kynthos.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * Sketches (round 53): the TV's Family home shows one sketch, and this screen decides which and
 * when. "Show on the TV" with a timer (always, 24 hours, 48 hours, or between dates; the TV shows no timer text),
 * and every sketch this phone sent, newest first: tap one, then Show this one. Hold one to delete it. All the
 * sketches stay on the phone ({@link SketchHistory}).
 */
public class SketchesActivity extends Activity {
    private static final String CHOICE_PREF = "choice";

    private DrawSender sender;
    private View showToggle;
    private FrameLayout segHost;
    private TextView hint;
    private TextView untilLine;
    private LinearLayout grid;
    private TextView empty;
    private List<SketchHistory.Entry> entries = new ArrayList<>();
    private final List<Bitmap> pictures = new ArrayList<>();
    private long picked;

    static void open(Context c) {
        c.startActivity(new Intent(c, SketchesActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        sender = new DrawSender(TvEvents.api(this), (state, problem) -> {
            if (state == DrawSender.State.PAUSED) KynthosTasks.toast(this, problem == null ? "The TV could not be reached." : problem);
        });
        LinearLayout body = SubPage.body(this);
        TextView draw = KynthosBlocks.button(this, "\u270E Draw one", false);
        draw.setOnClickListener(v -> DrawActivity.open(this));
        TextView picture = KynthosBlocks.button(this, "\u25A4 Show a picture", true);
        picture.setContentDescription("Show a picture on the TV");
        picture.setOnClickListener(v -> pickPicture());
        body.addView(SubPage.split(this, draw, picture), SubPage.top(this, 0));
        body.addView(showRows(), SubPage.top(this, 3));
        body.addView(KynthosBlocks.section(this, "History", null, null), KynthosUi.matchWidth());
        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        body.addView(grid, KynthosUi.matchWidth());
        empty = KynthosBlocks.text(this, "Nothing sent yet. Draw one, or show a picture: it goes on the Family home's sketch card as it is, no drawing needed.",
                3.6f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, KynthosBlocks.cqw(this, 10), 0, KynthosBlocks.cqw(this, 10));
        body.addView(empty, KynthosUi.matchWidth());
        hint = SubPage.para(this, "Tap one to show it again; hold to delete.");
        body.addView(hint, SubPage.top(this, 2));
        setContentView(SubPage.wrap(this, "Sketches", body, true));
        paintShow();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadHistory(); // a sketch sent from Draw on TV shows up here when coming back
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (sender != null) sender.shutdown();
        releasePictures();
    }

    // ---- Show on the TV, and for how long ----

    private static final String[] SPAN_LABELS = {"Always", "24 h", "48 h", "Dates"};

    /** .rows: "Show on the TV" with its switch, and "How long" with the four timer choices. */
    private View showRows() {
        LinearLayout rows = KynthosBlocks.rows(this);
        showToggle = KynthosBlocks.toggle(this, !SketchShow.OFF.equals(SketchHistory.show(this).mode), on -> {
            if (on) setShow(SketchShow.always(), 0);
            else setShow(SketchShow.of(SketchShow.OFF, 0, 0), choice());
        });
        KynthosBlocks.row(this, rows, "Show on the TV", null, showToggle);
        segHost = new FrameLayout(this);
        LinearLayout how = KynthosBlocks.row(this, rows, "How long", "", segHost);
        untilLine = (TextView) ((LinearLayout) how.getChildAt(0)).getChildAt(1);
        return rows;
    }

    private void pickSpan(int choice) {
        long now = System.currentTimeMillis();
        if (choice == 0) setShow(SketchShow.always(), 0);
        else if (choice == 1) setShow(SketchShow.forHours(now, 24), 1);
        else if (choice == 2) setShow(SketchShow.forHours(now, 48), 2);
        else pickDates();
    }

    private void pickDates() {
        Calendar c = Calendar.getInstance();
        new DatePickerDialog(this, (v, y1, m1, d1) -> {
            DatePickerDialog end = new DatePickerDialog(this, (w, y2, m2, d2) -> {
                SketchShow s = SketchesText.dates(y1, m1, d1, y2, m2, d2, TimeZone.getDefault());
                if (SketchShow.ALWAYS.equals(s.mode)) {
                    KynthosTasks.toast(this, "The last day comes before the first.");
                    return;
                }
                setShow(s, 3);
            }, y1, m1, d1);
            end.setTitle("Last day");
            end.show();
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show();
    }

    /** Tells the TV (through the PC), then remembers it here once the PC took it. */
    private void setShow(SketchShow s, int choice) {
        sender.visibility(s, () -> {
            SketchHistory.setShow(this, s);
            getSharedPreferences("kynthos_sketch_phone", MODE_PRIVATE).edit().putInt(CHOICE_PREF, choice).apply();
            paintShow();
            KynthosTasks.toast(this, SketchShow.OFF.equals(s.mode) ? "Sketch hidden on the TV" : "Sketch shown on the TV");
        });
    }

    private int choice() {
        return getSharedPreferences("kynthos_sketch_phone", MODE_PRIVATE).getInt(CHOICE_PREF, 0);
    }

    private void paintShow() {
        SketchShow s = SketchHistory.show(this);
        boolean on = !SketchShow.OFF.equals(s.mode);
        int lit = on ? SketchesText.choiceOf(s, choice()) : -1;
        segHost.removeAllViews();
        LinearLayout seg = KynthosBlocks.seg(this, SPAN_LABELS, lit, this::pickSpan);
        seg.setAlpha(on ? 1f : 0.35f);
        seg.setEnabled(on);
        segHost.addView(seg);
        boolean plain = on && SketchShow.ALWAYS.equals(s.mode);
        untilLine.setVisibility(plain ? View.GONE : View.VISIBLE);
        untilLine.setText(SketchesText.line(s, System.currentTimeMillis(), TimeZone.getDefault()));
    }

    // ---- History ----

    private void loadHistory() {
        KynthosTasks.runQuiet(this, () -> {
            List<SketchHistory.Entry> all = SketchHistory.all(this);
            List<Bitmap> pics = new ArrayList<>();
            for (SketchHistory.Entry e : all) pics.add(SketchHistory.picture(this, e));
            return new Object[]{all, pics};
        }, r -> {
            if (isFinishing() || isDestroyed()) return;
            @SuppressWarnings("unchecked") List<SketchHistory.Entry> all = (List<SketchHistory.Entry>) r[0];
            @SuppressWarnings("unchecked") List<Bitmap> pics = (List<Bitmap>) r[1];
            releasePictures();
            entries = all;
            pictures.addAll(pics);
            if (picked == 0 && !entries.isEmpty()) picked = entries.get(0).id;
            drawGrid();
        }, null);
    }

    private void drawGrid() {
        grid.removeAllViews();
        empty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
        hint.setVisibility(entries.isEmpty() ? View.GONE : View.VISIBLE);
        long onTv = SketchHistory.onTv(this);
        LinearLayout pair = null;
        for (int i = 0; i < entries.size(); i++) {
            if (i % 2 == 0) {
                pair = KynthosUi.row(this);
                grid.addView(pair, SubPage.top(this, i == 0 ? 0 : 2.4f));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 2 == 1) lp.setMarginStart(KynthosBlocks.cqw(this, 2.4f));
            pair.addView(cell(entries.get(i), pictures.get(i), onTv), lp);
        }
        if (entries.size() % 2 == 1 && pair != null) pair.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
    }

    /** .skgrid div: a 16:9 paper tile, 2.4cqw corners, the newest on the TV carries the accent badge; tap shows it again. */
    private View cell(SketchHistory.Entry e, Bitmap pic, long onTv) {
        FrameLayout f = new FrameLayout(this) {
            @Override
            protected void onMeasure(int w, int h) {
                int width = MeasureSpec.getSize(w);
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(Math.round(width * 9f / 16f), MeasureSpec.EXACTLY));
            }
        };
        f.setBackground(KynthosBlocks.shape(0xFFF6F1F8, 0, 2.4f, this));
        f.setClipToOutline(true);
        f.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), KynthosBlocks.cqw(SketchesActivity.this, 2.4f));
            }
        });
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setImageBitmap(pic);
        f.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (e.id == onTv) {
            TextView badge = KynthosBlocks.text(this, "ON THE TV", 2.4f, KynthosUi.ON_ACCENT, KynthosUi.Weight.MONO);
            badge.setPadding(KynthosBlocks.cqw(this, 1.2f), KynthosBlocks.cqw(this, 0.4f), KynthosBlocks.cqw(this, 1.2f), KynthosBlocks.cqw(this, 0.4f));
            badge.setBackground(KynthosBlocks.shape(KynthosUi.ACCENT, 0, 1.6f, this));
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            bp.setMargins(KynthosBlocks.cqw(this, 1.6f), KynthosBlocks.cqw(this, 1.6f), 0, 0);
            f.addView(badge, bp);
        }
        f.setContentDescription("Sketch" + (e.bgTitle != null ? " on " + e.bgTitle : "") + ". Tap to show it again.");
        KynthosViews.focusable(f);
        f.setOnClickListener(v -> {
            picked = e.id;
            showPicked();
        });
        f.setOnLongClickListener(v -> {
            KynthosBlocks.confirm(this, "Delete this sketch?", "It goes from this phone. The TV keeps showing what it shows now.", "Keep", "Delete", () -> {
                SketchHistory.delete(this, e);
                if (picked == e.id) picked = 0;
                loadHistory();
            }).show();
            return true;
        });
        return f;
    }

    // ---- Show a picture ----

    private static final int REQ_PICTURE = 71;

    private void pickPicture() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "Pick a picture"), REQ_PICTURE);
        } catch (android.content.ActivityNotFoundException e) {
            KynthosTasks.toast(this, "This phone has no photo picker.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICTURE || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        KynthosTasks.toast(this, "Sending the picture...");
        KynthosApi api = TvEvents.api(this);
        android.content.ContentResolver cr = getContentResolver();
        KynthosTasks.runQuietWith(this, () -> {
            byte[] jpeg = PhotoPrep.prepare(cr, uri);
            uploadPicture(api, jpeg);
            return SketchHistory.savePicture(this, jpeg);
        }, id -> afterPictureSent(id), e -> KynthosTasks.toast(this, e instanceof java.io.IOException && !(e instanceof KynthosApi.ApiException)
                ? "That picture could not be read." : TvEvents.problem(e)));
    }

    /** Uploads the JPEG through the PC and tells the TV to put it on the sketch card. */
    private void uploadPicture(KynthosApi api, byte[] jpeg) throws java.io.IOException {
        long id = api.tvPhoto(jpeg, "image/jpeg");
        api.tvEvent(TvEvent.BOARD_PICTURE, TvEvent.pictureData(id));
    }

    private void afterPictureSent(long id) {
        if (id > 0) SketchHistory.setOnTv(this, id);
        if (!SketchHistory.show(this).showsAt(System.currentTimeMillis())) setShow(SketchShow.always(), 0);
        loadHistory();
        KynthosTasks.toast(this, "Picture on the TV");
    }

    /** Sends the picked sketch again, on its own background; the TV shows it as its newest. */
    private void showPicked() {
        SketchHistory.Entry e = null;
        for (SketchHistory.Entry x : entries) if (x.id == picked) e = x;
        if (e == null) {
            KynthosTasks.toast(this, entries.isEmpty() ? "No sketches yet." : "Tap a sketch first.");
            return;
        }
        final long id = e.id;
        if (e.photo) {
            showPickedPicture(e);
            return;
        }
        sender.setBackdrop(e.bg == null ? DrawBackdrop.NONE : e.bg);
        sender.sendWhole(e.batches, () -> {
            SketchHistory.setOnTv(this, id);
            if (!SketchHistory.show(this).showsAt(System.currentTimeMillis())) setShow(SketchShow.always(), 0);
            drawGrid();
            KynthosTasks.toast(this, "That sketch is on the TV");
        });
    }

    /** A chosen picture shown again: its kept JPEG goes up and the TV puts it on the card. */
    private void showPickedPicture(SketchHistory.Entry e) {
        byte[] jpeg = SketchHistory.pictureBytes(this, e);
        if (jpeg == null) {
            KynthosTasks.toast(this, "That picture is no longer on this phone.");
            return;
        }
        KynthosApi api = TvEvents.api(this);
        final long id = e.id;
        KynthosTasks.runQuietWith(this, () -> {
            uploadPicture(api, jpeg);
            return id;
        }, this::afterPictureSent, err -> KynthosTasks.toast(this, TvEvents.problem(err)));
    }

    private void releasePictures() {
        for (Bitmap b : pictures) if (b != null && !b.isRecycled()) b.recycle();
        pictures.clear();
    }

    private LinearLayout.LayoutParams top(int dp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = dp(dp);
        return lp;
    }

    private int dp(int v) {
        return KynthosUi.dp(this, v);
    }
}
