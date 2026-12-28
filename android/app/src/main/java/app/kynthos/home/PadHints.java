package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Button hints that follow the controller (round-3-tv.html, "Console
 * comfort"): Ⓐ Ⓑ Ⓨ for Xbox pads, ✕ ○ △ for PlayStation pads, OK and Back
 * for the TV remote, whichever was pressed last. Drawn as the mock-up's
 * .hint: 1.0 text, 2.0 between hints, .pb discs and kbd keys.
 */
final class PadHints {
    static final String XBOX = "xbox";
    static final String PLAYSTATION = "ps";
    static final String REMOTE = "remote";

    /** What a hint does, independent of the button that does it. */
    enum Action { SELECT, BACK, ALT, MENU, HOLD_SELECT, HOME }

    private static final int SONY = 0x054c;
    // .pb.a, .pb.b, .pb.y, .pb.x from the mock-up.
    private static final int GREEN = Color.parseColor("#2E9B3E");
    private static final int RED = Color.parseColor("#C8323A");
    private static final int YELLOW = Color.parseColor("#C99A1E");
    private static final int GREY = Color.parseColor("#444444");

    private PadHints() {}

    /**
     * A real controller: gamepad buttons and sticks. The Sharp TV's own remotes ("virtual-remote", "TV BLE Remote")
     * claim to be one or the other, never both.
     */
    static boolean isPad(InputDevice d) {
        return d != null && !d.isVirtual()
                && (d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                && app.kynthos.stream.binding.input.ControllerHandler.isRealGamepad(d);
    }

    /** The kind of the device a key came from. */
    static String kindOf(InputDevice d) {
        if (!isPad(d)) return REMOTE;
        if (d.getVendorId() == SONY) return PLAYSTATION;
        return XBOX; // Xbox and most other pads use the Xbox layout
    }

    /** A row of hints: pairs of an action and what it does here. */
    static LinearLayout row(Context c, TvUi ui, String kind, Object... actionThenLabel) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i + 1 < actionThenLabel.length; i += 2) {
            Action a = (Action) actionThenLabel[i];
            String label = (String) actionThenLabel[i + 1];
            TextView key = key(ui, kind, a);
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) kp.setMarginStart(ui.cq(2f));
            row.addView(key, kp);
            TextView what = ui.text(label, 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wp.setMarginStart(ui.cq(REMOTE.equals(kind) ? 0.4f : 0.26f));
            row.addView(what, wp);
        }
        return row;
    }

    /** One button: a .pb disc (1.6 x .85 across, bold mono) for pads, a kbd key for the remote. */
    private static TextView key(TvUi ui, String kind, Action a) {
        if (REMOTE.equals(kind)) {
            String k;
            switch (a) {
                case SELECT: k = "OK"; break;
                case BACK: k = "Back"; break;
                case HOLD_SELECT: k = "hold OK"; break;
                case HOME: k = "hold Back"; break;
                default: k = "☰"; break;
            }
            TextView t = ui.text(k, 1.05f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
            t.setPadding(ui.cq(0.5f), ui.cq(0.1f), ui.cq(0.5f), ui.cq(0.1f));
            GradientDrawable box = new GradientDrawable();
            box.setStroke(Math.max(1, ui.cq(0.06f)), Color.argb(60, 255, 255, 255));
            box.setCornerRadius(ui.cq(0.4f));
            t.setBackground(box);
            return t;
        }
        boolean ps = PLAYSTATION.equals(kind);
        String glyph;
        int color;
        boolean square = false;
        switch (a) {
            case SELECT:
            case HOLD_SELECT: glyph = ps ? "✕" : "A"; color = GREEN; break;
            case BACK: glyph = ps ? "○" : "B"; color = RED; break;
            case ALT: glyph = ps ? "△" : "Y"; color = YELLOW; break;
            case HOME: glyph = ps ? "PS" : "⌂"; color = GREY; square = true; break;
            default: glyph = "≡"; color = GREY; square = true; break;
        }
        TextView t = ui.text(a == Action.HOLD_SELECT ? glyph + "…" : glyph, 0.85f, Color.WHITE, KynthosUi.Weight.MEDIUM, 1);
        t.setGravity(Gravity.CENTER);
        int size = ui.cq(1.36f);
        t.setMinWidth(size);
        t.setWidth(size);
        t.setHeight(size);
        GradientDrawable disc = new GradientDrawable();
        if (square) disc.setCornerRadius(ui.cq(0.34f));
        else disc.setShape(GradientDrawable.OVAL);
        disc.setColor(color);
        t.setBackground(disc);
        return t;
    }
}
