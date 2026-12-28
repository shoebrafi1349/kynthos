package app.kynthos.home;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen play loading overlay view added over the stream surface while connecting.
 * On TV, shows darkened hero behind with drift, centered breathing logo, sweep line,
 * plain status line, top-left quality badge with pulsing green dot, and cancel controls.
 * On phone, styled to the round 84 look: centered logo, "Starting on your laptop" subtitle,
 * glass card showing connect steps with markers, 4 dp accent progress bar, and glass pill cancel.
 */
public class PlayLoading extends FrameLayout {
    /** Over the on-screen buttons and stats, which sit at StreamStyle.LAYER_ELEVATION. */
    public static final float ABOVE_STREAM_TOOLS = StreamStyle.LAYER_ELEVATION + 1000f;
    private final Activity activity;
    private final String appName;
    private final String appUUID;
    private final int appId;
    private final String pcName;
    private final int streamHeight;
    private final int streamFps;
    private final boolean isTv;
    private final Runnable onCancel;

    private boolean isWaking;
    private boolean hasEverWoken;
    private String currentStage = "";
    private PlayLoadingLogic.State currentState = PlayLoadingLogic.State.CONNECTING;
    private long startTimeMs;
    private boolean isFailed = false;
    private int currentStepIndex = 0;

    private HeroImageView heroView;
    private DimOverlayView dimOverlay;
    private FrameLayout logoContainer;
    private TextView nameView;
    private LogoImageView logoView;
    private SweepLineView sweepLine;
    private LinearLayout statusContainer;
    private TextView statusText;
    private TextView technicalText;
    private LinearLayout badgeLayout;
    private DotView dotView;
    private TextView badgeText;
    private View cancelView;

    // Phone-specific views (round 84)
    private LinearLayout phoneCenterColumn;
    private TextView phoneSubtitleView;
    private LinearLayout phoneCard;
    private View phoneProgressBarFill;
    private final List<StepRow> phoneStepRows = new ArrayList<>();

    private ValueAnimator heroDriftAnim;
    private ValueAnimator logoBreatheAnim;
    private ValueAnimator dotPulseAnim;

    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private final Runnable slowTimerRunnable = this::onSlowTimerTick;

    public PlayLoading(Activity activity, String appName, String appUUID, int appId,
                          String pcName, int streamHeight, int streamFps,
                          boolean isWaking, Runnable onCancel) {
        super(activity);
        this.activity = activity;
        this.appName = appName;
        this.appUUID = appUUID;
        this.appId = appId;
        this.pcName = pcName;
        this.streamHeight = streamHeight;
        this.streamFps = streamFps;
        this.isWaking = isWaking;
        this.hasEverWoken = isWaking;
        this.onCancel = onCancel;
        this.isTv = KynthosTv.isTv(activity);
        if (this.isTv) TvUi.applyLook(KynthosLook.load(activity));

        this.currentState = isWaking ? PlayLoadingLogic.State.WAKING : PlayLoadingLogic.State.CONNECTING;
        setBackgroundColor(isTv ? TvUi.PAGE : 0xFF06050A);
        setClickable(true);
        setFocusable(true);

        buildViews(activity);
        startTimers();
        startAnimations();
        loadArtAsync();
    }

    private void buildViews(Context c) {
        buildHero(c);
        buildBadge(c);
        if (isTv) {
            buildLogo(c);
            buildSweepLine(c);
            buildStatusLine(c);
            buildCancel(c);
        } else {
            buildPhoneOverlay(c);
        }
    }

    private void buildHero(Context c) {
        heroView = new HeroImageView(c, isTv);
        heroView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        addView(heroView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        dimOverlay = new DimOverlayView(c, isTv);
        addView(dimOverlay, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildBadge(Context c) {
        badgeLayout = new LinearLayout(c);
        badgeLayout.setOrientation(LinearLayout.HORIZONTAL);
        badgeLayout.setGravity(Gravity.CENTER_VERTICAL);

        dotView = new DotView(c, isTv);
        int dotSize = cq(0.9f);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotLp.setMarginEnd(cq(1.0f));
        badgeLayout.addView(dotView, dotLp);

        badgeText = new TextView(c);
        badgeText.setTypeface(KynthosUi.font(c, isTv ? KynthosUi.Weight.MEDIUM : KynthosUi.Weight.MONO));
        float sizeCq = isTv ? 1.35f : 1.7f;
        badgeText.setTextSize(TypedValue.COMPLEX_UNIT_PX, cq(sizeCq));
        badgeText.setTextColor(isTv ? (TvUi.TEXT & 0x00FFFFFF) | (0xC7 << 24) : 0xC7F3F1F6);
        String badge = PlayLoadingLogic.formatQualityBadge(pcName, streamHeight, streamFps);
        if (!isTv) {
            badgeText.setLetterSpacing(0.08f);
            badge = badge.toUpperCase();
        }
        badgeText.setText(badge);
        badgeLayout.addView(badgeText);

        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = cq(isTv ? 4.0f : 6.0f);
        lp.topMargin = cq(isTv ? 3.0f : 4.0f);
        addView(badgeLayout, lp);
    }

    private void buildLogo(Context c) {
        logoContainer = new FrameLayout(c);
        int logoW = cq(isTv ? PlayLoadingLogic.TV_LOGO_MAX_W_CQ : PlayLoadingLogic.PHONE_LOGO_MAX_W_CQ);
        int logoH = cq(isTv ? PlayLoadingLogic.TV_LOGO_MAX_H_CQ : PlayLoadingLogic.PHONE_LOGO_MAX_H_CQ);

        nameView = new TextView(c);
        nameView.setText(appName != null && !appName.isEmpty() ? appName : "Game");
        nameView.setTypeface(KynthosUi.font(c, KynthosUi.Weight.BOLD));
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_PX, cq(isTv ? 3.4f : 3.8f));
        nameView.setTextColor(TvUi.TEXT);
        nameView.setGravity(Gravity.CENTER);
        nameView.setShadowLayer(cq(0.6f), 0, Math.max(1, cq(0.1f)), Color.argb(190, 0, 0, 0));
        logoContainer.addView(nameView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        logoView = new LogoImageView(c);
        logoView.setAdjustViewBounds(true);
        logoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logoView.setVisibility(View.GONE);
        logoView.setOnBitmapSet(this::onLogoBitmapReady);
        logoContainer.addView(logoView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        LayoutParams lp = new LayoutParams(logoW, logoH);
        lp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        lp.topMargin = Math.max(0, Math.round(screenHeight() * 0.42f - (logoH / 2f)));
        addView(logoContainer, lp);
    }

    private void buildPhoneOverlay(Context c) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int cardWidth = Math.min(KynthosUi.dp(c, 340), Math.round(screenW * 0.88f));

        phoneCenterColumn = new LinearLayout(c);
        phoneCenterColumn.setOrientation(LinearLayout.VERTICAL);
        phoneCenterColumn.setGravity(Gravity.CENTER_HORIZONTAL);

        buildPhoneLogo(c);
        buildPhoneSubtitle(c);
        buildPhoneCard(c);
        buildPhoneProgressBar(c);
        buildPhoneStatus(c);
        buildPhoneCancel(c);

        LayoutParams lp = new LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        addView(phoneCenterColumn, lp);

        updatePhoneSteps(0);
    }

    private void buildPhoneLogo(Context c) {
        logoContainer = new FrameLayout(c);
        int logoW = KynthosUi.dp(c, 200);
        int logoH = KynthosUi.dp(c, 56);

        nameView = new TextView(c);
        nameView.setText(appName != null && !appName.isEmpty() ? appName : "Game");
        nameView.setTypeface(KynthosUi.font(c, KynthosUi.Weight.BOLD));
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        nameView.setTextColor(0xFFF3F1F6);
        nameView.setGravity(Gravity.CENTER);
        nameView.setMaxLines(2);
        nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nameView.setShadowLayer(KynthosUi.dp(c, 3), 0, KynthosUi.dp(c, 1), Color.argb(190, 0, 0, 0));
        logoContainer.addView(nameView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        logoView = new LogoImageView(c);
        logoView.setAdjustViewBounds(true);
        logoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logoView.setVisibility(View.GONE);
        logoView.setOnBitmapSet(this::onLogoBitmapReady);
        logoContainer.addView(logoView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(logoW, logoH);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        phoneCenterColumn.addView(logoContainer, lp);
    }

    private void buildPhoneSubtitle(Context c) {
        phoneSubtitleView = new TextView(c);
        phoneSubtitleView.setText("Starting on your PC");
        phoneSubtitleView.setTypeface(KynthosUi.font(c, KynthosUi.Weight.REGULAR));
        phoneSubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        phoneSubtitleView.setTextColor(KynthosUi.MUTED);
        phoneSubtitleView.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = KynthosUi.dp(c, 8);
        lp.bottomMargin = KynthosUi.dp(c, 14);
        phoneCenterColumn.addView(phoneSubtitleView, lp);
    }

    private void buildPhoneCard(Context c) {
        phoneCard = new LinearLayout(c);
        phoneCard.setOrientation(LinearLayout.VERTICAL);
        phoneCard.setBackground(KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, KynthosUi.RADIUS_INNER, c));
        int padH = KynthosUi.dp(c, 12);
        int padV = KynthosUi.dp(c, 10);
        phoneCard.setPadding(padH, padV, padH, padV);

        populatePhoneStepRows(c);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        phoneCenterColumn.addView(phoneCard, lp);
    }

    private void populatePhoneStepRows(Context c) {
        phoneCard.removeAllViews();
        phoneStepRows.clear();

        List<String> labels = ConnectSteps.steps(appName, hasEverWoken);
        for (int i = 0; i < labels.size(); i++) {
            String labelText = PcWord.word(c, labels.get(i));
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(KynthosUi.dp(c, 10), KynthosUi.dp(c, 7), KynthosUi.dp(c, 10), KynthosUi.dp(c, 7));

            StepMarkerView marker = new StepMarkerView(c);
            LinearLayout.LayoutParams markerLp = new LinearLayout.LayoutParams(KynthosUi.dp(c, 18), KynthosUi.dp(c, 18));
            row.addView(marker, markerLp);

            TextView label = new TextView(c);
            label.setText(labelText);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            label.setIncludeFontPadding(false);
            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            textLp.setMarginStart(KynthosUi.dp(c, 10));
            row.addView(label, textLp);

            StepRow stepRow = new StepRow(row, marker, label);
            phoneStepRows.add(stepRow);

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                rowLp.topMargin = KynthosUi.dp(c, 2);
            }
            phoneCard.addView(row, rowLp);

            KynthosMotion.enter(row, i);
        }
    }

    private void buildPhoneProgressBar(Context c) {
        FrameLayout track = new FrameLayout(c);
        track.setBackground(KynthosUi.rounded(0x26FFFFFF, 0, 2, c));

        phoneProgressBarFill = new View(c);
        phoneProgressBarFill.setBackground(KynthosUi.rounded(KynthosUi.ACCENT, 0, 2, c));
        phoneProgressBarFill.setPivotX(0f);
        phoneProgressBarFill.setPivotY(0f);
        phoneProgressBarFill.setScaleX(0f);

        track.addView(phoneProgressBarFill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, KynthosUi.dp(c, 4));
        lp.topMargin = KynthosUi.dp(c, 10);
        phoneCenterColumn.addView(track, lp);

        // Round 84: which way the stream travels (Cable route, Wi-Fi, Private link), under the bar.
        String route = RouteChip.current(c);
        if (!route.isEmpty()) {
            TextView chip = KynthosUi.text(c, route, 11.5f, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
            chip.setBackground(KynthosUi.rounded(KynthosUi.SURFACE_2, KynthosUi.BORDER, 99, c));
            chip.setPadding(KynthosUi.dp(c, 10), KynthosUi.dp(c, 4), KynthosUi.dp(c, 10), KynthosUi.dp(c, 4));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.gravity = Gravity.CENTER_HORIZONTAL;
            cp.topMargin = KynthosUi.dp(c, 12);
            phoneCenterColumn.addView(chip, cp);
        }
    }

    private void buildPhoneStatus(Context c) {
        statusContainer = new LinearLayout(c);
        statusContainer.setOrientation(LinearLayout.VERTICAL);
        statusContainer.setGravity(Gravity.CENTER_HORIZONTAL);

        statusText = new TextView(c);
        statusText.setTypeface(KynthosUi.font(c, KynthosUi.Weight.MEDIUM));
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusText.setTextColor(KynthosUi.TEXT);
        statusText.setGravity(Gravity.CENTER);
        statusContainer.addView(statusText);

        technicalText = new TextView(c);
        technicalText.setTypeface(KynthosUi.font(c, KynthosUi.Weight.REGULAR));
        technicalText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        technicalText.setTextColor(KynthosUi.MUTED);
        technicalText.setGravity(Gravity.CENTER);
        technicalText.setVisibility(View.GONE);
        statusContainer.addView(technicalText);

        statusContainer.setVisibility(View.GONE);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = KynthosUi.dp(c, 8);
        phoneCenterColumn.addView(statusContainer, lp);
    }

    private void buildPhoneCancel(Context c) {
        cancelView = buildPhoneCancelButton(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = KynthosUi.dp(c, 14);
        phoneCenterColumn.addView(cancelView, lp);
    }

    private void buildSweepLine(Context c) {
        sweepLine = new SweepLineView(c);
        int w = cq(isTv ? PlayLoadingLogic.TV_SWEEP_W_CQ : PlayLoadingLogic.PHONE_SWEEP_W_CQ);
        int h = Math.max(2, cq(PlayLoadingLogic.SWEEP_H_CQ));
        LayoutParams lp = new LayoutParams(w, h);
        lp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        lp.bottomMargin = cq(isTv ? 12.0f : 21.0f);
        addView(sweepLine, lp);
        sweepLine.setPulse(PlayLoadingLogic.isSweepPulse(currentState));
    }

    private void buildStatusLine(Context c) {
        statusContainer = new LinearLayout(c);
        statusContainer.setOrientation(LinearLayout.VERTICAL);
        statusContainer.setGravity(Gravity.CENTER_HORIZONTAL);

        statusText = new TextView(c);
        statusText.setTypeface(KynthosUi.font(c, KynthosUi.Weight.MEDIUM));
        float sizeCq = isTv ? PlayLoadingLogic.TV_STATUS_TEXT_CQ : PlayLoadingLogic.PHONE_STATUS_TEXT_CQ;
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_PX, cq(sizeCq));
        statusText.setTextColor((TvUi.TEXT & 0x00FFFFFF) | (0xE0 << 24));
        statusText.setGravity(Gravity.CENTER);
        statusText.setShadowLayer(cq(0.6f), 0, 0, Color.BLACK);
        statusText.setText(PlayLoadingLogic.statusLine(currentState, 0));
        statusContainer.addView(statusText);

        technicalText = new TextView(c);
        technicalText.setTypeface(KynthosUi.font(c, KynthosUi.Weight.REGULAR));
        technicalText.setTextSize(TypedValue.COMPLEX_UNIT_PX, cq(PlayLoadingLogic.TV_TEXT_MIN_CQ));
        technicalText.setTextColor(TvUi.MUTED);
        technicalText.setGravity(Gravity.CENTER);
        technicalText.setVisibility(View.GONE);
        statusContainer.addView(technicalText);

        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        lp.bottomMargin = cq(isTv ? 8.0f : 15.5f);
        addView(statusContainer, lp);
    }

    private void buildCancel(Context c) {
        if (isTv) {
            cancelView = buildTvCancelHint(c);
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
            lp.bottomMargin = cq(3.2f);
            addView(cancelView, lp);
        } else {
            cancelView = buildPhoneCancelButton(c);
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
            lp.bottomMargin = cq(5.0f);
            addView(cancelView, lp);
        }
    }

    private View buildTvCancelHint(Context c) {
        LinearLayout hint = new LinearLayout(c);
        hint.setOrientation(LinearLayout.HORIZONTAL);
        hint.setGravity(Gravity.CENTER);

        TextView backBadge = new TextView(c);
        backBadge.setText("Back");
        backBadge.setTypeface(KynthosUi.font(c, KynthosUi.Weight.MEDIUM));
        backBadge.setTextSize(TypedValue.COMPLEX_UNIT_PX, cq(PlayLoadingLogic.TV_TEXT_MIN_CQ));
        backBadge.setTextColor(TvUi.TEXT);
        backBadge.setPadding(cq(0.7f), cq(0.2f), cq(0.7f), cq(0.2f));
        backBadge.setBackground(KynthosUi.rounded(TvUi.page(0x73), 0x40FFFFFF, cq(0.5f), c));

        TextView cancelText = new TextView(c);
        cancelText.setText(" cancel");
        cancelText.setTypeface(KynthosUi.font(c, KynthosUi.Weight.REGULAR));
        cancelText.setTextSize(TypedValue.COMPLEX_UNIT_PX, cq(TvTokens.info(1.3f)));
        cancelText.setTextColor((TvUi.TEXT & 0x00FFFFFF) | (0x99 << 24));

        hint.addView(backBadge);
        hint.addView(cancelText);
        return hint;
    }

    private View buildPhoneCancelButton(Context c) {
        TextView btn = KynthosUi.text(c, "Cancel", 13, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(KynthosUi.rounded(Color.argb(38, 255, 255, 255), KynthosUi.BORDER, 99, c));
        int padH = KynthosUi.dp(c, 24);
        int padV = KynthosUi.dp(c, 10);
        btn.setPadding(padH, padV, padH, padV);
        btn.setOnClickListener(v -> cancel());
        KynthosViews.focusable(btn);
        KynthosMotion.press(btn);
        return btn;
    }

    private void startTimers() {
        startTimeMs = SystemClock.uptimeMillis();
        timerHandler.postDelayed(slowTimerRunnable, PlayLoadingLogic.SLOW_THRESHOLD_MS);
        timerHandler.postDelayed(slowTimerRunnable, PlayLoadingLogic.GIVE_UP_MS);
        timerHandler.postDelayed(slowTimerRunnable, PlayLoadingLogic.WAKE_GIVE_UP_MS);
    }

    private void startAnimations() {
        startLogoBreathe();
        startDotPulse();
    }

    private void startLogoBreathe() {
        if (TvMotion.reduced || !TvMotion.enabled(this)) return;
        logoBreatheAnim = ValueAnimator.ofFloat(1.0f, PlayLoadingLogic.LOGO_BREATHE_SCALE);
        logoBreatheAnim.setDuration(PlayLoadingLogic.BREATHE_DURATION_MS / 2);
        logoBreatheAnim.setRepeatMode(ValueAnimator.REVERSE);
        logoBreatheAnim.setRepeatCount(ValueAnimator.INFINITE);
        logoBreatheAnim.setInterpolator(new AccelerateDecelerateInterpolator());
        logoBreatheAnim.addUpdateListener(a -> {
            float s = (float) a.getAnimatedValue();
            logoContainer.setScaleX(s);
            logoContainer.setScaleY(s);
        });
        logoBreatheAnim.start();
    }

    private void startDotPulse() {
        if (dotView == null || TvMotion.reduced || !TvMotion.enabled(this)) return;
        dotPulseAnim = ValueAnimator.ofFloat(1.0f, 0.3f);
        dotPulseAnim.setDuration(700);
        dotPulseAnim.setRepeatMode(ValueAnimator.REVERSE);
        dotPulseAnim.setRepeatCount(ValueAnimator.INFINITE);
        dotPulseAnim.setInterpolator(new AccelerateDecelerateInterpolator());
        dotPulseAnim.addUpdateListener(a -> dotView.setAlpha((float) a.getAnimatedValue()));
        dotPulseAnim.start();
    }

    private void startHeroDrift() {
        if (heroView == null || TvMotion.reduced || !TvMotion.enabled(this)) return;
        heroDriftAnim = ValueAnimator.ofFloat(0f, 1f);
        heroDriftAnim.setDuration(24000);
        heroDriftAnim.setRepeatMode(ValueAnimator.REVERSE);
        heroDriftAnim.setRepeatCount(ValueAnimator.INFINITE);
        heroDriftAnim.setInterpolator(new AccelerateDecelerateInterpolator());
        heroDriftAnim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            float scale = 1.0f + 0.05f * f;
            heroView.setScaleX(scale);
            heroView.setScaleY(scale);
            heroView.setTranslationX(-0.012f * getWidth() * f);
            heroView.setTranslationY(-0.008f * getHeight() * f);
        });
        heroDriftAnim.start();
    }

    private void loadArtAsync() {
        new Thread(() -> {
            Context c = getContext();
            KynthosConfig config = KynthosConfig.load(c);
            KynthosApi api = config != null ? new KynthosApi(config) : null;
            KynthosApi.LibraryEntry entry = resolveLibraryEntry(c);
            String gameKey = entry != null && entry.game_key != null ? entry.game_key : resolveGameKey(c);
            post(() -> loadArt(api, gameKey, entry));
        }, "kynthos-play-loading-art").start();
    }

    private KynthosApi.LibraryEntry resolveLibraryEntry(Context c) {
        Intent intent = activity.getIntent();
        String intentKey = null;
        if (intent != null) {
            intentKey = intent.getStringExtra("kynthos_game_key");
            if (intentKey == null || intentKey.isEmpty()) {
                intentKey = intent.getStringExtra("game_key");
            }
        }
        KynthosApi.LibraryEntry found = matchEntry(PcMemory.savedLibrary(c), intentKey);
        if (found != null) return found;
        return matchEntry(PcMemory.savedContinue(c), intentKey);
    }

    private KynthosApi.LibraryEntry matchEntry(List<KynthosApi.LibraryEntry> entries, String intentKey) {
        if (entries == null) return null;
        for (KynthosApi.LibraryEntry entry : entries) {
            if (entry == null) continue;
            if (intentKey != null && !intentKey.isEmpty() && intentKey.equals(entry.game_key)) return entry;
            if (appUUID != null && appUUID.equals(entry.apollo_uuid)) return entry;
            if (appName != null && appName.equalsIgnoreCase(entry.title)) return entry;
        }
        return null;
    }

    private String resolveGameKey(Context c) {
        Intent intent = activity.getIntent();
        if (intent != null) {
            String k = intent.getStringExtra("kynthos_game_key");
            if (k != null && !k.isEmpty()) return k;
            k = intent.getStringExtra("game_key");
            if (k != null && !k.isEmpty()) return k;
        }
        return (appUUID != null && !appUUID.isEmpty()) ? appUUID : null;
    }

    private void loadArt(KynthosApi api, String gameKey, KynthosApi.LibraryEntry entry) {
        if (gameKey == null) return;
        if (!isTv) {
            FocalCrop.apply(heroView, entry != null ? entry.focus : null);
            FocalCrop.applyLogoStyle(logoView, entry != null ? entry.logo_style : null);
        }
        String heroUrl = KynthosApi.artPath(gameKey, "hero", TvTokens.HERO_W_PX);
        KynthosImages.load(activity, api, heroUrl, heroView, TvTokens.HERO_W_PX);
        int logoW = isTv ? cq(PlayLoadingLogic.TV_LOGO_MAX_W_CQ) : KynthosUi.dp(activity, 200);
        String logoUrl = KynthosApi.artPath(gameKey, "logo", logoW);
        KynthosImages.load(activity, api, logoUrl, logoView, logoW);
    }

    private void onLogoBitmapReady() {
        if (nameView != null) nameView.setVisibility(View.GONE);
        if (logoView != null) {
            logoView.setVisibility(View.VISIBLE);
            logoView.setAlpha(1.0f);
        }
    }

    public void setStage(String stage) {
        post(() -> {
            currentStage = stage != null ? stage : "";
            currentState = PlayLoadingLogic.stateForStage(currentStage, isWaking);
            updateStatus();
        });
    }

    public void setWaking(boolean waking) {
        post(() -> {
            isWaking = waking;
            if (waking) {
                hasEverWoken = true;
            }
            currentState = PlayLoadingLogic.stateForStage(currentStage, isWaking);
            updateStatus();
        });
    }

    private void onSlowTimerTick() {
        updateStatus();
    }

    private void updateStatus() {
        long elapsed = SystemClock.uptimeMillis() - startTimeMs;
        statusText.setText(PlayLoadingLogic.statusLine(currentState, elapsed));
        if (sweepLine != null) {
            sweepLine.setPulse(PlayLoadingLogic.isSweepPulse(currentState));
        }
        String tech = PlayLoadingLogic.hint(currentState, elapsed);
        if (tech == null) tech = PlayLoadingLogic.technicalStage(elapsed, currentStage);
        if (tech != null) {
            technicalText.setText(tech);
            technicalText.setVisibility(View.VISIBLE);
            if (isTv) statusContainer.setTranslationY(cq(1.4f)); // two lines: step down, clear of the bar above
        } else {
            technicalText.setVisibility(View.GONE);
            if (isTv) statusContainer.setTranslationY(0);
        }

        if (!isTv) {
            updatePhoneSteps(elapsed);
        }
    }

    private void updatePhoneSteps(long elapsed) {
        int totalExpected = ConnectSteps.steps(appName, hasEverWoken).size();
        if (phoneStepRows.size() != totalExpected) {
            populatePhoneStepRows(getContext());
        }

        int targetIndex = ConnectSteps.stepFor(currentStage, hasEverWoken);
        if (targetIndex > currentStepIndex) {
            currentStepIndex = targetIndex;
        }

        int totalSteps = phoneStepRows.size();
        boolean givenUp = PlayLoadingLogic.isGivenUp(currentState, elapsed);
        boolean showFailure = isFailed || givenUp;

        for (int i = 0; i < totalSteps; i++) {
            StepRow row = phoneStepRows.get(i);
            if (i < currentStepIndex) {
                row.update(StepMarkerView.Mark.DONE, getContext());
            } else if (i == currentStepIndex) {
                if (showFailure) {
                    row.update(StepMarkerView.Mark.FAILED, getContext());
                } else {
                    row.update(StepMarkerView.Mark.CURRENT, getContext());
                }
            } else {
                row.update(StepMarkerView.Mark.LATER, getContext());
            }
        }

        if (showFailure) {
            if (statusContainer != null) {
                statusContainer.setVisibility(View.VISIBLE);
            }
        }

        int doneSteps = currentStepIndex;
        float targetScale = totalSteps > 0 ? (float) doneSteps / totalSteps : 0f;
        if (phoneProgressBarFill != null) {
            if (KynthosMotion.reduced(activity)) {
                phoneProgressBarFill.setScaleX(targetScale);
            } else {
                phoneProgressBarFill.animate()
                        .scaleX(targetScale)
                        .setDuration(260)
                        .setInterpolator(new PathInterpolator(0.32f, 0.72f, 0f, 1f))
                        .start();
            }
        }
    }

    public void onFailure() {
        post(() -> {
            isFailed = true;
            if (logoBreatheAnim != null) logoBreatheAnim.cancel();
            if (logoContainer != null) {
                logoContainer.animate().cancel();
                logoContainer.animate()
                        .alpha(0.35f)
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(400)
                        .start();
            }
            if (!isTv) {
                long elapsed = SystemClock.uptimeMillis() - startTimeMs;
                updatePhoneSteps(elapsed);
            }
        });
    }

    public void dismissReady() {
        post(() -> {
            cancelAllAnimators();
            if (isTv) {
                if (TvMotion.reduced || !TvMotion.enabled(this)) {
                    dismissImmediate();
                    return;
                }
                animate().cancel();
                animate()
                        .alpha(0f)
                        .scaleX(PlayLoadingLogic.READY_SCALE)
                        .scaleY(PlayLoadingLogic.READY_SCALE)
                        .setDuration(PlayLoadingLogic.READY_DURATION_MS)
                        .setInterpolator(new PathInterpolator(0.32f, 0.72f, 0f, 1f))
                        .withEndAction(this::dismissImmediate)
                        .start();
            } else {
                onReadyPhone();
            }
        });
    }

    private void onReadyPhone() {
        if (phoneStepRows != null) {
            for (StepRow row : phoneStepRows) {
                row.update(StepMarkerView.Mark.DONE, getContext());
            }
        }
        if (phoneProgressBarFill != null) {
            if (KynthosMotion.reduced(activity)) {
                phoneProgressBarFill.setScaleX(1.0f);
            } else {
                phoneProgressBarFill.animate().scaleX(1.0f).setDuration(260).start();
            }
        }
        if (KynthosMotion.reduced(activity)) {
            dismissImmediate();
            return;
        }
        animate().cancel();
        animate()
                .alpha(0f)
                .scaleX(PlayLoadingLogic.READY_SCALE)
                .scaleY(PlayLoadingLogic.READY_SCALE)
                .setDuration(PlayLoadingLogic.READY_DURATION_MS)
                .setInterpolator(new PathInterpolator(0.32f, 0.72f, 0f, 1f))
                .withEndAction(this::dismissImmediate)
                .start();
    }

    public void dismissImmediate() {
        cancelAllAnimators();
        timerHandler.removeCallbacksAndMessages(null);
        ViewGroup parent = (ViewGroup) getParent();
        if (parent != null) {
            parent.removeView(this);
        }
    }

    public void cancel() {
        dismissImmediate();
        if (onCancel != null) {
            onCancel.run();
        }
    }

    public boolean isShowing() {
        return getVisibility() == VISIBLE && getParent() != null;
    }

    private void cancelAllAnimators() {
        if (heroDriftAnim != null) {
            heroDriftAnim.cancel();
            heroDriftAnim = null;
        }
        if (logoBreatheAnim != null) {
            logoBreatheAnim.cancel();
            logoBreatheAnim = null;
        }
        if (dotPulseAnim != null) {
            dotPulseAnim.cancel();
            dotPulseAnim = null;
        }
        if (sweepLine != null) {
            sweepLine.cancelAnimations();
        }
        if (phoneProgressBarFill != null) {
            phoneProgressBarFill.animate().cancel();
        }
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            DisplayCutout cutout = insets.getDisplayCutout();
            if (cutout != null && !isTv && badgeLayout != null) {
                badgeLayout.setTranslationX(cutout.getSafeInsetLeft());
                badgeLayout.setTranslationY(cutout.getSafeInsetTop());
            }
        }
        return super.onApplyWindowInsets(insets);
    }

    int cq(float percent) {
        int w = getWidth();
        if (w <= 0) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            w = Math.max(dm.widthPixels, dm.heightPixels);
        }
        return Math.round(percent * (w / 100f));
    }

    private int screenHeight() {
        int h = getHeight();
        if (h <= 0) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            h = Math.min(dm.widthPixels, dm.heightPixels);
        }
        return h;
    }

    private static class StepRow {
        final View rowView;
        final StepMarkerView markerView;
        final TextView labelView;

        StepRow(View rowView, StepMarkerView markerView, TextView labelView) {
            this.rowView = rowView;
            this.markerView = markerView;
            this.labelView = labelView;
        }

        void update(StepMarkerView.Mark mark, Context c) {
            markerView.setMark(mark);
            if (mark == StepMarkerView.Mark.CURRENT) {
                rowView.setBackground(KynthosUi.rounded(0x26FFFFFF, 0, 8, c));
                labelView.setTextColor(KynthosUi.TEXT);
                labelView.setTypeface(KynthosUi.font(c, KynthosUi.Weight.SEMIBOLD));
            } else if (mark == StepMarkerView.Mark.DONE) {
                rowView.setBackground(null);
                labelView.setTextColor(KynthosUi.TEXT);
                labelView.setTypeface(KynthosUi.font(c, KynthosUi.Weight.MEDIUM));
            } else if (mark == StepMarkerView.Mark.FAILED) {
                rowView.setBackground(null);
                labelView.setTextColor(KynthosUi.TEXT);
                labelView.setTypeface(KynthosUi.font(c, KynthosUi.Weight.MEDIUM));
            } else {
                rowView.setBackground(null);
                labelView.setTextColor(KynthosUi.MUTED);
                labelView.setTypeface(KynthosUi.font(c, KynthosUi.Weight.REGULAR));
            }
        }
    }

    private static class StepMarkerView extends View {
        enum Mark { DONE, CURRENT, LATER, FAILED }
        private Mark mark = Mark.LATER;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path checkPath = new Path();

        StepMarkerView(Context context) {
            super(context);
        }

        void setMark(Mark mark) {
            if (this.mark != mark) {
                this.mark = mark;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            float cx = w / 2f;
            float cy = h / 2f;
            float r = Math.min(cx, cy) * 0.72f;

            if (mark == Mark.DONE) {
                paint.reset();
                paint.setAntiAlias(true);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(KynthosUi.TEXT);
                paint.setStrokeWidth(KynthosUi.dp(getContext(), 1.8f));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                checkPath.reset();
                checkPath.moveTo(cx - r * 0.65f, cy);
                checkPath.lineTo(cx - r * 0.15f, cy + r * 0.55f);
                checkPath.lineTo(cx + r * 0.75f, cy - r * 0.55f);
                canvas.drawPath(checkPath, paint);
            } else if (mark == Mark.CURRENT) {
                paint.reset();
                paint.setAntiAlias(true);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(KynthosUi.ACCENT);
                canvas.drawCircle(cx, cy, r * 0.60f, paint);
            } else if (mark == Mark.FAILED) {
                paint.reset();
                paint.setAntiAlias(true);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(KynthosUi.WARN);
                canvas.drawCircle(cx, cy, r * 0.60f, paint);
            } else {
                paint.reset();
                paint.setAntiAlias(true);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(KynthosUi.MUTED);
                paint.setStrokeWidth(KynthosUi.dp(getContext(), 1.5f));
                canvas.drawCircle(cx, cy, r * 0.55f, paint);
            }
        }
    }

    private static class HeroImageView extends ImageView {
        private final boolean isTv;

        HeroImageView(Context context, boolean isTv) {
            super(context);
            this.isTv = isTv;
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            if (!isTv && bm != null) {
                int bw = Math.max(32, bm.getWidth() / 8);
                int bh = Math.max(18, bm.getHeight() / 8);
                Bitmap small = Bitmap.createScaledBitmap(bm, bw, bh, true);
                super.setImageBitmap(small);
            } else {
                super.setImageBitmap(bm);
            }
            View parent = (View) getParent();
            if (parent instanceof PlayLoading) {
                ((PlayLoading) parent).startHeroDrift();
            }
        }
    }

    private static class LogoImageView extends ImageView {
        private Runnable onBitmapSet;

        LogoImageView(Context context) {
            super(context);
        }

        void setOnBitmapSet(Runnable r) {
            this.onBitmapSet = r;
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            super.setImageBitmap(bm);
            if (bm != null && onBitmapSet != null) {
                onBitmapSet.run();
            }
        }

        @Override
        public void setImageDrawable(Drawable d) {
            super.setImageDrawable(d);
            if (d != null && onBitmapSet != null) {
                onBitmapSet.run();
            }
        }
    }

    private static class DimOverlayView extends View {
        private final boolean isTv;
        private final Paint basePaint = new Paint();
        private final Paint vignettePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DimOverlayView(Context context, boolean isTv) {
            super(context);
            this.isTv = isTv;
            basePaint.setColor(isTv ? TvUi.page(140) : Color.argb(140, 0, 0, 0));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0 && h > 0) {
                float cx = w * 0.5f;
                float cy = h * 0.46f;
                float r = (float) Math.hypot(w * 0.7f, h * 0.7f);
                int[] colors = isTv ? new int[]{TvUi.page(0x59), TvUi.page(0xD1)} : new int[]{0x59000000, 0xD1000000};
                RadialGradient rg = new RadialGradient(cx, cy, r,
                        colors,
                        new float[]{0f, 1f}, Shader.TileMode.CLAMP);
                vignettePaint.setShader(rg);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRect(0, 0, getWidth(), getHeight(), basePaint);
            canvas.drawRect(0, 0, getWidth(), getHeight(), vignettePaint);
        }
    }

    private static class DotView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DotView(Context context, boolean isTv) {
            super(context);
            paint.setColor(isTv ? TvUi.OK : 0xFF4CD6A0);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float r = Math.min(getWidth(), getHeight()) / 2f;
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r, paint);
        }
    }

    private static class SweepLineView extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint beamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final Path clipPath = new Path();

        private float progress = -0.40f;
        private float pulseAlpha = 0.2f;
        private boolean isPulse = false;
        private float cornerPx;

        private ValueAnimator sweepAnim;
        private ValueAnimator pulseAnim;

        SweepLineView(Context context) {
            super(context);
            trackPaint.setColor(0x29FFFFFF);
            beamPaint.setColor(0xFFFFFFFF);
            startSweepAnimation();
        }

        void setPulse(boolean pulse) {
            if (this.isPulse == pulse) return;
            this.isPulse = pulse;
            if (pulse) {
                stopSweep();
                startPulseAnimation();
            } else {
                stopPulse();
                startSweepAnimation();
            }
            invalidate();
        }

        private void startSweepAnimation() {
            if (TvMotion.reduced || !TvMotion.enabled(this)) return;
            stopSweep();
            sweepAnim = ValueAnimator.ofFloat(-0.40f, 1.02f);
            sweepAnim.setDuration(PlayLoadingLogic.SWEEP_DURATION_MS);
            sweepAnim.setRepeatCount(ValueAnimator.INFINITE);
            sweepAnim.setInterpolator(new PathInterpolator(0.32f, 0.72f, 0f, 1f));
            sweepAnim.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                invalidate();
            });
            sweepAnim.start();
        }

        private void startPulseAnimation() {
            if (TvMotion.reduced || !TvMotion.enabled(this)) return;
            stopPulse();
            pulseAnim = ValueAnimator.ofFloat(0.2f, 1.0f);
            pulseAnim.setDuration(1500);
            pulseAnim.setRepeatMode(ValueAnimator.REVERSE);
            pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
            pulseAnim.setInterpolator(new AccelerateDecelerateInterpolator());
            pulseAnim.addUpdateListener(a -> {
                pulseAlpha = (float) a.getAnimatedValue();
                invalidate();
            });
            pulseAnim.start();
        }

        private void stopSweep() {
            if (sweepAnim != null) {
                sweepAnim.cancel();
                sweepAnim = null;
            }
        }

        private void stopPulse() {
            if (pulseAnim != null) {
                pulseAnim.cancel();
                pulseAnim = null;
            }
        }

        void cancelAnimations() {
            stopSweep();
            stopPulse();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            trackRect.set(0, 0, w, h);
            cornerPx = h * 0.5f;
            clipPath.reset();
            clipPath.addRoundRect(trackRect, cornerPx, cornerPx, Path.Direction.CW);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRoundRect(trackRect, cornerPx, cornerPx, trackPaint);
            if (isPulse) {
                beamPaint.setShader(null);
                beamPaint.setColor(0xFFFFFFFF);
                beamPaint.setAlpha(Math.round(pulseAlpha * 255));
                canvas.drawRoundRect(trackRect, cornerPx, cornerPx, beamPaint);
            } else {
                int w = getWidth();
                int h = getHeight();
                float beamW = 0.38f * w;
                float beamX = progress * w;
                LinearGradient shader = new LinearGradient(beamX, 0, beamX + beamW, 0,
                        new int[]{0x00FFFFFF, 0xFFFFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
                beamPaint.setShader(shader);
                canvas.save();
                canvas.clipPath(clipPath);
                canvas.drawRect(beamX, 0, beamX + beamW, h, beamPaint);
                canvas.restore();
            }
        }
    }
}
