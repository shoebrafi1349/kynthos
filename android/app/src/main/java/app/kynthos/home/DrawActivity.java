package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * The full drawing board on the normal phone (pen, eraser, size, Save). Open it from the ⋮ menu's
 * "Draw on TV" row with {@link #open}.
 */
public class DrawActivity extends Activity {
    private DrawPanel panel;

    static void open(Context c) {
        c.startActivity(new Intent(c, DrawActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        panel = new DrawPanel(this, true);
        setContentView(SubPage.wrap(this, "Draw on TV", panel.build(), true));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == DrawPanel.PICK_PHOTO && resultCode == RESULT_OK && data != null && panel != null) {
            panel.onPhotoPicked(data.getData());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (panel != null) panel.onPause();
    }
}
