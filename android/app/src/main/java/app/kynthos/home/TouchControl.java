package app.kynthos.home;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import java.util.List;

/**
 * One live touch control: a button, trigger, key, mouse button, wheel, macro, stick or d-pad,
 * drawn in the skin and sending its input while a finger is on it. It takes the first finger that
 * lands on it and nothing else, so the rest of the screen (the video's own touch) keeps working.
 */
@SuppressLint("ViewConstructor")
final class TouchControl extends View {
    /** Where a control's input goes (TouchOutput). */
    interface Output {
        PadState pad();

        void keyDown(short vk);

        void keyUp(short vk);

        void mouse(int button, boolean down);

        void wheel(int clicks);

        void macro(List<KynthosMacro.Step> steps);
    }

    private static final long WHEEL_REPEAT_MS = 140;

    private final TouchElement element;
    private final Output out;
    private final TouchPaint painter;
    private final TouchSkin.Palette palette;
    private final boolean vibrate;
    private final TouchPaint.State state = new TouchPaint.State();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable wheelRepeat = new Runnable() {
        @Override
        public void run() {
            if (!state.pressed) return;
            out.wheel(element.code);
            handler.postDelayed(this, WHEEL_REPEAT_MS);
        }
    };

    /** How far (dp) the second tap of a stick double tap may land from the first. */
    private static final float DOUBLE_TAP_SLOP_DP = 40f;

    /** Set only on a gamepad stick with the double tap switched on. */
    private final StickClick click;
    private final float clickSlopPx;

    private int pointerId = -1;
    private int wasdHeld;
    /** True while the second tap of a double tap holds the stick in (L3 or R3). */
    private boolean clicking;

    TouchControl(Context context, TouchElement element, Output out, TouchPaint painter,
                    TouchSkin.Palette palette, boolean vibrate, boolean stickClick) {
        super(context);
        this.element = element;
        this.out = out;
        this.painter = painter;
        this.palette = palette;
        this.vibrate = vibrate;
        boolean clickable = stickClick && element.kind == TouchElement.Kind.STICK && element.isPad();
        this.click = clickable ? new StickClick() : null;
        this.clickSlopPx = DOUBLE_TAP_SLOP_DP * context.getResources().getDisplayMetrics().density;
        setFocusable(false);
    }

    /** The button flag a stick sends when pressed in: L3 for the left stick, R3 for the right. */
    private int clickFlag() {
        return element.code == TouchElement.LEFT ? ControllerPacket.LS_CLK_FLAG : ControllerPacket.RS_CLK_FLAG;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        painter.draw(canvas, element, getWidth(), getHeight(), palette, state);
    }

    @Override
    @SuppressLint("ClickableViewAccessibility")
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pointerId = e.getPointerId(0);
                begin(e.getX(0), e.getY(0));
                return true;
            case MotionEvent.ACTION_MOVE:
                int i = e.findPointerIndex(pointerId);
                if (i >= 0) drag(e.getX(i), e.getY(i));
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerId(e.getActionIndex()) == pointerId) end();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                end();
                return true;
            default:
                return true;
        }
    }

    private void begin(float x, float y) {
        state.pressed = true;
        if (vibrate) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (element.stay) {
            latch(!latched);
            return;
        }
        switch (element.kind) {
            case BUTTON:
                out.pad().press(element.code);
                break;
            case TRIGGER:
                out.pad().setTrigger(element.code, true);
                break;
            case KEY:
                out.keyDown((short) element.code);
                break;
            case MOUSE:
                out.mouse(element.code, true);
                break;
            case WHEEL:
                out.wheel(element.code);
                handler.postDelayed(wheelRepeat, WHEEL_REPEAT_MS);
                break;
            case MACRO:
                out.macro(element.steps);
                break;
            case STICK:
                if (click != null && click.onDown(SystemClock.uptimeMillis(), x, y, clickSlopPx)) {
                    clicking = true;
                    out.pad().press(clickFlag());
                }
                drag(x, y);
                break;
            case DPAD:
                drag(x, y);
                break;
        }
        invalidate();
    }

    /** True while a "stay down" key is held by an earlier tap. */
    private boolean latched;

    private void latch(boolean on) {
        latched = on;
        state.pressed = on;
        if (element.kind == TouchElement.Kind.MOUSE) out.mouse(element.code, on);
        else if (on) out.keyDown((short) element.code);
        else out.keyUp((short) element.code);
        invalidate();
    }

    /** The controls hide or the stream pauses: a key that stays down comes up too. */
    void letGo() {
        if (latched) latch(false);
        else end();
    }

    private void drag(float x, float y) {
        if (element.stay) return;
        if (click != null) click.onMove(x, y, clickSlopPx);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float radius = Math.min(getWidth(), getHeight()) / 2f;
        if (element.kind == TouchElement.Kind.STICK) {
            float[] v = TouchGeometry.stick(x - cx, y - cy, radius);
            state.knobX = v[0];
            state.knobY = -v[1];
            if (element.isPad()) out.pad().setStick(element.code, v[0], v[1]);
            else setWasd(TouchGeometry.wasd(v));
            invalidate();
        } else if (element.kind == TouchElement.Kind.DPAD) {
            state.dpadFlags = TouchGeometry.dpad(x - cx, y - cy, radius);
            out.pad().setDpad(state.dpadFlags);
            invalidate();
        }
    }

    private void setWasd(int now) {
        for (int bit : new int[]{TouchGeometry.WASD_W, TouchGeometry.WASD_A, TouchGeometry.WASD_S, TouchGeometry.WASD_D}) {
            boolean was = (wasdHeld & bit) != 0;
            boolean is = (now & bit) != 0;
            if (is && !was) out.keyDown(TouchGeometry.wasdKey(bit));
            if (!is && was) out.keyUp(TouchGeometry.wasdKey(bit));
        }
        wasdHeld = now;
    }

    /** The finger lifted (or the control hid): let go of whatever this control holds. */
    private void end() {
        if (!state.pressed || element.stay) return;
        state.pressed = false;
        pointerId = -1;
        handler.removeCallbacks(wheelRepeat);
        switch (element.kind) {
            case BUTTON:
                out.pad().release(element.code);
                break;
            case TRIGGER:
                out.pad().setTrigger(element.code, false);
                break;
            case KEY:
                out.keyUp((short) element.code);
                break;
            case MOUSE:
                out.mouse(element.code, false);
                break;
            case STICK:
                state.knobX = 0;
                state.knobY = 0;
                if (clicking) {
                    clicking = false;
                    out.pad().release(clickFlag());
                }
                if (click != null) click.onUp(SystemClock.uptimeMillis());
                if (element.isPad()) out.pad().setStick(element.code, 0, 0);
                else setWasd(0);
                break;
            case DPAD:
                state.dpadFlags = 0;
                out.pad().setDpad(0);
                break;
            default:
                break;
        }
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        letGo();
        super.onDetachedFromWindow();
    }

    @Override
    public void setVisibility(int visibility) {
        if (visibility != VISIBLE) letGo();
        super.setVisibility(visibility);
    }
}
