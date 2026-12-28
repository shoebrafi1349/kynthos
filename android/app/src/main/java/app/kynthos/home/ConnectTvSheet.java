package app.kynthos.home;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Round 130: "Connect your TV". The phone looks for the TV by itself, one tap makes the TV show its code
 * ({@link GoogleRemotePairing}), and the sixth character connects. Playing PC games on the TV is a separate step
 * at the end. Every way to pair the remote opens this sheet: the Home card, Settings, and the "forgot" notice.
 */
final class ConnectTvSheet {
    private static final long GIVE_UP_MS = 8000;
    private static final int KEYS_PER_ROW = 6;

    private final Activity a;
    private final Runnable onPaired;
    private final Runnable openRemote;
    private final BottomSheetDialog dialog;
    private final LinearLayout panel;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable giveUp = () -> showNotFound(false);

    private TvFinder finder;
    private List<TvFinder.Tv> tvs = new ArrayList<>();
    private TvFinder.Tv tv;
    private GoogleRemotePairing session;
    private boolean asking;
    private boolean checking;
    private boolean onCodeScreen;
    private boolean paired;
    private boolean toRemote;
    private String typed = "";
    private LinearLayout boxes;
    private TextView lead;
    private TextView message;
    private EditText typedAddress;

    private ConnectTvSheet(Activity a, Runnable onPaired, Runnable openRemote) {
        this.a = a;
        this.onPaired = onPaired;
        this.openRemote = openRemote;
        LinearLayout body = new LinearLayout(a);
        dialog = KynthosBlocks.sheet(a, body);
        panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        body.addView(panel, KynthosUi.matchWidth());
        dialog.getBehavior().setSkipCollapsed(true);
        dialog.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        dialog.setOnKeyListener((d, code, event) -> onHardwareKey(code, event));
        dialog.setOnDismissListener(d -> {
            stopLooking();
            closeSession();
            io.shutdown();
            if (!paired || a.isFinishing() || a.isDestroyed()) return;
            this.onPaired.run();
            if (toRemote) this.openRemote.run();
        });
    }

    /**
     * Opens the sheet and starts looking. {@code onPaired} runs when the sheet closes after a TV was paired;
     * {@code openRemote} shows the remote, or is null where there is none to open.
     */
    static void open(Activity a, Runnable onPaired, Runnable openRemote) {
        ConnectTvSheet s = new ConnectTvSheet(a, onPaired, openRemote);
        s.look();
        s.dialog.show();
    }

    /** The TV forgot this phone: asks the known TV for a code at once, or looks for it when no address is known. */
    static void openCode(Activity a, Runnable onPaired) {
        ConnectTvSheet s = new ConnectTvSheet(a, onPaired, null);
        String host = GoogleRemote.host(a);
        if (host.isEmpty()) s.look();
        else s.ask(new TvFinder.Tv(GoogleRemote.name(a), host));
        s.dialog.show();
    }

    // ---------------------------------------------------------------- Looking

    private void look() {
        stopLooking();
        tvs = new ArrayList<>();
        screen("Connect your TV", "Turn the TV on. The phone finds it by itself.");
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, cqw(5f), 0, cqw(5f));
        ProgressBar spin = new ProgressBar(a);
        spin.setIndeterminateTintList(ColorStateList.valueOf(KynthosUi.ACCENT));
        row.addView(spin, new LinearLayout.LayoutParams(cqw(7f), cqw(7f)));
        LinearLayout.LayoutParams tp = KynthosUi.wrap();
        tp.setMarginStart(cqw(3.4f));
        row.addView(KynthosBlocks.text(a, "Looking for your TV", 4f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR), tp);
        panel.addView(row, KynthosUi.matchWidth());
        button("Cancel", false, dialog::dismiss);
        finder = new TvFinder(a, found -> {
            tvs = found;
            // A TV that starts late still shows up, but not over an address someone is typing.
            if (typedAddress == null || typedAddress.getText().length() == 0) showFound();
        });
        finder.start();
        main.postDelayed(giveUp, GIVE_UP_MS);
    }

    private void stopLooking() {
        main.removeCallbacks(giveUp);
        if (finder != null) finder.stop();
        finder = null;
    }

    private void showFound() {
        main.removeCallbacks(giveUp);
        screen(tvs.size() > 1 ? "Which TV?" : "Is this your TV?", "Tap it, and it shows a code.");
        for (TvFinder.Tv t : tvs) addTv(t);
        link("My TV is not here", () -> showNotFound(true));
    }

    private void addTv(TvFinder.Tv t) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(cqw(20f));
        row.setPadding(cqw(4f), cqw(3f), cqw(4f), cqw(3f));
        row.setBackground(KynthosBlocks.shape(tint(33), tint(128), 5f, a));
        row.addView(icon(app.kynthos.stream.R.drawable.ic_tv_monitor, KynthosUi.ACCENT), new LinearLayout.LayoutParams(cqw(9f), cqw(9f)));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, t.name, 4.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(a, "On, same Wi-Fi", 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        LinearLayout.LayoutParams wp = KynthosUi.grow();
        wp.setMarginStart(cqw(3.6f));
        wp.setMarginEnd(cqw(2f));
        row.addView(words, wp);
        row.addView(KynthosBlocks.text(a, "Connect", 4f, KynthosUi.ACCENT, KynthosUi.Weight.SEMIBOLD), KynthosUi.wrap());
        KynthosViews.focusable(row);
        row.setContentDescription("Connect " + t.name);
        row.setOnClickListener(v -> ask(t));
        add(row, 3.4f);
    }

    /** What to check when nothing answered, and the TV's address as the last way in. */
    private void showNotFound(boolean chosen) {
        if (chosen) stopLooking(); // otherwise the search goes on behind this screen
        screen(chosen ? "Find my TV" : "No TV found yet", "Check these, then look again:");
        bullet("The TV is on, not only in standby");
        bullet("The phone and TV use the same Wi-Fi");
        button("Look again", true, this::look);
        add(KynthosBlocks.text(a, "Or type its address (on the TV: Settings, Network)", 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR), 4.6f);
        EditText address = new EditText(a);
        typedAddress = address;
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("192.168.1.20");
        address.setHintTextColor(KynthosUi.MUTED);
        address.setTextColor(KynthosUi.TEXT);
        address.setTextSize(16);
        address.setPadding(cqw(3.6f), cqw(3f), cqw(3.6f), cqw(3f));
        address.setBackground(KynthosBlocks.shape(Color.argb(18, 255, 255, 255), KynthosBlocks.LINE, 4f, a));
        address.setContentDescription("The TV's address");
        add(address, 2f);
        button("Connect to this address", false, () -> {
            String host = address.getText().toString().trim();
            if (TvFinder.usableHost(host)) ask(new TvFinder.Tv("Your TV", host));
            else say("An address looks like 192.168.1.20.");
        });
        note();
    }

    // ---------------------------------------------------------------- The code

    /** Asks {@code target} to show its code. Also "Show it again". */
    private void ask(TvFinder.Tv target) {
        if (asking || checking) return;
        stopLooking();
        closeSession();
        tv = target;
        asking = true;
        showCode();
        GoogleRemoteIdentity id = GoogleRemoteIdentity.of(a);
        io.execute(() -> {
            GoogleRemotePairing fresh = new GoogleRemotePairing(id, clientName());
            String problem = null;
            try {
                fresh.begin(target.host);
            } catch (GoogleRemotePairing.PairingException e) {
                problem = e.getMessage();
            } catch (IOException | RuntimeException e) {
                problem = "Could not reach the TV. Check that it is on and on the same Wi-Fi as this phone.";
            }
            String p = problem;
            main.post(() -> {
                asking = false;
                if (gone()) {
                    fresh.close();
                    return;
                }
                if (p != null) {
                    fresh.close();
                    lead.setText(target.name + " did not show a code.");
                    say(p);
                    return;
                }
                session = fresh;
                lead.setText(target.name + " is showing it now.");
            });
        });
    }

    private void showCode() {
        screen("Type the code on your TV", "Asking " + tv.name + " for a code...");
        typed = "";
        onCodeScreen = true;
        boxes = new LinearLayout(a);
        add(boxes, 4.4f);
        note();
        drawBoxes(false);
        for (int i = 0; i < CodePad.KEYS.length(); i += KEYS_PER_ROW) {
            LinearLayout row = new LinearLayout(a);
            row.setBaselineAligned(false); // the smaller "Delete" would sit lower than the keys
            for (int k = i; k < Math.min(i + KEYS_PER_ROW, CodePad.KEYS.length()); k++) {
                String key = String.valueOf(CodePad.KEYS.charAt(k));
                addKey(row, key, 1f, () -> type(key));
            }
            if (i + KEYS_PER_ROW >= CodePad.KEYS.length()) addKey(row, "Delete", 2f, this::deleteOne);
            add(row, i == 0 ? 2f : 1.8f);
        }
        link("No code on the TV? Show it again", () -> ask(tv));
    }

    private void addKey(LinearLayout row, String label, float weight, Runnable onTap) {
        TextView k = KynthosBlocks.text(a, label, weight > 1 ? 4.2f : 5.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        k.setGravity(Gravity.CENTER);
        k.setBackground(KynthosBlocks.shape(Color.argb(23, 255, 255, 255), 0, 3.4f, a));
        KynthosViews.focusable(k);
        k.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            onTap.run();
        });
        // A key two wide also covers the gap between the two.
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(weight > 1 ? cqw(1.8f) : 0, cqw(13f), weight);
        if (row.getChildCount() > 0) lp.setMarginStart(cqw(1.8f));
        row.addView(k, lp);
    }

    private void type(String key) {
        if (session == null || checking || !onCodeScreen) return;
        typed = CodePad.add(typed, key);
        say("");
        drawBoxes(false);
        if (CodePad.isFull(typed)) send();
    }

    private void deleteOne() {
        if (checking) return;
        typed = CodePad.delete(typed);
        say("");
        drawBoxes(false);
    }

    private boolean onHardwareKey(int code, KeyEvent event) {
        if (!onCodeScreen || event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (code == KeyEvent.KEYCODE_DEL) {
            deleteOne();
            return true;
        }
        String key = String.valueOf((char) event.getUnicodeChar()).toUpperCase(java.util.Locale.US);
        if (!CodePad.isKey(key)) return false;
        type(key);
        return true;
    }

    private void drawBoxes(boolean wrong) {
        boxes.removeAllViews();
        for (int i = 0; i < GoogleRemotePairing.CODE_LENGTH; i++) {
            TextView b = KynthosBlocks.text(a, i < typed.length() ? typed.substring(i, i + 1) : "", 7f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
            b.setGravity(Gravity.CENTER);
            int line = wrong ? KynthosUi.WARN : i == typed.length() ? KynthosUi.ACCENT : KynthosBlocks.LINE;
            b.setBackground(KynthosBlocks.shape(Color.argb(18, 255, 255, 255), line, 3.4f, a));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, cqw(15f), 1f);
            if (i > 0) lp.setMarginStart(cqw(1.8f));
            boxes.addView(b, lp);
        }
        boxes.setContentDescription(typed.isEmpty() ? "Code, empty" : "Code " + typed.replace("", " ").trim());
        if (wrong && ValueAnimator.areAnimatorsEnabled()) {
            float d = cqw(2.4f);
            ObjectAnimator.ofFloat(boxes, View.TRANSLATION_X, 0, -d, d, -d * .6f, d * .6f, 0).setDuration(360).start();
        }
    }

    private void send() {
        GoogleRemotePairing current = session;
        TvFinder.Tv target = tv;
        String code = typed;
        checking = true;
        message.setTextColor(KynthosUi.MUTED);
        message.setText("Connecting");
        io.execute(() -> {
            String problem = null;
            boolean retype = false;
            try {
                current.finish(code);
            } catch (GoogleRemotePairing.PairingException e) {
                problem = e.wrongCode ? "That is not the code on the TV. Try again." : e.getMessage();
                retype = e.wrongCode;
            } catch (IOException | RuntimeException e) {
                problem = "That code has run out. Tap \"Show it again\" for a new one.";
            }
            boolean accepted = problem == null;
            if (accepted) GoogleRemote.setTv(a, target.host, target.name);
            boolean ready = accepted && kynthosIsOnTv();
            String p = problem;
            boolean keep = retype;
            main.post(() -> {
                checking = false;
                if (accepted) {
                    session = null;
                    new GoogleRemote(a).reset();
                    paired = true;
                    if (!gone()) showDone(ready);
                    else if (!a.isFinishing() && !a.isDestroyed()) onPaired.run(); // closed while the TV was answering
                    return;
                }
                if (gone()) return;
                if (!keep) closeSession();
                typed = "";
                drawBoxes(true);
                say(p);
            });
        });
    }

    /** True when the TV's Kynthos has told the PC about itself, so games already play there. Off the main thread. */
    private boolean kynthosIsOnTv() {
        try {
            KynthosConfig config = KynthosConfig.load(a);
            if (config == null) return false;
            JsonObject answer = new KynthosApi(config).tvState();
            return TvState.now(answer, System.currentTimeMillis()) != null;
        } catch (Exception e) {
            return false; // the PC is asleep or away: the set up is offered, and it can be skipped
        }
    }

    // ---------------------------------------------------------------- Connected

    private void showDone(boolean ready) {
        panel.removeAllViews();
        onCodeScreen = false;
        ImageView tick = icon(app.kynthos.stream.R.drawable.ic_check, KynthosUi.OK);
        int p = cqw(3.4f);
        tick.setPadding(p, p, p, p);
        GradientDrawable round = new GradientDrawable();
        round.setShape(GradientDrawable.OVAL);
        round.setColor(KynthosUi.OK_DIM);
        tick.setBackground(round);
        LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(cqw(15f), cqw(15f));
        kp.bottomMargin = cqw(3f);
        panel.addView(tick, kp);
        heading(tv.name + " is connected", "This phone is now its remote.");
        LinearLayout rows = KynthosBlocks.rows(a);
        if (ready) {
            KynthosBlocks.row(a, rows, "PC games on this TV", null,
                    KynthosBlocks.text(a, "Ready", 3.8f, KynthosUi.OK, KynthosUi.Weight.SEMIBOLD));
        } else {
            LinearLayout row = KynthosBlocks.row(a, rows, "Play PC games on it too", "Needs Kynthos on the TV, about 5 minutes",
                    KynthosBlocks.text(a, "Set up", 3.8f, KynthosUi.ACCENT, KynthosUi.Weight.SEMIBOLD));
            KynthosViews.focusable(row);
            row.setOnClickListener(v -> showGames());
        }
        add(rows, 3f);
        if (openRemote != null) button("Open the remote", true, this::leaveToRemote);
        button("Done", openRemote == null, dialog::dismiss);
    }

    private void showGames() {
        boolean guide = TvPaired.hasGuide(app.kynthos.stream.BuildConfig.SETUP_GUIDE_URL);
        screen("Play PC games on the TV", "");
        bullet(guide ? "On the TV, open the Downloader app and type the address in the guide."
                : "Install Kynthos on the TV, or ask the person who set up your PC to do it.");
        bullet("Open Kynthos on the TV. It finds your PC and shows a number.");
        bullet("Check that the PC shows the same number, then press Allow there.");
        if (guide) button("Open the guide", true, this::openGuide);
        button(guide ? "Later" : "Done", !guide, dialog::dismiss);
    }

    private void leaveToRemote() {
        toRemote = true;
        dialog.dismiss();
    }

    private void openGuide() {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(app.kynthos.stream.BuildConfig.SETUP_GUIDE_URL)));
        } catch (RuntimeException e) {
            KynthosTasks.toast(a, "No browser to open the guide");
        }
    }

    // ---------------------------------------------------------------- Pieces

    private boolean gone() {
        return a.isFinishing() || a.isDestroyed() || !dialog.isShowing();
    }

    private void closeSession() {
        GoogleRemotePairing s = session;
        session = null;
        // Closing says goodbye over the network, which Android refuses on the main thread.
        if (s != null && !io.isShutdown()) io.execute(s::close);
    }

    /** The name the TV lists the phone under. */
    private static String clientName() {
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        return model.isEmpty() ? "Kynthos phone" : "Kynthos " + model;
    }

    private void screen(String title, String under) {
        panel.removeAllViews();
        onCodeScreen = false;
        message = null;
        typedAddress = null;
        heading(title, under);
    }

    private void heading(String title, String under) {
        panel.addView(KynthosBlocks.text(a, title, 6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.matchWidth());
        lead = KynthosBlocks.text(a, under, 3.8f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        if (!under.isEmpty()) add(lead, 1f);
    }

    private void bullet(String s) {
        LinearLayout row = new LinearLayout(a);
        row.addView(KynthosBlocks.text(a, "\u2022", 3.8f, KynthosUi.ACCENT, KynthosUi.Weight.BOLD));
        LinearLayout.LayoutParams wp = KynthosUi.grow();
        wp.setMarginStart(cqw(2.6f));
        row.addView(KynthosBlocks.text(a, s, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR), wp);
        add(row, 2.4f);
    }

    /** The line where a problem is said. It keeps its height, so the keys do not jump. */
    private void note() {
        message = KynthosBlocks.text(a, "", 3.6f, KynthosUi.WARN, KynthosUi.Weight.REGULAR);
        message.setMinHeight(cqw(5.4f));
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(message, 1.8f);
    }

    private void say(String text) {
        if (message == null) return;
        message.setTextColor(KynthosUi.WARN);
        message.setText(text);
    }

    private void button(String label, boolean primary, Runnable onTap) {
        TextView b = KynthosBlocks.button(a, label, primary);
        b.setOnClickListener(v -> onTap.run());
        add(b, 3.4f);
    }

    private void link(String label, Runnable onTap) {
        TextView t = KynthosBlocks.text(a, label, 3.8f, KynthosUi.ACCENT, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(KynthosUi.dp(a, 44));
        KynthosViews.focusable(t);
        t.setOnClickListener(v -> onTap.run());
        add(t, 1.6f);
    }

    private ImageView icon(int drawable, int color) {
        ImageView i = new ImageView(a);
        i.setImageResource(drawable);
        i.setImageTintList(ColorStateList.valueOf(color));
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return i;
    }

    private void add(View v, float topCqw) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = cqw(topCqw);
        panel.addView(v, lp);
    }

    private static int tint(int alpha) {
        return Color.argb(alpha, Color.red(KynthosUi.ACCENT), Color.green(KynthosUi.ACCENT), Color.blue(KynthosUi.ACCENT));
    }

    private int cqw(float v) {
        return KynthosBlocks.cqw(a, v);
    }
}
