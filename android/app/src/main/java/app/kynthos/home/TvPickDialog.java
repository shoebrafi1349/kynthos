package app.kynthos.home;

import android.widget.ImageView;

import java.util.List;
import java.util.Random;

/**
 * The TV's "Pick for me" (round 126), on the TV pop-up card: Up and Down move, OK chooses, Back closes. No Menu key
 * is needed.
 */
final class TvPickDialog {
    private final HomeHost host;
    private final KynthosApi.History history;
    private final String runningUuid;
    private final Random random = new Random();
    private List<KynthosApi.LibraryCollection> collections;
    private PickLogic.Time time = PickLogic.Time.HOUR;
    private boolean together;
    private PickLogic.Round round;

    private TvPickDialog(HomeHost host, KynthosApi.History history, String runningUuid) {
        this.host = host;
        this.history = history;
        this.runningUuid = runningUuid;
    }

    static void open(HomeHost host, KynthosApi.History history, String runningUuid) {
        TvPickDialog d = new TvPickDialog(host, history, runningUuid);
        // Only Together needs the collections; they are asked for now so they are there by then.
        KynthosTasks.runQuiet(host.activity(), () -> host.api().optional().collections(), c -> d.collections = c, () -> {});
        d.ask();
    }

    private void ask() {
        PickLogic.Time[] times = PickLogic.Time.values();
        String[] labels = new String[times.length + 1];
        for (int i = 0; i < times.length; i++) labels[i] = times[i].label;
        labels[times.length] = together ? "Playing: Together (change)" : "Playing: Alone (change)";
        TvDialog.pick(host.activity(), "Pick for me", "How long do you have?",
                "Kynthos picks one game from your PC and tells you why.", labels, "Close", i -> {
                    if (i == times.length) {
                        together = !together;
                        ask();
                        return;
                    }
                    time = times[i];
                    round = new PickLogic.Round(PickLogic.playable(host.games(), null), history, collections,
                            runningUuid, time, together, System.currentTimeMillis(), random);
                    answer(round.next());
                }, () -> {});
    }

    private void answer(PickLogic.Pick pick) {
        if (pick == null) {
            end(round.size() == 0 ? "No game is ready to play" : "That was every one",
                    round.size() == 0 ? "Look at your games to see why." : "You have seen every pick.", round.size() > 0);
            return;
        }
        KynthosApi.LibraryEntry game = pick.game;
        String about = pick.reason;
        if (round.togetherUnknown) about += " Put two-player games in a Co-op collection on your PC.";
        if (!host.pcOnline()) about += " Your PC is asleep. Play wakes it first.";
        String play = game.apollo_uuid.equals(runningUuid) ? "Resume" : host.pcOnline() ? "Play" : "Wake and play";
        ImageView cover = new ImageView(host.activity());
        cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int w = host.ui().cq(9f);
        KynthosImages.load(host.activity(), host.api(), KynthosApi.artPath(game.game_key, "portrait", w), cover, w);
        TvDialog.pick(host.activity(), time.label + " · " + (together ? "Together" : "Alone"),
                KynthosLaunch.cleanName(game), about, cover, w, PlayTiles.coverHeight(w),
                new String[]{play, "Another one"}, "Close", i -> {
                    if (i == 0) {
                        host.play(game);
                    } else if (round.skip()) {
                        end("Still not feeling it?", "You skipped three picks. Look through your games instead.", true);
                    } else {
                        answer(round.next());
                    }
                }, () -> {});
    }

    private void end(String title, String about, boolean again) {
        String[] labels = again ? new String[]{"Just show me the list", "Pick again"} : new String[]{"Just show me the list"};
        TvDialog.pick(host.activity(), "Pick for me", title, about, labels, "Close", i -> {
            if (i == 1) ask();
        }, () -> {});
    }
}
