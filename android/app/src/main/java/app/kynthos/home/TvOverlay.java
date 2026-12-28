package app.kynthos.home;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

import com.google.gson.JsonObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Draws what phones send to this TV on top of whatever is running, from the accessibility service
 * (TYPE_ACCESSIBILITY_OVERLAY windows need no extra permission). Two layers:
 * a card window (message, answer, "click a box first" notice) above a full screen window (the photo
 * slideshow). A new card replaces the card showing, a card shows over the slideshow without closing it,
 * and Back closes the top card first, then the slideshow. Drawing (round 29) no longer opens a window:
 * strokes go to the off screen {@link SketchReceiver}, which keeps the picture for the Sketchpad card.
 * The windows never take focus: the service sees the remote's keys first and routes them here, so the
 * app underneath keeps its focus (and the text box that type.text fills).
 * Only plain text and parsed strokes are drawn; nothing sent is run, and no content is logged.
 */
final class TvOverlay {
    private static final String TAG = "TvOverlay";
    private static final long ANSWER_MS = 20_000;
    private static final long MESSAGE_MS = 12_000;
    private static final long NOTICE_MS = 8_000;
    /** A slideshow nobody touches for this long closes itself, so one can never be left behind. */
    private static final long PHOTOS_IDLE_MS = 30 * 60_000L;
    private static final String NO_FIELD = "Click the text box on the TV first, then send again.";

    private final AccessibilityService service;
    private final WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService backdropLoader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-tv-backdrop");
        t.setDaemon(true);
        return t;
    });
    private final float scale;

    private View card;
    private View full;
    private TvPhotos photos;
    private final SketchReceiver sketch;
    private int backdropGeneration;
    /** What the phone sends in board.clear's `bg` for "no picture". */
    static final String NO_BACKDROP = "none";

    private final Runnable dismissCard = this::closeCard;
    private final Runnable closeFull = this::closeFullMode;

    TvOverlay(AccessibilityService service) {
        this.service = service;
        this.sketch = new SketchReceiver(service);
        this.wm = (WindowManager) service.getSystemService(AccessibilityService.WINDOW_SERVICE);
        float h = service.getResources().getDisplayMetrics().heightPixels;
        this.scale = h > 0 ? h / 1080f : 1f;
    }

    boolean isShowing() {
        return card != null || full != null;
    }

    /** Handles a batch from the poller, in order. Main thread. Never throws. */
    void handle(List<TvEventsLogic.Event> events) {
        for (TvEventsLogic.Event e : events) {
            try {
                handleOne(e);
            } catch (RuntimeException ex) {
                Log.w(TAG, "event failed: " + e.kind + " " + ex.getClass().getSimpleName());
            }
        }
    }

    private void handleOne(TvEventsLogic.Event e) {
        switch (e.kind) {
            case "message.show":
                showText("From a phone", TvEventsLogic.textOf(e.data, TvEventsLogic.MESSAGE_MAX), false, MESSAGE_MS);
                break;
            case "answer.show":
                showText("Answer", TvEventsLogic.textOf(e.data, TvEventsLogic.ANSWER_MAX), true, ANSWER_MS);
                break;
            case "type.text":
                typeText(TvEventsLogic.textOf(e.data, TvEventsLogic.TYPED_MAX));
                break;
            case "board.stroke":
                SketchStore.noteDrawer(e.from);
                sketch.onStroke(TvEventsLogic.parseStroke(e.data));
                break;
            case "board.clear":
                boardClear(TvEventsLogic.backdropKey(e.data));
                break;
            case "board.close":
                sketch.finish(); // saves the picture; nothing on the TV is hidden or wiped
                break;
            case "board.visibility":
                // Round 53: the phone shows or hides the Family home's sketch, with a timer. No text on the TV.
                SketchVisibility.save(service, SketchVisibility.parse(e.data));
                break;
            case "photos.show":
                showPhotos(TvEventsLogic.photoIds(e.data));
                break;
            case "wallpaper.set":
                handleWallpaperSet(e.data);
                break;
            case "wallpaper.photo":
                handleWallpaperPhoto(e.data);
                break;
            case TvEvent.TV_TOOL:
                TvTools.run(service, e.data != null && e.data.has("tool") && e.data.get("tool").isJsonPrimitive()
                        ? e.data.get("tool").getAsString() : null);
                break;
            case TvEvent.BOARD_PICTURE:
                showPicture(e.data);
                break;
            case TvEvent.TV_INPUT:
                TvInput.apply(service, e.data);
                break;
            case TvEvent.SCREENSAVER_PREVIEW:
                ScreensaverPreview.start(service);
                break;
            case "wall.album.add":
                WallStore.learnName(service, e.data, e.from);
                addAlbumPhoto(TvEventsLogic.withFriendlyBy(e.data, e.from));
                break;
            case StreamHandoff.STREAM_START:
                startStream(StreamHandoff.parse(e.data));
                break;
            case StreamHandoff.STREAM_STOP:
                stopStream();
                break;
            default:
                if (TvAlarmEvents.isAlarmKind(e.kind)) TvAlarmEvents.apply(service, e.kind, e.data);
                // Round 58: the Family wall and the screensaver settings live on the TV; nothing is shown here.
                if (KynthosWall.isWallKind(e.kind)) {
                    WallStore.learnName(service, e.data, e.from); // round 69: old cards said "SM-S928B"
                    WallStore.apply(service, e.kind, TvEventsLogic.withFriendlyBy(e.data, e.from),
                            System.currentTimeMillis());
                }
                break; // other unknown kinds are ignored
        }
    }

    /** stream.start (round 63): the game's cover start screen, then the stream through the normal launch path. */
    private void startStream(StreamHandoff.Request request) {
        if (request == null) return;
        TvStreamStartActivity.show(service, request);
    }

    /** stream.stop: ends the stream without quitting the game on the PC, and goes home. */
    private void stopStream() {
        TvStreamStartActivity.end();
        app.kynthos.stream.Game game = app.kynthos.stream.Game.instance;
        if (game != null) game.disconnect();
        Intent home = new Intent(service, KynthosLauncherActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        service.startActivity(home);
    }

    /** board.picture {id}: fetches the phone's photo and keeps it as the newest sketch, so the Family card shows it. */
    private void showPicture(JsonObject data) {
        long photoId = TvEventsLogic.parsePhotoId(data);
        TvPhotos.Source source = photoSource(data);
        if (photoId <= 0 || source == null) return;
        backdropLoader.execute(() -> {
            try {
                byte[] bytes = source.photo(photoId);
                android.graphics.Bitmap picture = bytes == null ? null : SketchPicture.compose(bytes);
                if (picture == null) return;
                SketchStore.save(service, picture, System.currentTimeMillis());
                handler.post(() -> SketchStore.publishLive(picture, false));
            } catch (Exception ex) {
                Log.w(TAG, "sketch picture failed: " + ex.getClass().getSimpleName());
            }
        });
    }

    /** wall.album.add {photoId, by}: fetches the phone's uploaded picture into the album folder, then lists it. */
    private void addAlbumPhoto(JsonObject data) {
        long photoId = TvEventsLogic.parsePhotoId(data);
        TvPhotos.Source source = photoSource(data);
        if (photoId <= 0 || source == null) return;
        JsonObject listed = new JsonObject();
        listed.addProperty("ref", photoId + ".jpg");
        if (data.has("by") && data.get("by").isJsonPrimitive()) listed.add("by", data.get("by"));
        backdropLoader.execute(() -> {
            try {
                byte[] bytes = source.photo(photoId);
                if (bytes == null) return;
                java.io.File out = new java.io.File(WallStore.albumDir(service), photoId + ".jpg");
                try (java.io.FileOutputStream os = new java.io.FileOutputStream(out)) {
                    os.write(bytes);
                }
                handler.post(() -> WallStore.apply(service, "wall.album.add", listed, System.currentTimeMillis()));
            } catch (Exception ex) {
                Log.w(TAG, "album photo failed: " + ex.getClass().getSimpleName());
            }
        });
    }

    private void handleWallpaperSet(JsonObject data) {
        WallpaperStore.Choice choice = TvEventsLogic.parseWallpaperSet(data);
        long photoId = TvEventsLogic.parsePhotoId(data);
        if (choice.isPhoto() && photoId > 0) {
            fetchWallpaperPhoto(photoId, choice, photoSource(data));
        } else {
            WallpaperStore.save(service, choice);
            WallpaperStore.notifyChanged();
        }
    }

    /** Where a photo event's picture comes from: the PC's event channel. */
    private TvPhotos.Source photoSource(JsonObject data) {
        KynthosConfig config = KynthosConfig.load(service);
        return config == null ? null : new TvEventsApi(config);
    }

    private void handleWallpaperPhoto(JsonObject data) {
        long photoId = TvEventsLogic.parsePhotoId(data);
        float dim = data != null && data.has("dim") && data.get("dim").isJsonPrimitive()
                ? data.get("dim").getAsFloat() : WallpaperStore.DEFAULT_DIM;
        float blur = data != null && data.has("blur") && data.get("blur").isJsonPrimitive()
                ? data.get("blur").getAsFloat() : WallpaperStore.DEFAULT_BLUR;
        WallpaperStore.Choice choice = new WallpaperStore.Choice(WallpaperStore.TYPE_PHOTO, null, dim, blur);
        if (photoId > 0) {
            fetchWallpaperPhoto(photoId, choice, photoSource(data));
        } else {
            WallpaperStore.save(service, choice);
            WallpaperStore.notifyChanged();
        }
    }

    private void fetchWallpaperPhoto(long photoId, WallpaperStore.Choice choice, TvPhotos.Source source) {
        if (source == null) return;
        backdropLoader.execute(() -> {
            try {
                byte[] bytes = source.photo(photoId);
                if (bytes != null) {
                    WallpaperStore.savePhotoFile(service, bytes);
                    handler.post(() -> {
                        WallpaperStore.save(service, choice);
                        WallpaperStore.notifyChanged();
                    });
                }
            } catch (Exception ex) {
                Log.w(TAG, "wallpaper photo failed: " + ex.getClass().getSimpleName());
            }
        });
    }

    // ------------------------------------------------------------------ cards

    private void showText(String eyebrow, String text, boolean atBottom, long ms) {
        if (text == null) return;
        closeCard(); // the latest card replaces the one showing
        View v = TvOverlayCard.build(service, scale, eyebrow, text, atBottom);
        if (!add(v)) return;
        card = v;
        handler.postDelayed(dismissCard, ms);
    }

    private void closeCard() {
        handler.removeCallbacks(dismissCard);
        View v = card;
        card = null;
        remove(v);
    }

    private void typeText(String text) {
        if (text == null) return;
        if (!TvTypeText.apply(service, text)) showText("Typing", NO_FIELD, false, NOTICE_MS);
    }

    // ------------------------------------------------------------ board / photos

    /** A new empty picture (the old one is saved first); the phone may also pick the art behind it, or "none". */
    private void boardClear(String bg) {
        sketch.clear();
        if (bg == null) return;
        backdropGeneration++; // a load for the old choice must not land
        if (NO_BACKDROP.equals(bg)) sketch.setBackdrop(null);
        else loadBackdrop(bg, backdropGeneration);
    }

    private void showPhotos(List<Long> ids) {
        if (ids.isEmpty()) return;
        KynthosConfig config = KynthosConfig.load(service);
        if (config == null) return;
        closeFullMode();
        TvPhotos.Source source = new TvEventsApi(config);
        TvPhotos p = new TvPhotos(service, ids, source, scale);
        if (!add(p)) {
            p.release();
            return;
        }
        photos = p;
        full = p;
        armFullTimeout(PHOTOS_IDLE_MS);
    }

    private void armFullTimeout(long ms) {
        handler.removeCallbacks(closeFull);
        handler.postDelayed(closeFull, ms);
    }

    private void closeFullMode() {
        handler.removeCallbacks(closeFull);
        View v = full;
        TvPhotos p = photos;
        full = null;
        photos = null;
        remove(v);
        if (p != null) p.release();
    }

    /** The game art the phone chose, fetched off the main thread; the picture stays plain when anything fails. */
    private void loadBackdrop(String chosen, int generation) {
        KynthosConfig config = KynthosConfig.load(service);
        if (config == null) return;
        backdropLoader.execute(() -> {
            Bitmap art = null;
            try {
                long photoId = TvEventsLogic.backdropPhotoId(chosen);
                art = photoId > 0 ? photoArt(new TvEventsApi(config), photoId) : gameArt(new KynthosApi(config), chosen);
            } catch (Exception | OutOfMemoryError ex) {
                Log.w(TAG, "backdrop failed: " + ex.getClass().getSimpleName());
            }
            final Bitmap result = art;
            handler.post(() -> {
                if (generation == backdropGeneration && result != null) {
                    sketch.setBackdrop(result);
                } else if (result != null) {
                    result.recycle();
                }
            });
        });
    }

    /** A game's landscape art for the board, decoded small (the TV has little memory). */
    private static Bitmap gameArt(KynthosApi api, String gameKey) throws java.io.IOException {
        return decodeSmall(api.cover(KynthosApi.artPath(gameKey, "landscape", 1280)));
    }

    /** A photo the phone uploaded for behind the drawing (round 53, bg "photo:&lt;id&gt;"), decoded small. */
    private static Bitmap photoArt(TvEventsApi api, long id) throws java.io.IOException {
        byte[] bytes = api.photo(id);
        return bytes == null ? null : decodeSmall(bytes);
    }

    private static Bitmap decodeSmall(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        o.inJustDecodeBounds = false;
        o.inSampleSize = TvEventsLogic.sampleSize(o.outWidth, o.outHeight, 1280, 720);
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
    }

    // ------------------------------------------------------------------ keys

    /**
     * Routes a remote key while something is showing; true when it was used. A card takes OK and Back.
     * A slideshow takes OK, Right and Down for next, Left and Up for previous, and Back to close.
     */
    boolean onKey(KeyEvent e) {
        if (!isShowing()) return false;
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
        if (card != null) {
            if (!isOk(code) && code != KeyEvent.KEYCODE_BACK) return false;
            if (down) closeCard();
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (down) closeFullMode();
            return true;
        }
        if (photos != null) {
            int step = 0;
            if (isOk(code) || code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN) step = 1;
            else if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP) step = -1;
            if (step == 0) return false;
            if (down) {
                photos.page(step);
                armFullTimeout(PHOTOS_IDLE_MS);
            }
            return true;
        }
        return false;
    }

    private static boolean isOk(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    // ------------------------------------------------------------------ windows

    private boolean add(View v) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        try {
            wm.addView(v, lp);
            return true;
        } catch (RuntimeException ex) {
            Log.w(TAG, "overlay failed: " + ex.getClass().getSimpleName());
            return false;
        }
    }

    private void remove(View v) {
        if (v == null) return;
        try {
            wm.removeViewImmediate(v);
        } catch (RuntimeException ignored) {
            // Already gone.
        }
    }

    /** Takes everything down (the service is stopping). */
    void shutdown() {
        handler.removeCallbacksAndMessages(null);
        closeCard();
        closeFullMode();
        sketch.release();
        backdropLoader.shutdownNow();
    }
}
