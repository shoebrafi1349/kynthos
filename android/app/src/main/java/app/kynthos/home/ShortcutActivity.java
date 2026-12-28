package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Exported entry for launcher shortcuts (the launcher starts them from its own
 * process). Passes on only a tab number, so nothing outside Kynthos can drive
 * KynthosActivity with anything else.
 */
public class ShortcutActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int tab = getIntent() == null ? 0 : getIntent().getIntExtra(KynthosActivity.EXTRA_TAB, 0);
        startActivity(new Intent(this, KynthosActivity.class)
                .putExtra(KynthosActivity.EXTRA_TAB, Math.max(0, Math.min(4, tab)))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
        finish();
    }
}
