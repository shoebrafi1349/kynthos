package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.function.Consumer;

/**
 * Reusable colour picker bottom sheet built from {@link ColorWheel}, strength slider,
 * hex code input and saved swatches.
 */
final class LightsColorSheet {
    private static final String PREFS = "kynthos_lights";
    private static final String KEY_SAVED = "saved";

    private LightsColorSheet() {}

    static void open(Activity a, String title, String initialHex, Consumer<String> onPick) {
        open(a, title, initialHex, onPick, null, null);
    }

    /**
     * Same sheet with a live preview: {@code onPreview} gets the colour on every change (the caller
     * shows it on the real lights, throttled), and {@code onDiscard} runs when the sheet closes
     * without "Use this colour" so the caller can put the lights back.
     */
    static void open(Activity a, String title, String initialHex, Consumer<String> onPick,
            Consumer<String> onPreview, Runnable onDiscard) {
        LinearLayout sheetBody = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, sheetBody);
        final boolean[] confirmed = {false};
        if (onDiscard != null) {
            d.setOnDismissListener(x -> {
                if (!confirmed[0]) onDiscard.run();
            });
        }
        int[] startHsv = LightsLogic.hexToHsv(initialHex);
        if (startHsv == null) startHsv = new int[] {215, 76, 100};
        final int[] hsv = {startHsv[0], startHsv[1], 100};
        final Runnable preview = () -> {
            if (onPreview == null) return;
            onPreview.accept(LightsPlusLogic.normalizeHex(
                    LightsLogic.hsvToHex(hsv[0], hsv[1], 100), "#3B82F6"));
        };

        SetBlocks.sheetTitle(a, sheetBody, title == null ? "Pick a colour" : title);
        TextView nameLabel = KynthosBlocks.text(a, "", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        sheetBody.addView(nameLabel);

        View previewDot = dotSwatch(a, KynthosHardware.colorOf(LightsLogic.hsvToHex(hsv[0], hsv[1], 100)), false, 44);
        EditText codeInput = new EditText(a);
        codeInput.setSingleLine(true);
        codeInput.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(7)});
        codeInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        codeInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        codeInput.setTypeface(android.graphics.Typeface.MONOSPACE);
        codeInput.setTextColor(KynthosUi.TEXT);
        codeInput.setMinHeight(KynthosUi.dp(a, 48));
        codeInput.setContentDescription("Colour code");

        ColorWheel wheel = new ColorWheel(a);
        wheel.setColour(hsv[0], hsv[1]);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 240), KynthosUi.dp(a, 240));
        wp.gravity = Gravity.CENTER_HORIZONTAL;
        wp.topMargin = KynthosBlocks.cqw(a, 2f);
        sheetBody.addView(wheel, wp);

        LinearLayout codeRow = KynthosUi.row(a);
        codeRow.addView(previewDot, new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48)));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 128), -2);
        cp.setMarginStart(KynthosBlocks.cqw(a, 3f));
        codeRow.addView(codeInput, cp);
        sheetBody.addView(codeRow, SubPage.top(a, 2f));

        LinearLayout satRow = KynthosUi.row(a);
        satRow.addView(KynthosBlocks.text(a, "Strength", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        TextView satReadout = KynthosBlocks.text(a, hsv[1] + "%", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        PcBlocks.Slider satSlider = new PcBlocks.Slider(a, hsv[1], false);
        LinearLayout.LayoutParams sp = KynthosUi.grow();
        sp.setMarginStart(KynthosBlocks.cqw(a, 3f));
        satRow.addView(satSlider, sp);
        satRow.addView(satReadout);
        sheetBody.addView(satRow, SubPage.top(a, 1.5f));

        LinearLayout savedHolder = new LinearLayout(a);
        savedHolder.setOrientation(LinearLayout.VERTICAL);
        sheetBody.addView(savedHolder, SubPage.top(a, 2f));

        final Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> {
            String hex = LightsPlusLogic.normalizeHex(LightsLogic.hsvToHex(hsv[0], hsv[1], 100), "#3B82F6");
            nameLabel.setText(LightsLogic.colourName(hsv[0], hsv[1]));
            setDotColor(previewDot, KynthosHardware.colorOf(hex), false);
            codeInput.setText(hex);
            satReadout.setText(hsv[1] + "%");
            rebuildSaved(a, savedHolder, hex, picked -> {
                int[] next = LightsLogic.hexToHsv(picked);
                if (next != null) {
                    hsv[0] = next[0];
                    hsv[1] = next[1];
                    wheel.setColour(hsv[0], hsv[1]);
                    refresh[0].run();
                    preview.run();
                }
            });
        };

        wheel.setOnPick((h, s, done) -> {
            hsv[0] = h;
            hsv[1] = s;
            codeInput.clearFocus();
            String hex = LightsPlusLogic.normalizeHex(LightsLogic.hsvToHex(h, s, 100), "#3B82F6");
            nameLabel.setText(LightsLogic.colourName(h, s));
            setDotColor(previewDot, KynthosHardware.colorOf(hex), false);
            codeInput.setText(hex);
            satReadout.setText(s + "%");
            if (done) refresh[0].run();
            preview.run();
        });

        satSlider.setOnChange((v, done) -> {
            hsv[1] = v;
            wheel.setColour(hsv[0], hsv[1]);
            codeInput.clearFocus();
            String hex = LightsPlusLogic.normalizeHex(LightsLogic.hsvToHex(hsv[0], v, 100), "#3B82F6");
            nameLabel.setText(LightsLogic.colourName(hsv[0], v));
            setDotColor(previewDot, KynthosHardware.colorOf(hex), false);
            codeInput.setText(hex);
            satReadout.setText(v + "%");
            if (done) refresh[0].run();
            preview.run();
        });

        codeInput.setOnEditorActionListener((v, action, ev) -> {
            applyTypedCode(a, codeInput, hsv, wheel, refresh[0]);
            preview.run();
            return false;
        });
        codeInput.setOnFocusChangeListener((v, focus) -> {
            if (!focus) {
                applyTypedCode(a, codeInput, hsv, wheel, refresh[0]);
                preview.run();
            }
        });

        refresh[0].run();

        TextView save = KynthosBlocks.button(a, "Use this colour", true);
        save.setMinHeight(KynthosUi.dp(a, 48));
        save.setOnClickListener(v -> {
            String typed = codeInput.getText().toString();
            int[] parsed = LightsLogic.hexToHsv(typed);
            if (parsed != null) {
                hsv[0] = parsed[0];
                hsv[1] = parsed[1];
            }
            String hex = LightsPlusLogic.normalizeHex(LightsLogic.hsvToHex(hsv[0], hsv[1], 100), "#3B82F6");
            confirmed[0] = true;
            d.dismiss();
            if (onPick != null) onPick.accept(hex);
        });
        sheetBody.addView(save, SubPage.top(a, 3.5f));
        KynthosMotion.pressAll(sheetBody);
        d.show();
    }

    private static void applyTypedCode(Activity a, EditText codeInput, int[] hsv, ColorWheel wheel, Runnable refresh) {
        String typed = codeInput.getText().toString();
        int[] parsed = LightsLogic.hexToHsv(typed);
        if (parsed == null) {
            KynthosBlocks.toast(a, "Use a colour code like #FF2D2D", NoticeLogic.Kind.ERROR, null, null);
            refresh.run();
            return;
        }
        hsv[0] = parsed[0];
        hsv[1] = parsed[1];
        wheel.setColour(hsv[0], hsv[1]);
        refresh.run();
    }

    private static void rebuildSaved(Activity a, LinearLayout holder, String currentHex, Consumer<String> onTap) {
        holder.removeAllViews();
        holder.addView(SetBlocks.groupLabel(a, "Saved colours"), KynthosUi.matchWidth());
        SharedPreferences prefs = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String csv = prefs.getString(KEY_SAVED, LightsPage.DEFAULT_SAVED);

        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = KynthosUi.row(a);

        TextView plus = KynthosBlocks.text(a, "+", 5f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        plus.setGravity(Gravity.CENTER);
        plus.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 20f, a));
        plus.setContentDescription("Save this colour");
        KynthosViews.focusable(plus);
        plus.setOnClickListener(v -> {
            prefs.edit().putString(KEY_SAVED, LightsPage.addSaved(csv, currentHex)).apply();
            KynthosBlocks.toast(a, "Colour saved");
            rebuildSaved(a, holder, currentHex, onTap);
        });
        row.addView(plus, new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48)));

        for (String raw : csv.split(",")) {
            String h = raw.trim();
            if (LightsLogic.hexToHsv(h) == null) continue;
            View d = dotSwatch(a, KynthosHardware.colorOf(h), h.equalsIgnoreCase(currentHex), 48);
            d.setContentDescription("Use " + h);
            KynthosViews.focusable(d);
            d.setOnClickListener(v -> onTap.accept(h));
            d.setOnLongClickListener(v -> {
                prefs.edit().putString(KEY_SAVED, LightsPage.removeSaved(csv, h)).apply();
                KynthosBlocks.toast(a, "Removed");
                rebuildSaved(a, holder, currentHex, onTap);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 48), KynthosUi.dp(a, 48));
            lp.setMarginStart(KynthosBlocks.cqw(a, 2.2f));
            row.addView(d, lp);
        }
        scroll.addView(row);
        holder.addView(scroll, KynthosUi.matchWidth());
    }

    static View dotSwatch(Context c, int argb, boolean ring, int sizeDp) {
        View v = new View(c);
        setDotColor(v, argb, ring);
        v.setMinimumWidth(KynthosUi.dp(c, sizeDp));
        v.setMinimumHeight(KynthosUi.dp(c, sizeDp));
        return v;
    }

    static void setDotColor(View v, int argb, boolean ring) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(argb);
        g.setStroke(KynthosUi.dp(v.getContext(), 2), ring ? Color.WHITE : KynthosUi.BORDER);
        v.setBackground(g);
    }
}
