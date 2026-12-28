package app.kynthos.home;

import android.content.Context;
import android.util.TypedValue;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RectShape;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.DateFormat;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * TV Game page (round 44 frame A, round 46 motion):
 * One fixed focus slot the games travel through; logo sits to the right of
 * the focused cover; Play and "..." sit at the bottom right; soft radial vignette;
 * small AM/PM clock; and full approved motion set.
 */
final class GamesHome {
    static final String APPS_LABEL = "Apps";
    private static final int SHARP_QUICK_SETTINGS_SCAN = 0x000c009f;
    private static final long TICK_MS = 15_000L;
    private static final int LOGO_W_REQUEST = 700;

    private final HomeHost host;
    private final TvPcCalls calls;
    private final HoldOk holdOk = new HoldOk();
    private final PreflightDrawer preflight;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<String> heroHeld = new ArrayList<>();

    private FrameLayout stage;
    private FrameLayout heroBox;
    private ImageView heroA;
    private ImageView heroB;
    private ImageView heroFront;
    private View vignetteView;
    private HomeComfort comfort;
    private LinearLayout clockBlock;
    private TextView clockTime;
    private TextView clockDate;
    private FrameLayout wheelContainer;
    private View focusRing;
    private FrameLayout logoBox;
    private ImageView logoImage;
    private TextView titleFallback;
    private LinearLayout buttonsBox;
    private TextView playButton;
    private TextView pickButton;
    private TextView dotsButton;

    private final List<KynthosApi.LibraryEntry> gamesList = new ArrayList<>();
    private final List<GameCoverView> coverViews = new ArrayList<>();
    private int selectedIndex = 0;
    private String shownKey;
    private KynthosApi.CurrentSession currentSession;
    private KynthosApi.History currentHistory;
    private Runnable heroSwap;

    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            refreshClock();
            handler.postDelayed(this, TICK_MS);
        }
    };

    GamesHome(HomeHost host, TvPcCalls calls, TonightRow tonight) {
        this.host = host;
        this.calls = calls;
        this.preflight = new PreflightDrawer(host);
    }

    boolean isShowing() {
        return stage != null && stage.getParent() != null;
    }

    /** Safe margins changed in the Look. */
    void refreshComfort() {
        if (stage != null && comfort != null) comfort.applySafe(stage, heroBox, vignetteView);
    }

    View view() {
        return stage;
    }

    boolean onBack() {
        return preflight.cancel();
    }

    boolean focusShelf() {
        if (!isShowing()) return false;
        if (selectedIndex >= 0 && selectedIndex < coverViews.size()) {
            return coverViews.get(selectedIndex).requestFocus();
        }
        return playButton != null && playButton.requestFocus();
    }

    void show(View above, String keepTag) {
        hide();
        FrameLayout root = host.root();
        build();
        int at = above == null ? root.getChildCount() : root.indexOfChild(above) + 1;
        root.addView(stage, at, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        KynthosLayers.of(root).join(stage);
        View drawn = stage;
        stage.post(() -> {
            if (stage != drawn) return; // drawn again since
            resolveSelection(keepTag);
            populateWheel();
            updateWheelPositions(0, false, true);
            // Settings opened from another app draws this home underneath: the games are there, the focus stays in the panel.
            if (!host.panelOpen()) focusCurrentCover();
        });
    }

    void hide() {
        if (heroSwap != null) handler.removeCallbacks(heroSwap);
        handler.removeCallbacks(clockTick);
        FrameLayout root = host.root();
        if (stage != null) root.removeView(stage);
        stage = null;
        shownKey = null;
        heroFront = null;
        coverViews.clear();
    }

    void release() {
        preflight.dismiss();
        for (String u : heroHeld) KynthosImages.drop(u, TvTokens.HERO_W_PX);
        heroHeld.clear();
        hide();
    }

    private void resolveSelection(String keepTag) {
        gamesList.clear();
        // Round 64: the Windows Desktop tile is the last entry of the wheel (none when the host has no Windows Desktop).
        gamesList.addAll(DesktopTile.gamesWithTile(host.games(), host.desktopTile()));
        if (gamesList.isEmpty()) return;
        selectedIndex = 0;
        if (keepTag != null) {
            String prefix = FamilyHome.TAG_GAME;
            String key = keepTag.startsWith(prefix) ? keepTag.substring(prefix.length()) : keepTag;
            for (int i = 0; i < gamesList.size(); i++) {
                if (key.equals(gamesList.get(i).game_key)) {
                    selectedIndex = i;
                    break;
                }
            }
        }
    }

    private void build() {
        Context c = host.activity();
        TvUi ui = host.ui();
        stage = new FrameLayout(c);
        stage.setBackgroundColor(TvUi.PAGE);
        stage.setClipChildren(false);

        buildHeroBox(c);
        buildVignette(c, ui);
        buildClock(c, ui);
        buildWheel(c, ui);
        buildFocusRing(c, ui);
        buildLogoBox(c, ui);
        buildBottomRightButtons(c, ui);

        // Round 55: Safe margins keep everything but the picture in from the edges.
        comfort = new HomeComfort(host);
        comfort.applySafe(stage, heroBox, vignetteView);
        fetchSessionAndHistory();
        handler.post(clockTick);
    }

    private void buildHeroBox(Context c) {
        heroBox = new FrameLayout(c);
        heroA = new ImageView(c);
        heroB = new ImageView(c);
        for (ImageView h : new ImageView[]{heroA, heroB}) {
            h.setScaleType(ImageView.ScaleType.CENTER_CROP);
            h.setAlpha(0f);
            heroBox.addView(h, HomeViews.match());
        }
        heroFront = heroA;
        stage.addView(heroBox, HomeViews.match());
    }

    private void buildVignette(Context c, TvUi ui) {
        vignetteView = new View(c);
        ShapeDrawable vig = new ShapeDrawable(new RectShape());
        vig.setShaderFactory(new ShapeDrawable.ShaderFactory() {
            @Override
            public Shader resize(int w, int h) {
                float cx = w * 0.56f;
                float cy = h * 0.48f;
                float rx = w * 0.72f;
                float ry = h * 0.70f;
                int alpha = (int) (GamePageLogic.VIGNETTE_STRENGTH * 255);
                RadialGradient g = new RadialGradient(cx, cy, ry,
                        new int[]{TvUi.page(0), TvUi.page(0), TvUi.page(alpha)},
                        new float[]{0f, 0.01f, 1f},
                        Shader.TileMode.CLAMP);
                Matrix m = new Matrix();
                m.setScale(rx / ry, 1f, cx, cy);
                g.setLocalMatrix(m);
                return g;
            }
        });
        vignetteView.setBackground(vig);
        stage.addView(vignetteView, HomeViews.match());
    }

    private void buildClock(Context c, TvUi ui) {
        clockBlock = new LinearLayout(c);
        clockBlock.setOrientation(LinearLayout.VERTICAL);
        clockBlock.setGravity(Gravity.END);
        float scale = GamePageLogic.CLOCK_SCALE;

        clockTime = ui.text("", 5.4f * scale, Color.WHITE, KynthosUi.Weight.MEDIUM, 1);
        clockTime.setShadowLayer(ui.cq(0.6f), 0, ui.cq(0.1f), Color.argb(178, 0, 0, 0));
        clockTime.setGravity(Gravity.END);
        clockTime.setIncludeFontPadding(false);
        clockTime.setEllipsize(null);
        clockBlock.addView(clockTime, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        clockDate = ui.text("", 1.5f * scale, (TvUi.TEXT & 0x00FFFFFF) | (225 << 24), KynthosUi.Weight.MEDIUM, 1);
        clockDate.setGravity(Gravity.END);
        clockDate.setShadowLayer(ui.cq(0.6f), 0, ui.cq(0.1f), Color.argb(178, 0, 0, 0));
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dp.topMargin = ui.cq(0.4f);
        clockBlock.addView(clockDate, dp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ui.cq(32f), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        lp.rightMargin = ui.cq(TvTokens.SAFE_MARGIN_CQ);
        lp.topMargin = ui.cq(2.6f);
        stage.addView(clockBlock, lp);
        refreshClock();
    }

    private void refreshClock() {
        if (clockTime == null || stage == null) return;
        Context c = host.activity();
        Date now = new Date();
        boolean is24 = KynthosClock.is24();
        if (is24) {
            clockTime.setText(new SimpleDateFormat("H:mm", Locale.US).format(now));
        } else {
            String timeStr = new SimpleDateFormat("h:mm a", Locale.US).format(now).toLowerCase(Locale.US);
            int space = timeStr.indexOf(' ');
            if (space > 0) {
                SpannableString span = new SpannableString(timeStr);
                span.setSpan(new RelativeSizeSpan(2.3f / 5.4f), space, timeStr.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                clockTime.setText(span);
            } else {
                clockTime.setText(timeStr);
            }
        }
        SimpleDateFormat df = new SimpleDateFormat("EEE d MMM", Locale.US);
        clockDate.setText(df.format(now));
    }

    private void buildWheel(Context c, TvUi ui) {
        wheelContainer = new FrameLayout(c);
        wheelContainer.setClipChildren(false);

        float leftCq = TvTokens.SAFE_MARGIN_CQ + GamePageLogic.WHEEL_X_CQ;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ui.cq(26f), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.TOP);
        lp.leftMargin = ui.cq(leftCq);
        stage.addView(wheelContainer, lp);
    }

    private void buildFocusRing(Context c, TvUi ui) {
        focusRing = new View(c);
        final int rad = ui.cq(1.1f);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(rad);
        ring.setStroke(ui.cq(0.30f), TvUi.ringColor());
        focusRing.setBackground(ring);
        focusRing.setFocusable(false);

        float leftCq = TvTokens.SAFE_MARGIN_CQ + GamePageLogic.WHEEL_X_CQ;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ui.cq(GamePageLogic.slotWidthCq(0)),
                ui.cq(GamePageLogic.slotHeightCq(0)));
        lp.leftMargin = ui.cq(leftCq);
        lp.topMargin = ui.cq(GamePageLogic.slotTopCq(0));
        stage.addView(focusRing, lp);
    }

    private void buildLogoBox(Context c, TvUi ui) {
        float leftCq = TvTokens.SAFE_MARGIN_CQ + GamePageLogic.WHEEL_X_CQ
                + GamePageLogic.slotWidthCq(0) + 2.6f;
        int wPx = ui.cq(26.0f);
        int hPx = ui.cq(8.0f);

        logoBox = new FrameLayout(c);
        logoBox.setClipChildren(false);
        int pad = ui.cq(0.6f);
        logoBox.setPadding(pad, pad, pad, pad);

        logoImage = new ImageView(c);
        logoImage.setScaleType(ImageView.ScaleType.FIT_START);
        logoBox.addView(logoImage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START | Gravity.CENTER_VERTICAL));

        titleFallback = ui.text("", 2.2f, TvUi.TEXT, KynthosUi.Weight.BOLD, 2);
        logoBox.addView(titleFallback, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(wPx, hPx, Gravity.START | Gravity.TOP);
        lp.leftMargin = ui.cq(leftCq);
        lp.topMargin = ui.cq(GamePageLogic.slotTopCq(0) + 0.95f);
        stage.addView(logoBox, lp);
    }

    private void buildBottomRightButtons(Context c, TvUi ui) {
        buttonsBox = new LinearLayout(c);
        buttonsBox.setOrientation(LinearLayout.HORIZONTAL);
        buttonsBox.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        buttonsBox.setClipChildren(false);

        float btnTextSize = GamePageLogic.clampTextMin(1.25f);
        playButton = createPlayButton(c, ui, btnTextSize);
        buttonsBox.addView(playButton);

        pickButton = createPickButton(c, ui, btnTextSize);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.setMarginStart(ui.cq(0.7f));
        buttonsBox.addView(pickButton, pp);

        dotsButton = createDotsButton(c, ui, btnTextSize);
        int dPx = ui.cq(2.6f);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(dPx, dPx);
        dp.setMarginStart(ui.cq(0.7f));
        buttonsBox.addView(dotsButton, dp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        lp.rightMargin = ui.cq(5.0f);
        lp.bottomMargin = ui.cq(5.0f);
        stage.addView(buttonsBox, lp);

        wirePlayKeys(playButton);
        wirePickKeys(pickButton);
        wireDotsKeys(dotsButton);
    }

    private TextView createPlayButton(Context c, TvUi ui, float btnTextSize) {
        TextView btn = new TextView(c);
        btn.setTextColor(TvUi.DAY_INK);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.cq(btnTextSize));
        KynthosGlyphs.withPlayIcon(btn, "Play");
        btn.setTypeface(KynthosUi.font(c, KynthosUi.Weight.SEMIBOLD));
        btn.setPadding(ui.cq(2.2f), ui.cq(0.6f), ui.cq(2.2f), ui.cq(0.6f));
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);

        final GradientDrawable playBg = new GradientDrawable();
        playBg.setColor(TvUi.DAY);
        playBg.setCornerRadius(ui.cq(4.0f));
        btn.setBackground(playBg);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setOnFocusChangeListener((v, has) -> {
            playBg.setColor(has ? TvUi.TEXT : TvUi.DAY);
            playBg.setStroke(has ? ui.cq(0.30f) : 0, TvUi.ringColor());
            btn.setTextColor(has ? TvUi.DARK_TEXT : TvUi.DAY_INK);
            TvMotion.grow(v, has, 1.06f);
        });
        return btn;
    }

    private TextView createPickButton(Context c, TvUi ui, float btnTextSize) {
        TextView btn = new TextView(c);
        btn.setText("Pick for me");
        btn.setTextColor(TvUi.TEXT);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.cq(btnTextSize));
        btn.setTypeface(KynthosUi.font(c, KynthosUi.Weight.SEMIBOLD));
        btn.setPadding(ui.cq(1.6f), ui.cq(0.6f), ui.cq(1.6f), ui.cq(0.6f));
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);

        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(ui.cq(4.0f));
        bg.setColor((TvUi.SURFACE & 0x00FFFFFF) | (153 << 24));
        bg.setStroke(ui.cq(0.08f), Color.argb(76, 255, 255, 255));
        btn.setBackground(bg);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setOnFocusChangeListener((v, has) -> {
            bg.setStroke(ui.cq(has ? 0.22f : 0.08f), has ? TvUi.ringColor() : Color.argb(76, 255, 255, 255));
            TvMotion.grow(v, has, 1.06f);
        });
        return btn;
    }

    private void wirePickKeys(View pick) {
        pick.setOnClickListener(v -> TvPickDialog.open(host,
                currentHistory != null ? currentHistory : host.history(),
                currentSession == null ? null : currentSession.app_uuid));
        pick.setOnKeyListener((v, code, e) -> {
            if (e.getScanCode() == SHARP_QUICK_SETTINGS_SCAN) return false;
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            boolean fast = e.getRepeatCount() > 0;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (playButton != null) playButton.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (dotsButton != null) dotsButton.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) { step(-1, fast); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) { step(1, fast); return true; }
            return false;
        });
    }

    private TextView createDotsButton(Context c, TvUi ui, float btnTextSize) {
        TextView btn = new TextView(c);
        btn.setText("···");
        btn.setTextColor(TvUi.TEXT);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.cq(btnTextSize));
        btn.setTypeface(KynthosUi.font(c, KynthosUi.Weight.BOLD));

        final GradientDrawable dotsBg = new GradientDrawable();
        dotsBg.setShape(GradientDrawable.OVAL);
        dotsBg.setColor((TvUi.SURFACE & 0x00FFFFFF) | (153 << 24));
        dotsBg.setStroke(ui.cq(0.08f), Color.argb(76, 255, 255, 255));
        btn.setBackground(dotsBg);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setOnFocusChangeListener((v, has) -> {
            dotsBg.setStroke(ui.cq(has ? 0.22f : 0.08f), has ? TvUi.ringColor() : Color.argb(76, 255, 255, 255));
            TvMotion.grow(v, has, 1.06f);
        });
        return btn;
    }

    private void populateWheel() {
        if (wheelContainer == null) return;
        wheelContainer.removeAllViews();
        coverViews.clear();
        Context c = host.activity();
        TvUi ui = host.ui();

        for (int i = 0; i < gamesList.size(); i++) {
            KynthosApi.LibraryEntry g = gamesList.get(i);
            GameCoverView cv = new GameCoverView(c, ui);
            final int index = i;
            // OK on the focused cover plays the game (hold OK opens its options); on another cover it selects it.
            cv.setOnClickListener(v -> {
                if (index == selectedIndex) playCurrent();
                else selectGame(index);
            });
            wireCoverDpad(cv);

            int dist = distanceOf(i);
            int w = ui.cq(GamePageLogic.slotWidthCq(dist));
            int h = ui.cq(GamePageLogic.slotHeightCq(dist));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
            lp.topMargin = ui.cq(GamePageLogic.slotTopCq(dist));
            wheelContainer.addView(cv, lp);

            bindCoverData(cv, g, dist);
            coverViews.add(cv);
        }
    }

    private void bindCoverData(GameCoverView cv, KynthosApi.LibraryEntry g, int dist) {
        boolean running = isGameRunning(g);
        boolean fav = host.store().isGameFavorite(g.game_key);
        String recent = getRecentText(g);
        boolean installed = g.exe_exists || DesktopTile.isTile(g);
        cv.bind(g, host.api(), dist, running, fav, recent, installed);
    }

    private void updateWheelPositions(int dir, boolean fast, boolean immediate) {
        if (gamesList.isEmpty() || selectedIndex < 0 || selectedIndex >= gamesList.size()) return;
        KynthosApi.LibraryEntry cur = gamesList.get(selectedIndex);

        for (int i = 0; i < coverViews.size(); i++) {
            GameCoverView cv = coverViews.get(i);
            int before = cv.getCurrentDistance();
            int dist = distanceOf(i);
            bindCoverData(cv, gamesList.get(i), dist);
            // A cover that goes round the back of the loop is moved without animation; at that end it is invisible.
            if (immediate || GamePageLogic.jumpedRoundBack(before, dist, gamesList.size())) {
                cv.animateToSlot(dist, false, true);
            } else {
                cv.animateToSlot(dist, fast, TvMotion.reduced);
            }
        }

        pulseRing();
        updateLogo(cur, dir, fast);
        scheduleHeroSwap(cur, dir, fast, immediate);
        shownKey = cur.game_key;
    }

    private void focusCurrentCover() {
        if (selectedIndex >= 0 && selectedIndex < coverViews.size()) {
            coverViews.get(selectedIndex).requestFocus();
        }
    }

    private void step(int dir, boolean fast) {
        if (gamesList.isEmpty()) return;
        int count = gamesList.size();
        int next = GamePageLogic.nextIndex(selectedIndex, dir, count);
        if (next < 0) {
            nudgeWheel(dir); // a short list has a real end
            return;
        }
        boolean wrapped = GamePageLogic.stepWraps(selectedIndex, dir, count);
        selectedIndex = next;
        refreshPlayLabel();
        updateWheelPositions(dir, fast, false);
        focusCurrentCover();
        if (wrapped) {
            KynthosTasks.toast(host.activity(), dir > 0
                    ? GamePageLogic.TOAST_WRAPPED_FORWARD : GamePageLogic.TOAST_WRAPPED_BACK);
        }
    }

    /** Slot of the cover at index relative to the focused one (round 50: the short way round the loop). */
    private int distanceOf(int index) {
        return GamePageLogic.distance(index, selectedIndex, gamesList.size());
    }

    private void selectGame(int index) {
        if (index < 0 || index >= gamesList.size() || index == selectedIndex) return;
        int dir = distanceOf(index) > 0 ? 1 : -1;
        selectedIndex = index;
        refreshPlayLabel();
        updateWheelPositions(dir, false, false);
        focusCurrentCover();
    }

    private void nudgeWheel(int dir) {
        if (TvMotion.reduced || wheelContainer == null) return;
        wheelContainer.animate().cancel();
        float targetY = (dir > 0 ? -1f : 1f) * host.ui().cq(GameMotionConstants.NUDGE_CQ);
        wheelContainer.animate()
                .translationY(targetY)
                .setDuration(200L)
                .setInterpolator(GameMotionConstants.EASE)
                .withEndAction(() -> {
                    if (wheelContainer != null) {
                        wheelContainer.animate()
                                .translationY(0f)
                                .setDuration(300L)
                                .setInterpolator(GameMotionConstants.EASE)
                                .start();
                    }
                })
                .start();
    }

    private void pulseRing() {
        if (focusRing == null || TvMotion.reduced) return;
        focusRing.animate().cancel();
        focusRing.setScaleX(1.0f);
        focusRing.setScaleY(1.0f);
        focusRing.animate()
                .scaleX(GameMotionConstants.RING_PULSE_SCALE)
                .scaleY(GameMotionConstants.RING_PULSE_SCALE)
                .setDuration(GameMotionConstants.RING_PULSE_MS / 2)
                .setInterpolator(GameMotionConstants.EASE)
                .withEndAction(() -> {
                    if (focusRing != null) {
                        focusRing.animate()
                                .scaleX(1.0f)
                                .scaleY(1.0f)
                                .setDuration(GameMotionConstants.RING_PULSE_MS / 2)
                                .setInterpolator(GameMotionConstants.EASE)
                                .start();
                    }
                })
                .start();
    }

    private void updateLogo(KynthosApi.LibraryEntry g, int dir, boolean fast) {
        if (logoBox == null || g == null) return;
        TvUi ui = host.ui();
        float transPx = ui.cq(GameMotionConstants.LOGO_SLIDE_CQ);
        long dur = GameMotionConstants.scaledDuration(
                GameMotionConstants.LOGO_FADE_MS, fast, TvMotion.reduced);
        long delay = GameMotionConstants.scaledDelay(
                GameMotionConstants.LOGO_DELAY_MS, fast, TvMotion.reduced);

        if (TvMotion.reduced || dir == 0) {
            applyLogoContent(g);
            logoBox.setAlpha(1f);
            logoBox.setTranslationX(0f);
            return;
        }

        float outX = dir > 0 ? -transPx : transPx;
        float inStartX = dir > 0 ? transPx : -transPx;

        logoBox.animate().cancel();
        logoBox.animate()
                .alpha(0f)
                .translationX(outX)
                .scaleX(0.96f)
                .scaleY(0.96f)
                .setDuration(dur)
                .setInterpolator(GameMotionConstants.EASE)
                .withEndAction(() -> {
                    applyLogoContent(g);
                    logoBox.setTranslationX(inStartX);
                    logoBox.animate()
                            .alpha(1f)
                            .translationX(0f)
                            .scaleX(1.0f)
                            .scaleY(1.0f)
                            .setDuration(dur)
                            .setStartDelay(delay)
                            .setInterpolator(GameMotionConstants.EASE)
                            .start();
                })
                .start();
    }

    private void applyLogoContent(KynthosApi.LibraryEntry g) {
        titleFallback.setText(KynthosLaunch.cleanName(g));
        titleFallback.setVisibility(View.VISIBLE);
        logoImage.setImageBitmap(null);
        logoImage.setAlpha(0f);
        String key = DesktopTile.artKey(g);
        if (DesktopTile.isTile(g) && key == null) return; // no logo art: the name stands alone
        KynthosImages.load(host.activity(), host.api(),
                KynthosApi.artPath(key, "logo", LOGO_W_REQUEST), logoImage, LOGO_W_REQUEST);
        if (DesktopTile.isTile(g)) {
            // The desktop often has no logo: its name goes only once a picture is really there.
            Object asked = logoImage.getTag();
            Runnable check = () -> {
                if (asked == null || !asked.equals(logoImage.getTag())) return;
                boolean none = WindowsLogo.isEmpty(logoImage);
                titleFallback.setVisibility(none ? View.VISIBLE : View.INVISIBLE);
                if (!none) logoImage.setAlpha(1f);
            };
            logoImage.postDelayed(check, 200L);
            logoImage.postDelayed(check, 1000L);
            logoImage.postDelayed(check, 3000L);
            return;
        }
        logoImage.postDelayed(() -> {
            if (logoImage.getDrawable() != null) {
                titleFallback.setVisibility(View.INVISIBLE);
                logoImage.setAlpha(1f);
            }
        }, 150L);
    }

    private void scheduleHeroSwap(KynthosApi.LibraryEntry g, int dir, boolean fast, boolean immediate) {
        if (heroSwap != null) handler.removeCallbacks(heroSwap);
        heroSwap = () -> performHeroSwap(g, dir, fast);
        if (immediate || shownKey == null || TvMotion.reduced || fast) {
            heroSwap.run();
        } else {
            handler.postDelayed(heroSwap, 120L);
        }
    }

    private void performHeroSwap(KynthosApi.LibraryEntry g, int dir, boolean fast) {
        if (stage == null || g == null) return;
        String key = DesktopTile.artKey(g);
        if (DesktopTile.isTile(g) && key == null) {
            final ImageView tileNext = heroFront == heroA ? heroB : heroA;
            final ImageView tileOld = heroFront;
            WindowsLogo.loadOver(host.activity(), host.api(), null, tileNext, 0, "hero");
            animateHero(tileNext, tileOld, dir, fast);
            heroFront = tileNext;
            return;
        }
        String url = KynthosApi.artPath(key, "hero", TvTokens.HERO_W_PX);
        for (String old : MemoryTrim.evictions(heroHeld, url, TvTokens.HERO_KEEP)) {
            KynthosImages.drop(old, TvTokens.HERO_W_PX);
        }
        List<String> kept = MemoryTrim.after(heroHeld, url, TvTokens.HERO_KEEP);
        heroHeld.clear();
        heroHeld.addAll(kept);

        final ImageView nextHero = heroFront == heroA ? heroB : heroA;
        final ImageView oldHero = heroFront;

        KynthosImages.load(host.activity(), host.api(), url, nextHero, TvTokens.HERO_W_PX);
        // The desktop keeps its logo until (and unless) its hero arrives.
        if (DesktopTile.isTile(g)) WindowsLogo.fillIfEmpty(nextHero);
        animateHero(nextHero, oldHero, dir, fast);
        heroFront = nextHero;
    }

    private void animateHero(ImageView next, ImageView old, int dir, boolean fast) {
        if (TvMotion.reduced) {
            next.setAlpha(1f);
            next.setTranslationX(0f);
            next.setScaleX(1f);
            next.setScaleY(1f);
            old.setAlpha(0f);
            return;
        }

        TvUi ui = host.ui();
        float transPx = ui.cq(GameMotionConstants.HERO_SLIDE_CQ);
        long dur = fast ? 400L : GameMotionConstants.HERO_FADE_MS;

        next.animate().cancel();
        old.animate().cancel();

        float enterX = dir > 0 ? transPx : (dir < 0 ? -transPx : 0f);
        float exitX = dir > 0 ? -transPx : (dir < 0 ? transPx : 0f);

        next.setAlpha(0f);
        next.setTranslationX(enterX);
        next.setScaleX(GameMotionConstants.HERO_SCALE_START);
        next.setScaleY(GameMotionConstants.HERO_SCALE_START);

        next.animate()
                .alpha(1f)
                .translationX(0f)
                .scaleX(1.0f)
                .scaleY(1.0f)
                .setDuration(dur)
                .setInterpolator(GameMotionConstants.EASE)
                .start();

        old.animate()
                .alpha(0f)
                .translationX(exitX)
                .scaleX(1.08f)
                .scaleY(1.08f)
                .setDuration(dur)
                .setInterpolator(GameMotionConstants.EASE)
                .start();
    }

    private void wireCoverDpad(View cover) {
        cover.setOnKeyListener((v, code, e) -> {
            if (e.getScanCode() == SHARP_QUICK_SETTINGS_SCAN) return false;
            // Key-up must reach the hold-OK logic: it is what turns a short OK into a click.
            if (e.getAction() != KeyEvent.ACTION_DOWN) return holdOk.handle(v, code, e, this::openCurrentOptions);
            boolean fast = e.getRepeatCount() > 0;
            if (code == KeyEvent.KEYCODE_DPAD_UP) { step(-1, fast); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) { step(1, fast); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (playButton != null) playButton.requestFocus();
                return true;
            }
            return holdOk.handle(v, code, e, this::openCurrentOptions);
        });
    }

    private void wirePlayKeys(View play) {
        play.setOnClickListener(v -> playCurrent());
        play.setOnKeyListener((v, code, e) -> {
            if (e.getScanCode() == SHARP_QUICK_SETTINGS_SCAN) return false;
            // Key-up must reach the hold-OK logic: it is what turns a short OK into a click.
            if (e.getAction() != KeyEvent.ACTION_DOWN) return holdOk.handle(v, code, e, this::openCurrentOptions);
            boolean fast = e.getRepeatCount() > 0;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                focusCurrentCover();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (pickButton != null) pickButton.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) { step(-1, fast); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) { step(1, fast); return true; }
            return holdOk.handle(v, code, e, this::openCurrentOptions);
        });
    }

    private void wireDotsKeys(View dots) {
        dots.setOnClickListener(v -> openCurrentOptions());
        dots.setOnKeyListener((v, code, e) -> {
            if (e.getScanCode() == SHARP_QUICK_SETTINGS_SCAN) return false;
            // Key-up must reach the hold-OK logic: it is what turns a short OK into a click.
            if (e.getAction() != KeyEvent.ACTION_DOWN) return holdOk.handle(v, code, e, this::openCurrentOptions);
            boolean fast = e.getRepeatCount() > 0;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (pickButton != null) pickButton.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) { step(-1, fast); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) { step(1, fast); return true; }
            return holdOk.handle(v, code, e, this::openCurrentOptions);
        });
    }

    private void playCurrent() {
        if (selectedIndex >= 0 && selectedIndex < gamesList.size()) {
            KynthosApi.LibraryEntry g = gamesList.get(selectedIndex);
            if (DesktopTile.isTile(g)) {
                host.play(g); // wakes the PC if it sleeps, then streams the whole screen; no game pre-flight
                return;
            }
            preflight.show(g, () -> host.play(g));
        }
    }

    private void openCurrentOptions() {
        if (selectedIndex >= 0 && selectedIndex < gamesList.size()) {
            KynthosApi.LibraryEntry g = gamesList.get(selectedIndex);
            if (DesktopTile.isTile(g)) {
                host.openDesktopOptions();
                return;
            }
            host.openGameOptions(g);
        }
    }

    /** The game is running on the PC, streamed or left there. */
    boolean isGameRunning(KynthosApi.LibraryEntry g) {
        if (currentSession == null || g.apollo_uuid == null) return false;
        return g.apollo_uuid.equals(currentSession.app_uuid);
    }

    private String getRecentText(KynthosApi.LibraryEntry g) {
        KynthosApi.History h = currentHistory != null ? currentHistory : host.history();
        if (h == null) return null;
        KynthosApi.PlayedGame p = Widgets.stats(h, g);
        if (p == null || p.last_played == null) return null;
        long ts = GamePageLogic.parseIsoTimestamp(p.last_played);
        return GamePageLogic.recentFooter(System.currentTimeMillis(), ts);
    }

    void fetchSessionAndHistory() {
        KynthosTasks.runQuiet(host.activity(), () -> host.api().session(), s -> {
            currentSession = s;
            refreshCoverBadges();
        }, () -> {});

        if (host.history() == null) {
            KynthosTasks.runQuiet(host.activity(), () -> host.api().history(50), h -> {
                currentHistory = h;
                refreshCoverBadges();
            }, () -> {});
        }
    }

    /** A game still running on the PC is picked up again, not started. */
    private void refreshPlayLabel() {
        if (playButton == null || selectedIndex >= gamesList.size()) return;
        playButton.setText(isGameRunning(gamesList.get(selectedIndex)) ? "Resume" : "Play");
    }

    private void refreshCoverBadges() {
        refreshPlayLabel();
        for (int i = 0; i < coverViews.size(); i++) {
            if (i < gamesList.size()) {
                bindCoverData(coverViews.get(i), gamesList.get(i), distanceOf(i));
            }
        }
    }
}
