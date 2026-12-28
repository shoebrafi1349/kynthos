package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;

/**
 * TV fonts (round 65): six pairs for the whole TV, each shown in its own faces with the real time, and an override
 * for each element (clock, greeting and titles, text, notes on the wall). A change goes out as
 * {@code tv.settings.set} ({@code pair}, {@code fo_clock}...); widgets on the wall can still have a font of their
 * own in the Wall Studio, which beats these. The eight families ship inside the app.
 */
public class TvFontsActivity extends Activity {
    private LinearLayout body;
    private TvSettingsState state = TvSettingsState.unknown();

    public static void open(Context c) {
        c.startActivity(new Intent(c, TvFontsActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        body = SubPage.body(this);
        setContentView(SubPage.wrap(this, "TV fonts", body, true));
        draw();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void change(String key, String value) {
        if (!state.known) {
            KynthosBlocks.toast(this, "Can't read the TV yet.", NoticeLogic.Kind.ERROR, "Retry", this::reload);
            return;
        }
        String old = state.get(key);
        state.values.put(key, value);
        draw();
        TvSettingsState.send(this, key, value,
                () -> StudioAck.announce(this, "Fonts", s -> s.holds(key, value), null, null),
                words -> {
                    state.values.put(key, old);
                    draw();
                    StudioAck.failed(this, words, () -> change(key, value));
                });
    }

    private void reload() {
        TvSettingsState.load(this, s -> {
            state = s;
            draw();
        });
    }

    private String time() {
        Calendar c = Calendar.getInstance();
        int h = c.get(Calendar.HOUR_OF_DAY), m = c.get(Calendar.MINUTE);
        String mm = (m < 10 ? "0" : "") + m;
        if (state.on("h24")) return (h < 10 ? "0" : "") + h + ":" + mm;
        return (h % 12 == 0 ? 12 : h % 12) + ":" + mm + (h < 12 ? " am" : " pm");
    }

    /** " · 34°/22° UV 6" from the weather the TV shared; nothing while it has not shared any (never a sample). */
    private String weatherWords() {
        if (state.snap.weather.isEmpty()) return "";
        return " · " + android.text.TextUtils.join(" ", state.snap.weather);
    }

    private void draw() {
        body.removeAllViews();
        body.addView(SubPage.para(this, "Pick a pair for the whole TV. Change any element below; widgets on the wall "
                + "can each have their own font too (in the Wall Studio)."));
        String current = state.get("pair");
        for (String[] p : Fonts.PAIRS) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            boolean on = p[0].equals(current);
            card.setBackground(KynthosBlocks.shape(Color.argb(30, 0, 0, 0), on ? KynthosUi.ACCENT : KynthosBlocks.LINE, 3, this));
            int pad = KynthosBlocks.cqw(this, 3.4f);
            card.setPadding(pad, pad, pad, pad);
            TextView big = KynthosBlocks.text(this, time() + " Still up?", 8f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
            big.setTypeface(Fonts.typeface(this, p[1], false));
            card.addView(big);
            TextView sm = KynthosBlocks.text(this, "Your apps · " + KynthosClock.dateLine(System.currentTimeMillis(),
                    java.util.TimeZone.getDefault()) + weatherWords(), 3.3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            sm.setTypeface(Fonts.typeface(this, p[2], false));
            card.addView(sm);
            TextView nm = KynthosBlocks.text(this, (p[3] + " · " + p[1] + (p[1].equals(p[2]) ? "" : " + " + p[2])).toUpperCase(),
                    2.8f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
            card.addView(nm);
            card.setOnClickListener(v -> change("pair", p[0]));
            LinearLayout.LayoutParams lp = SubPage.top(this, 2.4f);
            body.addView(card, lp);
        }
        body.addView(WallUi.section(this, "PER ELEMENT", null));
        LinearLayout rows = KynthosBlocks.rows(this);
        String[][] elements = {{"clock", "Clock", "home, screensaver, quick panel"},
                {"title", "Greeting and titles", "\"Still up?\", row names"},
                {"body", "Text", "dates, weather, labels"}, {"note", "Notes on the wall", "sticky notes"}};
        for (String[] e : elements) {
            KynthosBlocks.row(this, rows, e[1], e[2], null);
            HorizontalScrollView scroll = new HorizontalScrollView(this);
            scroll.setHorizontalScrollBarEnabled(false);
            LinearLayout chips = new LinearLayout(this);
            String now = state.get("fo_" + e[0]);
            chips.addView(chip("From the pair", Fonts.FROM_PAIR.equals(now), null, "fo_" + e[0], Fonts.FROM_PAIR));
            for (String f : Fonts.FAMILIES) chips.addView(chip(f, f.equals(now), f, "fo_" + e[0], f));
            scroll.addView(chips);
            // The chosen chip can sit past the screen edge (notes default to Caveat, 7th in the row): bring it into view.
            int chosen = Fonts.FROM_PAIR.equals(now) ? 0 : Fonts.FAMILIES.indexOf(now) + 1;
            if (chosen > 0) {
                scroll.post(() -> {
                    View c = chips.getChildAt(chosen);
                    if (c != null) scroll.scrollTo(Math.max(0, c.getLeft() - KynthosBlocks.cqw(this, 4f)), 0);
                });
            }
            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            lp.bottomMargin = KynthosBlocks.cqw(this, 3f);
            ((ViewGroup) rows.getChildAt(rows.getChildCount() - 1)).addView(scroll, lp);
        }
        body.addView(rows, KynthosUi.matchWidth());
        body.addView(SubPage.para(this, "The 8 families ship inside the app, so the TV never downloads fonts."),
                SubPage.top(this, 3f));
    }

    private View chip(String label, boolean on, String family, String key, String value) {
        TextView t = KynthosBlocks.text(this, label, 3.3f, on ? Color.WHITE : KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        if (family != null) t.setTypeface(Fonts.typeface(this, family, false));
        else t.setTypeface(Typeface.DEFAULT);
        t.setSingleLine(true);
        t.setPadding(KynthosBlocks.cqw(this, 3.2f), KynthosBlocks.cqw(this, 1.6f), KynthosBlocks.cqw(this, 3.2f), KynthosBlocks.cqw(this, 1.6f));
        t.setBackground(KynthosBlocks.shape(on ? Color.argb(40, 255, 45, 85) : Color.argb(15, 255, 255, 255),
                on ? KynthosUi.ACCENT : KynthosBlocks.LINE, 5, this));
        t.setOnClickListener(v -> change(key, value));
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.rightMargin = KynthosBlocks.cqw(this, 1.6f);
        t.setLayoutParams(lp);
        return t;
    }
}
