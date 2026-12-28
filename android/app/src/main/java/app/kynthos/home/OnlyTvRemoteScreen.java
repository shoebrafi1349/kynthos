package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The remote of the round 57 prototype (with the round 62 feel): the dotted rounded-square pad with the square OK
 * key, and a row of Back, Home, Quick panel and the volume rocker with the TV's level. On the TV tab that is all; on
 * the Only TV Remote page the TV power key joins the row and a typing box with the soft keyboard sits below.
 * The old Pad / Trackpad switch is gone: the pad itself takes swipes and taps, and Feel opens from its corner.
 */
final class OnlyTvRemoteScreen implements OnlyTvScreen {
    private static final int COLOR_CRIMSON = Color.parseColor("#d41b3c");
    private static final int COLOR_GREEN = Color.parseColor("#6df0a4");
    private static final float UNREACHABLE_ALPHA = 0.38f;
    private static final int VOLUME_POLLS = 6;
    private static final long VOLUME_POLL_MS = 1500;

    private Activity a;
    private TvRemote tv;
    private FrameLayout pad;
    private TextView fieldIndicator;
    private EditText input;
    private String lastSentText = "";
    /** On the TV tab: no text box and no soft keyboard (the Type button opens Type on TV). */
    private final boolean embedded;
    private RemoteFeel feel;
    private RemoteTouch touch;
    private TextView volumeNumber;
    private static final long VOLUME_KEY_MS = 70;
    private static final long VOLUME_SETTLE_MS = 700;
    private final TvVolumeSteps volumeSteps = new TvVolumeSteps();
    private PcBlocks.Slider volumeSlider;
    private FrameLayout muteKey;
    private boolean volumeRunning;
    private int volumePolls;
    private float cqw;
    /** "The TV forgot this phone" with "Pair again" (round 69); shown when the TV turns a key press down. */
    private View forgotNotice;

    OnlyTvRemoteScreen() {
        this(false);
    }

    OnlyTvRemoteScreen(boolean embedded) {
        this.embedded = embedded;
    }

    @Override
    public View build(Activity activity, TvRemote remote) {
        a = activity;
        tv = remote;
        feel = new RemoteFeel(a);
        touch = new RemoteTouch(feel, new RemoteTouch.Host() {
            @Override
            public void send(TvRemote.Key key) {
                sendKey(key);
            }

            @Override
            public int[] volume() {
                return tv.volume();
            }

            @Override
            public void holdDown(TvRemote.Key key) {
                tv.holdKey(key, true, (ok, problem) -> {
                    if (problem != null) KynthosTasks.toast(a, problem);
                });
            }

            @Override
            public void holdUp(TvRemote.Key key) {
                tv.holdKey(key, false, null);
            }
        });
        cqw = KynthosBlocks.cqw(a, 100) / 100f; // a phone's width at most, also sideways

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Color.TRANSPARENT);
        if (!embedded) root.setPadding(px(5f), 0, px(5f), px(6f));

        if (!GoogleRemoteIdentity.of(a).isPaired()) {
            // The phone has not been paired with the TV yet: the keys would only fail, so offer the set up first.
            root.addView(OnlyTvScreens.note(a, "This phone is not paired with the TV yet. Turn the TV on, then set up the remote once."), matchWidth());
            TextView setUp = KynthosUi.button(a, "Set up the TV remote", KynthosUi.Kind.PRIMARY);
            setUp.setOnClickListener(v -> ConnectTvSheet.open(a, a::recreate, null));
            root.addView(setUp, matchWidth(px(2f)));
        }
        forgotNotice = RemoteForgotNotice.build(a,
                () -> ConnectTvSheet.openCode(a, () -> showForgot(false)));
        forgotNotice.setVisibility(View.GONE);
        root.addView(forgotNotice, matchWidth(px(3f)));
        RemoteForgotNotice.hideWhenPaired(forgotNotice, tv, this::showForgot);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(px(70f), px(70f));
        pp.topMargin = px(5f);
        pp.bottomMargin = px(2f);
        root.addView(buildPad(), pp);
        root.addView(buildKeyRow());
        root.addView(buildVolumeBar(), volumeBarParams());
        checkReachable();
        watchEdges(root);
        if (!embedded) {
            root.addView(buildTypeBox(), matchWidth(px(4f)));
            queryTvField();
            setupKeyboardPersistence();
        }
        return root;
    }

    // ---------------------------------------------------------------- Pad

    private View buildPad() {
        View[] arrows = new View[4];
        TextView[] okOut = new TextView[1];
        pad = OnlyTvPad.build(a, arrows, okOut);
        TvRemote.Key[] keys = {TvRemote.Key.UP, TvRemote.Key.DOWN, TvRemote.Key.LEFT, TvRemote.Key.RIGHT};
        String[] names = {"up", "down", "left", "right"};
        for (int i = 0; i < arrows.length; i++) {
            arrows[i].setContentDescription(names[i]);
            arrows[i].setFocusable(false);
            touch.bindKey(arrows[i], keys[i]);
        }
        TextView ok = okOut[0];
        ok.setContentDescription("OK");
        touch.bindOkStick(ok);
        pad.setContentDescription("Pad: swipe to move, tap for OK");
        touch.bindSwipe(pad);
        return pad;
    }

    // ---------------------------------------------------------------- key row (.keyrow)

    /** Back, Home, Quick panel and the volume rocker with the TV's level in the middle (tap the number to mute). */
    private View buildKeyRow() {
        LinearLayout row = KynthosUi.row(a);
        row.setGravity(Gravity.CENTER);
        row.addView(iconKey("←", "Back", TvRemote.Key.BACK));
        row.addView(spacer(px(3f)));
        row.addView(iconKey("⌂", "Home", TvRemote.Key.HOME));
        row.addView(spacer(px(3f)));
        row.addView(iconKey("☰", "Quick panel", TvRemote.Key.QUICK));
        if (!embedded) {
            row.addView(spacer(px(3f)));
            row.addView(powerKey());
        }
        row.addView(spacer(px(3f)));
        row.addView(buildRocker());
        return row;
    }

    /** The PC tab's volume line for the TV: a round mute button and a slider that sets the TV's level. */
    private View buildVolumeBar() {
        LinearLayout row = KynthosUi.row(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        muteKey = new FrameLayout(a);
        KynthosViews.focusable(muteKey);
        muteKey.setOnClickListener(v -> {
            feel.play(v, RemoteFeel.Kind.SOFT);
            sendKey(TvRemote.Key.MUTE);
        });
        showMuted(false);
        row.addView(muteKey, new LinearLayout.LayoutParams(px(12f), px(12f)));
        volumeSlider = new PcBlocks.Slider(a, 0, false);
        volumeSlider.setContentDescription("TV volume");
        volumeSlider.setOnChange((percent, done) -> aimVolume(percent));
        LinearLayout.LayoutParams sp = KynthosUi.grow();
        sp.setMarginStart(px(3f));
        row.addView(volumeSlider, sp);
        return row;
    }

    private LinearLayout.LayoutParams volumeBarParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(3.1f);
        lp.setMarginStart(px(9.7f));
        lp.setMarginEnd(px(9.7f));
        return lp;
    }

    private void showMuted(boolean muted) {
        muteKey.removeAllViews();
        muteKey.addView(KynthosBlocks.icon(a, muted ? KynthosBlocks.Icon.SPEAKER_MUTED : KynthosBlocks.Icon.SPEAKER, 4.6f, KynthosUi.TEXT),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        muteKey.setBackground(KynthosBlocks.shape(muted ? KynthosUi.ACCENT_DIM : KynthosBlocks.GLASS, KynthosBlocks.LINE,
                muted && PhoneTheme.look() ? 3.2f : 50, a)); // 3.2: the corners the other keys get
        muteKey.setContentDescription(muted ? "Unmute the TV" : "Mute the TV");
    }

    /** The slider moved: the TV only knows up and down, so step there. */
    private void aimVolume(int percent) {
        int[] v = tv.volume();
        if (v == null || v[1] <= 0) return; // the TV has not said its level: the next report puts the slider right
        int wanted = Math.round(percent * v[1] / 100f);
        volumeNumber.setText(String.valueOf(wanted));
        volumeSteps.aim(wanted, v[0]);
        if (!volumeRunning) {
            volumeRunning = true;
            stepVolume();
        }
    }

    private void stepVolume() {
        if (!volumeNumber.isAttachedToWindow()) {
            volumeSteps.stop();
            volumeRunning = false;
            return;
        }
        TvVolumeSteps.Step step = volumeSteps.next();
        if (step == TvVolumeSteps.Step.NONE) {
            volumeNumber.postDelayed(this::settleVolume, VOLUME_SETTLE_MS);
            return;
        }
        tv.sendKey(step == TvVolumeSteps.Step.UP ? TvRemote.Key.VOLUME_UP : TvRemote.Key.VOLUME_DOWN, (ok, problem) -> {
            if (problem != null) volumeSteps.stop();
            onKeyResult(ok, problem);
        });
        volumeNumber.postDelayed(this::stepVolume, VOLUME_KEY_MS);
    }

    /** The keys are through: the TV's own report decides whether some were lost. */
    private void settleVolume() {
        int[] v = tv.volume();
        if (volumeSlider.isPressed() || volumeSteps.correct(v == null ? -1 : v[0])) {
            stepVolume();
            return;
        }
        volumeRunning = false;
        refreshVolume();
    }

    private View iconKey(String glyph, String description, TvRemote.Key key) {
        TextView b = KynthosBlocks.text(a, glyph, 4.6f, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM);
        b.setGravity(Gravity.CENTER);
        b.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 50, a));
        b.setFocusable(false);
        b.setContentDescription(description);
        touch.bindKey(b, key);
        b.setLayoutParams(new LinearLayout.LayoutParams(px(12f), px(12f)));
        return b;
    }

    private View powerKey() {
        FrameLayout f = new FrameLayout(a);
        f.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 50, a));
        f.addView(KynthosBlocks.icon(a, KynthosBlocks.Icon.POWER, 4.6f, KynthosUi.TEXT),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        f.setContentDescription("Power");
        f.setFocusable(false);
        touch.bindKey(f, TvRemote.Key.POWER);
        f.setLayoutParams(new LinearLayout.LayoutParams(px(12f), px(12f)));
        return f;
    }

    private View buildRocker() {
        LinearLayout rocker = KynthosUi.row(a);
        rocker.setGravity(Gravity.CENTER_VERTICAL);
        rocker.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 6, a));
        rocker.addView(rockerKey("−", "Volume down", TvRemote.Key.VOLUME_DOWN));
        volumeNumber = KynthosBlocks.text(a, "--", 3.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        volumeNumber.setGravity(Gravity.CENTER);
        volumeNumber.setMinWidth(px(6f));
        volumeNumber.setContentDescription("TV volume, tap to mute");
        volumeNumber.setOnClickListener(v -> {
            feel.play(v, RemoteFeel.Kind.SOFT);
            sendKey(TvRemote.Key.MUTE);
        });
        rocker.addView(volumeNumber, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(12f)));
        rocker.addView(rockerKey("+", "Volume up", TvRemote.Key.VOLUME_UP));
        volumeNumber.postDelayed(this::refreshVolume, 900);
        return rocker;
    }

    private View rockerKey(String glyph, String description, TvRemote.Key key) {
        TextView b = KynthosBlocks.text(a, glyph, 5f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(false);
        b.setContentDescription(description);
        touch.bindKey(b, key);
        b.setLayoutParams(new LinearLayout.LayoutParams(px(10f), px(12f)));
        return b;
    }

    /** Shows the level the TV last reported; keeps asking a few times while it has not said. */
    private void refreshVolume() {
        if (volumeNumber == null) return;
        int[] v = tv.volume();
        if (v != null) {
            if (volumeRunning) return;
            volumeNumber.setText(String.valueOf(v[0]));
            if (v[1] > 0) volumeSlider.show(Math.round(v[0] * 100f / v[1]), tv.muted());
            showMuted(tv.muted());
            return;
        }
        if (volumePolls++ < VOLUME_POLLS) volumeNumber.postDelayed(this::refreshVolume, VOLUME_POLL_MS);
    }

    // ---------------------------------------------------------------- Type Box (Only TV Remote page)

    private View buildTypeBox() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, a));
        box.setPadding(px(4f), px(2.8f), px(4f), px(2.8f));

        LinearLayout labelRow = KynthosUi.row(a);
        TextView title = KynthosBlocks.text(a, "TYPING INTO THE TV", 2.7f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        fieldIndicator = KynthosBlocks.text(a, "No text box open on the TV", 2.7f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        labelRow.addView(title);
        labelRow.addView(spacer(px(2f)));
        labelRow.addView(fieldIndicator, KynthosUi.grow());
        box.addView(labelRow, matchWidth());

        LinearLayout inputRow = KynthosUi.row(a);
        input = new EditText(a);
        input.setSingleLine(true);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(4.4f));
        input.setTextColor(KynthosUi.TEXT);
        input.setHintTextColor(KynthosUi.MUTED);
        input.setBackground(null);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        input.setOnEditorActionListener((v, actionId, e) -> {
            tv.sendKey(TvRemote.Key.OK, null);
            return true;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                onTextChangedSend(s.toString());
            }
        });

        int goSize = px(10f);
        TextView sendBtn = KynthosBlocks.text(a, "⏎", 5f, Color.WHITE, KynthosUi.Weight.BOLD);
        sendBtn.setGravity(Gravity.CENTER);
        sendBtn.setBackground(KynthosBlocks.shape(COLOR_CRIMSON, 0, 50, a));
        sendBtn.setFocusable(false);
        sendBtn.setOnClickListener(v -> tv.sendKey(TvRemote.Key.OK, null));

        inputRow.addView(input, KynthosUi.grow());
        inputRow.addView(sendBtn, new LinearLayout.LayoutParams(goSize, goSize));
        box.addView(inputRow, matchWidth(px(1.4f)));
        return box;
    }

    private void onTextChangedSend(String text) {
        if (text.equals(lastSentText)) return;
        lastSentText = text;
        String cleaned = TvEvent.cleanText(text, TvEvent.MAX_TEXT_CHARS);
        TvEvents.send(a, TvEvent.TYPE_TEXT, TvEvent.textData(cleaned), null, null);
    }

    private void queryTvField() {
        tv.currentTextField((fieldName, prob) -> {
            if (fieldName != null && !fieldName.trim().isEmpty()) {
                fieldIndicator.setText("● " + fieldName.trim());
                fieldIndicator.setTextColor(COLOR_GREEN);
            } else {
                fieldIndicator.setText("No text box open on the TV");
                fieldIndicator.setTextColor(KynthosUi.MUTED);
            }
        });
    }

    private void setupKeyboardPersistence() {
        input.post(() -> {
            input.requestFocus();
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_FORCED);
        });
    }

    private void keepKeyboardOpen() {
        if (input == null) return;
        input.post(() -> {
            input.requestFocus();
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_FORCED);
        });
    }

    /**
     * Round 62: while this screen is showing, Kynthos on the TV may say its D-pad hit the end of a row;
     * the phone then gives the two low taps and the pad nudges, when the Bump switch is on.
     */
    private void watchEdges(View root) {
        RemoteEdgeWatcher watcher = new RemoteEdgeWatcher(a, this::onEdge);
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                watcher.start(); // the Bump switch is checked when an edge arrives, so flipping it needs no restart
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                watcher.stop();
            }
        });
    }

    private void onEdge(RemoteEdgeLogic.Edge edge) {
        if (!feel.endBump()) return;
        feel.play(pad, RemoteFeel.Kind.REJECT);
        int[] to = RemoteEdgeLogic.nudge(edge.dir, px(1.6f));
        pad.animate().translationX(to[0]).translationY(to[1]).setDuration(70)
                .withEndAction(() -> pad.animate().translationX(0).translationY(0).setDuration(150)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(3f)).start())
                .start();
    }

    /** Greys the pad out while the TV cannot be reached, and brings it back as soon as it can. */
    private void setReachable(boolean reachable) {
        if (pad != null) pad.setAlpha(reachable ? 1f : UNREACHABLE_ALPHA);
    }

    private void checkReachable() {
        if (!GoogleRemoteIdentity.of(a).isPaired()) return;
        tv.status((status, problem) -> {
            if (status != null) setReachable(status.state != TvRemote.State.UNREACHABLE);
        });
    }

    /** One long low buzz and a grey pad for "can't reach the TV"; any other problem is only said. */
    private void onKeyResult(Boolean ok, String problem) {
        if (problem == null) {
            setReachable(true);
            showForgot(false);
            return;
        }
        if (GoogleRemote.PAIR_AGAIN.equals(problem)) {
            // The TV turned the phone down: offer "Pair again" above the pad instead of a toast that can't be acted on.
            showForgot(true);
            KynthosTasks.toast(a, RemoteForgotNotice.TOAST);
            return;
        }
        if (GoogleRemote.UNREACHABLE.equals(problem)) {
            setReachable(false);
            feel.play(pad, RemoteFeel.Kind.BUZZ);
        }
        KynthosTasks.toast(a, problem);
    }

    /** Shows or hides the "TV forgot this phone" notice; the pad dims while it shows. */
    private void showForgot(boolean show) {
        if (forgotNotice == null) return;
        forgotNotice.setVisibility(show ? View.VISIBLE : View.GONE);
        if (pad != null) pad.setAlpha(show ? RemoteForgotNotice.PAD_ALPHA : 1f);
    }

    private void sendKey(TvRemote.Key key) {
        if (volumeNumber != null && (key == TvRemote.Key.VOLUME_UP || key == TvRemote.Key.VOLUME_DOWN
                || key == TvRemote.Key.MUTE)) {
            volumePolls = 0;
            volumeNumber.postDelayed(this::refreshVolume, 600);
        }
        tv.sendKey(key, this::onKeyResult);
        keepKeyboardOpen();
    }

    private int px(float valCqw) {
        return Math.round(valCqw * cqw);
    }

    private View spacer(int widthPx) {
        View v = new View(a);
        v.setLayoutParams(new LinearLayout.LayoutParams(widthPx, 1));
        return v;
    }

    private LinearLayout.LayoutParams matchWidth() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams matchWidth(int topPx) {
        LinearLayout.LayoutParams lp = matchWidth();
        lp.topMargin = topPx;
        return lp;
    }
}
