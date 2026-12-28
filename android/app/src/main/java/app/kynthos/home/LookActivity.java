package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Settings, Colours and icon: lets the user pick one of the eight two-tone palettes and choose the launcher icon
 * design (either following the chosen palette or pinned to its own colour).
 */
public class LookActivity extends Activity {
    private static final String[] DESIGN_KEYS = KynthosLook.ICON_DESIGNS;
    private static final String[] DESIGN_NAMES = {"The controller", "Half game", "Mountain and valley", "Block mountain"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        render();
    }

    private void render() {
        LinearLayout body = SetBlocks.body(this);
        KynthosPalettes.Palette currentPalette = PhoneTheme.palette(this);
        String rawDesign = KynthosLook.iconDesign(this);
        String currentDesign = rawDesign == null || rawDesign.isEmpty() ? "pad" : rawDesign;
        String rawColour = KynthosLook.iconColour(this);
        String currentIconColour = rawColour == null ? "" : rawColour;

        coloursCard(body, currentPalette.key);
        iconCard(body, currentPalette.key, currentDesign, currentIconColour);
        body.addView(SetBlocks.para(this, "The new icon shows on your home screen after you leave Kynthos."),
                KynthosUi.matchWidth());

        SetBlocks.show(this, "Colours and icon", body);
    }

    private void coloursCard(LinearLayout body, String chosenKey) {
        LinearLayout card = SetBlocks.group(this, body, "Colours");
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(0, KynthosBlocks.cqw(this, 2f), 0, KynthosBlocks.cqw(this, 2.5f));

        int gap = KynthosBlocks.cqw(this, 2f);
        int swatchHeight = KynthosUi.dp(this, 48);
        int framePad = KynthosUi.dp(this, 3);
        float radiusPx = KynthosUi.dp(this, 10);
        int minTouch = KynthosUi.dp(this, 48);

        for (int rowStart = 0; rowStart < PhoneTheme.PALETTES.length; rowStart += 4) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 4; col++) {
                int idx = rowStart + col;
                if (idx >= PhoneTheme.PALETTES.length) {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, 1, 1f);
                    if (col > 0) sp.setMarginStart(gap);
                    row.addView(spacer, sp);
                    continue;
                }
                KynthosPalettes.Palette p = PhoneTheme.PALETTES[idx];
                boolean chosen = p.key.equals(chosenKey);

                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setMinimumWidth(minTouch);
                cell.setMinimumHeight(minTouch);
                cell.setContentDescription(p.name);
                cell.setSelected(chosen);
                KynthosViews.focusable(cell);
                cell.setOnClickListener(v -> {
                    if (!p.key.equals(PhoneTheme.palette(this).key)) {
                        PhoneTheme.choosePalette(this, p.key);
                    }
                });

                FrameLayout frame = new FrameLayout(this);
                frame.setPadding(framePad, framePad, framePad, framePad);
                if (chosen) {
                    frame.setBackground(outline(radiusPx + framePad));
                }
                View swatch = new View(this);
                swatch.setBackground(new KynthosScene.Swatch(p, radiusPx));
                frame.addView(swatch, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, swatchHeight));
                cell.addView(frame, KynthosUi.matchWidth());

                TextView label = KynthosBlocks.text(this, p.name, 2.8f,
                        chosen ? KynthosUi.TEXT : KynthosUi.MUTED,
                        chosen ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR);
                label.setGravity(Gravity.CENTER_HORIZONTAL);
                label.setMaxLines(2);
                label.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
                lp.topMargin = KynthosBlocks.cqw(this, 1.2f);
                cell.addView(label, lp);

                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col > 0) cp.setMarginStart(gap);
                row.addView(cell, cp);
            }
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            if (rowStart > 0) rp.topMargin = KynthosBlocks.cqw(this, 2.8f);
            grid.addView(row, rp);
        }
        card.addView(grid, KynthosUi.matchWidth());
    }

    private void iconCard(LinearLayout body, String themePaletteKey, String currentDesign, String currentIconColour) {
        LinearLayout card = SetBlocks.group(this, body, "App icon");
        boolean pickOne = !currentIconColour.isEmpty();
        int minTouch = KynthosUi.dp(this, 48);

        LinearLayout seg = KynthosBlocks.seg(this, new String[]{"Follow the colours", "Pick one"}, pickOne ? 1 : 0, i -> {
            if (i == 0 && pickOne) {
                KynthosLook.chooseIcon(this, currentDesign, "");
                render();
            } else if (i == 1 && !pickOne) {
                KynthosLook.chooseIcon(this, currentDesign, themePaletteKey);
                render();
            }
        });
        for (int i = 0; i < seg.getChildCount(); i++) {
            seg.getChildAt(i).setMinimumHeight(minTouch);
        }
        LinearLayout.LayoutParams segLp = KynthosUi.wrap();
        segLp.topMargin = KynthosBlocks.cqw(this, 2f);
        card.addView(seg, segLp);

        String previewPaletteKey = pickOne ? currentIconColour : themePaletteKey;
        LinearLayout designsRow = new LinearLayout(this);
        designsRow.setOrientation(LinearLayout.HORIZONTAL);
        designsRow.setPadding(0, KynthosBlocks.cqw(this, 3f), 0, KynthosBlocks.cqw(this, pickOne ? 1.5f : 2.5f));

        int gap = KynthosBlocks.cqw(this, 1.8f);
        int iconPx = KynthosUi.dp(this, 56);
        int framePad = KynthosUi.dp(this, 3);
        float iconRadius = KynthosUi.dp(this, 14);

        for (int i = 0; i < DESIGN_KEYS.length; i++) {
            String key = DESIGN_KEYS[i];
            String name = DESIGN_NAMES[i];
            boolean chosen = key.equals(currentDesign);

            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setMinimumWidth(minTouch);
            cell.setMinimumHeight(minTouch);
            cell.setContentDescription(name);
            cell.setSelected(chosen);
            KynthosViews.focusable(cell);
            cell.setOnClickListener(v -> {
                if (!key.equals(currentDesign)) {
                    KynthosLook.chooseIcon(this, key, currentIconColour);
                    render();
                }
            });

            FrameLayout frame = new FrameLayout(this);
            frame.setPadding(framePad, framePad, framePad, framePad);
            if (chosen) {
                frame.setBackground(outline(iconRadius + framePad));
            }
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int resId = resolveIconMipmap(previewPaletteKey, key);
            if (resId != 0) {
                img.setImageResource(resId);
            }
            frame.addView(img, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
            cell.addView(frame, KynthosUi.wrap());

            TextView label = KynthosBlocks.text(this, name, 2.8f,
                    chosen ? KynthosUi.TEXT : KynthosUi.MUTED,
                    chosen ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR);
            label.setGravity(Gravity.CENTER_HORIZONTAL);
            label.setMaxLines(2);
            label.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            lp.topMargin = KynthosBlocks.cqw(this, 1.2f);
            cell.addView(label, lp);

            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) cp.setMarginStart(gap);
            designsRow.addView(cell, cp);
        }
        card.addView(designsRow, KynthosUi.matchWidth());

        if (pickOne) {
            LinearLayout colourRow = new LinearLayout(this);
            colourRow.setOrientation(LinearLayout.HORIZONTAL);
            colourRow.setGravity(Gravity.CENTER_VERTICAL);
            int dotSize = KynthosUi.dp(this, 32);

            for (int i = 0; i < PhoneTheme.PALETTES.length; i++) {
                KynthosPalettes.Palette p = PhoneTheme.PALETTES[i];
                boolean chosen = p.key.equals(currentIconColour);

                FrameLayout item = new FrameLayout(this);
                item.setMinimumWidth(minTouch);
                item.setMinimumHeight(minTouch);
                item.setContentDescription(p.name);
                item.setSelected(chosen);
                KynthosViews.focusable(item);
                item.setOnClickListener(v -> {
                    if (!p.key.equals(currentIconColour)) {
                        KynthosLook.chooseIcon(this, currentDesign, p.key);
                        render();
                    }
                });

                View ring = new View(this);
                if (chosen) {
                    ring.setBackground(outline(KynthosUi.dp(this, 20)));
                }
                int ringSize = KynthosUi.dp(this, 40);
                item.addView(ring, new FrameLayout.LayoutParams(ringSize, ringSize, Gravity.CENTER));

                View dot = new View(this);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(p.accent);
                d.setStroke(Math.max(1, KynthosUi.dp(this, 1)), KynthosBlocks.LINE);
                dot.setBackground(d);
                item.addView(dot, new FrameLayout.LayoutParams(dotSize, dotSize, Gravity.CENTER));

                colourRow.addView(item, new LinearLayout.LayoutParams(minTouch, minTouch));
            }

            HorizontalScrollView scroll = new HorizontalScrollView(this);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.setPadding(0, KynthosBlocks.cqw(this, 1f), 0, KynthosBlocks.cqw(this, 2f));
            scroll.addView(colourRow, KynthosUi.wrap());
            card.addView(scroll, KynthosUi.matchWidth());
        }
    }

    private GradientDrawable outline(float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.TRANSPARENT);
        d.setStroke(KynthosUi.dp(this, 2), KynthosUi.ACCENT);
        d.setCornerRadius(radiusPx);
        return d;
    }

    private int resolveIconMipmap(String paletteKey, String design) {
        String e = KynthosPalettes.iconKey(false, paletteKey).toLowerCase(Locale.US);
        String suffix = "pad".equals(design) ? "" : "_" + design;
        int id = getResources().getIdentifier("ic_kynthos_" + e + suffix, "mipmap", getPackageName());
        if (id == 0) {
            id = getResources().getIdentifier("ic_kynthos_" + e, "mipmap", getPackageName());
        }
        return id;
    }
}
