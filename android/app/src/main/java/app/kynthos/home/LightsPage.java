package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

/**
 * The round 97 Lights page body: status and brightness, colour (wheel, strength, code, saved colours, match the
 * game), effect tiles, parts, night times and "give the lights back". It is driven by the PC's own lists (effects,
 * parts) and degrades to what an older PC sends. Every change goes out through {@link Host#post}.
 */
final class LightsPage {
    interface Host {
        /** POST /pc/lights with this change; the host repaints by calling render again with the answer. */
        void post(Map<String, Object> change);

        void takeOver();

        /** POST /pc/lights/handback (the page has already asked the user). */
        void giveBack();
    }

    private static final String PREFS = "kynthos_lights";
    private static final String KEY_SAVED = "saved";
    static final String DEFAULT_SAVED = "#7dd3fc,#ff2d2d,#a855f7,#22c55e,#ffb020,#ffffff";
    private static final int MAX_SAVED = 10;
    private static final long THROTTLE_MS = 150;

    private final Activity a;
    private final LinearLayout body;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Runnable> pending = new java.util.HashMap<>();
    private final Map<String, Long> lastSent = new java.util.HashMap<>();
    private KynthosHardware.Lights lights;
    private KynthosHardware.Lights deferred;
    private String error;
    private int dragging;

    LightsPage(Activity activity, LinearLayout body, Host host) {
        this.a = activity;
        this.body = body;
        this.host = host;
    }

    // ---------------------------------------------------------------- saved colours (pure helpers)

    /** Puts hex first, drops a repeat and keeps the newest ten. */
    static String addSaved(String csv, String hex) {
        String h = hex.trim().toLowerCase(java.util.Locale.US);
        List<String> out = new ArrayList<>();
        out.add(h);
        for (String s : csv.split(",")) {
            String t = s.trim().toLowerCase(java.util.Locale.US);
            if (!t.isEmpty() && !t.equals(h) && out.size() < MAX_SAVED) out.add(t);
        }
        return android.text.TextUtils.join(",", out);
    }

    static String removeSaved(String csv, String hex) {
        List<String> out = new ArrayList<>();
        for (String s : csv.split(",")) {
            String t = s.trim();
            if (!t.isEmpty() && !t.equalsIgnoreCase(hex.trim())) out.add(t);
        }
        return android.text.TextUtils.join(",", out);
    }

    private SharedPreferences prefs() {
        return a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private String savedCsv() {
        return prefs().getString(KEY_SAVED, DEFAULT_SAVED);
    }

    // ---------------------------------------------------------------- entry points

    void showError(String sentence) {
        error = sentence == null || sentence.isEmpty() ? null : sentence;
        if (lights != null) render(lights);
    }

    void render(KynthosHardware.Lights l) {
        if (dragging > 0) {
            deferred = l;
            return;
        }
        lights = l;
        deferred = null;
        body.removeAllViews();
        if (error != null) body.addView(infoBox(error, KynthosUi.DANGER, KynthosUi.DANGER_DIM), SubPage.top(a, 1));
        addHero(l);
        LinearLayout rest = column();
        rest.setAlpha(l.on ? 1f : 0.45f);
        addColour(rest, l);
        addEffects(rest, l);
        addParts(rest, l);
        body.addView(rest, KynthosUi.matchWidth());
        addNight(l);
        addFooter();
        KynthosMotion.pressAll(body);
    }

    // ---------------------------------------------------------------- small builders

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    private TextView label(String s) {
        return SetBlocks.groupLabel(a, s);
    }

    private View infoBox(String text, int ink, int fill) {
        TextView t = KynthosBlocks.text(a, text, 3.3f, ink, KynthosUi.Weight.REGULAR);
        int p = KynthosBlocks.cqw(a, 3.2f);
        t.setPadding(p, p, p, p);
        t.setBackground(KynthosBlocks.shape(fill, Color.TRANSPARENT, 3f, a));
        return t;
    }

    private LinearLayout headerRow(LinearLayout into, String title, String right) {
        LinearLayout h = KynthosUi.row(a);
        h.setGravity(Gravity.BOTTOM);
        h.addView(label(title), KynthosUi.grow());
        if (right != null && !right.isEmpty()) h.addView(rightNote(right));
        into.addView(h, KynthosUi.matchWidth());
        return h;
    }

    private TextView rightNote(String s) {
        TextView t = KynthosBlocks.text(a, s, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        t.setPadding(0, 0, 0, KynthosBlocks.cqw(a, 1.6f));
        return t;
    }

    private void toggleRow(LinearLayout rows, String label, String small, boolean on, String key) {
        View t = KynthosBlocks.toggle(a, on, v -> host.post(LightsLogic.change(key, v)));
        LinearLayout r = KynthosBlocks.row(a, rows, label, small, t);
        r.setMinimumHeight(KynthosUi.dp(a, 44));
        r.setOnClickListener(v -> t.performClick());
    }

    private View chip(String text, boolean selected, View.OnClickListener click) {
        TextView t = KynthosBlocks.text(a, text, 3.4f, selected ? KynthosUi.ON_ACCENT : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(KynthosUi.dp(a, 44));
        t.setMinHeight(KynthosUi.dp(a, 44));
        t.setPadding(KynthosBlocks.cqw(a, 3), 0, KynthosBlocks.cqw(a, 3), 0);
        t.setBackground(KynthosBlocks.shape(selected ? KynthosUi.ACCENT : KynthosUi.SURFACE_2, selected ? KynthosUi.ACCENT : KynthosUi.BORDER, 3f, a));
        KynthosViews.focusable(t);
        t.setOnClickListener(click);
        return t;
    }

    private View dotSwatch(int argb, boolean ring, int sizeDp) {
        View v = new View(a);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(argb);
        g.setStroke(KynthosUi.dp(a, 2), ring ? Color.WHITE : KynthosUi.BORDER);
        v.setBackground(g);
        v.setMinimumWidth(KynthosUi.dp(a, sizeDp));
        v.setMinimumHeight(KynthosUi.dp(a, sizeDp));
        return v;
    }

    // ---------------------------------------------------------------- throttle

    /** Sends at most one change per key every 150 ms while a finger moves; done sends the final value at once. */
    private void sendContinuous(String key, Map<String, Object> change, boolean done) {
        Runnable queued = pending.remove(key);
        if (queued != null) handler.removeCallbacks(queued);
        long now = android.os.SystemClock.uptimeMillis();
        Long last = lastSent.get(key);
        long wait = done || last == null ? 0 : Math.max(0, last + THROTTLE_MS - now);
        Runnable send = () -> {
            pending.remove(key);
            lastSent.put(key, android.os.SystemClock.uptimeMillis());
            host.post(change);
        };
        if (wait == 0) {
            send.run();
        } else {
            pending.put(key, send);
            handler.postDelayed(send, wait);
        }
    }

    private void drag(boolean done) {
        if (!done) {
            dragging = Math.max(dragging, 1);
            return;
        }
        dragging = 0;
        if (deferred != null) render(deferred);
    }

    private PcBlocks.Slider slider(int value, TextView readout, String suffix, String key, LightsSliderMap map) {
        PcBlocks.Slider s = new PcBlocks.Slider(a, value, false);
        s.setOnChange((v, done) -> {
            if (readout != null) readout.setText(v + suffix);
            drag(done);
            sendContinuous(key, map.change(v), done);
        });
        return s;
    }

    /** Turns a slider value into the request body. */
    private interface LightsSliderMap {
        Map<String, Object> change(int value);
    }

    // ---------------------------------------------------------------- hero

    private void addHero(KynthosHardware.Lights l) {
        LinearLayout bar = KynthosUi.row(a);
        bar.setMinimumHeight(KynthosUi.dp(a, 56));
        LinearLayout text = column();
        text.addView(KynthosBlocks.text(a, l.on ? "Lights on" : "Lights off", 5f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        text.addView(KynthosBlocks.text(a, LightsLogic.heroLine(l), 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        bar.addView(text, KynthosUi.grow());
        View t = KynthosBlocks.toggle(a, l.on, v -> host.post(LightsLogic.change("on", v)));
        bar.addView(t);
        bar.setOnClickListener(v -> t.performClick());
        KynthosViews.focusable(bar);
        body.addView(colourBand(l), SubPage.top(a, 1));
        body.addView(bar, SubPage.top(a, 2));
        LinearLayout line = KynthosUi.row(a);
        line.addView(KynthosBlocks.text(a, "☀", 4.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        TextView n = KynthosBlocks.text(a, l.brightness + "%", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        line.addView(slider(l.brightness, n, "%", "brightness", v -> LightsLogic.change("brightness", LightsLogic.clampBrightness(v))),
                KynthosUi.grow());
        n.setPadding(KynthosBlocks.cqw(a, 3f), 0, 0, 0);
        line.addView(n);
        body.addView(line, SubPage.top(a, 1));
    }

    /** A strip showing the colour now: the chosen colour, or the rainbow when the effect makes its own. */
    private View colourBand(KynthosHardware.Lights l) {
        View v = new View(a);
        int[] hsv = LightsLogic.hsvOf(l);
        int mine = KynthosHardware.colorOf(LightsLogic.hsvToHex(hsv[0], hsv[1], 100));
        GradientDrawable g;
        if (LightsLogic.currentEffect(l).uses_colour) {
            g = new GradientDrawable();
            g.setColor(mine);
        } else {
            g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {
                    0xFFFF3B3B, 0xFFFFB020, 0xFF22C55E, 0xFF38BDF8, 0xFFA855F7});
        }
        g.setCornerRadius(KynthosBlocks.cqw(a, 3f));
        v.setBackground(g);
        v.setAlpha(l.on ? 1f : 0.3f);
        v.setMinimumHeight(KynthosUi.dp(a, 56));
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, KynthosUi.dp(a, 56)));
        return v;
    }

    // ---------------------------------------------------------------- colour

    private void addColour(LinearLayout into, KynthosHardware.Lights l) {
        KynthosHardware.Effect fx = LightsLogic.currentEffect(l);
        int[] hsv = LightsLogic.hsvOf(l);
        headerRow(into, "Colour", fx.uses_colour ? (l.match_game ? "from the game" : LightsLogic.colourName(hsv[0], hsv[1])) : "");
        if (!fx.uses_colour) {
            into.addView(infoBox(fx.name + " makes its own colours, so there is nothing to pick. Choose "
                    + colourEffectNames(l) + " to use one colour.", KynthosUi.TEXT, KynthosBlocks.GLASS), KynthosUi.matchWidth());
            return;
        }
        String[] modes = {"Pick a colour", "Match the game"};
        into.addView(KynthosBlocks.seg(a, modes, l.match_game ? 1 : 0,
                i -> host.post(LightsLogic.change("match_game", i == 1))), SubPage.top(a, 1));
        if (l.match_game) {
            addMatchGame(into, hsv);
            return;
        }
        addPicker(into, hsv);
    }

    private String colourEffectNames(KynthosHardware.Lights l) {
        List<String> names = new ArrayList<>();
        for (KynthosHardware.Effect e : LightsLogic.effectsOf(l)) if (e.uses_colour && e.name != null) names.add(e.name);
        if (names.isEmpty()) return "another effect";
        if (names.size() == 1) return names.get(0);
        return android.text.TextUtils.join(", ", names.subList(0, names.size() - 1)) + " or " + names.get(names.size() - 1);
    }

    private void addMatchGame(LinearLayout into, int[] hsv) {
        into.addView(SetBlocks.para(a, "When a game starts, the lights take the main colour of its cover."), KynthosUi.matchWidth());
        LinearLayout rows = KynthosBlocks.rows(a);
        View sw = dotSwatch(KynthosHardware.colorOf(LightsLogic.hsvToHex(hsv[0], hsv[1], 100)), false, 24);
        sw.setLayoutParams(new LinearLayout.LayoutParams(KynthosUi.dp(a, 24), KynthosUi.dp(a, 24)));
        LinearLayout r = KynthosBlocks.row(a, rows, "Between games", "no game running: your own colour", sw);
        r.setMinimumHeight(KynthosUi.dp(a, 44));
        r.setOnClickListener(v -> host.post(LightsLogic.change("match_game", false)));
        into.addView(rows, SubPage.top(a, 1));
    }

    private void addPicker(LinearLayout into, int[] hsv) {
        ColorWheel wheel = new ColorWheel(a);
        wheel.setColour(hsv[0], hsv[1]);
        int[] cur = {hsv[0], hsv[1]};
        wheel.setOnPick((h, s, done) -> {
            cur[0] = h;
            cur[1] = s;
            drag(done);
            sendContinuous("colour", LightsLogic.colourChange(h, s, 100), done);
        });
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 268), KynthosUi.dp(a, 268));
        wp.gravity = Gravity.CENTER_HORIZONTAL;
        wp.topMargin = KynthosBlocks.cqw(a, 2f);
        into.addView(wheel, wp);
        into.addView(codeRow(hsv), KynthosUi.matchWidth());
        LinearLayout line = KynthosUi.row(a);
        line.addView(KynthosBlocks.text(a, "Strength", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        TextView n = KynthosBlocks.text(a, hsv[1] + "%", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        PcBlocks.Slider s = slider(hsv[1], n, "%", "colour", v -> LightsLogic.colourChange(hsv[0], v, 100));
        LinearLayout.LayoutParams sp = KynthosUi.grow();
        sp.setMarginStart(KynthosBlocks.cqw(a, 3f));
        line.addView(s, sp);
        line.addView(n);
        into.addView(line, SubPage.top(a, 1));
        into.addView(label("Saved colours"), KynthosUi.matchWidth());
        into.addView(savedRow(LightsLogic.hsvToHex(hsv[0], hsv[1], 100)), KynthosUi.matchWidth());
    }

    private View codeRow(int[] hsv) {
        String hex = LightsLogic.hsvToHex(hsv[0], hsv[1], 100);
        LinearLayout row = KynthosUi.row(a);
        View big = dotSwatch(KynthosHardware.colorOf(hex), false, 44);
        row.addView(big, new LinearLayout.LayoutParams(KynthosUi.dp(a, 44), KynthosUi.dp(a, 44)));
        EditText code = new EditText(a);
        code.setText(hex);
        code.setSingleLine(true);
        code.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(7)});
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        code.setImeOptions(EditorInfo.IME_ACTION_DONE);
        code.setTypeface(android.graphics.Typeface.MONOSPACE);
        code.setTextColor(KynthosUi.TEXT);
        code.setMinHeight(KynthosUi.dp(a, 44));
        code.setContentDescription("Colour code");
        code.setOnEditorActionListener((v, action, ev) -> {
            applyCode(code, hex);
            return false;
        });
        code.setOnFocusChangeListener((v, focus) -> {
            if (!focus) applyCode(code, hex);
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 120), -2);
        cp.setMarginStart(KynthosBlocks.cqw(a, 3f));
        row.addView(code, cp);
        return row;
    }

    private void applyCode(EditText code, String current) {
        String typed = code.getText().toString();
        if (typed.equalsIgnoreCase(current)) return;
        int[] hsv = LightsLogic.hexToHsv(typed);
        if (hsv == null) {
            code.setText(current);
            showError("Use a code like #FF2D2D");
            return;
        }
        host.post(LightsLogic.colourChange(hsv[0], hsv[1], 100));
    }

    private View savedRow(String currentHex) {
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = KynthosUi.row(a);
        TextView plus = KynthosBlocks.text(a, "+", 5f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        plus.setGravity(Gravity.CENTER);
        plus.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 20f, a));
        plus.setContentDescription("Save this colour");
        KynthosViews.focusable(plus);
        plus.setOnClickListener(v -> {
            prefs().edit().putString(KEY_SAVED, addSaved(savedCsv(), currentHex)).apply();
            KynthosBlocks.toast(a, "Colour saved");
            render(lights);
        });
        row.addView(plus, new LinearLayout.LayoutParams(KynthosUi.dp(a, 44), KynthosUi.dp(a, 44)));
        for (String hex : savedCsv().split(",")) {
            String h = hex.trim();
            int[] hsv = LightsLogic.hexToHsv(h);
            if (hsv == null) continue;
            View d = dotSwatch(KynthosHardware.colorOf(h), h.equalsIgnoreCase(currentHex), 44);
            d.setContentDescription("Use " + h);
            KynthosViews.focusable(d);
            d.setOnClickListener(v -> host.post(LightsLogic.colourChange(hsv[0], hsv[1], 100)));
            d.setOnLongClickListener(v -> {
                prefs().edit().putString(KEY_SAVED, removeSaved(savedCsv(), h)).apply();
                KynthosBlocks.toast(a, "Removed");
                render(lights);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 44), KynthosUi.dp(a, 44));
            lp.setMarginStart(KynthosBlocks.cqw(a, 2.4f));
            row.addView(d, lp);
        }
        scroll.addView(row);
        return scroll;
    }

    // ---------------------------------------------------------------- effects

    private void addEffects(LinearLayout into, KynthosHardware.Lights l) {
        headerRow(into, "Effect", "runs on the lights");
        List<KynthosHardware.Effect> all = LightsLogic.effectsOf(l);
        KynthosHardware.Effect cur = LightsLogic.currentEffect(l);
        int[] hsv = LightsLogic.hsvOf(l);
        int base = KynthosHardware.colorOf(LightsLogic.hsvToHex(hsv[0], hsv[1], 100));
        for (int i = 0; i < all.size(); i += 3) {
            LinearLayout line = KynthosUi.row(a);
            for (int j = i; j < i + 3; j++) {
                LinearLayout.LayoutParams lp = KynthosUi.grow();
                lp.setMarginEnd(j % 3 == 2 ? 0 : KynthosBlocks.cqw(a, 2f));
                lp.height = KynthosUi.dp(a, 80);
                if (j >= all.size()) {
                    line.addView(new View(a), lp);
                    continue;
                }
                KynthosHardware.Effect e = all.get(j);
                EffectTile tile = new EffectTile(a);
                tile.bind(e.id, e.name, LightsLogic.partsLabel(e, l.parts), e == cur, e.uses_colour, base);
                tile.setOnClickListener(v -> host.post(LightsLogic.change("effect", e.id)));
                line.addView(tile, lp);
            }
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            rp.topMargin = KynthosBlocks.cqw(a, 2f);
            into.addView(line, rp);
        }
        for (String note : LightsLogic.fallbackNotes(cur, all, l.parts)) {
            into.addView(infoBox(note, KynthosUi.WARN, KynthosUi.WARN_DIM), SubPage.top(a, 2));
        }
        if (LightsLogic.hasSpeed(cur)) addSpeed(into, l);
        if (LightsLogic.hasWaveStyles(cur)) addWaveStyles(into, l, cur);
    }

    private void addSpeed(LinearLayout into, KynthosHardware.Lights l) {
        into.addView(label("Speed"), KynthosUi.matchWidth());
        LinearLayout line = KynthosUi.row(a);
        line.addView(KynthosBlocks.text(a, "🐢", 4.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        int value = l.speed == null ? 50 : l.speed;
        line.addView(slider(value, null, "", "speed", v -> LightsLogic.change("speed", LightsLogic.clampSpeed(v))), KynthosUi.grow());
        line.addView(KynthosBlocks.text(a, "🐇", 4.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        into.addView(line, KynthosUi.matchWidth());
    }

    private void addWaveStyles(LinearLayout into, KynthosHardware.Lights l, KynthosHardware.Effect cur) {
        into.addView(label("Wave style"), KynthosUi.matchWidth());
        LinearLayout line = KynthosUi.row(a);
        int selected = l.wave_style == null ? 1 : l.wave_style;
        for (int n = 1; n <= cur.styles; n++) {
            int style = n;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 52), KynthosUi.dp(a, 44));
            lp.setMarginEnd(KynthosBlocks.cqw(a, 2f));
            line.addView(chip(String.valueOf(n), n == selected, v -> host.post(LightsLogic.change("wave_style", style))), lp);
        }
        into.addView(line, KynthosUi.matchWidth());
        into.addView(SetBlocks.para(a, "The board has four wave styles; the graphics card has one, so it keeps its own."), KynthosUi.matchWidth());
    }

    // ---------------------------------------------------------------- parts

    private void addParts(LinearLayout into, KynthosHardware.Lights l) {
        List<KynthosHardware.Part> parts = l.parts == null ? new ArrayList<KynthosHardware.Part>() : l.parts;
        int lit = 0;
        int present = 0;
        for (KynthosHardware.Part p : parts) {
            if (!p.present) continue;
            present++;
            if (p.enabled) lit++;
        }
        headerRow(into, "Parts", parts.isEmpty() ? "" : lit + " of " + present + " lit");
        LinearLayout rows = KynthosBlocks.rows(a);
        for (KynthosHardware.Part p : parts) {
            String small = !p.present ? "not found on this PC"
                    : "gpu".equals(p.kind) ? "lights on the graphics card" : "fans, cooler and board lights";
            if (!p.present) {
                KynthosBlocks.row(a, rows, p.name, small, null).setAlpha(0.45f);
                continue;
            }
            View t = KynthosBlocks.toggle(a, p.enabled, v -> host.post(LightsLogic.partChange(p.id, v)));
            LinearLayout r = KynthosBlocks.row(a, rows, p.name, small, t);
            r.setMinimumHeight(KynthosUi.dp(a, 44));
            r.setOnClickListener(v -> t.performClick());
        }
        KynthosBlocks.row(a, rows, "Memory", "this RAM has no lights", null).setAlpha(0.45f);
        into.addView(rows, KynthosUi.matchWidth());
    }

    // ---------------------------------------------------------------- night

    private void addNight(KynthosHardware.Lights l) {
        boolean times = LightsLogic.minutes(l.night_from) >= 0 && LightsLogic.minutes(l.night_to) >= 0;
        Calendar now = Calendar.getInstance();
        int nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        String right = "";
        if (times && l.off_at_night) right = LightsLogic.isNightNow(l.night_from, l.night_to, nowMin) ? "night time now" : "daytime now";
        LinearLayout head = KynthosUi.row(a);
        head.setGravity(Gravity.BOTTOM);
        head.addView(label("Off at night"), KynthosUi.grow());
        if (!right.isEmpty()) head.addView(rightNote(right));
        body.addView(head, KynthosUi.matchWidth());
        LinearLayout rows = KynthosBlocks.rows(a);
        String small = times ? LightsLogic.nightSummary(l.off_at_night, l.night_from, l.night_to) : "11 pm to 7 am";
        toggleRow(rows, "Turn off at night", small, l.off_at_night, "off_at_night");
        body.addView(rows, KynthosUi.matchWidth());
        if (times) {
            LinearLayout line = column();
            line.setAlpha(l.off_at_night ? 1f : 0.45f);
            LinearLayout buttons = KynthosUi.row(a);
            buttons.addView(timeButton("Off from", l.night_from, true), KynthosUi.grow());
            LinearLayout.LayoutParams second = KynthosUi.grow();
            second.setMarginStart(KynthosBlocks.cqw(a, 2f));
            buttons.addView(timeButton("Back on at", l.night_to, false), second);
            line.addView(buttons, SubPage.top(a, 2));
            View bar = dayBar(l, nowMin);
            LinearLayout.LayoutParams barLp = (LinearLayout.LayoutParams) bar.getLayoutParams();
            barLp.topMargin = KynthosBlocks.cqw(a, 2.5f);
            line.addView(bar, barLp);
            line.addView(dayTicks(), KynthosUi.matchWidth());
            body.addView(line, KynthosUi.matchWidth());
        }
        if (l.off_while_asleep != null) {
            LinearLayout sleep = KynthosBlocks.rows(a);
            toggleRow(sleep, "Also off while the PC sleeps", "back on when it wakes", l.off_while_asleep, "off_while_asleep");
            body.addView(sleep, SubPage.top(a, 3));
        }
    }

    private View timeButton(String caption, String hhmm, boolean isFrom) {
        LinearLayout b = column();
        b.setMinimumHeight(KynthosUi.dp(a, 56));
        b.setGravity(Gravity.CENTER_VERTICAL);
        int p = KynthosBlocks.cqw(a, 3f);
        b.setPadding(p, p / 2, p, p / 2);
        b.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 3f, a));
        b.addView(KynthosBlocks.text(a, caption, 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        b.addView(KynthosBlocks.text(a, LightsLogic.formatTime(hhmm), 4.4f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        KynthosViews.focusable(b);
        b.setOnClickListener(v -> openTimeSheet(isFrom, LightsLogic.minutes(hhmm)));
        return b;
    }

    private View dayBar(KynthosHardware.Lights l, int nowMin) {
        return LightsTimePicker.dayBarView(a, LightsLogic.nightSegments(l.night_from, l.night_to),
                nowMin, "Night hours across the day");
    }

    private View dayTicks() {
        return LightsTimePicker.dayTicksView(a);
    }

    // ---------------------------------------------------------------- time sheet

    private void openTimeSheet(boolean isFrom, int startMinutes) {
        int[] options = isFrom ? new int[] {22 * 60, 23 * 60, 0, 60} : new int[] {6 * 60, 7 * 60, 8 * 60, 9 * 60};
        LightsTimePicker.openTimeSheet(a,
                isFrom ? "Lights off from" : "Lights back on at",
                isFrom ? "Every night the lights go off at this time." : "Every morning they come back at this time.",
                startMinutes, options,
                picked -> host.post(LightsLogic.nightTimeChange(isFrom, picked)));
    }

    // ---------------------------------------------------------------- footer

    private void addFooter() {
        TextView back = KynthosBlocks.button(a, "Give the lights back", false);
        back.setMinHeight(KynthosUi.dp(a, 48));
        back.setOnClickListener(v -> KynthosBlocks.confirm(a, "Give the lights back?",
                "The other lights app takes over again and shows what it had before. Kynthos stops changing them, "
                        + "including Match the game and Off at night. You can take them back any time from this page.",
                "Keep Kynthos in charge", "Give them back", host::giveBack).show());
        body.addView(back, SubPage.top(a, 5));
        body.addView(SetBlocks.para(a, "Effects run on the lights themselves, so they stay smooth and keep going even if Kynthos closes."),
                KynthosUi.matchWidth());
    }
}
