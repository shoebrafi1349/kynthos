package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.List;
import java.util.Random;

/** The phone's "Pick for me" sheet (round 126): how long, one answer with its reason, Play or another one. */
final class PickSheet {
    /** What the Play tab knows and does; asked each time the sheet draws, so it follows the PC. */
    interface Host {
        List<KynthosApi.LibraryEntry> games();

        /** Null when the PC's history is not known. */
        KynthosApi.History history();

        List<KynthosApi.LibraryCollection> collections();

        String runningUuid();

        boolean pcAnswered();

        boolean canWake();

        KynthosApi apiFor(KynthosApi.LibraryEntry game);

        void play(KynthosApi.LibraryEntry game);

        void playOnTv(KynthosApi.LibraryEntry game);

        void showList();
    }

    private static final int COVER_DP = 96;

    private final Activity a;
    private final Host host;
    private final BottomSheetDialog dialog;
    private final LinearLayout content;
    private final Random random = new Random();
    private PickLogic.Time time = PickLogic.Time.HOUR;
    private boolean together;
    private boolean explained;
    private PickLogic.Round round;

    private PickSheet(Activity a, Host host) {
        this.a = a;
        this.host = host;
        LinearLayout body = new LinearLayout(a);
        dialog = KynthosBlocks.sheet(a, body);
        content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        body.addView(content, KynthosUi.matchWidth());
    }

    static void open(Activity a, Host host) {
        PickSheet s = new PickSheet(a, host);
        s.ask();
        s.dialog.show();
    }

    private void ask() {
        content.removeAllViews();
        title("How long do you have?");
        line("Kynthos picks one game from your PC and tells you why.", 0);
        LinearLayout rows = KynthosBlocks.rows(a);
        for (PickLogic.Time t : PickLogic.Time.values()) {
            TextView check = KynthosUi.text(a, t == time ? "✓" : "", 18, KynthosUi.ACCENT, KynthosUi.Weight.BOLD, 1);
            LinearLayout r = KynthosBlocks.row(a, rows, t.label, t.hint, check);
            r.setContentDescription(t.label + (t == time ? ", chosen" : ""));
            KynthosViews.focusable(r);
            r.setOnClickListener(v -> {
                time = t;
                ask();
            });
        }
        add(rows, 12);
        LinearLayout who = new LinearLayout(a);
        who.setGravity(Gravity.CENTER_VERTICAL);
        who.addView(KynthosUi.text(a, "Playing", 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        who.addView(KynthosBlocks.seg(a, new String[]{"Alone", "Together"}, together ? 1 : 0, i -> {
            together = i == 1;
            ask();
        }));
        add(who, 12);
        add(how(), 12);
        button("Pick a game", true, this::start);
    }

    /** Round 131: "How does it choose?" opens in the sheet. The words follow {@link PickLogic.Round#score}. */
    private View how() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout rows = KynthosBlocks.rows(a);
        LinearLayout head = KynthosBlocks.row(a, rows, "How does it choose?", null,
                KynthosUi.text(a, explained ? "Hide" : "Show", 13, KynthosUi.ACCENT, KynthosUi.Weight.SEMIBOLD, 1));
        KynthosViews.focusable(head);
        head.setOnClickListener(v -> {
            explained = !explained;
            ask();
        });
        box.addView(rows, KynthosUi.matchWidth());
        if (explained) {
            for (String rule : PickLogic.RULES) {
                TextView t = KynthosUi.text(a, "• " + rule, 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 4);
                LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
                lp.setMargins(KynthosUi.dp(a, 14), KynthosUi.dp(a, 6), KynthosUi.dp(a, 14), 0);
                box.addView(t, lp);
            }
        }
        return box;
    }

    private void start() {
        List<KynthosApi.LibraryEntry> games = PickLogic.playable(host.games(), HiddenGames.all(a).keySet());
        round = new PickLogic.Round(games, host.history(), host.collections(), host.runningUuid(), time, together,
                System.currentTimeMillis(), random);
        answer(round.next());
    }

    private void answer(PickLogic.Pick pick) {
        if (pick == null) {
            end(round.size() == 0 ? "No game is ready to play" : "That was every one",
                    round.size() == 0 ? "Open the list to see your games." : round.size() == 1
                            ? "There is only one game to pick from." : "You have seen all " + round.size() + " picks.",
                    round.size() > 0);
            return;
        }
        content.removeAllViews();
        KynthosApi.LibraryEntry game = pick.game;
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(KynthosUi.text(a, time.label + " · " + (together ? "Together" : "Alone"), 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView change = KynthosUi.text(a, "Change", 13, KynthosUi.ACCENT, KynthosUi.Weight.SEMIBOLD, 1);
        change.setPadding(KynthosUi.dp(a, 12), KynthosUi.dp(a, 8), 0, KynthosUi.dp(a, 8));
        KynthosViews.focusable(change);
        change.setOnClickListener(v -> ask());
        top.addView(change);
        add(top, 0);

        LinearLayout hero = new LinearLayout(a);
        ImageView cover = new ImageView(a);
        cover.setScaleType(ImageView.ScaleType.FIT_XY);
        cover.setBackgroundColor(KynthosUi.SURFACE_2);
        int w = KynthosUi.dp(a, COVER_DP);
        PlayTiles.roundPx(cover, KynthosUi.dp(a, 12));
        hero.addView(cover, new LinearLayout.LayoutParams(w, PlayTiles.coverHeight(w)));
        KynthosImages.load(a, host.apiFor(game), KynthosApi.artPath(game.game_key, "portrait", w), cover, w);
        LinearLayout copy = new LinearLayout(a);
        copy.setOrientation(LinearLayout.VERTICAL);
        copy.addView(KynthosUi.text(a, KynthosLaunch.cleanName(game), 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 3));
        copy.addView(KynthosUi.text(a, pick.reason, 14, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 6));
        copy.addView(KynthosUi.text(a, pick.meta, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cp.setMarginStart(KynthosUi.dp(a, 14));
        hero.addView(copy, cp);
        add(hero, 8);

        boolean running = game.apollo_uuid.equals(host.runningUuid());
        boolean answered = host.pcAnswered();
        if (round.togetherUnknown) {
            line("Kynthos does not know which games are for two. Put them in a Co-op collection on your PC.", 10);
        }
        if (!answered) {
            line(host.canWake() ? "Your PC is asleep. Play wakes it first." : "Your PC is not answering.", 10);
        }
        button(running ? "Resume" : !answered && host.canWake() ? "Wake and play" : "Play", true, () -> {
            dialog.dismiss();
            host.play(game);
        });
        if (answered && !running) {
            button("Play on TV", false, () -> {
                dialog.dismiss();
                host.playOnTv(game);
            });
        }
        button("Another one", false, () -> {
            if (round.skip()) {
                end("Still not feeling it?", "You skipped three picks. Look through your games instead.", true);
            } else {
                answer(round.next());
            }
        });
    }

    private void end(String heading, String text, boolean again) {
        content.removeAllViews();
        title(heading);
        line(text, 4);
        button("Just show me the list", true, () -> {
            dialog.dismiss();
            host.showList();
        });
        if (again) button("Pick again", false, this::ask);
    }

    private void title(String text) {
        add(KynthosUi.text(a, text, 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2), 0);
    }

    private void line(String text, int topDp) {
        add(KynthosUi.text(a, text, 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 4), topDp == 0 ? 4 : topDp);
    }

    private void button(String label, boolean accent, Runnable run) {
        TextView b = KynthosUi.text(a, label, 15, accent ? KynthosUi.DAY_INK : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        b.setGravity(Gravity.CENTER);
        b.setBackground(KynthosUi.rounded(accent ? KynthosUi.DAY : Color.argb(31, 255, 255, 255), 0, 99, a));
        b.setPadding(0, KynthosUi.dp(a, 14), 0, KynthosUi.dp(a, 14));
        b.setOnClickListener(v -> run.run());
        KynthosViews.focusable(b);
        KynthosMotion.press(b);
        add(b, accent ? 14 : 8);
    }

    private void add(View v, int topDp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(a, topDp);
        content.addView(v, lp);
    }
}
