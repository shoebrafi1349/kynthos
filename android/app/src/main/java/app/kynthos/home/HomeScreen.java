package app.kynthos.home;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Home, as screen 1 of pc/doc/mockups/phone-ui.html: the PC and
 * what it is streaming, the active download, health chips, then Continue
 * playing and the smaller store rows. Opening Kynthos answers "what is my PC
 * doing?" before anything else.
 */
final class HomeScreen {
    interface Actions {
        void resume(KynthosApi.CurrentSession s);
        void desktop();
        void endSession();
        void openTab(int tab);
        void play(KynthosApi.LibraryEntry game);
        void openSheet(KynthosApi.LibraryEntry game);

        /** Wake the PC (round 16, 2c). */
        default void wake() {
        }

        /** Ask the PC again. */
        default void retry() {
        }

        /** A saved game was pressed while the PC does not answer. */
        default void openSavedGame(KynthosApi.LibraryEntry game) {
        }
    }

    /** Everything Home shows; parts stay null/empty when the PC lacks a route. */
    static final class Data {
        KynthosApi.Status status;
        KynthosApi.CurrentSession session;
        KynthosApi.DisplayState display;
        KynthosApi.Health health;
        KynthosApi.Sensors sensors;
        List<KynthosApi.LibraryEntry> continuePlaying = new ArrayList<>();
        KynthosApi.History history;
        /** The last thing streamed, game or app (Desktop too). */
        KynthosApi.LibraryEntry lastPlayed;
        /** True when the PC did not answer: Home shows the PC card for that, and the saved games. */
        boolean unreachable;
        /** With {@link #unreachable}: the PC DID answer, but Home would not load (shows Could not load, never Wake). */
        boolean loadFailed;
        /** The PC is asleep and can be woken from here (see KynthosPcState.asleep). */
        boolean asleep;
        /** Away from home with a known address: the card says where Wake works. */
        boolean awayHint;
        /** "last seen 6:12 PM", or empty. */
        String lastSeen = "";
    }

    private static final int CONTINUE_LIMIT = 10;
    private static final float HOT_CELSIUS = 85;
    private static final int TAB_LIBRARY = 0;

    private final Activity a;
    private final KynthosApi api;
    private final Actions actions;
    private final ScrollView root;
    private final LinearLayout body;
    private static final float WIDE_RIGHT_WEIGHT = 1.1f;
    private static final int WIDE_GAP_DP = 14;
    private boolean wide;
    /** What Home last drew, so a change of layout redraws without asking the PC again. */
    private Data lastData;

    HomeScreen(Activity a, KynthosApi api, Actions actions) {
        this.a = a;
        this.api = api;
        this.actions = actions;
        root = new ScrollView(a);
        root.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        // .body: padding 14 14 0, 12 between blocks.
        body.setPadding(dp(14), dp(10), dp(14), dp(20));
        root.addView(body);
    }

    View view() {
        return root;
    }

    private int dp(int v) {
        return KynthosUi.dp(a, v);
    }

    /** Loads everything Home shows. Blocking; call off the main thread. */
    static Data load(KynthosApi api) throws Exception {
        Data d = new Data();
        d.status = api.status();
        try { d.session = api.session(); } catch (Exception ignored) { }
        if (d.session != null) {
            try { d.display = api.display(); } catch (Exception ignored) { }
        }
        try { d.health = api.health(); } catch (Exception ignored) { }
        try { d.sensors = api.sensors(); } catch (Exception ignored) { }
        try {
            d.history = api.history(20);
            List<KynthosApi.LibraryEntry> library = api.library();
            List<KynthosApi.LibraryEntry> recent = Widgets.recentlyPlayed(d.history, library);
            d.continuePlaying = recent.subList(0, Math.min(CONTINUE_LIMIT, recent.size()));
            d.lastPlayed = Widgets.lastPlayed(d.history, library);
        } catch (Exception ignored) { }
        return d;
    }

    /** "Try again" was pressed: the same quiet progress line the Library shows while the PC is asked again. */
    void showLoading() {
        lastData = null;
        body.removeAllViews();
        View line = StatePage.loading(a, KynthosPcState.LOADING_HOME_LINE);
        line.setBackground(null);
        add(line, 0);
    }

    /** Wide landscape with a controller (round 24): the PC card on the left, Continue playing on the right. */
    void setWide(boolean wide) {
        if (wide == this.wide) return;
        this.wide = wide;
        if (lastData != null) show(lastData);
    }

    void show(Data d) {
        lastData = d;
        body.removeAllViews();
        if (d.unreachable) {
            showOffline(d);
            return;
        }
        if (wide) {
            showTwoColumns(d);
        } else {
            add(hero(d), 0);
            View chips = healthChips(d);
            if (chips != null) add(chips, 12);
            if (!d.continuePlaying.isEmpty()) {
                add(KynthosUi.sectionHeader(a, "Continue playing", "Library", v -> actions.openTab(TAB_LIBRARY)), 16);
                add(continueStrip(d), 12);
            }
        }
    }

    /** round-24 section 2: host card, download and chips in the left column; Continue playing in the right one. */
    private void showTwoColumns(Data d) {
        LinearLayout left = new LinearLayout(a);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(hero(d), KynthosUi.matchWidth());
        View chips = healthChips(d);
        if (chips != null) addTo(left, chips, 12);
        LinearLayout cols = new LinearLayout(a);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        cols.setBaselineAligned(false);
        cols.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!d.continuePlaying.isEmpty()) {
            LinearLayout right = new LinearLayout(a);
            right.setOrientation(LinearLayout.VERTICAL);
            right.addView(KynthosUi.sectionHeader(a, "Continue playing", "Library", v -> actions.openTab(TAB_LIBRARY)), KynthosUi.matchWidth());
            addTo(right, continueStrip(d), 12);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, WIDE_RIGHT_WEIGHT);
            rp.setMarginStart(dp(WIDE_GAP_DP));
            cols.addView(right, rp);
        }
        add(cols, 0);
    }

    private void addTo(LinearLayout box, View v, int topDp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = dp(topDp);
        box.addView(v, lp);
    }

    // ---------------------------------------------------------------- PC did not answer

    /**
     * Round 16, 2c: the PC card says what is wrong and offers the fix right there (Wake, or Try again),
     * then the saved games a little dimmed. Pressing one while the PC sleeps offers "Wake and play".
     */
    private void showOffline(Data d) {
        KynthosPcState.Card card = d.loadFailed ? KynthosPcState.homeLoadFailedCard()
                : KynthosPcState.homeCard(d.asleep, d.lastSeen, d.awayHint);
        add(offlineCard(card), 0);
        if (!d.continuePlaying.isEmpty()) {
            add(KynthosUi.sectionHeader(a, "Continue playing", null, null), 16);
            View strip = savedStrip(d.continuePlaying);
            strip.setAlpha(SAVED_ALPHA);
            add(strip, 12);
        }
    }

    private static final float SAVED_ALPHA = 0.75f;

    private View offlineCard(KynthosPcState.Card card) {
        LinearLayout box = KynthosUi.heroCard(a);
        LinearLayout row = KynthosUi.row(a);
        row.addView(KynthosUi.dot(a, true));
        LinearLayout text = new LinearLayout(a);
        text.setOrientation(LinearLayout.VERTICAL);
        text.addView(KynthosUi.text(a, card.title, 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = dp(3);
        text.addView(KynthosUi.text(a, card.line, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 3), lp);
        LinearLayout.LayoutParams tp = KynthosUi.grow();
        tp.setMarginEnd(dp(10));
        row.addView(text, tp);
        TextView button = KynthosUi.button(a, KynthosPcState.cardButton(card.act), KynthosUi.Kind.PRIMARY);
        button.setPadding(dp(18), dp(9), dp(18), dp(9));
        button.setOnClickListener(v -> {
            if (card.act == KynthosPcState.Act.WAKE) actions.wake();
            else actions.retry();
        });
        row.addView(button, KynthosUi.wrap());
        box.addView(row, KynthosUi.matchWidth());
        return box;
    }

    private View savedStrip(List<KynthosApi.LibraryEntry> games) {
        View[] covers = new View[games.size()];
        for (int i = 0; i < games.size(); i++) {
            KynthosApi.LibraryEntry g = games.get(i);
            ImageView c = KynthosUi.cover(a, 104, 139);
            KynthosImages.load(a, api, KynthosApi.artPath(g.game_key, "portrait", dp(104)), c, dp(104));
            c.setContentDescription(KynthosLaunch.shownName(g));
            c.setOnClickListener(v -> actions.openSavedGame(g));
            covers[i] = c;
        }
        return KynthosUi.strip(a, covers);
    }

    private void add(View v, int topDp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = dp(topDp);
        body.addView(v, lp);
    }

    // ---------------------------------------------------------------- PC + Streaming now

    /**
     * The PC card. It keeps one size and layout whether or not something is
     * streaming: cover, eyebrow, title, chips, three buttons. Only what they
     * say changes.
     */
    private View hero(Data d) {
        LinearLayout card = KynthosUi.heroCard(a);
        LinearLayout top = KynthosUi.row(a);
        boolean apollo = d.status != null && d.status.apollo_reachable;
        top.addView(KynthosUi.dot(a, !apollo));
        top.addView(KynthosUi.text(a, d.status == null ? "PC" : d.status.host_name, 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1), KynthosUi.grow());
        top.addView(KynthosUi.chip(a, apollo ? "Host online" : "Host offline", apollo ? KynthosUi.Kind.NORMAL : KynthosUi.Kind.WARN));
        card.addView(top);

        KynthosApi.CurrentSession s = d.session;
        KynthosApi.LibraryEntry game = s != null ? streamed(d, s) : d.lastPlayed;
        boolean connected = s == null || Widgets.connected(s);
        String eyebrow = s == null ? "READY" : connected ? "STREAMING NOW" : "RUNNING ON THE PC";
        String title = s != null ? KynthosLaunch.shownName(game == null ? null : game.display_name, s.app_name)
                : game != null ? KynthosLaunch.shownName(game) : "Desktop";
        List<String> chipText = new ArrayList<>();
        if (s != null) {
            if (connected && s.device != null && !s.device.isEmpty()) chipText.add(s.device);
            chipText.add(KynthosText.duration(s.seconds));
        } else {
            KynthosApi.PlayedGame played = game == null ? null : Widgets.stats(d.history, game);
            if (played == null) {
                chipText.add(game != null ? "Not played yet" : "Nothing played yet");
            } else {
                chipText.add("Played " + Widgets.when(played.last_played));
                chipText.add(KynthosText.duration(played.total_seconds) + " in all");
            }
        }

        LinearLayout main = KynthosUi.row(a);
        ImageView cover = KynthosUi.cover(a, 54, 72);
        if (game != null) {
            KynthosImages.load(a, api, Widgets.art(game, "portrait", dp(54)), cover, dp(54));
        } else {
            cover.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            cover.setImageResource(app.kynthos.stream.R.drawable.ic_nav_pc);
        }
        main.addView(cover);
        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.addView(KynthosUi.text(a, eyebrow, 11, s != null ? KynthosUi.ACCENT : KynthosUi.MUTED, KynthosUi.Weight.MEDIUM, 1));
        info.addView(KynthosUi.text(a, title, 22, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1));
        LinearLayout chips = KynthosUi.row(a);
        for (int i = 0; i < chipText.size(); i++) {
            chips.addView(KynthosUi.chip(a, chipText.get(i), i == 0 ? KynthosUi.Kind.NORMAL : KynthosUi.Kind.GHOST), i == 0 ? KynthosUi.wrap() : chipGap());
        }
        LinearLayout.LayoutParams cp = KynthosUi.wrap();
        cp.topMargin = dp(6);
        info.addView(chips, cp);
        LinearLayout.LayoutParams ip = KynthosUi.grow();
        ip.setMarginStart(dp(12));
        main.addView(info, ip);
        LinearLayout.LayoutParams mp = KynthosUi.matchWidth();
        mp.topMargin = dp(12);
        card.addView(main, mp);

        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = dp(14);
        card.addView(s != null ? streamingButtons(s, game) : readyButtons(game), bp);
        return card;
    }

    /** Resume · Game details (or Library) · Quit game. */
    private View streamingButtons(KynthosApi.CurrentSession s, KynthosApi.LibraryEntry game) {
        TextView resume = KynthosUi.button(a, "▶ Resume", KynthosUi.Kind.PRIMARY);
        resume.setOnClickListener(v -> actions.resume(s));
        boolean hasPage = game != null && game.game_key != null;
        TextView middle = KynthosUi.button(a, hasPage ? "Game details" : "Library", KynthosUi.Kind.NORMAL);
        middle.setOnClickListener(v -> {
            if (hasPage) actions.openSheet(game);
            else actions.openTab(TAB_LIBRARY);
        });
        TextView quit = KynthosUi.button(a, "Quit game", KynthosUi.Kind.DANGER);
        quit.setOnClickListener(v -> actions.endSession());
        return KynthosUi.buttons(a, resume, middle, quit);
    }

    /** Play (the last game) · Desktop · Library. */
    private View readyButtons(KynthosApi.LibraryEntry game) {
        TextView desktop = KynthosUi.button(a, "Desktop", game == null ? KynthosUi.Kind.PRIMARY : KynthosUi.Kind.NORMAL);
        desktop.setOnClickListener(v -> actions.desktop());
        TextView library = KynthosUi.button(a, "Library", KynthosUi.Kind.NORMAL);
        library.setOnClickListener(v -> actions.openTab(TAB_LIBRARY));
        if (game == null) {
            return KynthosUi.buttons(a, desktop, library);
        }
        TextView play = KynthosUi.button(a, "▶ Play", KynthosUi.Kind.PRIMARY);
        play.setOnClickListener(v -> actions.play(game));
        if (KynthosLaunch.isDesktopEntry(game)) {
            // The last thing was the desktop: Play already opens it.
            return KynthosUi.buttons(a, play, library);
        }
        return KynthosUi.buttons(a, play, desktop, library);
    }

    private LinearLayout.LayoutParams chipGap() {
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.setMarginStart(dp(6));
        return lp;
    }

    /** What is streaming now: its library entry, or the app itself (Desktop). */
    static KynthosApi.LibraryEntry streamed(Data d, KynthosApi.CurrentSession s) {
        for (KynthosApi.LibraryEntry g : d.continuePlaying) {
            if (s.app_uuid != null && s.app_uuid.equals(g.apollo_uuid)) return g;
        }
        return s.app_uuid == null ? null : Widgets.appEntry(s.app_uuid, s.app_name);
    }

    // ---------------------------------------------------------------- Health

    private View healthChips(Data d) {
        if (d.health == null) {
            return null;
        }
        LinearLayout row = KynthosUi.row(a);
        KynthosApi.Drive drive = gamesDrive(d.health);
        if (drive != null) {
            TextView c = KynthosUi.chip(a, drive.root.replace("\\", "") + " " + KynthosText.bytes(drive.free_bytes) + " free",
                    drive.below_floor ? KynthosUi.Kind.WARN : KynthosUi.Kind.NORMAL);
            c.setOnClickListener(v -> a.startActivity(new android.content.Intent(a, StorageActivity.class)));
            KynthosViews.focusable(c);
            row.addView(c);
        }
        if (d.health.idle_seconds != null) {
            long idle = d.health.idle_seconds;
            TextView c = KynthosUi.chip(a, idle >= 60 ? "PC idle " + KynthosText.duration(idle) : "PC in use", KynthosUi.Kind.NORMAL);
            c.setOnClickListener(v -> PcActivity.open(a, PcActivity.LIVE));
            KynthosViews.focusable(c);
            row.addView(c, row.getChildCount() == 0 ? KynthosUi.wrap() : chipGap8());
        }
        // .chip.warn "CPU 92°C" when the laptop runs hot.
        if (d.sensors != null && d.sensors.cpu_celsius != null && d.sensors.cpu_celsius >= HOT_CELSIUS) {
            TextView c = KynthosUi.chip(a, String.format(Locale.US, "CPU %.0f°C", d.sensors.cpu_celsius), KynthosUi.Kind.WARN);
            c.setOnClickListener(v -> a.startActivity(new android.content.Intent(a, PcActivity.class)
                    .putExtra(PcActivity.EXTRA_PAGE, PcActivity.LIVE)));
            KynthosViews.focusable(c);
            row.addView(c, row.getChildCount() == 0 ? KynthosUi.wrap() : chipGap8());
        }
        android.widget.HorizontalScrollView s = new android.widget.HorizontalScrollView(a);
        s.setHorizontalScrollBarEnabled(false);
        s.addView(row);
        return s;
    }

    private LinearLayout.LayoutParams chipGap8() {
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.setMarginStart(dp(8));
        return lp;
    }

    /** The first drive the PC reports, or null. */
    private static KynthosApi.Drive gamesDrive(KynthosApi.Health h) {
        return Drives.pick(h);
    }

    // ---------------------------------------------------------------- Rows

    private View continueStrip(Data d) {
        // The game streaming now goes first.
        List<KynthosApi.LibraryEntry> games = new ArrayList<>(d.continuePlaying);
        KynthosApi.LibraryEntry live = null;
        for (KynthosApi.LibraryEntry g : games) {
            if (d.session != null && g.apollo_uuid != null && g.apollo_uuid.equals(d.session.app_uuid)) live = g;
        }
        if (live != null) {
            games.remove(live);
            games.add(0, live);
        }
        View[] covers = new View[games.size()];
        for (int i = 0; i < games.size(); i++) {
            KynthosApi.LibraryEntry g = games.get(i);
            ImageView c = KynthosUi.cover(a, 104, 139);
            KynthosImages.load(a, api, KynthosApi.artPath(g.game_key, "portrait", dp(104)), c, dp(104));
            c.setContentDescription(KynthosLaunch.shownName(g));
            c.setTag(g); // the controller's A, Y and X find the focused game by this
            boolean onAir = g == live;
            c.setOnClickListener(v -> {
                if (onAir) actions.resume(d.session);
                else actions.play(g);
            });
            c.setOnLongClickListener(v -> {
                actions.openSheet(g);
                return true;
            });
            if (!onAir) {
                covers[i] = c;
                continue;
            }
            android.widget.FrameLayout box = new android.widget.FrameLayout(a);
            box.addView(c);
            KynthosUi.onAir(c, true);
            android.widget.FrameLayout.LayoutParams bp = new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP | android.view.Gravity.START);
            bp.setMargins(dp(6), dp(6), 0, 0);
            box.addView(KynthosUi.liveBadge(a), bp);
            covers[i] = box;
        }
        return KynthosUi.strip(a, covers);
    }
}
