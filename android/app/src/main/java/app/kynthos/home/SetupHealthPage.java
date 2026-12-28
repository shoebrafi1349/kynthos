package app.kynthos.home;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The phone's "Setup and health" page (round 98): summary ring with "Checked at ..." and
 * "Check everything", required items then "Optional extras", and in-place expansion with purpose,
 * numbered steps, browser links, Check, Fix (with admin note), and 202 waiting-on-PC polling.
 */
final class SetupHealthPage {
    private static final long POLL_INTERVAL_MS = 4_000L;
    private static final long POLL_MAX_MS = 60_000L;
    private static final String MSG_UPDATE_PC = "Update Kynthos on the PC to see Setup and health.";

    private final Activity a;
    private final LinearLayout body;
    private final KynthosApi api;
    private final String pcId;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private SetupHealth.Report report;
    private boolean loaded;
    private boolean unsupported;
    private boolean loadFailed;
    private String expandedId;

    private boolean checkingAll;
    private final Set<String> checkingIds = new HashSet<>();
    private final Set<String> fixingIds = new HashSet<>();
    private final Map<String, RowNotice> rowNotices = new HashMap<>();

    private int pollGeneration;
    private String pollingId;
    private Runnable pendingPoll;

    private static final class RowNotice {
        final String message;
        final boolean isWarning;

        RowNotice(String message, boolean isWarning) {
            this.message = message;
            this.isWarning = isWarning;
        }
    }

    SetupHealthPage(Activity a, LinearLayout body, KynthosApi api, String pcId) {
        this.a = a;
        this.body = body;
        this.api = api;
        this.pcId = pcId;
        this.report = SetupHealthClient.last(pcId);
        this.loaded = this.report != null;
    }

    void refresh() {
        if (api == null || checkingAll || pollingId != null) return;
        KynthosTasks.runQuietWith(a, () -> SetupHealthClient.get(api, pcId), r -> {
            loaded = true;
            if (r == null) {
                unsupported = true;
                loadFailed = false;
                report = null;
            } else {
                unsupported = false;
                loadFailed = false;
                report = r;
            }
            render();
        }, e -> {
            loaded = true;
            if (report == null) {
                loadFailed = true;
                render();
            }
        });
    }

    void stop() {
        stopPolling();
    }

    void render() {
        body.removeAllViews();
        if (!loaded) {
            body.addView(SetBlocks.para(a, "Asking the PC..."), KynthosUi.matchWidth());
            return;
        }
        if (unsupported) {
            body.addView(SetBlocks.para(a, MSG_UPDATE_PC), KynthosUi.matchWidth());
            return;
        }
        if (report == null) {
            String msg = loadFailed
                    ? "The PC is asleep, or not answering. Wake it to see Setup and health."
                    : "Could not load Setup and health.";
            body.addView(SetBlocks.para(a, msg), KynthosUi.matchWidth());
            TextView retry = KynthosBlocks.button(a, "Try again", false);
            retry.setOnClickListener(v -> {
                loaded = false;
                loadFailed = false;
                render();
                refresh();
            });
            body.addView(retry, SubPage.top(a, 3));
            KynthosMotion.pressAll(body);
            return;
        }

        body.addView(summaryCard(), SubPage.top(a, 1));

        List<SetupHealth.Item> required = SetupHealth.requiredItems(report);
        for (SetupHealth.Item item : required) {
            body.addView(itemCard(item), SubPage.top(a, 2.2f));
        }

        List<SetupHealth.Item> optional = SetupHealth.optionalItems(report);
        if (!optional.isEmpty()) {
            body.addView(SetBlocks.groupLabel(a, "Optional extras"), KynthosUi.matchWidth());
            for (SetupHealth.Item item : optional) {
                body.addView(itemCard(item), SubPage.top(a, 2.2f));
            }
        }
        KynthosMotion.pressAll(body);
    }

    // ---------------------------------------------------------------- Summary card

    private View summaryCard() {
        LinearLayout card = KynthosUi.row(a);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.8f, a));
        int pad = KynthosBlocks.cqw(a, 3.6f);
        card.setPadding(pad, pad, pad, pad);

        card.addView(ringView(), new LinearLayout.LayoutParams(KynthosUi.dp(a, 68), KynthosUi.dp(a, 68)));

        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.VERTICAL);
        right.addView(KynthosBlocks.text(a, SetupHealth.rowValue(report), 4.3f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        String checked = SetupHealth.checkedAtText(report);
        if (!checked.isEmpty()) {
            TextView sub = KynthosBlocks.text(a, checked, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            LinearLayout.LayoutParams slp = KynthosUi.matchWidth();
            slp.topMargin = KynthosBlocks.cqw(a, 0.5f);
            right.addView(sub, slp);
        }

        TextView checkAllBtn = KynthosBlocks.button(a, checkingAll ? "Checking..." : "Check everything", true);
        if (checkingAll) {
            checkAllBtn.setAlpha(0.55f);
            checkAllBtn.setEnabled(false);
        } else {
            checkAllBtn.setOnClickListener(v -> checkAll());
        }
        right.addView(checkAllBtn, SubPage.top(a, 2.4f));

        LinearLayout.LayoutParams rp = KynthosUi.grow();
        rp.setMarginStart(KynthosBlocks.cqw(a, 3.4f));
        card.addView(right, rp);
        return card;
    }

    private View ringView() {
        FrameLayout box = new FrameLayout(a);
        int color = toneColor(SetupHealth.overallTone(report));
        box.addView(new RingArcView(a, SetupHealth.ringProgress(report), color),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout center = new LinearLayout(a);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        TextView num = KynthosBlocks.text(a, SetupHealth.ringText(report), 4.1f, KynthosUi.TEXT, KynthosUi.Weight.MONO);
        num.setGravity(Gravity.CENTER);
        TextView lbl = KynthosBlocks.text(a, "ready", 2.6f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        lbl.setGravity(Gravity.CENTER);
        center.addView(num);
        center.addView(lbl);
        box.addView(center, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return box;
    }

    private static int toneColor(SetupHealth.Tone tone) {
        if (tone == SetupHealth.Tone.PROBLEM) return KynthosUi.DANGER;
        if (tone == SetupHealth.Tone.WARN) return KynthosUi.WARN;
        return KynthosUi.OK;
    }

    private static final class RingArcView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final float sweep;

        RingArcView(Context c, float progress, int color) {
            super(c);
            float stroke = KynthosUi.dp(c, 6);
            bg.setStyle(Paint.Style.STROKE);
            bg.setStrokeWidth(stroke);
            bg.setColor(Color.argb(32, 255, 255, 255));
            fg.setStyle(Paint.Style.STROKE);
            fg.setStrokeWidth(stroke);
            fg.setStrokeCap(Paint.Cap.ROUND);
            fg.setColor(color);
            sweep = Math.max(0f, Math.min(1f, progress)) * 360f;
        }

        @Override
        protected void onDraw(Canvas c) {
            float inset = fg.getStrokeWidth() / 2f + KynthosUi.dp(getContext(), 1);
            box.set(inset, inset, getWidth() - inset, getHeight() - inset);
            c.drawArc(box, 0f, 360f, false, bg);
            if (sweep > 0f) c.drawArc(box, -90f, sweep, false, fg);
        }
    }

    // ---------------------------------------------------------------- Item rows

    private View itemCard(SetupHealth.Item item) {
        boolean open = item.id != null && item.id.equals(expandedId);
        int openStroke = Color.argb(97, Color.red(KynthosUi.ACCENT), Color.green(KynthosUi.ACCENT), Color.blue(KynthosUi.ACCENT));

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, open ? openStroke : KynthosBlocks.LINE, 3.4f, a));

        int pH = KynthosBlocks.cqw(a, 3.6f);
        int pV = KynthosBlocks.cqw(a, 3.2f);

        LinearLayout hd = KynthosUi.row(a);
        hd.setPadding(pH, pV, pH, pV);
        LinearLayout left = new LinearLayout(a);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(KynthosBlocks.text(a, safe(item.title), 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        if (!isEmpty(item.summary)) {
            TextView sub = KynthosBlocks.text(a, item.summary, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            if (!open) {
                sub.setMaxLines(2);
                sub.setEllipsize(TextUtils.TruncateAt.END);
            }
            LinearLayout.LayoutParams slp = KynthosUi.matchWidth();
            slp.topMargin = KynthosBlocks.cqw(a, 0.5f);
            left.addView(sub, slp);
        }
        hd.addView(left, KynthosUi.grow());

        View pill = statusPill(item);
        LinearLayout.LayoutParams plp = KynthosUi.wrap();
        plp.setMarginStart(KynthosBlocks.cqw(a, 2.5f));
        hd.addView(pill, plp);

        KynthosViews.focusable(hd);
        hd.setOnClickListener(v -> {
            expandedId = open ? null : item.id;
            render();
        });
        card.addView(hd, KynthosUi.matchWidth());

        if (open) {
            View div = new View(a);
            div.setBackgroundColor(KynthosBlocks.LINE);
            card.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
            card.addView(expandedBody(item, pH), KynthosUi.matchWidth());
        }
        return card;
    }

    private View statusPill(SetupHealth.Item item) {
        boolean checking = checkingAll
                || (item.id != null && checkingIds.contains(item.id))
                || (item.id != null && item.id.equals(pollingId));
        String label = checking ? "Checking" : SetupHealth.pillWord(item.status);
        int fg;
        int bg;
        int stroke;
        if (checking) {
            fg = KynthosUi.SHINE;
            bg = KynthosUi.ACCENT_DIM;
            stroke = Color.argb(90, Color.red(KynthosUi.ACCENT), Color.green(KynthosUi.ACCENT), Color.blue(KynthosUi.ACCENT));
        } else if (SetupHealth.STATUS_READY.equals(item.status)) {
            fg = KynthosUi.OK;
            bg = KynthosUi.OK_DIM;
            stroke = Color.argb(77, Color.red(KynthosUi.OK), Color.green(KynthosUi.OK), Color.blue(KynthosUi.OK));
        } else if (SetupHealth.STATUS_NEEDS.equals(item.status)) {
            fg = KynthosUi.WARN;
            bg = KynthosUi.WARN_DIM;
            stroke = Color.argb(77, Color.red(KynthosUi.WARN), Color.green(KynthosUi.WARN), Color.blue(KynthosUi.WARN));
        } else if (SetupHealth.STATUS_PROBLEM.equals(item.status)) {
            fg = KynthosUi.DANGER;
            bg = KynthosUi.DANGER_DIM;
            stroke = Color.argb(82, Color.red(KynthosUi.DANGER), Color.green(KynthosUi.DANGER), Color.blue(KynthosUi.DANGER));
        } else {
            fg = KynthosUi.MUTED;
            bg = Color.argb(26, 255, 255, 255);
            stroke = KynthosBlocks.LINE;
        }
        TextView t = KynthosBlocks.text(a, label, 2.9f, fg, KynthosUi.Weight.SEMIBOLD);
        t.setSingleLine(true);
        t.setPadding(KynthosBlocks.cqw(a, 2.4f), KynthosBlocks.cqw(a, 0.9f), KynthosBlocks.cqw(a, 2.4f), KynthosBlocks.cqw(a, 0.9f));
        t.setBackground(KynthosBlocks.shape(bg, stroke, 50, a));
        return t;
    }

    private View expandedBody(SetupHealth.Item item, int pad) {
        LinearLayout bd = new LinearLayout(a);
        bd.setOrientation(LinearLayout.VERTICAL);
        bd.setPadding(pad, KynthosBlocks.cqw(a, 2.8f), pad, pad);

        if (!isEmpty(item.purpose)) {
            TextView purpose = KynthosBlocks.text(a, item.purpose, 3.3f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
            purpose.setLineSpacing(0, 1.25f);
            bd.addView(purpose, KynthosUi.matchWidth());
        }

        RowNotice notice = item.id == null ? null : rowNotices.get(item.id);
        if (notice != null && !isEmpty(notice.message)) {
            int fg = notice.isWarning ? KynthosUi.WARN : KynthosUi.TEXT;
            int bg = notice.isWarning ? KynthosUi.WARN_DIM : KynthosUi.ACCENT_DIM;
            int edge = notice.isWarning
                    ? Color.argb(77, Color.red(KynthosUi.WARN), Color.green(KynthosUi.WARN), Color.blue(KynthosUi.WARN))
                    : Color.argb(77, Color.red(KynthosUi.ACCENT), Color.green(KynthosUi.ACCENT), Color.blue(KynthosUi.ACCENT));
            TextView note = KynthosBlocks.text(a, notice.message, 3.2f, fg, KynthosUi.Weight.REGULAR);
            note.setLineSpacing(0, 1.25f);
            int np = KynthosBlocks.cqw(a, 2.8f);
            note.setPadding(np, np, np, np);
            note.setBackground(KynthosBlocks.shape(bg, edge, 2.4f, a));
            bd.addView(note, SubPage.top(a, 2.4f));
        }

        if (item.steps != null && !item.steps.isEmpty()) {
            LinearLayout stepsCol = new LinearLayout(a);
            stepsCol.setOrientation(LinearLayout.VERTICAL);
            int num = 1;
            for (String step : item.steps) {
                if (isEmpty(step)) continue;
                TextView st = KynthosBlocks.text(a, (num++) + ". " + step, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
                st.setLineSpacing(0, 1.25f);
                LinearLayout.LayoutParams slp = KynthosUi.matchWidth();
                if (stepsCol.getChildCount() > 0) slp.topMargin = KynthosBlocks.cqw(a, 1.2f);
                stepsCol.addView(st, slp);
            }
            if (stepsCol.getChildCount() > 0) {
                bd.addView(stepsCol, SubPage.top(a, 2.4f));
            }
        }

        if (item.links != null && !item.links.isEmpty()) {
            FlowLayout links = new FlowLayout(a, KynthosBlocks.cqw(a, 2f), KynthosBlocks.cqw(a, 1.8f));
            for (SetupHealth.Link link : item.links) {
                if (link == null || isEmpty(link.label) || isEmpty(link.url)) continue;
                TextView pill = KynthosBlocks.text(a, link.label + " ↗", 3.1f, KynthosUi.ACCENT, KynthosUi.Weight.SEMIBOLD);
                pill.setSingleLine(true);
                pill.setPadding(KynthosBlocks.cqw(a, 3f), KynthosBlocks.cqw(a, 1.6f), KynthosBlocks.cqw(a, 3f), KynthosBlocks.cqw(a, 1.6f));
                pill.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 50, a));
                KynthosViews.focusable(pill);
                pill.setOnClickListener(v -> openLink(link.url));
                links.addView(pill, KynthosUi.wrap());
            }
            if (links.getChildCount() > 0) {
                bd.addView(links, SubPage.top(a, 2.4f));
            }
        }

        boolean itemChecking = checkingAll
                || (item.id != null && checkingIds.contains(item.id))
                || (item.id != null && item.id.equals(pollingId));
        boolean itemFixing = item.id != null && fixingIds.contains(item.id);
        boolean hasFix = item.fix != null && !isEmpty(item.fix.label);

        LinearLayout actions = KynthosUi.row(a);
        TextView checkBtn = KynthosBlocks.button(a, itemChecking ? "Checking..." : "Check", false);
        if (itemChecking || itemFixing) {
            checkBtn.setAlpha(0.55f);
            checkBtn.setEnabled(false);
        } else {
            checkBtn.setOnClickListener(v -> checkOne(item.id));
        }

        if (!hasFix) {
            actions.addView(checkBtn, KynthosUi.grow());
        } else {
            actions.addView(checkBtn, KynthosUi.wrap());
            TextView fixBtn = KynthosBlocks.button(a, itemFixing ? "Working..." : item.fix.label, true);
            fixBtn.setEllipsize(TextUtils.TruncateAt.END);
            if (itemChecking || itemFixing) {
                fixBtn.setAlpha(0.55f);
                fixBtn.setEnabled(false);
            } else {
                fixBtn.setOnClickListener(v -> fixOne(item));
            }
            LinearLayout.LayoutParams flp = KynthosUi.grow();
            flp.setMarginStart(KynthosBlocks.cqw(a, 2f));
            actions.addView(fixBtn, flp);
        }
        bd.addView(actions, SubPage.top(a, 3f));

        if (hasFix && item.fix.admin) {
            TextView adminNote = KynthosBlocks.text(a, "The PC will ask for permission", 3.0f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            bd.addView(adminNote, SubPage.top(a, 1.6f));
        }
        return bd;
    }

    // ---------------------------------------------------------------- Actions

    private void openLink(String url) {
        String trimmed = url == null ? "" : url.trim();
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) {
            KynthosTasks.toast(a, "Cannot open that link.");
            return;
        }
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)));
        } catch (ActivityNotFoundException e) {
            KynthosTasks.toast(a, "No browser app found to open that link.");
        }
    }

    private void checkAll() {
        if (checkingAll) return;
        stopPolling();
        checkingAll = true;
        render();
        KynthosTasks.runQuietWith(a, () -> SetupHealthClient.check(api, pcId, null), r -> {
            checkingAll = false;
            if (r == null) {
                unsupported = true;
                report = null;
            } else {
                unsupported = false;
                loadFailed = false;
                report = r;
                clearReadyNotices();
            }
            render();
        }, e -> {
            checkingAll = false;
            KynthosTasks.toast(a, KynthosTasks.failureText(e));
            render();
        });
    }

    private void checkOne(String id) {
        if (id == null || checkingIds.contains(id)) return;
        checkingIds.add(id);
        render();
        KynthosTasks.runQuietWith(a, () -> SetupHealthClient.check(api, pcId, id), r -> {
            checkingIds.remove(id);
            if (r == null) {
                unsupported = true;
                report = null;
                stopPolling();
            } else {
                unsupported = false;
                loadFailed = false;
                report = r;
                SetupHealth.Item updated = SetupHealth.findItem(r, id);
                if (updated != null && SetupHealth.STATUS_READY.equals(updated.status)) {
                    rowNotices.remove(id);
                    if (id.equals(pollingId)) stopPolling();
                }
            }
            render();
        }, e -> {
            checkingIds.remove(id);
            KynthosTasks.toast(a, KynthosTasks.failureText(e));
            render();
        });
    }

    private void fixOne(SetupHealth.Item item) {
        if (item == null || item.id == null) return;
        String id = item.id;
        if (fixingIds.contains(id)) return;
        stopPolling();
        fixingIds.add(id);
        rowNotices.remove(id);
        render();
        KynthosTasks.runQuietWith(a, () -> SetupHealthClient.fix(api, pcId, id), outcome -> {
            fixingIds.remove(id);
            switch (outcome.kind) {
                case UNSUPPORTED:
                    unsupported = true;
                    report = null;
                    render();
                    break;
                case REPORT:
                    unsupported = false;
                    loadFailed = false;
                    report = outcome.report;
                    rowNotices.remove(id);
                    render();
                    break;
                case ERROR:
                    rowNotices.put(id, new RowNotice(outcome.message, true));
                    render();
                    break;
                case WAITING_ON_PC:
                    rowNotices.put(id, new RowNotice(outcome.message, false));
                    startPolling(id);
                    render();
                    break;
                default:
                    render();
                    break;
            }
        }, e -> {
            fixingIds.remove(id);
            rowNotices.put(id, new RowNotice(KynthosTasks.failureText(e), true));
            render();
        });
    }

    private void startPolling(String id) {
        stopPolling();
        final int gen = ++pollGeneration;
        pollingId = id;
        final long deadlineMs = SystemClock.uptimeMillis() + POLL_MAX_MS;
        scheduleNextPoll(id, gen, deadlineMs);
    }

    private void scheduleNextPoll(String id, int gen, long deadlineMs) {
        pendingPoll = () -> {
            if (gen != pollGeneration || a.isFinishing() || a.isDestroyed()) return;
            if (SystemClock.uptimeMillis() >= deadlineMs) {
                stopPolling();
                render();
                return;
            }
            KynthosTasks.runQuietWith(a, () -> SetupHealthClient.check(api, pcId, id), r -> {
                if (gen != pollGeneration) return;
                if (r == null) {
                    unsupported = true;
                    report = null;
                    stopPolling();
                    render();
                    return;
                }
                report = r;
                SetupHealth.Item updated = SetupHealth.findItem(r, id);
                if (updated != null && SetupHealth.STATUS_READY.equals(updated.status)) {
                    rowNotices.remove(id);
                    stopPolling();
                    render();
                    return;
                }
                render();
                if (SystemClock.uptimeMillis() < deadlineMs) {
                    scheduleNextPoll(id, gen, deadlineMs);
                } else {
                    stopPolling();
                    render();
                }
            }, e -> {
                if (gen != pollGeneration) return;
                if (SystemClock.uptimeMillis() < deadlineMs) {
                    scheduleNextPoll(id, gen, deadlineMs);
                } else {
                    stopPolling();
                    render();
                }
            });
        };
        handler.postDelayed(pendingPoll, POLL_INTERVAL_MS);
    }

    private void stopPolling() {
        pollGeneration++;
        pollingId = null;
        if (pendingPoll != null) {
            handler.removeCallbacks(pendingPoll);
            pendingPoll = null;
        }
    }

    private void clearReadyNotices() {
        if (report == null || report.items == null) return;
        for (SetupHealth.Item item : report.items) {
            if (item != null && item.id != null && SetupHealth.STATUS_READY.equals(item.status)) {
                rowNotices.remove(item.id);
            }
        }
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    /** Wraps link pills onto new lines when the row runs out of width. */
    private static final class FlowLayout extends ViewGroup {
        private final int hGap;
        private final int vGap;

        FlowLayout(Context c, int hGap, int vGap) {
            super(c);
            this.hGap = hGap;
            this.vGap = vGap;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxWidth = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                    ? Integer.MAX_VALUE
                    : MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight();
            int x = 0;
            int y = 0;
            int lineHeight = 0;
            int usedWidth = 0;
            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                measureChild(child, widthMeasureSpec, heightMeasureSpec);
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > maxWidth) {
                    y += lineHeight + vGap;
                    x = 0;
                    lineHeight = 0;
                }
                x += cw + hGap;
                lineHeight = Math.max(lineHeight, ch);
                usedWidth = Math.max(usedWidth, x - hGap);
            }
            int totalHeight = y + lineHeight + getPaddingTop() + getPaddingBottom();
            int totalWidth = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY
                    ? MeasureSpec.getSize(widthMeasureSpec)
                    : usedWidth + getPaddingLeft() + getPaddingRight();
            setMeasuredDimension(resolveSize(totalWidth, widthMeasureSpec), resolveSize(totalHeight, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int maxWidth = r - l - getPaddingLeft() - getPaddingRight();
            int x = getPaddingLeft();
            int y = getPaddingTop();
            int lineHeight = 0;
            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > getPaddingLeft() && (x - getPaddingLeft()) + cw > maxWidth) {
                    y += lineHeight + vGap;
                    x = getPaddingLeft();
                    lineHeight = 0;
                }
                child.layout(x, y, x + cw, y + ch);
                x += cw + hGap;
                lineHeight = Math.max(lineHeight, ch);
            }
        }
    }
}
