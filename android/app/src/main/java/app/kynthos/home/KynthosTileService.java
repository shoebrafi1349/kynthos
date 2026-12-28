package app.kynthos.home;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile: shows what is streaming or downloading on the PC, and
 * opens Kynthos when tapped. Refreshed each time the shade is opened.
 */
@TargetApi(Build.VERSION_CODES.N)
public class KynthosTileService extends TileService {
    @Override
    public void onStartListening() {
        Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        // In-use PC on purpose: the Quick Settings tile has no PC of its own to choose, so it follows the PC in use (KynthosPcs.inUse).
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            show(tile, Tile.STATE_INACTIVE, "Not paired");
            return;
        }
        KynthosApi api = KynthosApi.quick(config);
        new Thread(() -> {
            String line;
            int state = Tile.STATE_ACTIVE;
            try {
                KynthosApi.CurrentSession s = api.session();
                KynthosApi.Health h = api.health();
                if (s != null) {
                    line = "Streaming " + s.app_name;
                } else if (h.downloading > 0) {
                    line = h.downloading + " downloading";
                } else if (h.installing > 0) {
                    line = h.installing + " installing";
                } else {
                    line = "PC idle";
                    state = Tile.STATE_INACTIVE;
                }
            } catch (Exception e) {
                line = "PC unreachable";
                state = Tile.STATE_UNAVAILABLE;
            }
            String text = line;
            int finalState = state;
            new android.os.Handler(getMainLooper()).post(() -> show(tile, finalState, text));
        }, "kynthos-tile").start();
    }

    private void show(Tile tile, int state, String subtitle) {
        tile.setLabel("Kynthos");
        tile.setState(state);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.setSubtitle(subtitle);
        } else {
            tile.setLabel("Kynthos: " + subtitle);
        }
        tile.updateTile();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onClick() {
        Intent open = new Intent(this, KynthosActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        } else {
            startActivityAndCollapse(open);
        }
    }
}
