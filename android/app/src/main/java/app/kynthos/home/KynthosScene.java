package app.kynthos.home;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

import androidx.core.graphics.PathParser;

/**
 * The Kynthos landscape (round 131, kynthos-look/kit.js): the strip behind a page's title, with the snowy mountain at
 * the right, and the ridge that ends every big picture. Flat, crisp layers; no glow and no blur.
 */
final class KynthosScene {
    enum Time { DAY, DUSK, NIGHT }

    private static final float W = 400f;
    private static final float H = 100f;
    private static final String NEAR = "M-3000 45H200C228 44 244 34 258 23L268 15 273 18 283 6 293 18 298 15 309 26C324 40 338 46 372 47H460";
    private static final Path FAR = path("M-3000 40H60L110 30 150 38 190 26 230 36 400 30V80H-3000Z");
    private static final Path EDGE = path(NEAR);
    private static final Path BODY = path(NEAR + "V101H-3000Z");
    private static final Path SHADE = path("M283 4L293 18 298 15 309 26C324 40 338 46 372 47V101H292L280 60 288 40Z");
    private static final Path SNOW = path("M250 32L268 13 273 18 283 4 284 24 279 31 275 26 270 34 265 29 258 37Z");
    private static final Path SNOW_SHADE = path("M283 4L293 18 298 15 310 28 303 26 299 32 293 24 288 31 284 24Z");
    private static final float[][] STARS = {{40, 14, .7f}, {96, 8, .5f}, {150, 17, .7f}, {-80, 12, .6f}, {-190, 20, .7f}};
    private static final Path RIDGE_FAR = path("M0 30C14 29 22 10 34 10C46 10 48 27 62 27C78 27 82 36 100 30V60H0Z");
    private static final Path RIDGE_NEAR = path("M0 38C14 37 22 20 34 20C46 20 48 36 62 36C78 36 82 45 100 39V60H0Z");
    private static final Path RIDGE_GROUND = path("M0 46C14 45 22 30 34 30C46 30 48 44 62 44C78 44 82 53 100 47V60H0Z");

    private KynthosScene() {}

    private static Path path(String d) {
        return PathParser.createPathFromPathData(d);
    }

    private static int mix(int a, int b, float shareOfA) {
        return KynthosPalettes.blend(b, a, shareOfA);
    }

    /** The strip from the top edge down to {@code bottom}; the peak and the sun stay below {@code inset}, the clock's line. It ends in the page's own colour. */
    static void draw(Canvas canvas, int width, int bottom, int inset, KynthosPalettes.Palette p, Time time) {
        if (width <= 0 || bottom <= 0) return;
        boolean night = time == Time.NIGHT;
        boolean day = time == Time.DAY;
        // The mountain keeps its size on a wide screen; the plain runs left as far as needed.
        float s = Math.min((bottom - inset) / H, width / W * 1.25f);
        canvas.save();
        canvas.clipRect(0, 0, width, bottom);
        canvas.drawColor(p.page);
        // A low strip (a phone held sideways): the land sits higher, so its line does not run through the title.
        boolean low = bottom - inset < 64 * android.content.res.Resources.getSystem().getDisplayMetrics().density;
        float foot = low ? bottom - (bottom - inset) * .32f : bottom;
        canvas.translate(width - W * s, foot - H * s);
        canvas.scale(s, s);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float top = -(foot - H * s) / s;

        int[] sky;
        float[] stops;
        if (night) {
            sky = new int[]{p.page, mix(p.night[3], p.page, .7f), mix(p.night[2], p.night[3], .28f)};
            stops = new float[]{0f, .55f, 1f};
        } else if (day) {
            sky = new int[]{mix(p.night[1], p.day[0], .55f), p.day[0], p.day[1]};
            stops = new float[]{0f, .6f, 1f};
        } else {
            sky = new int[]{p.night[3], mix(p.day[2], p.night[3], .38f), p.day[2], p.day[1]};
            stops = new float[]{0f, .5f, .8f, 1f};
        }
        paint.setShader(new LinearGradient(0, top, 0, 62, sky, stops, Shader.TileMode.CLAMP));
        canvas.drawRect(-3000, top - 1, 500, 62, paint);
        paint.setShader(null);

        if (night) {
            paint.setColor(p.night[0]);
            paint.setAlpha(204);
            for (float[] q : STARS) canvas.drawCircle(q[0], q[1], q[2], paint);
            paint.setAlpha(255);
            canvas.drawPath(moon(348, 18, 8), paint);
        } else {
            paint.setColor(day ? 0xFFFFFFFF : p.day[0]);
            canvas.drawCircle(348, 18, 8, paint);
        }

        paint.setColor(night ? mix(p.night[2], p.night[3], .14f) : day ? mix(p.night[2], p.day[1], .55f) : mix(p.day[2], p.night[3], .26f));
        canvas.drawPath(FAR, paint);
        line(canvas, paint, p.day[1], -1.9f);
        paint.setShader(new LinearGradient(0, 4, 0, 100, new int[]{mix(p.night[2], p.night[3], .4f), p.night[3], p.page},
                new float[]{0f, .42f, .95f}, Shader.TileMode.CLAMP));
        canvas.drawPath(BODY, paint);
        paint.setShader(null);
        canvas.save();
        canvas.clipPath(BODY);
        paint.setColor(p.page);
        paint.setAlpha(89);
        canvas.drawPath(SHADE, paint);
        paint.setColor(0xFFFFFFFF);
        canvas.drawPath(SNOW, paint);
        paint.setColor(p.night[1]);
        canvas.drawPath(SNOW_SHADE, paint);
        canvas.restore();
        line(canvas, paint, p.night[2], 0f);
        canvas.restore();
    }

    private static void line(Canvas canvas, Paint paint, int color, float dy) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setColor(color);
        canvas.save();
        canvas.translate(0, dy);
        canvas.drawPath(EDGE, paint);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
    }

    /** The crescent of the app icon. */
    private static Path moon(float x, float y, float r) {
        Path full = new Path();
        full.addCircle(x, y, r, Path.Direction.CW);
        Path bite = new Path();
        bite.addCircle(x + r * .55f, y - r * .4f, r * .8f, Path.Direction.CW);
        full.op(bite, Path.Op.DIFFERENCE);
        return full;
    }

    private static final Path BIG_FAR = path("M-10 700L170 590 300 640 470 520 600 610 760 480 900 590 1060 500 1230 600 1400 510 1560 610 1720 530 1930 640V1090H-10Z");
    private static final Path BIG_MID = path("M-10 760L140 700 320 750 520 640 640 700 1500 700 1660 640 1790 700 1930 660V1090H-10Z");
    private static final Path BIG_BODY = path("M330 860C520 800 640 690 760 560L846 452 884 478 960 356 1040 470 1078 446 1170 560C1290 690 1420 800 1600 860V1090H330Z");
    private static final Path BIG_EDGE = path("M-10 868H250C500 850 640 690 760 560L846 452 884 478 960 356 1040 470 1078 446 1170 560C1290 690 1430 850 1680 868H1930");
    private static final Path BIG_SHADE = path("M960 340L1040 470 1078 446 1170 560C1290 690 1420 800 1600 860V1090H1010L940 760 1000 620Z");
    private static final Path BIG_SNOW = path("M700 640L846 440 884 478 960 340 966 520 930 600 896 560 860 640 820 590 770 668Z");
    private static final Path BIG_SNOW_SHADE = path("M960 340L1040 470 1078 446 1180 575 1128 560 1096 612 1050 540 1010 606 966 520Z");
    private static final Path BIG_GROUND = path("M-10 872C300 850 520 800 800 812C1100 826 1300 880 1930 842V1090H-10Z");
    private static final float[][] BIG_STARS = {{210, 330, 3}, {420, 240, 2}, {610, 360, 2.5f}, {1290, 300, 2}, {1450, 420, 3}, {1730, 470, 2}};

    /** Day in the morning and afternoon, dusk in the evening, night late: the same hours as the Family home's lamp. */
    static Time timeAt(int hour) {
        switch (HourLook.partOf(hour)) {
            case MORNING:
            case AFTERNOON: return Time.DAY;
            case EVENING: return Time.DUSK;
            default: return Time.NIGHT;
        }
    }

    static Time timeNow() {
        return timeAt(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY));
    }

    /** The whole landscape over a screen of any shape (1920 by 1080, cropped to fill). */
    static void land(Canvas canvas, int width, int height, KynthosPalettes.Palette p, Time time) {
        boolean night = time == Time.NIGHT;
        boolean day = time == Time.DAY;
        float s = Math.max(width / 1920f, height / 1080f);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        canvas.save();
        canvas.translate((width - 1920 * s) / 2f, (height - 1080 * s) / 2f);
        canvas.scale(s, s);
        int[] sky;
        float[] stops;
        if (night) {
            sky = new int[]{p.page, mix(p.night[3], p.page, .7f), mix(p.night[2], p.night[3], .28f)};
            stops = new float[]{0f, .55f, 1f};
        } else if (day) {
            sky = new int[]{mix(p.night[1], p.day[0], .55f), p.day[0], p.day[1]};
            stops = new float[]{0f, .6f, 1f};
        } else {
            sky = new int[]{p.night[3], mix(p.day[2], p.night[3], .38f), p.day[2], p.day[1]};
            stops = new float[]{0f, .5f, .8f, 1f};
        }
        paint.setShader(new LinearGradient(0, 0, 0, 1080, sky, stops, Shader.TileMode.CLAMP));
        canvas.drawRect(-1920, -1080, 3840, 2160, paint);
        paint.setShader(null);
        if (night) {
            paint.setColor(p.night[0]);
            paint.setAlpha(204);
            for (float[] q : BIG_STARS) canvas.drawCircle(q[0], q[1], q[2], paint);
            paint.setAlpha(255);
            canvas.drawPath(moon(1370, 430, 62), paint);
        } else {
            paint.setColor(day ? 0xFFFFFFFF : p.day[0]);
            canvas.drawCircle(1370, 430, 62, paint);
        }
        paint.setColor(night ? mix(p.night[2], p.night[3], .3f) : day ? mix(p.night[1], p.day[1], .4f) : mix(p.day[2], p.night[3], .58f));
        canvas.drawPath(BIG_FAR, paint);
        paint.setColor(night ? mix(p.night[2], p.night[3], .14f) : day ? mix(p.night[2], p.day[1], .55f) : mix(p.day[2], p.night[3], .26f));
        canvas.drawPath(BIG_MID, paint);
        bigLine(canvas, paint, p.day[1], -13);
        paint.setShader(new LinearGradient(0, 356, 0, 1090, new int[]{mix(p.night[2], p.night[3], .42f), p.night[3], p.page},
                new float[]{0f, .55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(BIG_BODY, paint);
        paint.setShader(null);
        canvas.save();
        canvas.clipPath(BIG_BODY);
        paint.setColor(p.page);
        paint.setAlpha(107);
        canvas.drawPath(BIG_SHADE, paint);
        paint.setColor(0xFFFFFFFF);
        canvas.drawPath(BIG_SNOW, paint);
        paint.setColor(p.night[1]);
        canvas.drawPath(BIG_SNOW_SHADE, paint);
        canvas.restore();
        bigLine(canvas, paint, p.night[2], 0);
        paint.setShader(new LinearGradient(0, 800, 0, 1090, mix(p.night[3], p.page, .65f), p.page, Shader.TileMode.CLAMP));
        canvas.drawPath(BIG_GROUND, paint);
        canvas.restore();
    }

    private static void bigLine(Canvas canvas, Paint paint, int color, float dy) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(7);
        paint.setColor(color);
        canvas.save();
        canvas.translate(0, dy);
        canvas.drawPath(BIG_EDGE, paint);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
    }

    /** The landscape as a picture, with a page-coloured veil so words read over it: {@code veil} 0 is none, 1 the usual. */
    static android.graphics.Bitmap picture(int width, int height, KynthosPalettes.Palette p, Time time, float veil) {
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(Math.max(1, width), Math.max(1, height), android.graphics.Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(b);
        land(canvas, width, height, p, time);
        if (veil > 0) {
            Paint paint = new Paint(Paint.DITHER_FLAG);
            paint.setShader(new LinearGradient(0, 0, 0, height, new int[]{veil(p.page, 224, veil), veil(p.page, 166, veil), veil(p.page, 230, veil)},
                    new float[]{0f, .42f, .78f}, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, width, height, paint);
        }
        return b;
    }

    private static int veil(int page, int alpha, float share) {
        return (page & 0x00FFFFFF) | (Math.min(245, Math.round(alpha * share)) << 24);
    }

    /** The landscape behind a whole screen (setup, an alarm, the PC being off). Drawn once, then shown as a picture. */
    static final class Land extends PaintDrawable {
        private final KynthosPalettes.Palette p;
        private final Time time;
        private final float veil;
        private android.graphics.Bitmap done;

        Land(KynthosPalettes.Palette p, Time time, float veil) {
            this.p = p;
            this.time = time;
            this.veil = veil;
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            if (w <= 0 || h <= 0) return;
            if (done == null || done.getWidth() != w || done.getHeight() != h) done = picture(w, h, p, time, veil);
            canvas.drawBitmap(done, getBounds().left, getBounds().top, null);
        }
    }

    /** The strip as a background of its own, for a page that scrolls its title away. */
    static final class Strip extends PaintDrawable {
        private final KynthosPalettes.Palette p;
        private final Time time;

        private final int inset;

        Strip(KynthosPalettes.Palette p, Time time, int inset) {
            this.inset = inset;
            this.p = p;
            this.time = time;
        }

        @Override
        public void draw(Canvas canvas) {
            KynthosScene.draw(canvas, getBounds().width(), getBounds().height(), inset, p, time);
        }
    }

    /** The mountain line that ends a big picture: day band, night band, then the page. */
    static final class Ridge extends PaintDrawable {
        private final KynthosPalettes.Palette p;

        Ridge(KynthosPalettes.Palette p) {
            this.p = p;
        }

        @Override
        public void draw(Canvas canvas) {
            Matrix m = new Matrix();
            m.setScale(getBounds().width() / 100f, getBounds().height() / 60f);
            Path[] layers = {RIDGE_FAR, RIDGE_NEAR, RIDGE_GROUND};
            int[] colors = {p.day[2], p.night[2], p.page};
            Path out = new Path();
            for (int i = 0; i < layers.length; i++) {
                layers[i].transform(m, out);
                paint.setColor(colors[i]);
                canvas.drawPath(out, paint);
            }
        }
    }

    /** A small picture of a colour set: its sky with the ridge in it. */
    static final class Swatch extends PaintDrawable {
        private final KynthosPalettes.Palette p;
        private final float radius;

        Swatch(KynthosPalettes.Palette p, float radius) {
            this.p = p;
            this.radius = radius;
        }

        @Override
        public void draw(Canvas canvas) {
            Path clip = new Path();
            clip.addRoundRect(new android.graphics.RectF(getBounds()), radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            canvas.drawColor(p.day[1]);
            Matrix m = new Matrix();
            m.setScale(getBounds().width() / 100f, getBounds().height() / 60f);
            Path[] layers = {RIDGE_FAR, RIDGE_NEAR, RIDGE_GROUND};
            int[] colors = {p.day[2], p.night[2], p.night[3]};
            Path out = new Path();
            for (int i = 0; i < layers.length; i++) {
                layers[i].transform(m, out);
                paint.setColor(colors[i]);
                canvas.drawPath(out, paint);
            }
            canvas.restore();
        }
    }

    abstract static class PaintDrawable extends android.graphics.drawable.Drawable {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(android.graphics.ColorFilter filter) {}

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }
}
