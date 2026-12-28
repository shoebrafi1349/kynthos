package app.kynthos.home;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Her home screen while Only TV is on (round-23, frame 3): the Kynthos mark and ⋮, a card for the TV
 * with a pill that says in words whether it is on, then big buttons: Remote, TV apps, Ask, Draw,
 * Photos, Message on TV, Type on TV. No bottom bar, no tabs. A card offers a new version of the app
 * only when one is ready.
 */
public class OnlyTvActivity extends Activity {
    private TvRemote tv;
    private LinearLayout body;
    private LinearLayout tvCard;
    private LinearLayout updateSlot;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        // Idempotent: keeps the outside doors shut even after an app update reset them.
        OnlyTv.applyDoors(this, true);
        tv = TvRemotes.get(this);
        LinearLayout root = KynthosScreens.page(this);
        LinearLayout header = KynthosUi.row(this);
        header.setPadding(dp(14), dp(12), dp(14), dp(2));
        header.addView(OnlyTvMenu.wordmark(this), KynthosUi.grow());
        LinearLayout.LayoutParams kp = KynthosUi.wrap();
        kp.setMarginStart(dp(8));
        header.addView(OnlyTvMenu.button(this), kp);
        root.addView(header, KynthosUi.matchWidth());

        ScrollView scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(10), dp(14), dp(24));
        scroll.addView(body);
        tvCard = KynthosUi.heroCard(this);
        body.addView(tvCard, KynthosUi.matchWidth());
        updateSlot = new LinearLayout(this);
        updateSlot.setOrientation(LinearLayout.VERTICAL);
        body.addView(updateSlot, gap(12));
        body.addView(tiles(), gap(12));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        showTv(new TvRemote.Status(TvRemotes.TV_NAME, TvRemote.State.UNKNOWN));
    }

    @Override
    protected void onResume() {
        super.onResume();
        askTv();
        updateSlot.removeAllViews();
        OnlyTvUpdates.loadForCard(this, this::showUpdate);
    }

    private void askTv() {
        tv.status((status, problem) -> {
            if (isFinishing() || isDestroyed()) return;
            showTv(status != null ? status : new TvRemote.Status(TvRemotes.TV_NAME, TvRemote.State.UNREACHABLE));
        });
    }

    // ---------------------------------------------------------------- The TV card

    /** .host card: a dot and the TV's name, a pill in words, one plain line, and Try again when it cannot be found. */
    private void showTv(TvRemote.Status status) {
        tvCard.removeAllViews();
        TvRemote.State s = status.state;
        LinearLayout top = KynthosUi.row(this);
        top.addView(KynthosUi.dot(this, s == TvRemote.State.UNREACHABLE));
        TextView name = KynthosUi.text(this, status.name, 16, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        LinearLayout.LayoutParams np = KynthosUi.grow();
        np.setMarginStart(dp(10));
        top.addView(name, np);
        top.addView(KynthosUi.chip(this, pill(s), s == TvRemote.State.ON ? KynthosUi.Kind.OK : s == TvRemote.State.UNREACHABLE ? KynthosUi.Kind.NORMAL : KynthosUi.Kind.GHOST));
        tvCard.addView(top, KynthosUi.matchWidth());
        tvCard.addView(OnlyTvScreens.note(this, line(s)), gap(8));
        if (s == TvRemote.State.UNKNOWN) {
            TextView setUp = KynthosUi.button(this, "Set up the TV remote", KynthosUi.Kind.PRIMARY);
            setUp.setOnClickListener(v -> ConnectTvSheet.open(this, this::askTv, null));
            tvCard.addView(setUp, gap(12));
        }
        if (s == TvRemote.State.UNREACHABLE) {
            TextView again = KynthosUi.button(this, "Try again", KynthosUi.Kind.PRIMARY);
            again.setOnClickListener(v -> askTv());
            tvCard.addView(again, gap(12));
        }
    }

    static String pill(TvRemote.State s) {
        switch (s) {
            case ON: return "TV is on";
            case OFF: return "TV is off";
            case UNREACHABLE: return "Can't find it";
            default: return "Not connected";
        }
    }

    static String line(TvRemote.State s) {
        switch (s) {
            case ON: return "On the home Wi-Fi";
            case OFF: return "Nothing is playing";
            case UNREACHABLE: return "Make sure the TV is on and on the home Wi-Fi.";
            default: return TvRemotes.NOT_SET_UP;
        }
    }

    // ---------------------------------------------------------------- Update card

    private void showUpdate(KynthosApi.KynthosLatest latest) {
        updateSlot.removeAllViews();
        LinearLayout card = KynthosUi.card(this);
        card.addView(KynthosUi.text(this, "A new version is ready", 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        card.addView(OnlyTvScreens.note(this, "It takes a minute. The TV stays as it is."), gap(6));
        TextView later = KynthosUi.button(this, "Later", KynthosUi.Kind.NORMAL);
        later.setOnClickListener(v -> updateSlot.removeAllViews());
        TextView update = KynthosUi.button(this, "Update", KynthosUi.Kind.PRIMARY);
        update.setOnClickListener(v -> OnlyTvUpdates.install(this, latest));
        card.addView(KynthosUi.buttons(this, later, update), gap(12));
        updateSlot.addView(card, KynthosUi.matchWidth());
    }

    // ---------------------------------------------------------------- Tiles

    /** Remote across the top, then the rest in pairs; an odd last entry runs the full width. */
    private LinearLayout tiles() {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        List<OnlyTvRules.Entry> entries = OnlyTvRules.homeEntries();
        grid.addView(tile(entries.get(0), true), KynthosUi.matchWidth());
        int i = 1;
        while (i < entries.size()) {
            boolean pair = i + 1 < entries.size() && i < 5;
            LinearLayout row = KynthosUi.row(this);
            row.addView(tile(entries.get(i), !pair), KynthosUi.grow());
            if (pair) {
                LinearLayout.LayoutParams lp = KynthosUi.grow();
                lp.setMarginStart(dp(10));
                row.addView(tile(entries.get(i + 1), false), lp);
            }
            grid.addView(row, gap(10));
            i += pair ? 2 : 1;
        }
        return grid;
    }

    /** .tile: a tinted glyph square and the name; wide ones sit side by side, narrow ones stacked. */
    private LinearLayout tile(OnlyTvRules.Entry entry, boolean wide) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        t.setGravity(wide ? android.view.Gravity.CENTER_VERTICAL : android.view.Gravity.NO_GRAVITY);
        boolean main = entry == OnlyTvRules.Entry.REMOTE;
        t.setBackground(KynthosUi.rounded(KynthosUi.SURFACE, main ? KynthosUi.ACCENT_DEEP : KynthosUi.BORDER, 14, this));
        t.setPadding(dp(14), dp(14), dp(14), dp(14));
        TextView glyph = KynthosUi.text(this, entry.glyph, 20, KynthosUi.SHINE, KynthosUi.Weight.REGULAR, 1);
        glyph.setGravity(android.view.Gravity.CENTER);
        glyph.setBackground(KynthosUi.rounded(KynthosUi.ACCENT_DIM, 0, 12, this));
        t.addView(glyph, new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView name = KynthosUi.text(this, entry.title, 16, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (wide) np.setMarginStart(dp(12));
        else np.topMargin = dp(22);
        t.addView(name, np);
        t.setContentDescription(entry.title);
        KynthosViews.focusable(t);
        t.setOnClickListener(v -> startActivity(OnlyTvEntryActivity.intent(this, entry)));
        return t;
    }

    private LinearLayout.LayoutParams gap(int topDp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = dp(topDp);
        return lp;
    }

    private int dp(int v) {
        return KynthosUi.dp(this, v);
    }
}
