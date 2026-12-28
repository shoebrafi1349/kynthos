package app.kynthos.home;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Phone-only "Report a problem" screen (round 108): the person picks what went wrong, writes an
 * optional note, chooses which phone details to include, inspects the cleaned live preview with
 * replaced spans marked, and shares or copies the text themself. Makes no network calls and never
 * reads system logcat.
 */
public class ProblemReportActivity extends Activity {
    private ProblemReportLogic.Reason selectedReason = ProblemReportLogic.Reason.CANT_CONNECT;
    private boolean includeVersions = true;
    private boolean includePhoneModel = true;
    private boolean includeLastStream = true;
    private boolean hiddenExpanded = false;

    private String noteText = "";
    private String appVersion;
    private String androidVersion;
    private String phoneModel;
    private String lastStreamFacts;
    private ProblemReportLogic.Known known;
    private ProblemReportLogic.CleanResult currentResult;

    private final List<ReasonRow> reasonRows = new ArrayList<>();
    private TextView previewView;
    private TextView hiddenValueView;
    private LinearLayout hiddenListCard;

    static void open(Context context) {
        context.startActivity(new Intent(context, ProblemReportActivity.class));
    }

    private static final class ReasonRow {
        final ProblemReportLogic.Reason reason;
        final LinearLayout container;
        final TextView label;
        final TextView check;

        ReasonRow(ProblemReportLogic.Reason reason, LinearLayout container, TextView label, TextView check) {
            this.reason = reason;
            this.container = container;
            this.label = label;
            this.check = check;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (KynthosTv.isTv(this) || OnlyTv.isOn(this)) {
            finish();
            return;
        }
        PhoneTheme.ensure(this);

        appVersion = KynthosUpdate.installedVersionName(this);
        androidVersion = readAndroidVersion();
        phoneModel = readPhoneModel();
        lastStreamFacts = readLastStreamFacts();
        known = loadKnown();

        LinearLayout body = SetBlocks.body(this);
        buildReasonSection(body);
        buildReportSection(body);
        buildActionsSection(body);

        paintReasons();
        refreshPreview();
        SetBlocks.show(this, "Report a problem", body);
    }

    private void buildReasonSection(LinearLayout body) {
        TextView heading = SetBlocks.groupLabel(this, "1. What went wrong?");
        heading.setPadding(0, KynthosBlocks.cqw(this, 1f), 0, KynthosBlocks.cqw(this, 2f));
        body.addView(heading, KynthosUi.matchWidth());

        reasonRows.clear();
        for (int i = 0; i < ProblemReportLogic.Reason.values().length; i++) {
            ProblemReportLogic.Reason r = ProblemReportLogic.Reason.values()[i];
            LinearLayout row = KynthosUi.row(this);
            row.setPadding(KynthosBlocks.cqw(this, 3.4f), KynthosBlocks.cqw(this, 3f),
                    KynthosBlocks.cqw(this, 3.4f), KynthosBlocks.cqw(this, 3f));

            TextView label = KynthosBlocks.text(this, r.label, 3.6f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
            row.addView(label, KynthosUi.grow());

            TextView check = KynthosBlocks.text(this, "\u2713", 3.8f, KynthosUi.ACCENT, KynthosUi.Weight.BOLD);
            LinearLayout.LayoutParams cp = KynthosUi.wrap();
            cp.setMarginStart(KynthosBlocks.cqw(this, 2f));
            row.addView(check, cp);

            KynthosViews.focusable(row);
            row.setOnClickListener(v -> {
                selectedReason = r;
                paintReasons();
                refreshPreview();
            });

            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            if (i > 0) lp.topMargin = KynthosBlocks.cqw(this, 1.6f);
            body.addView(row, lp);
            reasonRows.add(new ReasonRow(r, row, label, check));
        }

        EditText noteBox = buildNoteBox();
        body.addView(noteBox, SubPage.top(this, 2.6f));
    }

    private EditText buildNoteBox() {
        EditText e = new EditText(this);
        e.setHint("Add a short note (optional)");
        e.setHintTextColor(KynthosUi.MUTED);
        e.setTextColor(KynthosUi.TEXT);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, KynthosBlocks.cqw(this, 3.6f));
        e.setTypeface(KynthosUi.font(this, KynthosUi.Weight.REGULAR));
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setHorizontallyScrolling(false);
        e.setMinLines(3);
        e.setMaxLines(6);
        e.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        e.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3f, this));
        int pad = KynthosBlocks.cqw(this, 3.4f);
        e.setPadding(pad, pad, pad, pad);
        e.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                noteText = s == null ? "" : s.toString();
                refreshPreview();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
        return e;
    }

    private void buildReportSection(LinearLayout body) {
        body.addView(SetBlocks.groupLabel(this, "2. This is what gets shared"), KynthosUi.matchWidth());

        LinearLayout partRows = KynthosBlocks.rows(this);
        SetBlocks.toggleRow(this, partRows, "Kynthos and Android version", includeVersions, on -> {
            includeVersions = on;
            refreshPreview();
        });
        SetBlocks.toggleRow(this, partRows, "Phone model", includePhoneModel, on -> {
            includePhoneModel = on;
            refreshPreview();
        });
        SetBlocks.toggleRow(this, partRows, "Last stream facts", includeLastStream, on -> {
            includeLastStream = on;
            refreshPreview();
        });
        body.addView(partRows, KynthosUi.matchWidth());

        body.addView(SetBlocks.para(this,
                "Only this phone's details are included. The PC's part is not included and can be made on the PC in Settings > Help."),
                KynthosUi.matchWidth());

        LinearLayout previewCard = new LinearLayout(this);
        previewCard.setOrientation(LinearLayout.VERTICAL);
        previewCard.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, this));
        int pad = KynthosBlocks.cqw(this, 3.6f);
        previewCard.setPadding(pad, pad, pad, pad);

        previewView = KynthosBlocks.text(this, "", 3.3f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        previewView.setLineSpacing(0, 1.35f);
        previewCard.addView(previewView, KynthosUi.matchWidth());
        body.addView(previewCard, SubPage.top(this, 1.5f));

        LinearLayout hiddenRows = KynthosBlocks.rows(this);
        hiddenValueView = KynthosBlocks.value(this, collapsedHiddenLabel());
        LinearLayout hiddenRow = KynthosBlocks.row(this, hiddenRows, "What is hidden", null, hiddenValueView);
        hiddenRow.setOnClickListener(v -> toggleHiddenList());
        body.addView(hiddenRows, SubPage.top(this, 2.5f));

        hiddenListCard = new LinearLayout(this);
        hiddenListCard.setOrientation(LinearLayout.VERTICAL);
        hiddenListCard.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, this));
        hiddenListCard.setPadding(pad, pad, pad, pad);
        hiddenListCard.setVisibility(View.GONE);
        for (int i = 0; i < ProblemReportLogic.HIDDEN_KINDS.length; i++) {
            TextView item = KynthosBlocks.text(this, "- " + ProblemReportLogic.HIDDEN_KINDS[i],
                    3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            LinearLayout.LayoutParams ip = KynthosUi.matchWidth();
            if (i > 0) ip.topMargin = KynthosBlocks.cqw(this, 1.2f);
            hiddenListCard.addView(item, ip);
        }
        body.addView(hiddenListCard, SubPage.top(this, 1.5f));
    }

    private void buildActionsSection(LinearLayout body) {
        body.addView(SetBlocks.groupLabel(this, "3. Share or copy"), KynthosUi.matchWidth());
        body.addView(SetBlocks.para(this, "Read the preview above first. Kynthos never sends anything by itself."),
                KynthosUi.matchWidth());

        TextView shareBtn = KynthosBlocks.button(this, "Share", true);
        shareBtn.setOnClickListener(v -> shareReport());
        TextView copyBtn = KynthosBlocks.button(this, "Copy", false);
        copyBtn.setOnClickListener(v -> copyReport());

        body.addView(SubPage.split(this, shareBtn, copyBtn), SubPage.top(this, 1.5f));
    }

    private void paintReasons() {
        for (ReasonRow row : reasonRows) {
            boolean on = row.reason == selectedReason;
            row.container.setBackground(KynthosBlocks.shape(
                    on ? KynthosUi.ACCENT_DIM : KynthosBlocks.GLASS,
                    on ? KynthosUi.ACCENT : KynthosBlocks.LINE,
                    3f, this));
            row.label.setTypeface(KynthosUi.font(this, on ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR));
            row.check.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private void refreshPreview() {
        ProblemReportLogic.Parts parts = new ProblemReportLogic.Parts(
                includeVersions, includePhoneModel, includeLastStream);
        ProblemReportLogic.Input input = new ProblemReportLogic.Input(
                selectedReason, noteText, appVersion, androidVersion, phoneModel, lastStreamFacts, parts);
        currentResult = ProblemReportLogic.build(input, known);
        if (previewView != null) {
            previewView.setText(renderMarkedText(currentResult));
        }
    }

    private CharSequence renderMarkedText(ProblemReportLogic.CleanResult result) {
        SpannableStringBuilder sb = new SpannableStringBuilder(result.text);
        int len = sb.length();
        for (ProblemReportLogic.Span span : result.spans) {
            if (span.start < 0 || span.end > len || span.start >= span.end) continue;
            sb.setSpan(new BackgroundColorSpan(KynthosUi.WARN_DIM), span.start, span.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(KynthosUi.WARN), span.start, span.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.BOLD), span.start, span.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    private String collapsedHiddenLabel() {
        return ProblemReportLogic.HIDDEN_KINDS.length + " kinds \u203a";
    }

    private void toggleHiddenList() {
        hiddenExpanded = !hiddenExpanded;
        hiddenListCard.setVisibility(hiddenExpanded ? View.VISIBLE : View.GONE);
        hiddenValueView.setText(hiddenExpanded ? "hide \u2303" : collapsedHiddenLabel());
    }

    private void shareReport() {
        if (currentResult == null) return;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "Kynthos problem report");
        send.putExtra(Intent.EXTRA_TEXT, currentResult.text);
        try {
            startActivity(Intent.createChooser(send, "Share problem report"));
        } catch (ActivityNotFoundException e) {
            KynthosTasks.toast(this, "No app available to share text");
        }
    }

    private void copyReport() {
        if (currentResult == null) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("Kynthos problem report", currentResult.text));
        KynthosTasks.toast(this, "Report copied");
    }

    private ProblemReportLogic.Known loadKnown() {
        List<String> pcNames = new ArrayList<>();
        for (KynthosPcs.Pc pc : KynthosPcs.list(this)) {
            if (pc != null && pc.name != null && !pc.name.trim().isEmpty()) {
                pcNames.add(pc.name.trim());
            }
        }
        KynthosConfig config = KynthosConfig.load(this);
        if (config != null && config.name != null && !config.name.trim().isEmpty()) {
            pcNames.add(config.name.trim());
        }
        return new ProblemReportLogic.Known(pcNames, readUserPhoneName(), readWifiName());
    }

    private String readUserPhoneName() {
        String named = null;
        try {
            named = Settings.Global.getString(getContentResolver(), "device_name");
        } catch (RuntimeException ignored) {
        }
        String cleaned = DeviceName.clean(named);
        if (cleaned.isEmpty()) return "";
        String model = Build.MODEL == null ? "" : DeviceName.clean(Build.MODEL);
        return cleaned.equalsIgnoreCase(model) ? "" : cleaned;
    }

    private String readWifiName() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wm == null ? null : wm.getConnectionInfo();
            String ssid = info == null ? null : info.getSSID();
            if (ssid == null) return "";
            ssid = ssid.trim();
            if (ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
                ssid = ssid.substring(1, ssid.length() - 1).trim();
            }
            if ("<unknown ssid>".equalsIgnoreCase(ssid)) return "";
            return ssid;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private String readLastStreamFacts() {
        List<StreamHistory.Entry> entries = StreamHistory.load(this);
        if (entries.isEmpty()) return "";
        StreamHistory.Entry last = entries.get(0);
        List<String> parts = new ArrayList<>();
        parts.add(StreamHistory.whenText(last.whenMs, System.currentTimeMillis(), TimeZone.getDefault()));
        parts.add(StreamResolver.networkDisplayName(last.net));
        if (last.picture != null && !last.picture.trim().isEmpty() && !"-".equals(last.picture.trim())) {
            parts.add(last.picture.trim());
        }
        parts.add(last.seconds < 60 ? last.seconds + " s" : KynthosText.duration(last.seconds));
        if (last.rate >= 0f) {
            parts.add(StreamHistory.speedText(last.rate));
        }
        if (last.rtt >= 0f) {
            parts.add(StreamHistory.delayText(last.rtt) + " delay");
        }
        if (last.loss >= 0f) {
            parts.add(StreamHistory.lossText(last.loss) + " loss");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static String readAndroidVersion() {
        String rel = Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE.trim();
        return rel.isEmpty() ? "unknown" : rel;
    }

    private static String readPhoneModel() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        if (model.isEmpty()) return manufacturer.isEmpty() ? "unknown" : manufacturer;
        if (manufacturer.isEmpty()
                || model.toLowerCase(Locale.US).startsWith(manufacturer.toLowerCase(Locale.US))) {
            return model;
        }
        return manufacturer + " " + model;
    }
}
