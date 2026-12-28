package app.kynthos.home;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.File;
import java.io.FileInputStream;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TV colour wash backdrop (round 30, frame E; round 45, section 2):
 * shows either a drifting colour wash (random or fixed palette), a pre-blurred
 * dimmed photo from the phone, or the last played game's hero art.
 * Reads WallpaperStore on start() and when notified, cross-fades over 800 ms.
 */
final class WashView extends FrameLayout {
    private static final long CYCLE_INTERVAL_MS = 180_000L; // 3 minutes
    private static final long FADE_DURATION_MS = 4_000L;    // 4 seconds (palette cycle)
    private static final long WALLPAPER_FADE_MS = 800L;     // 800 ms (wallpaper change)
    private static final Interpolator EASE = new PathInterpolator(0.32f, 0.72f, 0f, 1f);

    private final TvUi ui;
    private final Random rng = new Random();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-wash-loader");
        t.setDaemon(true);
        return t;
    });

    private FrameLayout washContainer;
    private View glow1;
    private View glow2;
    private View glow3;
    private View scrimOverlay;

    private FrameLayout imageContainer;
    private ImageView photoView;
    private View dimOverlay;
    private Bitmap currentBitmap;

    private String currentPaletteName = "ember";
    private int curC1;
    private int curC2;
    private int curC3;
    private int targetC1;
    private int targetC2;
    private int targetC3;
    private int fromC1;
    private int fromC2;
    private int fromC3;

    private ObjectAnimator anim1;
    private ObjectAnimator anim2;
    private ObjectAnimator anim3;
    private ValueAnimator fadeAnimator;

    private View lampShade;
    private HourLook lamp;
    /** True while the wash shows the lamp by the hour (round 53) instead of a palette. */
    private boolean followingLamp;
    /** The wallpaper choice is the Hour lamp (the default), which waits for the first clock tick to know the hour. */
    private boolean onHourLamp;
    /** The choice while the wallpaper is the mountain, and the time of day it was drawn for. */
    private WallpaperStore.Choice mountain;
    private KynthosScene.Time mountainTime;

    private final Runnable cycleRunnable = this::cycleNextPalette;
    private final WallpaperStore.Listener wallpaperListener = this::onWallpaperChanged;

    WashView(Context context, TvUi ui) {
        super(context);
        this.ui = ui;
        setBackgroundColor(Color.parseColor("#07060A"));
        initLayers(context);
    }

    private void initLayers(Context context) {
        washContainer = new FrameLayout(context);
        addView(washContainer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        initGlows(context);

        imageContainer = new FrameLayout(context);
        imageContainer.setAlpha(0f);
        imageContainer.setVisibility(GONE);

        photoView = new ImageView(context);
        photoView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageContainer.addView(photoView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        dimOverlay = new View(context);
        dimOverlay.setBackgroundColor(Color.BLACK);
        dimOverlay.setAlpha(WallpaperStore.DEFAULT_DIM);
        imageContainer.addView(dimOverlay, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        addView(imageContainer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void initGlows(Context context) {
        WashLogic.Palette p = WashLogic.palette(currentPaletteName);
        curC1 = p.c1;
        curC2 = p.c2;
        curC3 = p.c3;

        glow1 = new View(context);
        glow1.setAlpha(0.62f);
        LayoutParams lp1 = new LayoutParams(ui.cq(62f), ui.cq(62f));
        lp1.leftMargin = -ui.cq(8f);
        lp1.topMargin = -ui.cq(18f);
        washContainer.addView(glow1, lp1);

        glow2 = new View(context);
        glow2.setAlpha(0.62f);
        LayoutParams lp2 = new LayoutParams(ui.cq(56f), ui.cq(56f), Gravity.BOTTOM | Gravity.END);
        lp2.rightMargin = -ui.cq(10f);
        lp2.bottomMargin = -ui.cq(19f);
        washContainer.addView(glow2, lp2);

        glow3 = new View(context);
        glow3.setAlpha(0.40f);
        LayoutParams lp3 = new LayoutParams(ui.cq(40f), ui.cq(40f));
        lp3.leftMargin = ui.cq(40f);
        lp3.topMargin = ui.cq(10f);
        washContainer.addView(glow3, lp3);

        scrimOverlay = new View(context);
        GradientDrawable scrim = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.argb(46, 0, 0, 0), Color.argb(107, 0, 0, 0)});
        scrimOverlay.setBackground(scrim);
        washContainer.addView(scrimOverlay, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Round 53: late night dims the lamp; the grain hides banding in the glows.
        lampShade = new View(context);
        lampShade.setBackgroundColor(Color.BLACK);
        lampShade.setAlpha(0f);
        washContainer.addView(lampShade, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View grainView = new View(context);
        grainView.setBackground(grain(context));
        washContainer.addView(grainView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        applyGlowColors();
    }

    private void applyGlowColors() {
        glow1.setBackground(radialGlow(curC1, ui.cq(31f)));
        glow2.setBackground(radialGlow(curC2, ui.cq(28f)));
        glow3.setBackground(radialGlow(curC3, ui.cq(20f)));
    }

    private static GradientDrawable radialGlow(int color, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        d.setGradientRadius(Math.max(1, radiusPx));
        d.setColors(new int[]{color, 0x00FFFFFF & color});
        return d;
    }

    void start() {
        WallpaperStore.addListener(wallpaperListener);
        WallpaperStore.Choice choice = WallpaperStore.load(getContext());
        applyWallpaperChoice(choice, false);
    }

    void stop() {
        WallpaperStore.removeListener(wallpaperListener);
        handler.removeCallbacks(cycleRunnable);
        stopDrift();
        if (fadeAnimator != null) fadeAnimator.cancel();
        recycleCurrentBitmap();
    }

    private void onWallpaperChanged() {
        WallpaperStore.Choice choice = WallpaperStore.load(getContext());
        applyWallpaperChoice(choice, true);
    }

    private void applyWallpaperChoice(WallpaperStore.Choice choice, boolean crossFade) {
        mountain = null;
        if (choice == null || choice.isHourLamp()) {
            applyHourLamp(crossFade);
        } else if (choice.isRandomWash()) {
            applyRandomWash(crossFade);
        } else if (choice.isFixedWash()) {
            applyFixedWash(choice.palette, crossFade);
        } else if (choice.isPhoto()) {
            loadAndApplyPhoto(choice, crossFade);
        } else if (choice.isGameArt()) {
            loadAndApplyGameArt(choice, crossFade);
        } else if (choice.isMountain()) {
            applyMountain(choice, crossFade);
        } else {
            applyRandomWash(crossFade);
        }
    }

    private void applyRandomWash(boolean crossFade) {
        handler.removeCallbacks(cycleRunnable);
        onHourLamp = false;
        followingLamp = false;
        lampShade.setAlpha(0f);
        transitionToWash(crossFade);
        startDrift();
        handler.postDelayed(cycleRunnable, CYCLE_INTERVAL_MS);
    }

    private void applyHourLamp(boolean crossFade) {
        handler.removeCallbacks(cycleRunnable);
        onHourLamp = true;
        transitionToWash(crossFade);
        startDrift();
        if (lamp != null) {
            followingLamp = true;
            showLamp(crossFade);
        }
    }

    private void applyFixedWash(String paletteName, boolean crossFade) {
        handler.removeCallbacks(cycleRunnable);
        onHourLamp = false;
        followingLamp = false;
        lampShade.setAlpha(0f);
        currentPaletteName = paletteName;
        WashLogic.Palette p = WashLogic.palette(paletteName);
        curC1 = p.c1;
        curC2 = p.c2;
        curC3 = p.c3;
        applyGlowColors();

        transitionToWash(crossFade);
        startDrift();
    }

    private void loadAndApplyPhoto(WallpaperStore.Choice choice, boolean crossFade) {
        handler.removeCallbacks(cycleRunnable);
        onHourLamp = false;
        followingLamp = false;
        stopDrift();
        final File file = WallpaperStore.getPhotoFile(getContext());
        loader.execute(() -> {
            Bitmap bmp = null;
            if (file.exists()) {
                try {
                    bmp = decodeAndBlurFile(file, choice.blur);
                } catch (Exception | OutOfMemoryError ignored) {
                    bmp = null;
                }
            }
            final Bitmap result = bmp;
            handler.post(() -> {
                if (result != null) {
                    transitionToBitmap(result, choice.dim, crossFade);
                } else {
                    applyRandomWash(crossFade);
                }
            });
        });
    }

    private void loadAndApplyGameArt(WallpaperStore.Choice choice, boolean crossFade) {
        handler.removeCallbacks(cycleRunnable);
        onHourLamp = false;
        followingLamp = false;
        stopDrift();
        loader.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = findLastGameHero();
            } catch (Exception | OutOfMemoryError ignored) {
                bmp = null;
            }
            final Bitmap result = bmp;
            handler.post(() -> {
                if (result != null) {
                    transitionToBitmap(result, choice.dim, crossFade);
                } else {
                    applyRandomWash(crossFade);
                }
            });
        });
    }

    /** The Kynthos landscape at this time of day; Wallpaper dim makes its veil thicker or thinner. */
    private void applyMountain(WallpaperStore.Choice choice, boolean crossFade) {
        handler.removeCallbacks(cycleRunnable);
        onHourLamp = false;
        followingLamp = false;
        stopDrift();
        mountain = choice;
        mountainTime = KynthosScene.timeNow();
        final KynthosScene.Time time = mountainTime;
        final KynthosPalettes.Palette pair = KynthosLook.load(getContext()).theme().palette;
        loader.execute(() -> {
            Bitmap bmp;
            try {
                bmp = KynthosScene.picture(1920, 1080, pair, time, choice.dim / WallpaperStore.DEFAULT_DIM);
            } catch (OutOfMemoryError e) {
                bmp = null;
            }
            final Bitmap result = bmp;
            handler.post(() -> {
                if (mountain != choice) {
                    if (result != null) result.recycle();
                } else if (result != null) {
                    transitionToBitmap(result, 0f, crossFade);
                } else {
                    applyRandomWash(crossFade);
                }
            });
        });
    }

    private Bitmap findLastGameHero() {
        Context c = getContext();
        List<KynthosApi.LibraryEntry> list = PcMemory.savedContinue(c);
        if (list == null || list.isEmpty()) list = PcMemory.savedLibrary(c);
        if (list == null || list.isEmpty()) return null;
        KynthosApi.LibraryEntry last = list.get(0);
        if (last == null || last.game_key == null) return null;

        String key = KynthosApi.artPath(last.game_key, "hero", 1920) + "@1920";
        File disk = new File(new File(c.getCacheDir(), "kynthos-images"), sha1Key(key) + ".img");
        if (!disk.exists()) {
            key = KynthosApi.artPath(last.game_key, "landscape", 1920) + "@1920";
            disk = new File(new File(c.getCacheDir(), "kynthos-images"), sha1Key(key) + ".img");
        }
        if (!disk.exists()) return null;
        return decodeFile(disk, 1920, 1080);
    }

    private static String sha1Key(String s) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-1").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private Bitmap decodeAndBlurFile(File f, float blur) throws Exception {
        Bitmap decoded = decodeFile(f, 1920, 1080);
        if (decoded == null) return null;
        if (blur <= 0.01f) return decoded;
        return cheapBlur(decoded, blur);
    }

    private static Bitmap decodeFile(File f, int maxW, int maxH) {
        try (FileInputStream in = new FileInputStream(f)) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = TvEventsLogic.sampleSize(bounds.outWidth, bounds.outHeight, maxW, maxH);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;

            try (FileInputStream in2 = new FileInputStream(f)) {
                return BitmapFactory.decodeStream(in2, null, opts);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap cheapBlur(Bitmap src, float blur) {
        float f = Math.max(0.01f, Math.min(1.0f, blur));
        float divisor = 1f + f * 35f;
        int sw = Math.max(16, Math.round(src.getWidth() / divisor));
        int sh = Math.max(9, Math.round(src.getHeight() / divisor));

        Bitmap small = Bitmap.createScaledBitmap(src, sw, sh, true);
        Bitmap blurred = Bitmap.createScaledBitmap(small, src.getWidth(), src.getHeight(), true);
        small.recycle();
        src.recycle();
        return blurred;
    }

    private void transitionToBitmap(Bitmap newBmp, float dim, boolean crossFade) {
        Bitmap oldBmp = currentBitmap;
        currentBitmap = newBmp;
        photoView.setImageBitmap(newBmp);
        dimOverlay.setAlpha(dim);

        if (crossFade && !TvMotion.reduced) {
            imageContainer.setAlpha(0f);
            imageContainer.setVisibility(VISIBLE);
            imageContainer.animate().cancel();
            imageContainer.animate().alpha(1f).setDuration(WALLPAPER_FADE_MS).setInterpolator(EASE)
                    .withEndAction(() -> {
                        if (oldBmp != null && oldBmp != newBmp && !oldBmp.isRecycled()) oldBmp.recycle();
                    }).start();
            washContainer.animate().cancel();
            washContainer.animate().alpha(0f).setDuration(WALLPAPER_FADE_MS).setInterpolator(EASE).start();
        } else {
            if (oldBmp != null && oldBmp != newBmp && !oldBmp.isRecycled()) oldBmp.recycle();
            imageContainer.setVisibility(VISIBLE);
            imageContainer.setAlpha(1f);
            washContainer.setAlpha(0f);
        }
    }

    private void transitionToWash(boolean crossFade) {
        Bitmap oldBmp = currentBitmap;
        currentBitmap = null;

        if (crossFade && !TvMotion.reduced) {
            washContainer.animate().cancel();
            washContainer.animate().alpha(1f).setDuration(WALLPAPER_FADE_MS).setInterpolator(EASE).start();
            imageContainer.animate().cancel();
            imageContainer.animate().alpha(0f).setDuration(WALLPAPER_FADE_MS).setInterpolator(EASE)
                    .withEndAction(() -> {
                        imageContainer.setVisibility(GONE);
                        photoView.setImageBitmap(null);
                        if (oldBmp != null && !oldBmp.isRecycled()) oldBmp.recycle();
                    }).start();
        } else {
            washContainer.setAlpha(1f);
            imageContainer.setAlpha(0f);
            imageContainer.setVisibility(GONE);
            photoView.setImageBitmap(null);
            if (oldBmp != null && !oldBmp.isRecycled()) oldBmp.recycle();
        }
    }

    private void recycleCurrentBitmap() {
        if (currentBitmap != null && !currentBitmap.isRecycled()) {
            currentBitmap.recycle();
            currentBitmap = null;
        }
        if (photoView != null) photoView.setImageBitmap(null);
    }

    private void startDrift() {
        if (anim1 != null || TvMotion.reduced) return;
        anim1 = ObjectAnimator.ofPropertyValuesHolder(glow1,
                PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, ui.cq(5f)),
                PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, ui.cq(3f)),
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.12f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.12f));
        anim1.setDuration(38_000L);
        anim1.setRepeatMode(ValueAnimator.REVERSE);
        anim1.setRepeatCount(ValueAnimator.INFINITE);
        anim1.setInterpolator(new AccelerateDecelerateInterpolator());
        anim1.start();

        anim2 = ObjectAnimator.ofPropertyValuesHolder(glow2,
                PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, -ui.cq(6f)),
                PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, -ui.cq(2f)),
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1.05f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.05f, 1f));
        anim2.setDuration(46_000L);
        anim2.setRepeatMode(ValueAnimator.REVERSE);
        anim2.setRepeatCount(ValueAnimator.INFINITE);
        anim2.setInterpolator(new AccelerateDecelerateInterpolator());
        anim2.start();

        anim3 = ObjectAnimator.ofPropertyValuesHolder(glow3,
                PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, -ui.cq(4f)),
                PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, ui.cq(2f)));
        anim3.setDuration(54_000L);
        anim3.setRepeatMode(ValueAnimator.REVERSE);
        anim3.setRepeatCount(ValueAnimator.INFINITE);
        anim3.setInterpolator(new AccelerateDecelerateInterpolator());
        anim3.start();
    }

    private void stopDrift() {
        if (anim1 != null) { anim1.cancel(); anim1 = null; }
        if (anim2 != null) { anim2.cancel(); anim2 = null; }
        if (anim3 != null) { anim3.cancel(); anim3 = null; }
    }

    private void cycleNextPalette() {
        String next = WashLogic.nextPalette(currentPaletteName, rng);
        crossFadeTo(next);
        handler.postDelayed(cycleRunnable, CYCLE_INTERVAL_MS);
    }

    void crossFadeTo(String nextPaletteName) {
        currentPaletteName = nextPaletteName;
        WashLogic.Palette target = WashLogic.palette(nextPaletteName);
        fadeToColors(target.c1, target.c2, target.c3);
    }

    // ---------------------------------------------------------------- Round 53: the lamp by the hour

    /**
     * The Family home's lamp (round 53): while the wallpaper is the Hour lamp (the default), the glows follow the time of
     * day (morning, afternoon, evening, late night dimmed) instead of cycling at random. A chosen palette, photo
     * or game picture still wins. Called on every clock tick; it only fades when the part of the day changes.
     */
    void setLamp(HourLook look) {
        if (look == null) return;
        if (mountain != null && mountainTime != KynthosScene.timeNow()) applyMountain(mountain, true);
        boolean changed = lamp == null || lamp.part != look.part;
        lamp = look;
        if (onHourLamp && !followingLamp) {
            // The wash started before the first tick told it the hour: take the lamp now.
            handler.removeCallbacks(cycleRunnable);
            followingLamp = true;
            showLamp(true);
        } else if (followingLamp && changed) {
            showLamp(true);
        }
    }

    private void showLamp(boolean fade) {
        HourLook l = lamp;
        if (l == null) return;
        int[] pair = l.lamp(TvUi.PAIR);
        int c1 = pair[0];
        int c2 = pair[1];
        int c3 = pair[2];
        if (fade && !TvMotion.reduced) {
            fadeToColors(c1, c2, c3);
            lampShade.animate().alpha(1f - l.dim).setDuration(FADE_DURATION_MS).start();
        } else {
            curC1 = c1;
            curC2 = c2;
            curC3 = c3;
            applyGlowColors();
            lampShade.setAlpha(1f - l.dim);
        }
    }

    /** A faint fixed grain over the glows: 8-bit panels band smooth gradients, a little noise hides the steps. */
    private static android.graphics.drawable.BitmapDrawable grain(Context c) {
        int size = 128;
        int[] px = new int[size * size];
        Random r = new Random(53);
        for (int i = 0; i < px.length; i++) {
            int v = r.nextInt(256);
            px[i] = Color.argb(10, v, v, v);
        }
        Bitmap b = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888);
        android.graphics.drawable.BitmapDrawable d = new android.graphics.drawable.BitmapDrawable(c.getResources(), b);
        d.setTileModeXY(android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT);
        return d;
    }

    private void fadeToColors(int c1, int c2, int c3) {
        fromC1 = curC1;
        fromC2 = curC2;
        fromC3 = curC3;
        targetC1 = c1;
        targetC2 = c2;
        targetC3 = c3;

        if (fadeAnimator != null) fadeAnimator.cancel();
        fadeAnimator = ValueAnimator.ofFloat(0f, 1f);
        fadeAnimator.setDuration(FADE_DURATION_MS);
        fadeAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        fadeAnimator.addUpdateListener(anim -> {
            float frac = (float) anim.getAnimatedValue();
            curC1 = WashLogic.blendColor(fromC1, targetC1, frac);
            curC2 = WashLogic.blendColor(fromC2, targetC2, frac);
            curC3 = WashLogic.blendColor(fromC3, targetC3, frac);
            applyGlowColors();
        });
        fadeAnimator.start();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        start();
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }
}
