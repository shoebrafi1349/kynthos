package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.gson.JsonObject;

/**
 * The "TV input" part of the TV tab's On the TV now card (rounds 66 to 68, prototype round-68-delete-and-tv-card):
 * a switch with one button per input the TV really has (Kynthos, HDMI 1 with its own name as a small second line,
 * HDMI 2 when there is one), greyed when the TV is off or has no HDMI, and a free-text name for HDMI 1 with
 * suggestion chips. It also owns the card's mini screen: it draws the one for what the TV really shows
 * ({@link TvNowLogic}) and hands the card's words to the owner. It reads the
 * TV's real screen and input, not a guess: a press shows at once, then the card re-reads the TV a few times; when
 * the TV confirms, a notice says "TV switched to X" with a way back to Kynthos, and when it does not, the card goes
 * back and says so (or "queued" when the TV is off).
 */
final class TvInputRow {
    private static final long CONFIRM_STEP_MS = 1_500;
    private static final int CONFIRM_STEPS = 3;
    private static final float SUB_SCALE = 0.75f;
    private static final float SUB_ALPHA = 0.7f;

    private final Activity a;
    private final FrameLayout miniSlot;
    private final java.util.function.Consumer<TvNowLogic.Card> onCard;
    private final LinearLayout box;
    private final LinearLayout seg;
    private final TextView renameLink;
    private final LinearLayout renameBox;
    private StudioSnapshot snap = StudioSnapshot.empty();
    private boolean tvOn = true;
    private long seenAt;
    private String override;
    /** HDMI 1's new name while the TV has not confirmed it (shown at once), or null. */
    private String pendingName;
    /** What the mini screen was last built for (look and app), so a refresh that changes nothing does not rebuild it. */
    private String miniKey = "";

    TvInputRow(Activity activity, FrameLayout miniSlot, java.util.function.Consumer<TvNowLogic.Card> onCard) {
        this.a = activity;
        this.miniSlot = miniSlot;
        this.onCard = onCard;
        box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int gap = KynthosBlocks.cqw(a, 2.6f);
        box.setPadding(0, gap, 0, 0);
        View line = new View(a);
        line.setBackgroundColor(Color.argb(20, 255, 255, 255));
        box.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        LinearLayout head = KynthosUi.row(a);
        head.setPadding(0, gap, 0, KynthosBlocks.cqw(a, 1.6f));
        head.addView(KynthosBlocks.text(a, "TV input", 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR), KynthosUi.grow());
        renameLink = KynthosBlocks.text(a, "name HDMI 1", 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        renameLink.setPaintFlags(renameLink.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        KynthosViews.focusable(renameLink);
        renameLink.setContentDescription("Name HDMI 1");
        renameLink.setOnClickListener(v -> toggleRename());
        head.addView(renameLink, KynthosUi.wrap());
        box.addView(head, KynthosUi.matchWidth());
        seg = KynthosUi.row(a);
        int sp = Math.max(1, KynthosBlocks.cqw(a, 0.8f));
        seg.setPadding(sp, sp, sp, sp);
        seg.setBackground(KynthosBlocks.shape(Color.argb(90, 0, 0, 0), 0, 3.2f, a));
        box.addView(seg, KynthosUi.matchWidth());
        renameBox = new LinearLayout(a);
        renameBox.setOrientation(LinearLayout.VERTICAL);
        renameBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
        rp.topMargin = KynthosBlocks.cqw(a, 2f);
        box.addView(renameBox, rp);
        paint();
    }

    View view() {
        return box;
    }

    /** False while the TV is off or cannot be reached: the buttons grey out and the mini goes dark. */
    void setTvOn(boolean on) {
        tvOn = on;
        paint();
    }

    /** "Last seen 14 min ago" for the card's first line while the TV is off; "" when it was never seen. */
    String lastSeen() {
        String age = StudioLogic.ageWords(System.currentTimeMillis(), seenAt);
        return age.isEmpty() ? "" : "Last seen " + age;
    }

    // ------------------------------------------------------------ reading the TV

    /** Reads the TV's shared wall and state; the card keeps its last look when it cannot. */
    void refreshFromTv() {
        refreshFromTv(null);
    }

    private void refreshFromTv(Runnable after) {
        KynthosApi api = new KynthosApi(KynthosConfig.load(a));
        KynthosTasks.runQuiet(a, () -> {
            JsonObject wall = null;
            JsonObject state = null;
            try {
                wall = api.tvWall();
            } catch (java.io.IOException ignored) {
                // The wall is the better source; the older state below may still answer.
            }
            try {
                state = api.tvState();
            } catch (java.io.IOException ignored) {
                // Nothing from the TV: the card keeps what it had.
            }
            return new JsonObject[]{wall, state};
        }, both -> {
            long now = System.currentTimeMillis();
            StudioSnapshot fresh = StudioLogic.mergeTv(both[0], both[1], now);
            if (both[0] != null || both[1] != null) {
                snap = fresh;
                long at = stamp(both[0], both[1]);
                if (at > 0) seenAt = at;
            }
            paint();
            if (after != null) after.run();
        }, after == null ? null : after);
    }

    private static long stamp(JsonObject wall, JsonObject state) {
        for (JsonObject o : new JsonObject[]{state, wall}) {
            if (o != null && o.has("at") && o.get("at").isJsonPrimitive()) {
                long t = TvState.parseAt(o.get("at").getAsString());
                if (t > 0) return t;
            }
        }
        return 0;
    }

    // ------------------------------------------------------------ painting

    private void paint() {
        boolean noHdmi = StudioLogic.noHdmi(snap);
        seg.removeAllViews();
        for (StudioLogic.InputButton b : StudioLogic.inputButtons(snap, hdmi1Name())) {
            boolean on = override != null ? override.equals(b.id) : b.on;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            seg.addView(button(b.label, b.sub, "Switch the TV to " + b.label, on,
                    tvOn && !(noHdmi && !TvInputLogic.TO_KYNTHOS.equals(b.id)), v -> choose(b)), lp);
        }
        if (noHdmi) seg.addView(button("No HDMI", "", "The TV has no HDMI input", false, false, null), KynthosUi.grow());
        renameLink.setVisibility(noHdmi ? View.GONE : View.VISIBLE);
        paintMini();
    }

    /** Draws the mini screen for what the TV shows (or what a press just asked for) and tells the card its words. */
    private void paintMini() {
        String hdmi = TvNowLogic.hdmiLabel(snap, override);
        boolean snapOnHdmi = TvNowLogic.hdmiLabel(snap, null) != null;
        // A press back to Kynthos while the snapshot still says HDMI: the screen is Kynthos'' home until the TV says more.
        String screen = snapOnHdmi ? TvNowLogic.HOME_NAME : StudioLogic.screenName(snap);
        TvNowLogic.Card card = TvNowLogic.card(tvOn, screen, hdmi, hdmi1Name());
        String pkg = card.kind == TvNowLogic.Kind.APP ? snap.screenPkg : "";
        String key = card.kind + "|" + card.title + "|" + card.tag + "|" + pkg;
        if (!key.equals(miniKey)) {
            miniKey = key;
            miniSlot.removeAllViews();
            miniSlot.addView(miniFor(card, pkg));
        }
        onCard.accept(card);
    }

    private View miniFor(TvNowLogic.Card card, String pkg) {
        switch (card.kind) {
            case OFF: return TvNowMini.off(a);
            case SAVER: return TvNowMini.saver(a);
            case APP: return TvNowMini.app(a, card.title, pkg);
            case HDMI: return TvNowMini.hdmi(a, card.tag);
            default: return TvTab.mini(a);
        }
    }

    private String hdmi1Name() {
        return pendingName != null ? pendingName : snap.hdmi1Name;
    }

    /** One switch button; {@code sub} (HDMI 1's own name, or "") is a small second line at 70% opacity. */
    private TextView button(String text, String sub, String description, boolean on, boolean enabled, View.OnClickListener l) {
        TextView b = KynthosBlocks.text(a, text, 3.4f, Color.parseColor("#CFC8DA"), KynthosUi.Weight.REGULAR);
        b.setGravity(Gravity.CENTER);
        int pad = KynthosBlocks.cqw(a, 2.4f);
        b.setPadding(KynthosBlocks.cqw(a, 1f), pad, KynthosBlocks.cqw(a, 1f), pad);
        b.setContentDescription(sub.isEmpty() ? description : description + ", named " + sub);
        KynthosViews.focusable(b);
        b.setBackground(on ? KynthosBlocks.shape(KynthosUi.TEXT, 0, 2.6f, a) : null);
        int ink = on ? Color.parseColor("#111111") : Color.parseColor("#CFC8DA");
        b.setTextColor(ink);
        b.setTypeface(KynthosUi.font(a, on ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR));
        if (sub.isEmpty()) {
            b.setSingleLine(true);
            b.setText(text);
        } else {
            b.setSingleLine(false);
            b.setMaxLines(2);
            b.setText(withSub(text, sub, ink));
        }
        b.setAlpha(enabled ? 1f : 0.35f);
        if (enabled && l != null) b.setOnClickListener(l);
        return b;
    }

    /** "HDMI 1" with the name under it, smaller (10.5sp on a 14sp label) and at 70% opacity. */
    private static android.text.SpannableString withSub(String text, String sub, int ink) {
        android.text.SpannableString s = new android.text.SpannableString(text + "\n" + sub);
        int from = text.length() + 1;
        s.setSpan(new android.text.style.RelativeSizeSpan(SUB_SCALE), from, s.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new android.text.style.ForegroundColorSpan(Color.argb(Math.round(255 * SUB_ALPHA), Color.red(ink), Color.green(ink), Color.blue(ink))),
                from, s.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }
    // ------------------------------------------------------------ switching

    private void choose(StudioLogic.InputButton b) {
        if (b.on && override == null) return;
        if (!tvOn) {
            KynthosBlocks.toast(a, "The TV is off.", NoticeLogic.Kind.WAITING, null, null);
            return;
        }
        override = b.id;
        paint();
        TvEvents.send(a, TvEvent.TV_INPUT, inputData(b.id), () -> confirm(b, 0), problem -> {
            override = null;
            paint();
            KynthosBlocks.toast(a, problem, NoticeLogic.Kind.ERROR, "Retry", () -> choose(b));
        });
    }

    /** {"to": "hdmi1"} or {"to": "kynthos"} as before; any other input names itself. */
    static String inputData(String id) {
        if (TvInputLogic.isTarget(id)) return TvEvent.inputData(id);
        JsonObject o = new JsonObject();
        o.addProperty("to", id);
        o.addProperty("id", id);
        return o.toString();
    }

    private void confirm(StudioLogic.InputButton b, int step) {
        box.postDelayed(() -> refreshFromTv(() -> {
            boolean there = b.id.equals(snap.inputId) || (TvInputLogic.TO_KYNTHOS.equals(b.id) && snap.inputId.isEmpty())
                    || (TvInputLogic.TO_HDMI1.equals(b.id) && snap.inputIsHdmi1);
            if (there) {
                override = null;
                paint();
                KynthosBlocks.toast(a, StudioLogic.switchedWords(b.label), NoticeLogic.Kind.OK,
                        TvInputLogic.TO_KYNTHOS.equals(b.id) ? null : "Back to Kynthos", () -> choose(kynthosButton()));
            } else if (step + 1 < CONFIRM_STEPS) {
                confirm(b, step + 1);
            } else if (!tvOn) {
                KynthosBlocks.toast(a, "Queued · switches when the TV wakes", NoticeLogic.Kind.WAITING, null, null);
            } else {
                override = null;
                paint();
                KynthosBlocks.toast(a, "The TV did not switch to " + b.label, NoticeLogic.Kind.ERROR, "Retry", () -> choose(b));
            }
        }), CONFIRM_STEP_MS);
    }

    private StudioLogic.InputButton kynthosButton() {
        return new StudioLogic.InputButton(TvInputLogic.TO_KYNTHOS, "Kynthos", false);
    }

    // ------------------------------------------------------------ rename HDMI 1

    private void toggleRename() {
        if (renameBox.getVisibility() == View.VISIBLE) {
            renameBox.setVisibility(View.GONE);
            return;
        }
        buildRename();
        renameBox.setVisibility(View.VISIBLE);
    }

    private void buildRename() {
        renameBox.removeAllViews();
        EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setHint("Name for HDMI 1");
        input.setTextColor(KynthosUi.TEXT);
        input.setHintTextColor(KynthosUi.MUTED);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TvInputLogic.NAME_MAX)});
        input.setText(snap.hdmi1Name);
        input.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3, a));
        int p = KynthosBlocks.cqw(a, 3f);
        input.setPadding(p, KynthosBlocks.cqw(a, 2.2f), p, KynthosBlocks.cqw(a, 2.2f));
        input.setContentDescription("Name for HDMI 1, up to " + TvInputLogic.NAME_MAX + " letters");
        renameBox.addView(input, KynthosUi.matchWidth());
        HorizontalScrollView chips = new HorizontalScrollView(a);
        chips.setHorizontalScrollBarEnabled(false);
        LinearLayout row = KynthosUi.row(a);
        for (String n : TvInputLogic.SUGGESTED_NAMES) row.addView(chip(n, input));
        chips.addView(row);
        LinearLayout.LayoutParams cp = KynthosUi.matchWidth();
        cp.topMargin = KynthosBlocks.cqw(a, 2f);
        renameBox.addView(chips, cp);
        LinearLayout buttons = KynthosUi.row(a);
        TextView save = KynthosBlocks.button(a, "Save", true);
        TextView cancel = KynthosBlocks.button(a, "Cancel", false);
        save.setOnClickListener(v -> saveName(input.getText().toString()));
        cancel.setOnClickListener(v -> renameBox.setVisibility(View.GONE));
        buttons.addView(cancel, KynthosUi.grow());
        LinearLayout.LayoutParams sp = KynthosUi.grow();
        sp.setMarginStart(KynthosBlocks.cqw(a, 2f));
        buttons.addView(save, sp);
        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = KynthosBlocks.cqw(a, 2.4f);
        renameBox.addView(buttons, bp);
    }

    private TextView chip(String n, EditText input) {
        TextView c = KynthosBlocks.text(a, n, 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        int h = KynthosBlocks.cqw(a, 2.6f);
        int v = KynthosBlocks.cqw(a, 1.3f);
        c.setPadding(h, v, h, v);
        c.setBackground(KynthosBlocks.shape(Color.argb(60, 0, 0, 0), KynthosBlocks.LINE, 50, a));
        KynthosViews.focusable(c);
        c.setContentDescription("Name HDMI 1 " + n);
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.setMarginEnd(KynthosBlocks.cqw(a, 1.6f));
        c.setLayoutParams(lp);
        c.setOnClickListener(x -> {
            input.setText("HDMI 1".equals(n) ? "" : n);
            input.setSelection(input.getText().length());
        });
        return c;
    }

    private void saveName(String typed) {
        String clean = TvInputLogic.cleanName(typed);
        renameBox.setVisibility(View.GONE);
        JsonObject d = new JsonObject();
        d.addProperty("hdmi1Name", clean);
        String shown = TvInputLogic.label(clean);
        // The button shows the new name at once; it goes back if the TV does not confirm it.
        pendingName = clean;
        paint();
        TvEvents.send(a, KynthosWall.TV_SETTINGS_SET, d.toString(), () -> {
            KynthosBlocks.toast(a, "HDMI 1 is now \"" + shown + "\" on the TV · sent", NoticeLogic.Kind.OK, null, null);
            confirmName(clean, 0);
        }, problem -> {
            pendingName = null;
            paint();
            KynthosBlocks.toast(a, problem, NoticeLogic.Kind.ERROR, "Retry", () -> saveName(typed));
        });
    }

    private void confirmName(String clean, int step) {
        box.postDelayed(() -> refreshFromTv(() -> {
            if (pendingName == null) return;
            if (clean.equals(snap.hdmi1Name)) {
                pendingName = null;
                paint();
            } else if (step + 1 < CONFIRM_STEPS) {
                confirmName(clean, step + 1);
            } else {
                pendingName = null;
                paint();
                KynthosBlocks.toast(a, tvOn ? "The TV did not take the new name" : "Queued · the name changes when the TV wakes",
                        tvOn ? NoticeLogic.Kind.ERROR : NoticeLogic.Kind.WAITING, null, null);
            }
        }), CONFIRM_STEP_MS);
    }
}
