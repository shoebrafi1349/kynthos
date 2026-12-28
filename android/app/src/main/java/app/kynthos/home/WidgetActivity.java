package app.kynthos.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Invisible step between a widget tap and the stream: wakes a sleeping PC, sets
 * Apollo up when the shape differs from the game's saved one, asks where to
 * play, or opens the game's sheet in Kynthos.
 */
public class WidgetActivity extends Activity {
    static final String EXTRA_MODE = "app.kynthos.home.widget.MODE";
    static final String EXTRA_GAME_KEY = "app.kynthos.home.widget.GAME_KEY";
    static final String EXTRA_APP_UUID = "app.kynthos.home.widget.APP_UUID";
    static final String EXTRA_TITLE = "app.kynthos.home.widget.TITLE";
    static final String EXTRA_SAVED_SHAPE = "app.kynthos.home.widget.SAVED_SHAPE";
    static final String EXTRA_ORIENTATION = "app.kynthos.home.widget.ORIENTATION";

    static final String MODE_PLAY = "play";
    static final String MODE_ASK = "ask";
    static final String MODE_OPEN = "open";
    static final String MODE_DESKTOP = "desktop";
    static final String MODE_TV = "tv";

    private PhoneWake wake;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // In-use PC on purpose: the widget launcher has no PC of its own to choose, so it follows the PC in use (KynthosPcs.inUse).
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            startActivity(new Intent(this, PairActivity.class));
            finish();
            return;
        }
        KynthosApi api = new KynthosApi(config);
        Intent in = getIntent();
        String mode = in.getStringExtra(EXTRA_MODE);
        PhoneTheme.ensure(this);
        if (MODE_DESKTOP.equals(mode)) {
            awake(config, () -> withHost(api, host -> {
                startActivity(KynthosLaunch.intent(this, host, null, KynthosLaunch.PORTRAIT_DESKTOP, "portrait"));
                finish();
            }));
            return;
        }

        KynthosApi.LibraryEntry game = new KynthosApi.LibraryEntry();
        game.game_key = in.getStringExtra(EXTRA_GAME_KEY);
        game.apollo_uuid = in.getStringExtra(EXTRA_APP_UUID);
        game.title = in.getStringExtra(EXTRA_TITLE);
        game.orientation = in.getStringExtra(EXTRA_SAVED_SHAPE);

        if (MODE_OPEN.equals(mode)) {
            open(game);
        } else if (MODE_ASK.equals(mode)) {
            ask(config, api, game);
        } else if (MODE_TV.equals(mode)) {
            awake(config, () -> onTv(game));
        } else {
            String shape = in.getStringExtra(EXTRA_ORIENTATION);
            awake(config, () -> play(api, game, shape == null ? game.orientation : shape));
        }
    }

    private void open(KynthosApi.LibraryEntry game) {
        // The game's page, with the Play tab under it for Back.
        startActivities(new Intent[]{
                new Intent(this, KynthosActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PhoneGameActivity.intent(this, game.game_key)});
        finish();
    }

    /** "Play X where?": this phone, the TV once one is connected, or the game's page. */
    private void ask(KynthosConfig config, KynthosApi api, KynthosApi.LibraryEntry game) {
        List<String> choices = new ArrayList<>();
        choices.add("This phone");
        if (TvPaired.isPaired(this)) choices.add("TV");
        choices.add("Open the page");
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Play " + KynthosText.cleanTitle(game.title) + " where?")
                .setItems(choices.toArray(new String[0]), (d, which) -> {
                    String choice = choices.get(which);
                    if ("TV".equals(choice)) awake(config, () -> onTv(game));
                    else if ("This phone".equals(choice)) awake(config, () -> play(api, game, "landscape"));
                    else open(game);
                })
                .setOnCancelListener(d -> finish())
                .show();
    }

    private void onTv(KynthosApi.LibraryEntry game) {
        if (!TvPaired.isPaired(this)) {
            Toast.makeText(this, "No TV is connected to Kynthos yet", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        String data = StreamHandoff.startData(game.apollo_uuid, game.title, StreamHandoff.REASON_PLAY,
                PlayOnTvFlow.phoneName(this));
        if (data == null) {
            Toast.makeText(this, "That game cannot be sent to the TV", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        TvEvents.send(this, StreamHandoff.STREAM_START, data, () -> {
            PlayOnTv.mark(game.apollo_uuid, game.title);
            Toast.makeText(this, "Starting on the TV", Toast.LENGTH_SHORT).show();
            finish();
        }, words -> {
            Toast.makeText(this, "Could not reach the TV. " + words, Toast.LENGTH_LONG).show();
            finish();
        });
    }

    /** Runs `then` once the PC answers, waking it first when it sleeps and can be woken. */
    private void awake(KynthosConfig config, Runnable then) {
        new Thread(() -> {
            boolean up = true;
            try {
                KynthosApi.quick(config).status();
            } catch (Exception e) {
                up = !KynthosWake.canWake(this);
            }
            boolean ready = up;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (ready) {
                    then.run();
                } else {
                    wake = new PhoneWake(this, config);
                    wake.start(then);
                }
            });
        }).start();
    }

    @Override
    public void onBackPressed() {
        if (wake != null) wake.onBack();
        finish();
    }

    @Override
    protected void onDestroy() {
        if (wake != null) wake.cancel();
        super.onDestroy();
    }

    private interface HostReady {
        void run(String hostUuid);
    }

    /** The PC's Apollo uuid, from the widgets' cache or asked for once. */
    private void withHost(KynthosApi api, HostReady then) {
        String cached = Widgets.hostUuid(this);
        if (!cached.isEmpty()) {
            then.run(cached);
            return;
        }
        new Thread(() -> {
            try {
                String uuid = api.status().host_uuid;
                Widgets.rememberHost(this, uuid);
                runOnUiThread(() -> then.run(uuid));
            } catch (Exception e) {
                runOnUiThread(() -> {
                    Toast.makeText(this, "The PC is not reachable", Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        }).start();
    }

    /** A different shape from the saved one is a one-off launch: Apollo is set up first. */
    private void play(KynthosApi api, KynthosApi.LibraryEntry game, String orientation) {
        boolean oneOff = !orientation.equals(game.orientation == null ? "landscape" : game.orientation);
        withHost(api, host -> new Thread(() -> {
            if (oneOff) {
                try {
                    api.launchOrientation(game.apollo_uuid, orientation);
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        Toast.makeText(this, "Could not set up " + orientation + ". " + KynthosText.failureWords(e), Toast.LENGTH_LONG).show();
                        finish();
                    });
                    return;
                }
            }
            runOnUiThread(() -> {
                startActivity(KynthosLaunch.intent(this, host, game.apollo_uuid, game.title, orientation));
                finish();
            });
        }).start());
    }
}
