package app.kynthos.home;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import java.util.List;

/**
 * The maths of the touch controls, with no Android types so it can be tested: where an element
 * sits on a screen, what a finger at a point means for a stick, a d-pad or a W A S D stick, and
 * which element a point hits (the editor's selection).
 */
final class TouchGeometry {
    /** Within this share of the stick's travel nothing is sent. */
    static final float STICK_DEADZONE = 0.08f;
    /** The d-pad's centre does nothing within this share of its radius. */
    static final float DPAD_DEADZONE = 0.22f;
    /** A W A S D stick presses a direction once pushed this far along its axis. */
    static final float WASD_THRESHOLD = 0.38f;

    static final int WASD_W = 1;
    static final int WASD_A = 2;
    static final int WASD_S = 4;
    static final int WASD_D = 8;

    private TouchGeometry() {}

    /** A rectangle on the screen, in pixels. */
    static final class Box {
        final int left;
        final int top;
        final int width;
        final int height;

        Box(int left, int top, int width, int height) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
        }

        float centerX() {
            return left + width / 2f;
        }

        float centerY() {
            return top + height / 2f;
        }

        boolean contains(float x, float y) {
            return x >= left && x <= left + width && y >= top && y <= top + height;
        }
    }

    /**
     * Where {@code e} sits on a screen of the given size. {@code scalePct} is the layer's size
     * setting. The box is kept fully on the screen.
     */
    static Box box(TouchElement e, int screenW, int screenH, int scalePct) {
        int shortEdge = Math.min(screenW, screenH);
        float k = scalePct / 100f;
        int w = Math.max(1, Math.round(e.w * shortEdge * k));
        int h = Math.max(1, Math.round(e.h * shortEdge * k));
        if (e.isSquareOnly()) {
            int side = Math.min(w, h);
            w = side;
            h = side;
        }
        w = Math.min(w, screenW);
        h = Math.min(h, screenH);
        int left = Math.round(e.cx * screenW - w / 2f);
        int top = Math.round(e.cy * screenH - h / 2f);
        left = Math.max(0, Math.min(screenW - w, left));
        top = Math.max(0, Math.min(screenH - h, top));
        return new Box(left, top, w, h);
    }

    /** The centre (as screen fractions) that puts a box's centre at the given pixel. */
    static float[] fractionOf(float px, float py, int screenW, int screenH) {
        return new float[]{clamp01(px / Math.max(1, screenW)), clamp01(py / Math.max(1, screenH))};
    }

    /** A size in pixels as a fraction of the short edge, undoing the layer's size setting. */
    static float sizeFraction(float px, int screenW, int screenH, int scalePct) {
        return px / (Math.min(screenW, screenH) * (scalePct / 100f));
    }

    /**
     * A stick pushed by a finger at ({@code dx}, {@code dy}) from its centre, as -1..1 on each
     * axis, y positive upward as the host expects. Past the rim the push stays at the rim.
     */
    static float[] stick(float dx, float dy, float radius) {
        if (radius <= 0) return new float[]{0, 0};
        float mag = (float) Math.hypot(dx, dy);
        if (mag <= STICK_DEADZONE * radius) return new float[]{0, 0};
        float shown = Math.min(mag, radius);
        float scaled = (shown / radius - STICK_DEADZONE) / (1f - STICK_DEADZONE);
        return new float[]{dx / mag * scaled, -dy / mag * scaled};
    }

    static short toAxis(float v) {
        return (short) Math.round(Math.max(-1f, Math.min(1f, v)) * 32767f);
    }

    /** The d-pad flags for a finger at ({@code dx}, {@code dy}) from the centre: none, one direction or two (a diagonal). */
    static int dpad(float dx, float dy, float radius) {
        if (radius <= 0 || Math.hypot(dx, dy) < DPAD_DEADZONE * radius) return 0;
        // 22.5 degrees either side of an axis counts as that axis alone; between them is a diagonal.
        double angle = Math.toDegrees(Math.atan2(-dy, dx));
        double a = (angle + 360) % 360;
        int flags = 0;
        if (a < 67.5 || a >= 292.5) flags |= ControllerPacket.RIGHT_FLAG;
        if (a >= 112.5 && a < 247.5) flags |= ControllerPacket.LEFT_FLAG;
        if (a >= 22.5 && a < 157.5) flags |= ControllerPacket.UP_FLAG;
        if (a >= 202.5 && a < 337.5) flags |= ControllerPacket.DOWN_FLAG;
        return flags;
    }

    /** Which of W, A, S, D (the WASD_ bits) a stick push of {@code v} (from {@link #stick}) holds down. */
    static int wasd(float[] v) {
        int keys = 0;
        if (v[1] >= WASD_THRESHOLD) keys |= WASD_W;
        if (v[1] <= -WASD_THRESHOLD) keys |= WASD_S;
        if (v[0] <= -WASD_THRESHOLD) keys |= WASD_A;
        if (v[0] >= WASD_THRESHOLD) keys |= WASD_D;
        return keys;
    }

    static short wasdKey(int bit) {
        switch (bit) {
            // A Windows virtual key for a letter is the capital letter's code.
            case WASD_W: return (short) 'W';
            case WASD_A: return (short) 'A';
            case WASD_S: return (short) 'S';
            default: return (short) 'D';
        }
    }

    /** The index of the topmost box (the last in the list) holding the point, or -1. */
    static int hit(List<Box> boxes, float x, float y) {
        for (int i = boxes.size() - 1; i >= 0; i--) {
            if (boxes.get(i).contains(x, y)) return i;
        }
        return -1;
    }

    /** The factor two fingers' distance changed by, kept within sensible bounds so a jitter cannot collapse a control. */
    static float pinchFactor(float startDistance, float nowDistance) {
        if (startDistance < 1f) return 1f;
        return Math.max(0.3f, Math.min(3f, nowDistance / startDistance));
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
