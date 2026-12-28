package app.kynthos.home;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.tv.TvInputInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import app.kynthos.stream.R;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * The Kynthos quick panel (round 48, layout A): a side panel that replaces the Google TV one once Google TV's
 * home is switched off. One overlay window that never takes focus: the Home key service (or, when that
 * helper is off, the launcher screen in front) routes the remote's keys here through {@link #onKey}. Every call is safe at any time and never throws,
 * so the Home button works whatever happens to the panel.
 */
final class QuickPanel {
    private static final String TAG = "QuickPanel";

    /** Sofa-distance sizes (a 43 inch 4K TV seen from 6 to 15 feet), in hundredths of the screen width. */
    private static final float T_BODY = 1.6f;
    private static final float T_SMALL = 1.4f;
    private static final float PANEL_WIDTH_CQ = 34f;
    private static final float TILE_HEIGHT_CQ = 6.8f;
    /** Height of the fade at the bottom of the scrolling tiles, in hundredths of the screen width. */
    private static final float FADE_CQ = 3f;

    private final Context service;
    private final WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float u;           // one "cq": a hundredth of the screen width in pixels
    private Typeface regular;
    private Typeface medium;
    private Typeface semibold;
    private List<QuickPanelLogic.Item> items = QuickPanelLogic.tiles(false, false, "");
    private List<int[]> rows = QuickPanelLogic.rows(items);
    // Live state from the PC (round 54: Now streaming and Your PC sections).
    private KynthosApi.CurrentSession session;
    private KynthosApi.Volume volume;
    private boolean pcOn;
    private String hostUuid;
    private String pcName;
    /** Version name of a newer Kynthos build waiting on the PC (null when none); shows the "update ready" notice. */
    private String updateVersion;
    private TextView pcHead;
    private TextView updateRow;
    private String shutToken;
    private boolean askingShutdown;
    private boolean askingQuit;
    private boolean sleepOn;
    private final List<TextView> subs = new ArrayList<>();
    private final List<LinearLayout> tileViews = new ArrayList<>();

    private FrameLayout root;
    private LinearLayout panel;
    private LinearLayout gear;
    private TextView dateLabel;
    private TextView timeLabel;
    private TextView notice;
    private TextView noticeHead;
    private MeterView volumeMeter;
    private android.widget.ScrollView gridScroll;
    private int selection;
    private List<TvInputInfo> inputPage;   // non-null while the Inputs list is showing
    private final Runnable tick = this::refreshLive;

    QuickPanel(Context service) {
        this.service = service;
        this.wm = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
        TvUi.applyLook(KynthosLook.load(service));
        this.u = service.getResources().getDisplayMetrics().widthPixels / 100f;
        // Round 67: the faces follow the Fonts page (body for text, title for headings and labels, clock for the time).
        this.regular = Fonts.roleFace(service, "body", KynthosUi.Weight.REGULAR);
        this.medium = Fonts.roleFace(service, "body", KynthosUi.Weight.MEDIUM);
        this.semibold = Fonts.roleFace(service, "title", KynthosUi.Weight.SEMIBOLD);
    }

    boolean isShowing() {
        return root != null;
    }

    void toggle() {
        if (isShowing()) hide();
        else show();
    }

    void show() {
        if (root != null) return;
        try {
            TvUi.applyLook(KynthosLook.load(service));
            regular = Fonts.roleFace(service, "body", KynthosUi.Weight.REGULAR);
            medium = Fonts.roleFace(service, "body", KynthosUi.Weight.MEDIUM);
            semibold = Fonts.roleFace(service, "title", KynthosUi.Weight.SEMIBOLD);
            selection = TvInputLogic.startTile(TvInput.onHdmi());
            inputPage = null;
            session = null;
            volume = null;
            pcOn = false;
            pcName = null;
            updateVersion = null;
            askingQuit = false;
            askingShutdown = false;
            items = currentTiles(false);
            rows = rowsWithNotice();
            build();
            WindowManager.LayoutParams wp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    service instanceof AccessibilityService
                            ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            : WindowManager.LayoutParams.TYPE_APPLICATION,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            wm.addView(root, wp);
            animateIn();
            handler.postDelayed(tick, 30_000L);
            fetchLive();
        } catch (RuntimeException ex) {
            Log.w(TAG, "panel failed: " + ex.getClass().getSimpleName());
            hide();
        }
    }

    void hide() {
        handler.removeCallbacks(tick);
        View v = root;
        root = null;
        panel = null;
        gear = null;
        notice = null;
        noticeHead = null;
        updateRow = null;
        pcHead = null;
        volumeMeter = null;
        gridScroll = null;
        inputPage = null;
        subs.clear();
        tileViews.clear();
        if (v == null) return;
        try {
            wm.removeViewImmediate(v);
        } catch (RuntimeException ignored) {
            // Already gone.
        }
    }

    /** The service gives the panel every key first; true means the panel used it. */
    boolean onKey(KeyEvent e) {
        if (root == null) return false;
        try {
            int code = e.getKeyCode();
            if (code == KeyEvent.KEYCODE_HOME) {
                hide();
                return false;            // Home still does its normal job
            }
            // Volume, mute, power and media keys keep working with the panel open.
            if (QuickPanelLogic.passesThrough(code)) return false;
            if (e.getAction() != KeyEvent.ACTION_DOWN) return true;   // keep the releases away from the app below
            // Hold Back opens the panel; the repeats of that same hold must not close it again.
            if (code == KeyEvent.KEYCODE_BACK && e.getRepeatCount() > 0) return true;
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BUTTON_B
                    || QuickPanelLogic.isQuickKey(code, e.getScanCode())) {
                if (inputPage != null) showTiles();
                else hide();
                return true;
            }
            if (inputPage != null) return onInputKey(code);
            int dir = direction(code);
            if (dir >= 0) {
                if (onVolumeKey(dir)) return true;
                int before = selection;
                selection = QuickPanelLogic.move(selection, dir, rows);
                if (selection != before) {
                    askingQuit = false;
                    askingShutdown = false;
                    refreshLive();
                }
                paintSelection();
                return true;
            }
            if (isOk(code)) {
                activate();
                return true;
            }
            return true;                 // the panel owns the remote while it is open
        } catch (RuntimeException ex) {
            Log.w(TAG, "key failed: " + ex.getClass().getSimpleName());
            hide();
            return false;
        }
    }

    private static int direction(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: return QuickPanelLogic.UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return QuickPanelLogic.DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return QuickPanelLogic.LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return QuickPanelLogic.RIGHT;
            default: return -1;
        }
    }

    private static boolean isOk(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
    }

    private void activate() {
        if (selection == QuickPanelLogic.GEAR) {
            hide();
            QuickPanelActions.openSettings(service);
            return;
        }
        if (selection == items.size()) {
            if (updateVersion != null) {
                hide();
                QuickPanelActions.installUpdate(service);
            }
            return;
        }
        QuickPanelLogic.Item item = items.get(selection);
        if (QuickPanelLogic.TV_VOLUME.equals(item.key)) {
            AudioManager am = service.getSystemService(AudioManager.class);
            if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
            refreshLive();
            return;
        }
        if (activatePc(item.key)) return;
        QuickPanelActions.After after = QuickPanelActions.run(service, item.key);
        if (after == QuickPanelActions.After.CLOSE) hide();
        else if (after == QuickPanelActions.After.INPUTS) showInputs();
        else refreshLive();
    }

    // ---------------------------------------------------------------- Build

    private void build() {
        root = new FrameLayout(service);
        root.setBackgroundColor(TvUi.page(0x8C));
        panel = newPanel();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(PANEL_WIDTH_CQ), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        lp.setMargins(0, px(1.6f), px(1.6f), px(1.6f));
        root.addView(panel, lp);
        showTiles();
    }

    private LinearLayout newPanel() {
        LinearLayout p = new LinearLayout(service);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(px(1.7f), px(1.6f), px(1.7f), px(1.2f));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor((TvUi.SHEET & 0x00FFFFFF) | (0xEB << 24));
        bg.setCornerRadius(px(2f));
        bg.setStroke(Math.max(1, px(.08f)), Color.argb(30, 255, 255, 255));
        p.setBackground(bg);
        return p;
    }

    private void showTiles() {
        inputPage = null;
        panel.removeAllViews();
        subs.clear();
        tileViews.clear();
        panel.addView(header());
        LinearLayout grid = new LinearLayout(service);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        // The last tile must scroll fully above the bottom fade (round 66 fix).
        int ring = px(.5f); // on the grid, not the scroller: the scroller's fade cuts whatever lies in its own padding
        grid.setPadding(ring, ring, ring, px(FADE_CQ + .6f) + ring);
        grid.setClipToPadding(false);
        // At sofa-distance sizes six rows do not fit the panel's height, so the tiles scroll under a fixed
        // header and footer (the approved round 48 text: "one scrolling list instead of two pages").
        gridScroll = new android.widget.ScrollView(service);
        gridScroll.setVerticalScrollBarEnabled(false);
        gridScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        gridScroll.setFocusable(false);
        gridScroll.setClipToPadding(false);
        gridScroll.setClipChildren(false);
        gridScroll.setVerticalFadingEdgeEnabled(true);
        gridScroll.setFadingEdgeLength(px(FADE_CQ));
        gridScroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, 0, 1f);
        gp.topMargin = px(1.2f);
        panel.addView(gridScroll, gp);
        String section = null;
        for (int[] cells : rows) {
            QuickPanelLogic.Item first = items.get(cells[0]);
            if (!first.section.equals(section)) {
                section = first.section;
                TextView head = label(section, 1.05f, TvUi.MUTED, medium);
                if (QuickPanelLogic.SEC_PC.equals(section)) pcHead = head;
                LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
                hp.topMargin = cells[0] == 0 ? 0 : px(1.3f);
                hp.bottomMargin = px(.6f);
                grid.addView(head, hp);
            }
            LinearLayout row = new LinearLayout(service);
            row.setClipChildren(false); // the focused tile grows a little past the row
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, px(TILE_HEIGHT_CQ));
            boolean afterHeading = grid.getChildAt(grid.getChildCount() - 1) instanceof TextView;
            rp.topMargin = grid.getChildCount() > 0 && !afterHeading ? px(.8f) : 0;
            grid.addView(row, rp);
            for (int c = 0; c < cells.length; c++) {
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -1, 1f);
                if (c == 1) tp.leftMargin = px(.8f);
                row.addView(tile(items.get(cells[c])), tp);
            }
        }
        noticeHead = label("Notices", T_SMALL, TvUi.MUTED, medium);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
        sp.topMargin = px(1.4f);
        panel.addView(noticeHead, sp);
        notice = label("", T_BODY, TvUi.TEXT, regular);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2);
        np.topMargin = px(.6f);
        panel.addView(notice, np);
        updateRow = label("", T_BODY, TvUi.TEXT, regular);
        updateRow.setPadding(px(1f), px(.6f), px(1f), px(.6f));
        updateRow.setSingleLine(false);
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(-1, -2);
        up.topMargin = px(.4f);
        panel.addView(updateRow, up);
        LinearLayout foot = new LinearLayout(service);
        foot.addView(label("Kynthos quick panel", T_SMALL, TvUi.MUTED, medium), new LinearLayout.LayoutParams(0, -2, 1f));
        foot.addView(label("Back to close", T_SMALL, TvUi.MUTED, medium));
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(-1, -2);
        fp.topMargin = px(1.2f);
        panel.addView(foot, fp);
        refreshLive();
        paintSelection();
    }

    /** Also on every refresh: the panel can stay open past the minute it was opened in. */
    private void updateClock() {
        if (dateLabel == null || timeLabel == null) return;
        Calendar c = Calendar.getInstance();
        dateLabel.setText(QuickPanelLogic.dateLine(c.get(Calendar.DAY_OF_WEEK) - 1,
                c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH)));
        timeLabel.setText(QuickPanelLogic.timeLine(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE),
                KynthosLook.load(service).clock24));
    }

    private View header() {
        LinearLayout h = new LinearLayout(service);
        h.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout when = new LinearLayout(service);
        when.setOrientation(LinearLayout.VERTICAL);
        dateLabel = label("", T_SMALL, TvUi.MUTED, medium);
        timeLabel = label("", 3.4f, TvUi.TEXT, Fonts.roleFace(service, "clock", KynthosUi.Weight.MEDIUM));
        updateClock();
        when.addView(dateLabel);
        when.addView(timeLabel);
        h.addView(when, new LinearLayout.LayoutParams(0, -2, 1f));
        gear = new LinearLayout(service);
        gear.setGravity(Gravity.CENTER);
        gear.addView(label("⚙", 2.3f, TvUi.MUTED, regular));
        h.addView(gear, new LinearLayout.LayoutParams(px(4.6f), px(4.6f)));
        return h;
    }

    private LinearLayout tile(QuickPanelLogic.Item item) {
        LinearLayout t = new LinearLayout(service);
        t.setOrientation(LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(px(1.2f), 0, px(.9f), 0);
        int iconRes = "⏻".equals(item.glyph) ? R.drawable.kynthos_w_power
                : QuickPanelLogic.ACCESSIBILITY.equals(item.key) ? R.drawable.kynthos_accessibility : iconRes(item.icon);
        if (iconRes != 0) {
            ImageView icon = new ImageView(service);
            icon.setImageResource(iconRes);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setColorFilter(item.kynthos ? TvUi.ACCENT : TvUi.MUTED, PorterDuff.Mode.SRC_IN);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(px(2.4f), px(2.4f));
            ip.setMarginEnd(px(.2f));
            t.addView(icon, ip);
        } else {
            TextView g = label(item.glyph, 2.1f, item.kynthos ? TvUi.ACCENT : TvUi.MUTED, regular);
            g.setGravity(Gravity.CENTER);
            t.addView(g, new LinearLayout.LayoutParams(px(2.6f), -2));
        }
        LinearLayout words = new LinearLayout(service);
        words.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1f);
        wp.leftMargin = px(.9f);
        // Two lines, so "Back to the game" and "closes it on the PC" are never cut off (round 66 fix).
        TextView title = label(item.label, T_BODY, TvUi.TEXT, medium);
        wrap(title);
        if (!item.label.contains(" ")) { // one long word shrinks to fit instead of breaking in the middle
            title.setMaxLines(1);
            title.setAutoSizeTextTypeUniformWithConfiguration(Math.round(T_BODY * u * 0.7f), Math.round(T_BODY * u), 1,
                    TypedValue.COMPLEX_UNIT_PX);
        }
        words.addView(title);
        TextView sub = label(item.sub, T_SMALL, TvUi.MUTED, regular);
        wrap(sub);
        sub.setVisibility(item.sub.isEmpty() ? View.GONE : View.VISIBLE);
        words.addView(sub);
        if (QuickPanelLogic.NO_HDMI.equals(item.sub)) t.setAlpha(0.4f); // greyed: nothing to switch to
        t.addView(words, wp);
        if (item.current) {
            View dot = new View(service);
            GradientDrawable dd = new GradientDrawable();
            dd.setShape(GradientDrawable.OVAL);
            dd.setColor(TvUi.OK);
            dot.setBackground(dd);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(px(1.2f), px(1.2f));
            dp.leftMargin = px(.6f);
            t.addView(dot, dp);
        }
        if (QuickPanelLogic.TV_VOLUME.equals(item.key)) {
            wp.weight = .8f;
            volumeMeter = new MeterView(service);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, px(2.4f), 1.2f);
            mp.leftMargin = px(.6f);
            t.addView(volumeMeter, mp);
        }
        subs.add(sub);
        tileViews.add(t);
        return t;
    }

    /** Lets a tile's text use up to two lines and end with an ellipsis instead of being cut mid-word. */
    private static void wrap(TextView v) {
        v.setSingleLine(false);
        v.setMaxLines(2);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
    }

    private static int iconRes(String icon) {
        switch (icon) {
            case QuickPanelLogic.ICON_HOME: return R.drawable.kynthos_input_home;
            case QuickPanelLogic.ICON_HDMI: return R.drawable.kynthos_input_hdmi;
            case QuickPanelLogic.ICON_PLAY: return R.drawable.kynthos_media_play;
            default: return 0;
        }
    }

    private TextView label(String text, float cq, int color, Typeface face) {
        TextView v = new TextView(service);
        v.setText(text);
        v.setTextColor(color);
        v.setTypeface(face);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, cq * u);
        v.setSingleLine(true);
        v.setIncludeFontPadding(false);
        return v;
    }

    // ---------------------------------------------------------------- Live state and focus

    private void refreshLive() {
        if (root == null || inputPage != null) return;
        int sleepMinutes = QuickPanelActions.sleepMinutes(service);
        sleepOn = sleepMinutes > 0;
        for (int i = 0; i < items.size(); i++) {
            switch (items.get(i).key) {
                case QuickPanelLogic.SLEEP_TIMER:
                    setSub(i, QuickPanelLogic.sleepLabel(sleepMinutes));
                    break;
                case QuickPanelLogic.TV_VOLUME:
                    refreshTvVolume(i);
                    break;
                case QuickPanelLogic.WIFI:
                    setSub(i, QuickPanelStatus.wifi(service));
                    break;
                case QuickPanelLogic.BLUETOOTH:
                    setSub(i, QuickPanelStatus.bluetooth(service));
                    break;
                case QuickPanelLogic.CONTROLLERS:
                    setSub(i, QuickPanelStatus.controllers(service));
                    break;
                case QuickPanelLogic.PC_VOLUME:
                    setSub(i, volume == null ? "PC not answering" : volume.muted ? "muted, OK unmutes" : volume.level + "%, left and right");
                    break;
                case QuickPanelLogic.PC_SLEEP_WAKE:
                    setTileLabel(i, pcOn ? "Sleep PC" : "Wake PC");
                    setSub(i, pcOn ? "" : "sends the wake signal");
                    break;
                case QuickPanelLogic.PC_SHUTDOWN:
                    setSub(i, askingShutdown ? "OK again to confirm" : "");
                    break;
                case QuickPanelLogic.STREAM_QUIT:
                    setSub(i, askingQuit ? "OK again to quit" : "closes it on the PC");
                    break;
                default:
                    break;
            }
        }
        if (pcHead != null) {
            String tag = QuickPanelStatus.pcTag(pcName, pcOn, session != null);
            String base = QuickPanelLogic.SEC_PC;
            android.text.SpannableString text = new android.text.SpannableString(tag.isEmpty() ? base : base + "   " + tag);
            if (!tag.isEmpty()) {
                text.setSpan(new android.text.style.ForegroundColorSpan(TvUi.TEXT), base.length() + 3, text.length(), 0);
                text.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), base.length() + 3, text.length(), 0);
            }
            pcHead.setText(text);
        }
        updateClock();
        List<String> notes = QuickPanelLogic.notices(QuickPanelActions.sleepMinutes(service));
        if (notice != null && noticeHead != null && updateRow != null) {
            boolean update = updateVersion != null;
            int before = noticeHead.getVisibility() + notice.getVisibility() + updateRow.getVisibility();
            noticeHead.setVisibility(notes.isEmpty() && !update ? View.GONE : View.VISIBLE);
            notice.setVisibility(notes.isEmpty() ? View.GONE : View.VISIBLE);
            notice.setText(notes.isEmpty() ? "" : String.join("\n", notes));
            updateRow.setVisibility(update ? View.VISIBLE : View.GONE);
            if (update) updateRow.setText("Kynthos update ready\n" + QuickPanelStatus.updateLine(updateVersion));
            // A notice that comes or goes changes the height of the tile list above it.
            if (before != noticeHead.getVisibility() + notice.getVisibility() + updateRow.getVisibility()) keepSelectionInView();
        }
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 30_000L);
    }

    private void refreshTvVolume(int i) {
        AudioManager am = service.getSystemService(AudioManager.class);
        if (am == null) return;
        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        boolean muted = am.isStreamMute(AudioManager.STREAM_MUSIC);
        setTileLabel(i, muted ? "Volume, muted" : "Volume " + cur);
        setSub(i, "" + VolumeGuard.label(VolumeGuard.level(service)));
        if (volumeMeter != null) {
            volumeMeter.set(muted ? 0f : cur / (float) max, VolumeGuard.level(service) / 100f);
        }
    }

    private void setSub(int i, String text) {
        TextView v = subs.get(i);
        v.setText(text);
        v.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void setTileLabel(int i, String text) {
        LinearLayout words = (LinearLayout) tileViews.get(i).getChildAt(1);
        ((TextView) words.getChildAt(0)).setText(text);
    }

    // ---------------------------------------------------------------- The PC and the stream (round 54)

    private void fetchLive() {
        // In-use PC on purpose: the quick panel (and its volume, session and power actions below) has no PC of its own to choose, so it follows the PC in use (KynthosPcs.inUse).
        KynthosConfig cfg = KynthosConfig.load(service);
        if (cfg == null) return;
        new Thread(() -> {
            KynthosApi api = KynthosApi.quick(cfg);
            KynthosApi.CurrentSession sess = null;
            KynthosApi.Volume vol = null;
            String host = null;
            String name = null;
            String version = null;
            try {
                sess = api.session();
            } catch (Exception ignored) {
                // The PC may be off; the sections just show that.
            }
            try {
                vol = api.volume();
            } catch (Exception ignored) {
                // Same.
            }
            try {
                KynthosApi.Status st = api.status();
                host = st.host_uuid;
                name = st.host_name;
            } catch (Exception ignored) {
                // Same.
            }
            try {
                KynthosApi.KynthosLatest latest = api.kynthosLatest(KynthosUpdate.abi());
                if (latest != null && KynthosUpdate.isNewerCode(latest.version_code, KynthosUpdate.installedVersionCode(service))) {
                    version = latest.version_name;
                }
            } catch (Exception ignored) {
                // No update notice without an answer.
            }
            KynthosApi.CurrentSession fs = sess;
            KynthosApi.Volume fv = vol;
            String fh = host;
            String fn = name;
            String fu = version;
            handler.post(() -> applyLive(fs, fv, fh, fn, fu));
        }, "kynthos-quick-live").start();
    }

    private void applyLive(KynthosApi.CurrentSession sess, KynthosApi.Volume vol, String host, String name, String update) {
        if (root == null || inputPage != null) return;
        boolean wasStreaming = ownSession(session) != null;
        boolean onNotice = updateVersion != null && selection == items.size();
        KynthosApi.CurrentSession own = ownSession(sess);
        session = sess;
        volume = vol;
        hostUuid = host;
        pcName = name;
        updateVersion = update;
        pcOn = sess != null || vol != null || host != null;
        if ((own != null) != wasStreaming) {
            items = currentTiles(own != null);
            rows = rowsWithNotice();
            if (onNotice) selection = items.size();
            else if (selection >= QuickPanelLogic.INPUT_TILES) {
                // The stream tiles sit between the input row and the rest: only tiles after the input row move.
                selection = own != null ? selection + 3 : Math.max(QuickPanelLogic.INPUT_TILES, selection - 3);
            }
            showTiles();
        } else {
            rows = rowsWithNotice();
            if (selection >= items.size() && !(update != null && selection == items.size())) selection = Math.max(0, items.size() - 1);
            refreshLive();
        }
    }

    /** The tiles for now: the TV INPUT row on top, the stream tiles only while this TV streams. */
    private List<QuickPanelLogic.Item> currentTiles(boolean streaming) {
        List<QuickPanelLogic.Item> base = QuickPanelLogic.tiles(streaming, TvInput.onHdmi(), TvInput.name(service));
        com.google.gson.JsonObject now = TvInput.currentJson(service);
        return QuickPanelLogic.adjustHdmiTile(base, WallSnapshot.hasHdmi(TvInput.listJson(service)),
                TvInput.onHdmi(), now.get("isHdmi1").getAsBoolean(), now.get("label").getAsString());
    }

    /**
     * The PC's session only when it is this TV's own live stream (a phone's stream, or a game running on the PC
     * with no device connected, is not "Now streaming" here); else null.
     */
    private KynthosApi.CurrentSession ownSession(KynthosApi.CurrentSession s) {
        if (s == null) return null;
        boolean mine = QuickPanelLogic.isThisTvStream(s.device, s.connected, s.screen_lost,
                DeviceName.get(service), android.os.Build.MODEL);
        Log.i(TAG, "session device=" + s.device + " connected=" + s.connected + " lost=" + s.screen_lost
                + " thisTv=" + mine);
        return mine ? s : null;
    }

    /** The tile rows, plus a last row for the "update ready" notice (index = items.size()) when one is showing. */
    private List<int[]> rowsWithNotice() {
        List<int[]> r = QuickPanelLogic.rows(items);
        if (updateVersion != null) r.add(new int[]{items.size()});
        return r;
    }

    /** Left and right on the PC volume tile change it by 5. True when the key was used. */
    private boolean onVolumeKey(int dir) {
        if (selection < 0 || selection >= items.size()) return false;
        if (QuickPanelLogic.TV_VOLUME.equals(items.get(selection).key)) {
            if (dir != QuickPanelLogic.LEFT && dir != QuickPanelLogic.RIGHT) return false;
            AudioManager am = service.getSystemService(AudioManager.class);
            if (am != null) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, QuickPanelLogic.tvVolumeStep(
                        am.getStreamVolume(AudioManager.STREAM_MUSIC),
                        am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), dir), 0);
                refreshLive();
            }
            return true;
        }
        if (!QuickPanelLogic.PC_VOLUME.equals(items.get(selection).key)) return false;
        if (dir != QuickPanelLogic.LEFT && dir != QuickPanelLogic.RIGHT) return false;
        if (volume == null) return true;
        setVolume(VolumeStep.next(volume.level, volume.muted,
                dir == QuickPanelLogic.RIGHT ? VolumeStep.Key.RIGHT : VolumeStep.Key.LEFT));
        return true;
    }

    private void setVolume(VolumeStep next) {
        KynthosConfig cfg = KynthosConfig.load(service);
        if (cfg == null) return;
        new Thread(() -> {
            try {
                KynthosApi.Volume v = KynthosApi.quick(cfg).setVolume(next.level, next.muted);
                handler.post(() -> {
                    volume = v;
                    refreshLive();
                });
            } catch (Exception e) {
                handler.post(() -> toast("The PC did not answer"));
            }
        }, "kynthos-quick-volume").start();
    }

    /** The stream and PC tiles. True when the tile was one of them and has been handled. */
    private boolean activatePc(String key) {
        switch (key) {
            case QuickPanelLogic.STREAM_BACK:
                resumeStream();
                return true;
            case QuickPanelLogic.STREAM_QUIT:
                quitStream();
                return true;
            case QuickPanelLogic.PC_SLEEP_WAKE:
                sleepOrWakePc();
                return true;
            case QuickPanelLogic.PC_SHUTDOWN:
                shutDownPc();
                return true;
            case QuickPanelLogic.PC_VOLUME:
                if (volume != null) setVolume(VolumeStep.next(volume.level, volume.muted, VolumeStep.Key.OK));
                return true;
            default:
                return false;
        }
    }

    private void resumeStream() {
        if (ownSession(session) == null || session.app_uuid == null) return;
        hide();
        service.startActivity(new Intent(service, KynthosLauncherActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(KynthosLauncherActivity.EXTRA_RESUME_APP, session.app_uuid)
                .putExtra(KynthosLauncherActivity.EXTRA_RESUME_NAME, session.app_name)
                .putExtra(KynthosLauncherActivity.EXTRA_RESUME_ORIENTATION, session.orientation)
                .putExtra(KynthosLauncherActivity.EXTRA_RESUME_HOST, hostUuid));
    }

    /** The first OK asks, the second quits (the old hold-Back menu asked in a dialog). */
    private void quitStream() {
        if (!askingQuit) {
            askingQuit = true;
            refreshLive();
            return;
        }
        KynthosConfig cfg = KynthosConfig.load(service);
        if (cfg == null) return;
        String name = session == null ? "the game" : session.app_name;
        hide();
        new Thread(() -> {
            try {
                KynthosApi.quick(cfg).endSession();
                handler.post(() -> toast("Quit " + name + " on the PC"));
            } catch (Exception e) {
                handler.post(() -> toast("The PC did not quit the game"));
            }
        }, "kynthos-quick-quit").start();
    }

    private void sleepOrWakePc() {
        if (!pcOn) {
            if (!KynthosWake.canWake(service)) {
                toast("This TV does not know your PC's address yet. Open Kynthos while the PC is on.");
                return;
            }
            new Thread(() -> KynthosWake.send(service), "kynthos-wake-send").start();
            hide();
            toast("Waking your PC");
            return;
        }
        KynthosConfig cfg = KynthosConfig.load(service);
        if (cfg == null) return;
        hide();
        new Thread(() -> {
            try {
                KynthosApi.quick(cfg).power("sleep", null);
                handler.post(() -> toast("PC is going to sleep"));
            } catch (Exception e) {
                handler.post(() -> toast("The PC did not answer"));
            }
        }, "kynthos-quick-sleep").start();
    }

    /** First OK asks the PC for its confirm token; the second OK shuts it down. */
    private void shutDownPc() {
        KynthosConfig cfg = KynthosConfig.load(service);
        if (cfg == null || !pcOn) return;
        if (askingShutdown) {
            String token = shutToken;
            hide();
            new Thread(() -> {
                try {
                    KynthosApi.quick(cfg).power("shutdown", token);
                    handler.post(() -> toast("Shutting down the PC"));
                } catch (Exception e) {
                    handler.post(() -> toast("The PC did not answer"));
                }
            }, "kynthos-quick-shutdown").start();
            return;
        }
        new Thread(() -> {
            try {
                KynthosApi.PowerResponse first = KynthosApi.quick(cfg).power("shutdown", null);
                handler.post(() -> {
                    if (first.done) {
                        hide();
                        toast("Shutting down the PC");
                    } else if (first.confirm != null) {
                        shutToken = first.confirm;
                        askingShutdown = true;
                        refreshLive();
                    } else {
                        toast(first.warning != null ? first.warning : "The PC did not agree to shut down");
                    }
                });
            } catch (Exception e) {
                handler.post(() -> toast("The PC did not answer"));
            }
        }, "kynthos-quick-shutdown-ask").start();
    }

    private void toast(String text) {
        android.widget.Toast.makeText(service, text, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void paintSelection() {
        for (int i = 0; i < tileViews.size(); i++) {
            style(tileViews.get(i), subs.get(i), items.get(i), i == selection);
            if (volumeMeter != null && QuickPanelLogic.TV_VOLUME.equals(items.get(i).key)) volumeMeter.onWhite(i == selection);
        }
        if (updateRow != null) {
            boolean f = updateVersion != null && selection == items.size();
            GradientDrawable ub = new GradientDrawable();
            ub.setCornerRadius(px(1.2f));
            ub.setColor(f ? TvUi.TEXT : TvUi.SURFACE);
            updateRow.setBackground(ub);
            updateRow.setTextColor(f ? TvUi.DARK_TEXT : TvUi.TEXT);
        }
        if (gear != null) {
            boolean f = selection == QuickPanelLogic.GEAR;
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(f ? TvUi.TEXT : Color.TRANSPARENT);
            gear.setBackground(g);
            ((TextView) gear.getChildAt(0)).setTextColor(f ? TvUi.DARK_TEXT : TvUi.MUTED);
            gear.setScaleX(f ? 1.045f : 1f);
            gear.setScaleY(f ? 1.045f : 1f);
        }
        keepSelectionInView();
    }

    /** Scrolls the tile list just enough that the focused row is fully visible (the gear: back to the top). */
    private void keepSelectionInView() {
        android.widget.ScrollView sv = gridScroll;
        if (sv == null) return;
        if (selection == tileViews.size()) return;   // the notice sits below the list
        if (selection == QuickPanelLogic.GEAR || selection < 0 || selection >= tileViews.size()) {
            sv.post(() -> sv.smoothScrollTo(0, 0));
            return;
        }
        View row = (View) tileViews.get(selection).getParent();
        sv.post(() -> {
            int pad = sv.getPaddingTop();
            int top = row.getTop() - pad;
            int bottom = row.getBottom() + pad + px(FADE_CQ);
            int y = sv.getScrollY();
            int h = sv.getHeight();
            if (top < y) sv.smoothScrollTo(0, top);
            else if (bottom > y + h) sv.smoothScrollTo(0, bottom - h);
        });
    }

    private void style(LinearLayout tile, TextView sub, QuickPanelLogic.Item item, boolean focused) {
        boolean active = item.current || (QuickPanelLogic.SLEEP_TIMER.equals(item.key) && sleepOn);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(1.2f));
        if (focused) {
            bg.setColor(TvUi.TEXT);
        } else if (active) {
            bg.setColor(TvUi.CHOSEN);
        } else {
            bg.setColor(TvUi.SURFACE);
        }
        tile.setBackground(bg);
        tile.setScaleX(focused ? 1.045f : 1f);
        tile.setScaleY(focused ? 1.045f : 1f);
        LinearLayout words = (LinearLayout) tile.getChildAt(1);
        ((TextView) words.getChildAt(0)).setTextColor(focused ? TvUi.DARK_TEXT : active ? TvUi.ACCENT : TvUi.TEXT);
        sub.setTextColor(focused ? TvUi.DARK_TEXT : active ? TvUi.ACCENT : TvUi.MUTED);
        int glyphColor = focused ? TvUi.DARK_TEXT : active ? TvUi.ACCENT : (item.kynthos ? TvUi.ACCENT : TvUi.MUTED);
        View glyph = tile.getChildAt(0);
        if (glyph instanceof ImageView) ((ImageView) glyph).setColorFilter(glyphColor, PorterDuff.Mode.SRC_IN);
        else ((TextView) glyph).setTextColor(glyphColor);
    }

    private void animateIn() {
        if (panel == null || TvMotion.reduced) return;
        panel.setTranslationX(px(6f));
        panel.setAlpha(0f);
        panel.animate().translationX(0f).alpha(1f).setDuration(420L)
                .setInterpolator(GameMotionConstants.EASE).start();
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(300L).start();
    }

    // ---------------------------------------------------------------- Inputs list

    private int inputSelection;

    private void showInputs() {
        List<TvInputInfo> list = QuickPanelActions.inputs(service);
        if (list.isEmpty()) {
            android.widget.Toast.makeText(service, "This TV lists no inputs", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        inputPage = list;
        inputSelection = 0;
        gridScroll = null;
        panel.removeAllViews();
        panel.addView(label("Inputs", 2.8f, TvUi.TEXT, semibold));
        for (TvInputInfo i : list) {
            LinearLayout row = new LinearLayout(service);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(px(1.3f), 0, px(1f), 0);
            row.addView(label(String.valueOf(i.loadLabel(service)), T_BODY, TvUi.TEXT, medium));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, px(6.4f));
            rp.topMargin = px(.8f);
            panel.addView(row, rp);
        }
        paintInputs();
    }

    private void paintInputs() {
        // children: 0 is the title, then one row per input
        for (int i = 0; i < inputPage.size(); i++) {
            LinearLayout row = (LinearLayout) panel.getChildAt(i + 1);
            boolean f = i == inputSelection;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(px(1.2f));
            bg.setColor(f ? TvUi.TEXT : TvUi.SURFACE);
            row.setBackground(bg);
            ((TextView) row.getChildAt(0)).setTextColor(f ? TvUi.DARK_TEXT : TvUi.TEXT);
        }
    }

    private boolean onInputKey(int code) {
        int n = inputPage.size();
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            inputSelection = Math.max(0, inputSelection - 1);
            paintInputs();
        } else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            inputSelection = Math.min(n - 1, inputSelection + 1);
            paintInputs();
        } else if (isOk(code)) {
            TvInputInfo chosen = inputPage.get(inputSelection);
            hide();
            QuickPanelActions.switchTo(service, chosen);
        }
        return true;
    }

    /** The volume line's bar: the level in the accent colour and a yellow mark at the volume guard. */
    private final class MeterView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float level;
        private float guard;
        private boolean white;

        MeterView(android.content.Context c) {
            super(c);
        }

        void set(float newLevel, float newGuard) {
            level = Math.max(0f, Math.min(1f, newLevel));
            guard = Math.max(0f, Math.min(1f, newGuard));
            invalidate();
        }

        /** The selected line is white, so the empty part of the bar turns dark there. */
        void onWhite(boolean selected) {
            white = selected;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float mid = getHeight() / 2f;
            float bar = px(.5f);
            paint.setColor(white ? Color.argb(70, 0, 0, 0) : Color.argb(46, 255, 255, 255));
            canvas.drawRoundRect(0, mid - bar / 2, w, mid + bar / 2, bar, bar, paint);
            paint.setColor(white ? TvUi.CHOSEN : TvUi.ACCENT); // the light accent cannot be seen on the white line
            canvas.drawRoundRect(0, mid - bar / 2, w * level, mid + bar / 2, bar, bar, paint);
            if (guard > 0f) {
                paint.setColor(TvUi.WARN);
                float x = w * guard;
                canvas.drawRect(x - px(.07f), mid - px(.7f), x + px(.07f), mid + px(.7f), paint);
            }
        }
    }

    private int px(float cq) {
        return Math.round(cq * u);
    }
}
