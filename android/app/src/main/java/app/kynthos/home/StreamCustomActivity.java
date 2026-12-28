package app.kynthos.home;

import android.app.Activity;
import android.os.Bundle;

/**
 * Folded into {@link StreamQualityActivity} profile editing; kept only as a clean redirect
 * if launched directly.
 */
public class StreamCustomActivity extends Activity {
    static void open(Activity a, StreamPlan.Network n, StreamPlan.Preset before) {
        StreamQualityActivity.open(a);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StreamQualityActivity.open(this);
        finish();
    }
}
