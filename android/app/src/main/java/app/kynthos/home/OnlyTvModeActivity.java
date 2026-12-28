package app.kynthos.home;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;

/**
 * Settings, Only TV mode (round 57 prototype, SCREENS.onlytv): one switch and one paragraph. Switching on asks once in a
 * sheet; switching off needs nothing. Named OnlyTv... so the Only TV guard lets it stay on screen while the mode is on.
 */
public class OnlyTvModeActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        LinearLayout body = SetBlocks.body(this);
        LinearLayout rows = KynthosBlocks.rows(this);
        SetBlocks.toggleRow(this, rows, "Show only the TV", OnlyTv.isOn(this), this::changed);
        body.addView(rows, KynthosUi.matchWidth());
        body.addView(SetBlocks.para(this, "For a family member's phone: it becomes just the TV remote, typing, photos and drawing. "
                + "No games, no PC controls."), KynthosUi.matchWidth());
        SetBlocks.show(this, "Only TV mode", body);
    }

    private void changed(boolean on) {
        if (!on) {
            OnlyTv.disable(this);
            return;
        }
        boolean[] confirmed = {false};
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.confirm(this, "Show only the TV?",
                "This phone will show just the TV remote and TV apps. PC and game screens are hidden. You can turn this off here at any time.",
                "Cancel", "Show only TV", () -> {
                    confirmed[0] = true;
                    OnlyTv.enable(this);
                });
        d.setOnDismissListener(x -> {
            if (!confirmed[0] && !isFinishing()) recreate();
        });
        d.show();
    }
}
