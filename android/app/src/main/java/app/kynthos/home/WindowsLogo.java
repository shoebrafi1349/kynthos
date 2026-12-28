package app.kynthos.home;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * The Windows Desktop tile's picture (round 64): the mock-up's blue gradient with the four-pane logo in
 * white at its centre. It has no size of its own, so it fills whatever view shows it (a card, a cover or
 * the Games home's backdrop).
 */
final class WindowsLogo extends Drawable {
    private static final float LOGO_FRACTION = 0.34f;
    private static final float GAP_FRACTION = 0.07f;

    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pane = new Paint(Paint.ANTI_ALIAS_FLAG);

    /**
     * The desktop's picture in {@code view}: the first of {@code shapes} the PC has for {@code key}, with the logo
     * until one arrives and for good when there is none (or {@code key} is null).
     */
    static void loadOver(android.content.Context c, KynthosApi api, String key, android.widget.ImageView view,
                         int width, String... shapes) {
        if (key == null || shapes.length == 0) {
            view.setTag(null); // a late picture for an earlier request must not replace the logo
            view.setImageDrawable(new WindowsLogo());
            return;
        }
        String[] rest = java.util.Arrays.copyOfRange(shapes, 1, shapes.length);
        KynthosImages.load(c, api, KynthosApi.artPath(key, shapes[0], width), view, width,
                rest.length == 0 ? null : () -> loadOver(c, api, key, view, width, rest));
        fillIfEmpty(view);
    }

    /** Whether no picture is showing: KynthosImages clears a view with a null bitmap, which is still a drawable. */
    static boolean isEmpty(android.widget.ImageView view) {
        Drawable d = view.getDrawable();
        return d == null || d instanceof android.graphics.drawable.BitmapDrawable
                && ((android.graphics.drawable.BitmapDrawable) d).getBitmap() == null;
    }

    static void fillIfEmpty(android.widget.ImageView view) {
        if (isEmpty(view)) view.setImageDrawable(new WindowsLogo());
    }

    WindowsLogo() {
        pane.setColor(0xFFFFFFFF);
    }

    @Override
    protected void onBoundsChange(Rect b) {
        bg.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                new int[]{DesktopTile.BLUE_DEEP, DesktopTile.BLUE_MID, DesktopTile.BLUE_LIGHT},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        canvas.drawRect(b, bg);
        float side = Math.min(b.width(), b.height()) * LOGO_FRACTION;
        float gap = side * GAP_FRACTION;
        float cell = (side - gap) / 2f;
        float left = b.exactCenterX() - side / 2f;
        float top = b.exactCenterY() - side / 2f;
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 2; col++) {
                float x = left + col * (cell + gap);
                float y = top + row * (cell + gap);
                canvas.drawRect(x, y, x + cell, y + cell, pane);
            }
        }
    }

    @Override
    public void setAlpha(int alpha) {
        bg.setAlpha(alpha);
        pane.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        bg.setColorFilter(filter);
        pane.setColorFilter(filter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
