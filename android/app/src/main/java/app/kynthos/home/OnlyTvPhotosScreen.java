package app.kynthos.home;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Photos to the TV (round-23, frame 6A): pick photos, then show them on the TV as a slideshow. Each photo is
 * shrunk on the phone (1920 px, under 2 MB), uploaded with POST /tv/photo, then one photos.show event names them.
 */
final class OnlyTvPhotosScreen implements OnlyTvScreen {
    private static final int REQ_PICK = 4121;
    private static final int COLUMNS = 3;
    private static final int THUMB_EDGE = 220;
    /** The PC takes 10 uploads a second per phone; stay well under. */
    private static final long UPLOAD_GAP_MS = 150;

    private Activity a;
    private static final int REQ_PERMISSION = 4122;
    private static final int GALLERY_SHOWN = 30;
    private static final float SELECT_RIM_CQW = 0.6f;

    /** The ones the person chose (from the grid or the system picker), in the order chosen. */
    private final List<Uri> picked = new ArrayList<>();
    /** The phone's most recent pictures, newest first, when the phone let us read them. */
    private final List<Uri> gallery = new ArrayList<>();
    private LinearLayout body;
    private LinearLayout grid;
    private TextView show;
    private TextView progress;
    private volatile boolean sending;
    private volatile boolean leaving;

    @Override
    public View build(Activity activity, TvRemote tv) {
        a = activity;
        body = SubPage.body(a);
        TextView para = SubPage.para(a, "Pick photos to show full screen on the TV. OK on the remote pages through them.");
        LinearLayout.LayoutParams pp = SubPage.top(a, 2);
        pp.bottomMargin = KynthosBlocks.cqw(a, 2);
        body.addView(para, pp);
        grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        body.addView(grid, KynthosUi.matchWidth());
        show = KynthosBlocks.button(a, "Show on the TV", true);
        show.setOnClickListener(v -> {
            if (picked.isEmpty()) KynthosTasks.toast(a, "Pick a photo first");
            else sendAll();
        });
        body.addView(show, SubPage.top(a, 2.6f));
        progress = KynthosBlocks.text(a, "", 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        progress.setGravity(Gravity.CENTER);
        body.addView(progress, SubPage.top(a, 2));
        refresh();
        loadGallery();
        return body;
    }

    private boolean canReadGallery() {
        String perm = android.os.Build.VERSION.SDK_INT >= 33 ? android.Manifest.permission.READ_MEDIA_IMAGES
                : android.Manifest.permission.READ_EXTERNAL_STORAGE;
        return a.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void askForGallery() {
        a.requestPermissions(new String[]{android.os.Build.VERSION.SDK_INT >= 33 ? android.Manifest.permission.READ_MEDIA_IMAGES
                : android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_PERMISSION);
    }

    @Override
    public void onPermissionResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_PERMISSION) loadGallery();
    }

    /** The newest pictures on the phone as content Uris, read off the main thread. */
    private void loadGallery() {
        if (!canReadGallery()) {
            refresh();
            return;
        }
        ContentResolver cr = a.getContentResolver();
        new Thread(() -> {
            List<Uri> found = new ArrayList<>();
            android.os.Bundle query = new android.os.Bundle();
            query.putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC");
            query.putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, GALLERY_SHOWN);
            try (android.database.Cursor c = cr.query(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{android.provider.MediaStore.Images.Media._ID}, query, null)) {
                while (c != null && c.moveToNext()) {
                    found.add(android.content.ContentUris.withAppendedId(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)));
                }
            } catch (RuntimeException e) {
                // A phone that will not list its pictures keeps the picker tile.
            }
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                gallery.clear();
                gallery.addAll(found);
                refresh();
            });
        }).start();
    }

    private void pick() {
        if (sending) return;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addCategory(Intent.CATEGORY_OPENABLE);
        try {
            a.startActivityForResult(Intent.createChooser(i, "Pick photos"), REQ_PICK);
        } catch (android.content.ActivityNotFoundException e) {
            KynthosTasks.toast(a, "This phone has no photo picker.");
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_PICK || resultCode != Activity.RESULT_OK || data == null) return;
        List<Uri> added = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) added.add(clip.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            added.add(data.getData());
        }
        for (Uri u : added) {
            if (picked.size() >= TvEvent.MAX_PHOTOS) {
                KynthosTasks.toast(a, "The TV shows up to " + TvEvent.MAX_PHOTOS + " photos at a time.");
                break;
            }
            if (u != null && !picked.contains(u)) picked.add(u);
        }
        refresh();
    }

    private static final float GAP_CQW = 1.6f;
    /** Thumbnails already decoded, so a redraw after a tap does not read every picture again. */
    private final java.util.Map<Uri, Bitmap> thumbs = new java.util.HashMap<>();

    /**
     * .photogrid: three square columns 1.6cqw apart. The phone's recent pictures come first (a tap picks or drops one;
     * a picked one has the accent border), anything chosen through the picker that is not among them, then a last tile
     * that opens the picker. Without gallery access the first tile asks for it.
     */
    private void refresh() {
        grid.removeAllViews();
        int cell = (KynthosBlocks.cqw(a, 90) - 2 * KynthosBlocks.cqw(a, GAP_CQW)) / COLUMNS;
        List<View> tiles = new ArrayList<>();
        if (!canReadGallery()) tiles.add(textTile("Show my" + (char) 10 + "photos", "Allow photos", v -> askForGallery()));
        List<Uri> shown = new ArrayList<>();
        for (Uri u : picked) if (!gallery.contains(u)) shown.add(u);
        shown.addAll(gallery);
        for (Uri u : shown) tiles.add(thumb(u));
        tiles.add(textTile("+", "Pick photos", v -> pick()));
        LinearLayout row = null;
        for (int i = 0; i < tiles.size(); i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(a);
                row.setBaselineAligned(false);
                grid.addView(row, SubPage.top(a, i == 0 ? 0 : GAP_CQW));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cell, cell);
            if (i % COLUMNS > 0) lp.setMarginStart(KynthosBlocks.cqw(a, GAP_CQW));
            row.addView(tiles.get(i), lp);
        }
        show.setAlpha(sending ? 0.5f : 1f);
    }

    private View textTile(String label, String description, View.OnClickListener go) {
        boolean plus = "+".equals(label);
        TextView t = KynthosBlocks.text(a, label, plus ? 8f : 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        t.setGravity(Gravity.CENTER);
        t.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 1.6f, a));
        t.setContentDescription(description);
        KynthosViews.focusable(t);
        t.setOnClickListener(go);
        return t;
    }

    /** A square of the photo; picked ones carry the accent border, and a tap picks or drops it. */
    private View thumb(Uri uri) {
        ImageView v = new ImageView(a);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        boolean on = picked.contains(uri);
        int rim = Math.max(2, KynthosBlocks.cqw(a, SELECT_RIM_CQW));
        v.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE, on ? KynthosUi.ACCENT : android.graphics.Color.TRANSPARENT, 1.6f, a));
        v.setPadding(rim, rim, rim, rim);
        v.setClipToOutline(true);
        v.setContentDescription(on ? "Photo, picked. Tap to drop it." : "Photo. Tap to pick it.");
        KynthosViews.focusable(v);
        v.setOnClickListener(x -> {
            if (sending) return;
            if (picked.contains(uri)) {
                picked.remove(uri);
            } else if (picked.size() >= TvEvent.MAX_PHOTOS) {
                KynthosTasks.toast(a, "The TV shows up to " + TvEvent.MAX_PHOTOS + " photos at a time.");
            } else {
                picked.add(uri);
            }
            refresh();
        });
        ContentResolver cr = a.getContentResolver();
        Bitmap cached = thumbs.get(uri);
        if (cached != null) {
            v.setImageBitmap(cached);
        } else {
            new Thread(() -> {
                Bitmap bmp = decodeThumb(cr, uri);
                if (bmp == null) return;
                thumbs.put(uri, bmp);
                a.runOnUiThread(() -> v.setImageBitmap(bmp));
            }).start();
        }
        return v;
    }

    private static Bitmap decodeThumb(ContentResolver cr, Uri uri) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            o.inSampleSize = PhotoSize.sampleSize(o.outWidth, o.outHeight, THUMB_EDGE);
            o.inJustDecodeBounds = false;
            try (InputStream in = cr.openInputStream(uri)) {
                return BitmapFactory.decodeStream(in, null, o);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void sendAll() {
        if (sending || picked.isEmpty()) return;
        sending = true;
        refresh();
        List<Uri> photos = new ArrayList<>(picked);
        KynthosApi api = TvEvents.api(a);
        ContentResolver cr = a.getContentResolver();
        new Thread(() -> {
            List<Long> ids = new ArrayList<>();
            String problem = null;
            int skipped = 0;
            try {
                for (int i = 0; i < photos.size() && !leaving; i++) {
                    int n = i + 1;
                    a.runOnUiThread(() -> progress.setText("Sending photo " + n + " of " + photos.size() + "..."));
                    byte[] jpeg;
                    try {
                        jpeg = PhotoPrep.prepare(cr, photos.get(i));
                    } catch (IOException e) {
                        skipped++;
                        continue;
                    }
                    ids.add(api.tvPhoto(jpeg, "image/jpeg"));
                    Thread.sleep(UPLOAD_GAP_MS);
                }
                String data = TvEvent.photosData(ids);
                if (data == null) problem = "None of those photos could be read.";
                else if (!leaving) api.tvEvent(TvEvent.PHOTOS_SHOW, data);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                problem = TvEvents.problem(e);
            }
            String fail = problem;
            int missed = skipped;
            int sent = ids.size();
            a.runOnUiThread(() -> {
                sending = false;
                if (a.isFinishing() || a.isDestroyed()) return;
                progress.setText(fail != null ? fail : missed > 0
                        ? "Showing " + sent + " on the TV. " + missed + " could not be read."
                        : "Showing " + sent + " on the TV.");
                refresh();
            });
        }).start();
    }

    @Override
    public void onPause() {
        leaving = a != null && a.isFinishing();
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
