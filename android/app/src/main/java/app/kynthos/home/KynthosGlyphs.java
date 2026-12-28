package app.kynthos.home;

import android.content.Context;

import app.kynthos.stream.R;
import android.graphics.drawable.Drawable;
import android.widget.TextView;

import androidx.core.content.res.ResourcesCompat;

/**
 * Media glyphs on the TV (round 65 follow-up to e2244cb5). The TV's font draws the play, pause, previous, next and
 * play-pause signs (and the left and right triangles) as colour emoji. Buttons get a vector icon beside plain text
 * ({@link #withPlayIcon}); labels that keep a glyph get the text presentation selector U+FE0E after it
 * ({@link #plain}), which asks the font for the plain black-and-white sign.
 */
final class KynthosGlyphs {
    /** The text presentation selector. */
    static final String TEXT_SELECTOR = "︎";
    private static final String GLYPHS = "▶◀⏸⏮⏭⏯";

    private KynthosGlyphs() {}

    /** {@code s} with U+FE0E after every media glyph that does not already have it. */
    static String plain(String s) {
        if (s == null || s.isEmpty()) return s;
        StringBuilder b = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c);
            if (GLYPHS.indexOf(c) >= 0 && (i + 1 >= s.length() || s.charAt(i + 1) != '︎')) b.append(TEXT_SELECTOR);
        }
        return b.toString();
    }

    /**
     * Sets {@code label} on a button with the kynthos_media_play vector before it (never a text glyph). The icon is
     * painted in whatever colour the button's text has at the moment it draws, so it follows the focused and the
     * unfocused text colour however the button changes it (a colour list or a focus listener).
     */
    static void withPlayIcon(TextView t, String label) {
        t.setText(label);
        Drawable raw = ResourcesCompat.getDrawable(t.getResources(), R.drawable.kynthos_media_play, null);
        if (raw == null) return;
        int size = Math.max(1, Math.round(t.getTextSize()));
        Drawable d = new TextColorIcon(raw.mutate(), t);
        d.setBounds(0, 0, size, size);
        t.setCompoundDrawablesRelative(d, null, null, null);
        t.setCompoundDrawablePadding(size / 2);
    }

    /** A drawable that tints another with its button's current text colour each time it is drawn. */
    private static final class TextColorIcon extends Drawable {
        private final Drawable inner;
        private final TextView owner;

        TextColorIcon(Drawable inner, TextView owner) {
            this.inner = inner;
            this.owner = owner;
        }

        @Override
        protected void onBoundsChange(android.graphics.Rect bounds) {
            inner.setBounds(bounds);
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            inner.setTint(owner.getCurrentTextColor());
            inner.draw(canvas);
        }

        @Override
        public void setAlpha(int alpha) {
            inner.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter filter) {
            inner.setColorFilter(filter);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }

        @Override
        public int getIntrinsicWidth() {
            return getBounds().width();
        }

        @Override
        public int getIntrinsicHeight() {
            return getBounds().height();
        }
    }
}
