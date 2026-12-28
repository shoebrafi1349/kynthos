package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * "Send to PC" in Android's share sheet: photos, videos, documents, or text
 * and links, into the PC's shared folder (its location comes from the PC). It closes at once; a
 * notification follows the transfer.
 */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            Toast.makeText(this, "Pair Kynthos with your PC first", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, PairActivity.class));
            finish();
            return;
        }
        Intent in = getIntent();
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(in.getAction())) {
            Uri one = stream(in);
            if (one != null) uris.add(one);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<? extends Parcelable> many = Build.VERSION.SDK_INT >= 33
                    ? in.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class)
                    : in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) {
                for (Parcelable p : many) {
                    if (p instanceof Uri) uris.add((Uri) p);
                }
            }
        }
        CharSequence text = in.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String sharedText = uris.isEmpty() && text != null && text.length() > 0 ? text.toString() : null;
        if (uris.isEmpty() && sharedText == null) {
            Toast.makeText(this, "Nothing to send", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        int count = uris.size() + (sharedText == null ? 0 : 1);
        Toast.makeText(this, count == 1 ? "Sending to the PC..." : "Sending " + count + " items to the PC...", Toast.LENGTH_SHORT).show();
        // Invisible until done: Android may stop letting Kynthos read the shared
        // files once this screen closes. The notification shows the progress.
        KynthosFiles.send(this, new KynthosApi(config), uris, sharedText, (ok, failed, error) -> {
            if (failed > 0) {
                Toast.makeText(getApplicationContext(), "Not sent: " + error, Toast.LENGTH_LONG).show();
            }
            finish();
        });
        moveTaskToBack(true);
    }

    @SuppressWarnings("deprecation")
    private static Uri stream(Intent in) {
        return Build.VERSION.SDK_INT >= 33 ? in.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class) : in.getParcelableExtra(Intent.EXTRA_STREAM);
    }
}
