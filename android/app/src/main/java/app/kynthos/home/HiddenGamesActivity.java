package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;

/**
 * Settings, Hidden games (round 57 prototype, `hiddenlist`): the games hidden from this library, each with a Show
 * button. "Hide from my games" on a game's page says they come back here. The list is the PC's; a PC
 * without the route (404) says so in one line.
 */
public class HiddenGamesActivity extends Activity {
    private KynthosApi api;
    private LinearLayout body;
    private TextView note;
    private LinearLayout list;

    static void open(Activity a) {
        a.startActivity(new Intent(a, HiddenGamesActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        KynthosConfig config = KynthosConfig.load(this);
        api = config == null ? null : new KynthosApi(config);
        body = SetBlocks.body(this);
        note = SetBlocks.para(this, "Games you hid from your library. Show brings one back. Nothing was uninstalled.");
        body.addView(note, KynthosUi.matchWidth());
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        body.addView(list, KynthosUi.matchWidth());
        SetBlocks.show(this, "Hidden games", body);
        load();
    }

    private void load() {
        if (api == null) {
            note.setText("Pair with a PC first.");
            return;
        }
        KynthosTasks.<Map<String, String>>run(this, () -> {
            try {
                return HiddenGames.fromPc(api.hiddenGames());
            } catch (Exception e) {
                if (HiddenGames.isUnsupported(e)) return null;
                throw e;
            }
        }, found -> {
            if (found == null) {
                note.setText("Update Kynthos on the PC to see hidden games here.");
                return;
            }
            render(found);
        });
    }

    private void render(Map<String, String> hidden) {
        list.removeAllViews();
        if (hidden.isEmpty()) {
            note.setText("Nothing hidden. Games you hide from your library show up here.");
            return;
        }
        LinearLayout rows = KynthosBlocks.rows(this);
        for (Map.Entry<String, String> e : hidden.entrySet()) {
            TextView show = KynthosBlocks.value(this, "Show");
            show.setTextColor(KynthosUi.ACCENT);
            KynthosBlocks.row(this, rows, KynthosText.cleanTitle(e.getValue()), null, show).setOnClickListener(v -> showAgain(e.getKey(), e.getValue()));
        }
        list.addView(rows, KynthosUi.matchWidth());
    }

    private void showAgain(String key, String title) {
        KynthosTasks.<Boolean>run(this, () -> api.unhideGame(key), done -> {
            if (!done) {
                KynthosTasks.toast(this, KynthosText.cleanTitle(title) + " could not be shown again");
                return;
            }
            HiddenGames.unhide(this, key);
            KynthosTasks.toast(this, KynthosText.cleanTitle(title) + " is back in your games");
            load();
        });
    }
}
