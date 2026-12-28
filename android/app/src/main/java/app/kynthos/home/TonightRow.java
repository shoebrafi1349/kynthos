package app.kynthos.home;

import android.app.SearchManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * The Tonight row (round 25) for one home: a Watch / Play switch and a short row of cards with the reason
 * for each pick. The state is TonightState (pure, tested); this class draws it, asks the PC for picks
 * (TvPcCalls) and keeps the last answer on the TV so the row never waits. Play cards start the game;
 * Watch cards open the matching app's own search for the title and say so (never a direct link).
 */
final class TonightRow {
    static final String TAG_PREFIX = "tn:";
    /** What a card says while its pick is being swapped. */
    static final String LOOKING_TEXT = "Looking for another";
    private static final String PREFS = "kynthos_tonight";
    private static final float CARD_W = 16.4f;
    private static final float CARD_H = 9.2f;
    private static final int MAX_APPS = 40;
    /** After an attempt (good or not) the PC is not asked again on its own for this long, so a PC that is off is not pestered. */
    static final long RETRY_MS = 600_000L;
    static final String TAG_SWITCH = TAG_PREFIX + "switch";
    static final String TAG_MORE = TAG_PREFIX + "more";

    private final HomeHost host;
    private final String homeId;
    private final TvPcCalls calls;
    private final HoldOk holdOk = new HoldOk();
    private TonightState state;
    private long lastAttemptMs;

    TonightRow(HomeHost host, String homeId, TvPcCalls calls) {
        this.host = host;
        this.homeId = homeId;
        this.calls = calls;
        TonightState.Mode first = HomeChoice.GAMES.equals(homeId) ? TonightState.Mode.PLAY : TonightState.Mode.WATCH;
        String saved = host.activity().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(homeId, null);
        state = TonightState.fromJson(saved, first, !watchApps().labels.isEmpty());
    }

    /** The apps Watch picks may be searched in: the TV's own apps from the visible rows, in the order they show. */
    private static final class Apps {
        final List<String> pkgs = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
    }

    private Apps watchApps() {
        Apps out = new Apps();
        LauncherStore store = host.store();
        for (LauncherStore.Row row : store.rows) {
            if (!row.visible || !"apps".equals(row.kind) || "other".equals(row.id)) continue;
            List<String> placed = store.placed.get(row.id);
            if (placed == null) continue;
            for (String pkg : placed) {
                if (LauncherStore.KYNTHOS_TILE.equals(pkg) || LauncherStore.isGameTile(pkg)) continue;
                if (!store.apps.containsKey(pkg) || out.pkgs.contains(pkg) || out.pkgs.size() >= MAX_APPS) continue;
                out.pkgs.add(pkg);
                out.labels.add(store.label(pkg));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- Asking the PC

    /** Home opened (or came back): ask for fresh picks when due (cold, an hour old, or after a stream). */
    void refreshIfDue(boolean afterStream) {
        if (!attemptAllowed(System.currentTimeMillis(), lastAttemptMs, afterStream)) return;
        if (afterStream) state = state.withExcludedCleared(); // turned-down titles last until the next stream
        state = state.withWatchAvailable(!watchApps().labels.isEmpty());
        if (state.shouldRefresh(System.currentTimeMillis(), afterStream)) fetch();
    }

    /** The row asks on its own schedule: after a stream at once, otherwise not within {@link #RETRY_MS} of the last try. */
    static boolean attemptAllowed(long nowMs, long lastAttemptMs, boolean afterStream) {
        return afterStream || lastAttemptMs <= 0L || nowMs < lastAttemptMs || nowMs - lastAttemptMs >= RETRY_MS;
    }

    /** The "Ask for another" card: turns down every pick on show and asks the PC for a new set. */
    private void askForNewSet() {
        if (state.display() == TonightState.Display.REFRESHING) return;
        state = state.withPicksExcluded();
        host.kit().toast(host.root(), "Looking for new picks");
        fetch();
        host.redraw();
    }

    private void fetch() {
        lastAttemptMs = System.currentTimeMillis();
        Apps apps = watchApps();
        state = state.withWatchAvailable(!apps.labels.isEmpty()).refreshStarted();
        TonightState.Mode asked = state.effectiveMode();
        int free = TonightState.freeMinutes(Calendar.getInstance().get(Calendar.HOUR_OF_DAY));
        List<String> labels = new ArrayList<>(apps.labels);
        List<String> excluded = new ArrayList<>(state.excludedTitles());
        KynthosTasks.runQuiet(host.activity(), () -> calls.tonight(asked, free, labels, excluded), t -> {
            TonightState before = state;
            long made = TonightState.madeAt(System.currentTimeMillis(), t.ageSeconds);
            state = state.refreshed(asked, t.picks, made);
            save();
            if (!before.sameRow(state)) host.redraw();
        }, () -> {
            // 429, 502, 503, offline: stay quiet, keep whatever is shown.
            TonightState before = state;
            state = state.refreshFailed();
            if (!before.sameRow(state)) host.redraw();
        });
    }

    /** Hold OK on a card: ask the PC for something else, skipping this title, and swap just that card. */
    private void askAnother(TonightState.Pick p) {
        if (!state.canAskAnother(p.title)) return;
        state = state.askingAnother(p.title);
        TonightState.Mode asked = state.effectiveMode();
        int free = TonightState.freeMinutes(Calendar.getInstance().get(Calendar.HOUR_OF_DAY));
        List<String> labels = new ArrayList<>(watchApps().labels);
        List<String> excluded = new ArrayList<>(state.excludedTitles());
        host.redraw();
        KynthosTasks.runQuiet(host.activity(), () -> calls.tonight(asked, free, labels, excluded), t -> {
            TonightState before = state;
            state = state.replaced(asked, p.title, t.picks);
            save();
            if (before.picks().equals(state.picks())) host.kit().toast(host.root(), "Nothing else to suggest right now");
            host.redraw();
        }, () -> {
            state = state.replaceFailed();
            host.kit().toast(host.root(), "Could not look for another. Try again later");
            host.redraw();
        });
    }

    /** The card of the pick being swapped: dimmed, with a short line in the middle. */
    private void markLooking(FrameLayout card) {
        TvUi ui = host.ui();
        View shade = new View(host.activity());
        shade.setBackgroundColor(TvUi.page(170));
        card.addView(shade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView t = ui.text(LOOKING_TEXT, TvTokens.CARD_NAME_CQ, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        card.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    private void wireAnother(View card, TonightState.Pick p) {
        card.setOnKeyListener((v, code, e) -> holdOk.handle(v, code, e, () -> askAnother(p)));
        if (p.title.equals(state.replacingTitle())) markLooking((FrameLayout) card);
    }

    private void save() {
        host.activity().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(homeId, state.toJson()).apply();
    }

    // ---------------------------------------------------------------- Drawing

    /** The row, or null while there is nothing to show (nothing fetched and the PC off, or a refused key). */
    View build() {
        Apps apps = watchApps();
        state = state.withWatchAvailable(!apps.labels.isEmpty());
        if (state.display() == TonightState.Display.HIDDEN) return null;
        TvUi ui = host.ui();
        LinearLayout items = new LinearLayout(host.activity());
        List<TonightState.Pick> picks = state.picks();
        boolean watch = state.effectiveMode() == TonightState.Mode.WATCH;
        for (int i = 0; i < picks.size(); i++) {
            View card = watch ? watchCard(picks.get(i), i, apps) : playCard(picks.get(i), i);
            HomeRows.addCard(ui, items, card, CARD_W, CARD_H);
        }
        HomeRows.addCard(ui, items, askCard(), CARD_W * 0.6f, CARD_H);
        return HomeRows.section(host, "Tonight", state.showSwitch() ? modeSwitch() : null, items);
    }

    /** The last card: a quiet tile that asks the PC for a whole new set. */
    private View askCard() {
        TvUi ui = host.ui();
        HomeViews.Card c = host.views().artCard(null);
        c.image.setVisibility(View.GONE);
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.argb(24, 255, 255, 255));
        d.setCornerRadius(ui.cq(TvUi.CORNER));
        c.view.setBackground(d);
        TextView t = ui.text("Ask for another", TvTokens.CARD_NAME_CQ, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
        t.setGravity(Gravity.CENTER);
        c.view.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        c.view.setTag(TAG_MORE);
        host.styleFocus(c.view, 1.06f);
        c.view.setOnClickListener(v -> askForNewSet());
        return c.view;
    }

    /** The row's focusable pieces in order (the switch, then the cards, then Ask for another). */
    static void collectTiles(View v, List<View> out) {
        Object tag = v.getTag();
        if (tag instanceof String && ((String) tag).startsWith(TAG_PREFIX)) {
            out.add(v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectTiles(g.getChildAt(i), out);
        }
    }

    /** Index of the first card in {@link #collectTiles}' list: past the switch when there is one. */
    static int firstCardIndex(List<View> tiles) {
        return !tiles.isEmpty() && TAG_SWITCH.equals(tiles.get(0).getTag()) && tiles.size() > 1 ? 1 : 0;
    }

    private View modeSwitch() {
        TvUi ui = host.ui();
        LinearLayout sw = new LinearLayout(host.activity());
        sw.setOrientation(LinearLayout.HORIZONTAL);
        sw.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(30, 255, 255, 255));
        bg.setCornerRadius(ui.cq(3f));
        bg.setStroke(Math.max(1, ui.cq(0.06f)), Color.argb(60, 255, 255, 255));
        sw.setBackground(bg);
        int pad = ui.cq(0.25f);
        sw.setPadding(pad, pad, pad, pad);
        boolean watch = state.effectiveMode() == TonightState.Mode.WATCH;
        sw.addView(switchHalf("Watch", watch));
        sw.addView(switchHalf("Play", !watch));
        sw.setTag(TAG_SWITCH);
        host.styleFocus(sw, 1f);
        sw.setOnClickListener(v -> setMode(watch ? TonightState.Mode.PLAY : TonightState.Mode.WATCH));
        sw.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && !watch) {
                setMode(TonightState.Mode.WATCH);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && watch) {
                setMode(TonightState.Mode.PLAY);
                return true;
            }
            return false;
        });
        return sw;
    }

    private TextView switchHalf(String s, boolean on) {
        TvUi ui = host.ui();
        TextView t = ui.info(s, TvTokens.INFO_MIN_CQ, on ? TvUi.ACCENT : TvUi.MUTED,
                on ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR, 1);
        t.setPadding(ui.cq(1.5f), ui.cq(0.4f), ui.cq(1.5f), ui.cq(0.4f));
        if (on) {
            GradientDrawable d = new GradientDrawable();
            d.setColor(TvUi.CHOSEN);
            d.setCornerRadius(ui.cq(3f));
            t.setBackground(d);
        }
        return t;
    }

    private void setMode(TonightState.Mode m) {
        state = state.withMode(m);
        save();
        if (state.shouldRefresh(System.currentTimeMillis(), false)) fetch();
        host.redraw();
    }

    /** A Play card: the game's own wide art, its name, the reason and the minutes. */
    private View playCard(TonightState.Pick p, int index) {
        KynthosApi.LibraryEntry game = matchGame(host.games(), p.title);
        HomeViews.Card c = host.views().artCard(null);
        c.view.setTag(TAG_PREFIX + index);
        if (game != null) {
            KynthosImages.load(host.activity(), host.api(), KynthosApi.artPath(game.game_key, "landscape", host.ui().cq(CARD_W)),
                    c.image, host.ui().cq(CARD_W));
        }
        boolean pcOff = !host.pcOnline();
        addTexts(c.view, p.title, pcOff ? "PC is off, " + p.why : p.why, pcOff ? "PC off" : TonightState.minutesBadge(p.minutes));
        if (pcOff) c.image.setColorFilter(greyFilter());
        host.styleFocus(c.view, 1.06f);
        c.view.setOnClickListener(v -> {
            if (game != null) host.play(game);
            else KynthosTasks.toast(host.activity(), "That game is not on this TV's list yet");
        });
        wireAnother(c.view, p);
        return c.view;
    }

    /** A Watch card: the app's colour and name, the title, the reason; OK opens that app's own search for the title. */
    private View watchCard(TonightState.Pick p, int index, Apps apps) {
        TvUi ui = host.ui();
        int at = TonightState.appForPick(p.title, p.why, apps.labels);
        String appLabel = at < 0 ? "" : apps.labels.get(at);
        HomeViews.Card c = host.views().artCard(null);
        c.view.setTag(TAG_PREFIX + index);
        c.view.setBackground(watchBackground(appLabel));
        c.image.setVisibility(View.GONE);
        addTexts(c.view, p.title, appLabel.isEmpty() ? p.why : "Search in " + appLabel + " · " + p.why,
                TonightState.minutesBadge(p.minutes));
        if (!appLabel.isEmpty()) {
            TextView badge = ui.text(appLabel, TvTokens.BADGE_CQ, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
            badge.setPadding(ui.cq(0.7f), ui.cq(0.25f), ui.cq(0.7f), ui.cq(0.25f));
            badge.setBackground(pillBackground());
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            bp.setMargins(ui.cq(0.8f), ui.cq(0.7f), 0, 0);
            c.view.addView(badge, bp);
        }
        host.styleFocus(c.view, 1.06f);
        String pkg = at < 0 ? null : apps.pkgs.get(at);
        c.view.setOnClickListener(v -> openSearch(pkg, appLabel, p.title));
        wireAnother(c.view, p);
        return c.view;
    }

    /** Play cards while the PC is off: the art greyed and dimmed (round 25 state B). */
    private static android.graphics.ColorMatrixColorFilter greyFilter() {
        android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
        m.setSaturation(0.2f);
        m.postConcat(new android.graphics.ColorMatrix(new float[]{0.7f, 0, 0, 0, 0, 0, 0.7f, 0, 0, 0, 0, 0, 0.7f, 0, 0, 0, 0, 0, 1, 0}));
        return new android.graphics.ColorMatrixColorFilter(m);
    }

    private void addTexts(FrameLayout card, String title, String why, String minutes) {
        TvUi ui = host.ui();
        LinearLayout col = new LinearLayout(host.activity());
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = ui.text(title, TvTokens.CARD_NAME_CQ, Color.WHITE, KynthosUi.Weight.SEMIBOLD, 2);
        col.addView(name);
        if (!why.isEmpty()) {
            TextView w = ui.info(why, TvTokens.INFO_MIN_CQ, Color.argb(190, 255, 255, 255), KynthosUi.Weight.REGULAR, 1);
            w.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(w);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.setMargins(ui.cq(0.9f), 0, ui.cq(0.9f), ui.cq(0.7f));
        card.addView(col, lp);
        if (!minutes.isEmpty()) {
            TextView m = ui.text(minutes, TvTokens.BADGE_CQ, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
            m.setPadding(ui.cq(0.7f), ui.cq(0.25f), ui.cq(0.7f), ui.cq(0.25f));
            m.setBackground(pillBackground());
            FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
            mp.setMargins(0, ui.cq(0.7f), ui.cq(0.8f), 0);
            card.addView(m, mp);
        }
    }

    private GradientDrawable pillBackground() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(TvUi.page(140));
        d.setCornerRadius(host.ui().cq(3f));
        return d;
    }

    private GradientDrawable watchBackground(String appLabel) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(watchColors(appLabel)[0]);
        d.setCornerRadius(host.ui().cq(TvUi.CORNER));
        return d;
    }

    /** Two dark shades of a colour taken from the app's name, so each app's cards look alike and differ from other apps'. */
    static int[] watchColors(String appLabel) {
        int hue = Math.abs((appLabel == null ? "" : appLabel.toLowerCase(Locale.ROOT)).hashCode()) % 360;
        return new int[]{Color.HSVToColor(new float[]{hue, 0.55f, 0.42f}), Color.HSVToColor(new float[]{(hue + 24) % 360, 0.6f, 0.22f})};
    }

    // ---------------------------------------------------------------- Opening

    /** The library game whose clean title matches {@code title}, ignoring case; null when there is none. */
    static KynthosApi.LibraryEntry matchGame(List<KynthosApi.LibraryEntry> games, String title) {
        if (games == null || title == null) return null;
        String want = KynthosText.cleanTitle(title).toLowerCase(Locale.ROOT);
        for (KynthosApi.LibraryEntry g : games) {
            if (g.title != null && KynthosText.cleanTitle(g.title).toLowerCase(Locale.ROOT).equals(want)) return g;
        }
        return null;
    }

    /** The app's own search for the title; if the app has no search entry, the app opens and a toast says what to look for. */
    private void openSearch(String pkg, String appLabel, String title) {
        if (pkg == null) return;
        android.app.Activity a = host.activity();
        Intent search = new Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra(SearchManager.QUERY, title)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (search.resolveActivity(a.getPackageManager()) != null) {
            try {
                a.startActivity(search);
                return;
            } catch (RuntimeException ignored) {
                // Fall through to opening the app.
            }
        }
        Intent launch = host.store().launchIntent(pkg);
        if (launch == null) return;
        try {
            a.startActivity(launch);
            host.kit().toast(host.root(), "Search for " + title + " in " + appLabel);
        } catch (RuntimeException e) {
            KynthosTasks.toast(a, appLabel + " could not be opened");
        }
    }
}
