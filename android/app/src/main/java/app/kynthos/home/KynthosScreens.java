package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.widget.LinearLayout;

/** The frame shared by the phone's screens: edge to edge, the theme's page, the tabs at the bottom. */
final class KynthosScreens {
    private KynthosScreens() {}

    /** A vertical page in the theme, clear of the status bar; the nav bar pads itself for the gesture line. */
    static LinearLayout page(Activity a) {
        a.getWindow().setStatusBarColor(PhoneTheme.look() ? android.graphics.Color.TRANSPARENT : KynthosUi.PAGE);
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(a.getWindow(), false);
        a.getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) a.getWindow().setNavigationBarContrastEnforced(false);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        KynthosBlocks.page(root);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            int top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top;
            v.setPadding(0, top, 0, 0);
            return insets;
        });
        return root;
    }

    /** The four tabs; on a screen the ⋮ menu opened, none is chosen and a tap goes back to that tab. */
    static NavBar navBar(Activity a, int selected) {
        NavBar bar = new NavBar(a, i -> {
            a.startActivity(new Intent(a, KynthosActivity.class)
                    .putExtra(KynthosActivity.EXTRA_TAB, NavBar.SLOT_TAB[i])
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            a.finish();
        });
        bar.setSelected(selected);
        return bar;
    }
}
