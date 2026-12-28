package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.util.List;

/**
 * kynthos:// links, from the TV's home-screen rows and the TV's QR code:
 * <ul>
 *   <li>kynthos://home opens Kynthos</li>
 *   <li>kynthos://play?uuid=... streams a library game on the TV, in landscape</li>
 *   <li>kynthos://send?href=... shows the send-to-phone page (on the TV)</li>
 *   <li>kynthos://tv/wall opens the Wall Studio (the TV shows a QR code for it)</li>
 * </ul>
 * Anyone can send these links, so only games already in the library are launched.
 */
public class LinkActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        Uri link = getIntent() == null ? null : getIntent().getData();
        KynthosConfig config = KynthosConfig.load(this);
        if (link == null || !"kynthos".equals(link.getScheme())) {
            finish();
            return;
        }
        if (config == null) {
            startActivity(new Intent(this, PairActivity.class));
            finish();
            return;
        }
        String host = link.getHost() == null ? "" : link.getHost();
        switch (host) {
            case "tv":
                if ("/wall".equals(link.getPath())) PhoneHooks.open(this, PhoneHooks.WALL_STUDIO, "Wall Studio");
                else startActivity(new Intent(this, KynthosActivity.class));
                finish();
                break;
            case "send": // the October TV send page is gone (round 54)
                finish();
                break;
            case "play":
                play(new KynthosApi(config), link.getQueryParameter("uuid"));
                break;
            default:
                startActivity(new Intent(this, KynthosActivity.class));
                finish();
                break;
        }
    }

    private void play(KynthosApi api, String uuid) {
        new Thread(() -> {
            try {
                List<KynthosApi.LibraryEntry> library = api.library();
                String host = api.status().host_uuid;
                for (KynthosApi.LibraryEntry g : library) {
                    if (g.apollo_uuid != null && g.apollo_uuid.equals(uuid)) {
                        runOnUiThread(() -> {
                            KynthosLaunch.launch(this, api, host, g, "landscape", !"landscape".equals(g.orientation));
                            finishSoon();
                        });
                        return;
                    }
                }
                runOnUiThread(() -> {
                    Toast.makeText(this, "That game is no longer in the library", Toast.LENGTH_LONG).show();
                    finish();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    Toast.makeText(this, "The PC is not reachable", Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        }).start();
    }

    /** KynthosLaunch starts the stream from a worker thread; give it a moment before closing. */
    private void finishSoon() {
        getWindow().getDecorView().postDelayed(this::finish, 4000);
    }
}
