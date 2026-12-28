package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * Wallpaper (round 57 prototype): five rows (Hour lamp, Game art, Colour wash, Random palette, A photo) with a check
 * on the chosen one, Dim as 0 / 25 / 50 %, "Apply to the TV" and one explanatory line. Colour wash opens a sheet of
 * the named palettes; A photo opens the picker. The sending logic is {@link WallpaperSend}.
 */
public final class WallpaperScreen implements OnlyTvScreen {
    private static final int REQUEST_PICK_PHOTO = 2405;
    private static final float[] DIMS = {0f, 0.25f, 0.5f};
    private static final String[] DIM_LABELS = {"0%", "25%", "50%"};
    private static final String[] ROWS = {"Hour lamp", "Game art", "Colour wash", "Random palette", "A photo", "Mountain"};

    private Activity activity;
    private String selectedType;
    private String selectedPalette;
    private String washName;
    private float currentDim;
    private float currentBlur;
    private byte[] chosenPhotoJpeg;
    private TextView[] checks;
    private TextView applyButton;

    @Override
    public View build(Activity a, TvRemote tv) {
        this.activity = a;
        WallpaperStore.Choice saved = WallpaperStore.load(a);
        selectedType = saved.type;
        selectedPalette = saved.palette;
        currentDim = saved.dim;
        currentBlur = saved.blur;
        washName = saved.isFixedWash() ? saved.palette : WashLogic.PALETTE_NAMES.get(0);

        LinearLayout body = SubPage.body(a);
        LinearLayout rows = KynthosBlocks.rows(a);
        checks = new TextView[ROWS.length];
        for (int i = 0; i < ROWS.length; i++) {
            int index = i;
            checks[i] = KynthosBlocks.value(a, "");
            KynthosBlocks.row(a, rows, ROWS[i], null, checks[i]).setOnClickListener(v -> choose(index));
        }
        int dimIndex = 0;
        for (int i = 1; i < DIMS.length; i++) if (Math.abs(DIMS[i] - currentDim) < Math.abs(DIMS[dimIndex] - currentDim)) dimIndex = i;
        KynthosBlocks.row(a, rows, "Dim", null, KynthosBlocks.seg(a, DIM_LABELS, dimIndex, i -> currentDim = DIMS[i]));
        body.addView(rows, KynthosUi.matchWidth());
        applyButton = KynthosBlocks.button(a, "Apply to the TV", true);
        applyButton.setOnClickListener(v -> applyToTv());
        body.addView(applyButton, SubPage.top(a, 2.6f));
        TextView para = SubPage.para(a, "The Family home's backdrop. Hour lamp follows the time of day (round 53).");
        body.addView(para, SubPage.top(a, 2));
        paintChecks();
        return body;
    }

    private int chosenIndex() {
        if (WallpaperStore.TYPE_GAME.equals(selectedType)) return 1;
        if (WallpaperStore.TYPE_PHOTO.equals(selectedType)) return 4;
        if (WallpaperStore.TYPE_MOUNTAIN.equals(selectedType)) return 5;
        if (selectedPalette == null) return 3;
        return WallpaperLogic.HOUR_LAMP.equals(selectedPalette) ? 0 : 2;
    }

    private void paintChecks() {
        int on = chosenIndex();
        for (int i = 0; i < checks.length; i++) {
            checks[i].setText(i != on ? "" : i == 2 ? cap(washName) + " ✓" : "✓");
        }
    }

    private static String cap(String s) {
        return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private void choose(int index) {
        switch (index) {
            case 0:
                selectedType = WallpaperStore.TYPE_WASH;
                selectedPalette = WallpaperLogic.HOUR_LAMP;
                break;
            case 1:
                selectedType = WallpaperStore.TYPE_GAME;
                break;
            case 2:
                paletteSheet();
                return;
            case 3:
                selectedType = WallpaperStore.TYPE_WASH;
                selectedPalette = null;
                break;
            case 5:
                selectedType = WallpaperStore.TYPE_MOUNTAIN;
                break;
            default:
                if (chosenPhotoJpeg == null || chosenIndex() == 4) {
                    launchPhotoPicker();
                    return;
                }
                selectedType = WallpaperStore.TYPE_PHOTO;
                break;
        }
        paintChecks();
    }

    /** The named palettes as rows with a colour swatch; picking one makes it the Colour wash. */
    private void paletteSheet() {
        LinearLayout body = new LinearLayout(activity);
        BottomSheetDialog d = KynthosBlocks.sheet(activity, body);
        body.addView(KynthosBlocks.text(activity, "Colour wash", 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        LinearLayout rows = KynthosBlocks.rows(activity);
        for (String name : WashLogic.PALETTE_NAMES) {
            int sw = KynthosBlocks.cqw(activity, 14);
            int sh = KynthosBlocks.cqw(activity, 7);
            View swatch = new View(activity) {
                @Override
                protected void onMeasure(int w, int h) {
                    setMeasuredDimension(sw, sh);
                }
            };
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, WashLogic.palette(name).colors());
            g.setCornerRadius(KynthosBlocks.cqw(activity, 2));
            swatch.setBackground(g);
            KynthosBlocks.row(activity, rows, cap(name), null, swatch).setOnClickListener(v -> {
                selectedType = WallpaperStore.TYPE_WASH;
                selectedPalette = name;
                washName = name;
                paintChecks();
                d.dismiss();
            });
        }
        LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
        rp.topMargin = KynthosBlocks.cqw(activity, 3);
        body.addView(rows, rp);
        d.show();
    }

    private void launchPhotoPicker() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            activity.startActivityForResult(Intent.createChooser(intent, "Select TV Wallpaper Photo"), REQUEST_PICK_PHOTO);
        } catch (Exception e) {
            KynthosTasks.toast(activity, "Could not open photo picker.");
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_PICK_PHOTO && resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            KynthosTasks.runQuietWith(activity, () -> WallpaperSend.preparePhotoFromUri(activity, uri), jpeg -> {
                if (jpeg != null) {
                    chosenPhotoJpeg = jpeg;
                    selectedType = WallpaperStore.TYPE_PHOTO;
                    paintChecks();
                } else {
                    KynthosTasks.toast(activity, "Could not load the chosen photo.");
                }
            }, err -> KynthosTasks.toast(activity, "Failed to read image."));
        }
    }

    private void applyToTv() {
        applyButton.setEnabled(false);
        Runnable onOk = () -> {
            applyButton.setEnabled(true);
            KynthosBlocks.toast(activity, "Wallpaper applied to the TV");
        };
        java.util.function.Consumer<String> onFail = msg -> {
            applyButton.setEnabled(true);
            KynthosBlocks.toast(activity, msg != null ? msg : "Failed to apply wallpaper.");
        };
        if (WallpaperStore.TYPE_WASH.equals(selectedType)) {
            WallpaperSend.sendWash(activity, selectedPalette, currentDim, currentBlur, onOk, onFail);
        } else if (WallpaperStore.TYPE_PHOTO.equals(selectedType)) {
            if (chosenPhotoJpeg == null) {
                applyButton.setEnabled(true);
                KynthosBlocks.toast(activity, "Pick a photo first");
                return;
            }
            WallpaperSend.sendPhoto(activity, chosenPhotoJpeg, currentDim, currentBlur, onOk, onFail);
        } else if (WallpaperStore.TYPE_MOUNTAIN.equals(selectedType)) {
            WallpaperSend.sendMountain(activity, currentDim, onOk, onFail);
        } else {
            WallpaperSend.sendGameArt(activity, currentDim, onOk, onFail);
        }
    }
}
