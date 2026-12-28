package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * All 124 legacy settings browser (Round 81, #s-all):
 * Search filter, status filter chips, section picker, and item bottom sheet with verdict overrides.
 */
public class StreamAllSettingsActivity extends Activity {

    private static final String PREFS_OVERRIDES = "r74_overrides";

    static final class SettingItem {
        final String key;
        final String title;
        final String section;
        final String type;
        final String defVal;
        final String what;
        final String verdict; // "KEEP", "FOLD", "DROP"
        final String why;
        final String home;

        SettingItem(String key, String title, String section, String type,
                    String defVal, String what, String verdict, String why, String home) {
            this.key = key;
            this.title = title;
            this.section = section;
            this.type = type;
            this.defVal = defVal;
            this.what = what;
            this.verdict = verdict;
            this.why = why;
            this.home = home;
        }
    }

    private static final List<SettingItem> SETTINGS = createSettings();

    private String filterVerdict = "ALL";
    private String filterSection = "ALL";
    private String searchQuery = "";

    private LinearLayout listContainer;
    private TextView countView;
    private EditText searchBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        render();
    }

    private void render() {
        LinearLayout body = SetBlocks.body(this);

        // Search box
        searchBox = SetBlocks.typebox(this, "Search the 124 settings");
        searchBox.setText(searchQuery);
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s.toString().trim();
                refreshList();
            }
            @Override
            public void afterTextChanged(Editable s) {}
        });
        body.addView(searchBox, KynthosUi.matchWidth());

        // Filter chips: All, Kept, Kynthos decides, Removed
        LinearLayout chips = KynthosUi.row(this);
        chips.setPadding(0, KynthosBlocks.cqw(this, 2.5f), 0, KynthosBlocks.cqw(this, 1.5f));

        chips.addView(chip("ALL", "All"), KynthosUi.grow());
        chips.addView(chip("KEEP", "Kept"), KynthosUi.grow());
        chips.addView(chip("FOLD", "Decides"), KynthosUi.grow());
        chips.addView(chip("DROP", "Removed"), KynthosUi.grow());
        body.addView(chips, KynthosUi.matchWidth());

        // Section dropdown and count line
        LinearLayout subHeader = KynthosUi.row(this);
        subHeader.setGravity(Gravity.CENTER_VERTICAL);
        subHeader.setPadding(0, KynthosBlocks.cqw(this, 1f), 0, KynthosBlocks.cqw(this, 2f));

        TextView secBtn = KynthosBlocks.value(this, SetBlocks.chevron(filterSection.equals("ALL") ? "All sections" : filterSection));
        secBtn.setOnClickListener(v -> showSectionPicker(secBtn));
        subHeader.addView(secBtn, KynthosUi.grow());

        countView = KynthosBlocks.text(this, "", 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        subHeader.addView(countView, KynthosUi.wrap());
        body.addView(subHeader, KynthosUi.matchWidth());

        // Scrollable list container
        listContainer = KynthosBlocks.rows(this);
        body.addView(listContainer, KynthosUi.matchWidth());

        refreshList();

        SetBlocks.show(this, "All settings", body);
    }

    private View chip(String code, String label) {
        TextView t = KynthosBlocks.text(this, label, 3.2f, code.equals(filterVerdict) ? KynthosUi.ON_ACCENT : KynthosUi.MUTED, KynthosUi.Weight.MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setPadding(KynthosBlocks.cqw(this, 2f), KynthosBlocks.cqw(this, 1.2f), KynthosBlocks.cqw(this, 2f), KynthosBlocks.cqw(this, 1.2f));
        t.setBackground(code.equals(filterVerdict)
                ? KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, this)
                : KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3, this));
        t.setOnClickListener(v -> {
            filterVerdict = code;
            render();
        });
        LinearLayout.LayoutParams lp = KynthosUi.grow();
        lp.setMarginEnd(KynthosBlocks.cqw(this, 1.5f));
        t.setLayoutParams(lp);
        return t;
    }

    private void showSectionPicker(TextView target) {
        Map<String, Integer> sections = new LinkedHashMap<>();
        sections.put("All sections", 0);
        for (SettingItem s : SETTINGS) {
            sections.put(s.section, sections.getOrDefault(s.section, 0) + 1);
        }

        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, "Section");

        LinearLayout rows = KynthosBlocks.rows(this);
        for (String sec : sections.keySet()) {
            String code = "All sections".equals(sec) ? "ALL" : sec;
            TextView v = KynthosBlocks.value(this, code.equals(filterSection) ? "✓" : "");
            KynthosBlocks.row(this, rows, sec, null, v).setOnClickListener(x -> {
                filterSection = code;
                target.setText(SetBlocks.chevron(sec));
                d.dismiss();
                refreshList();
            });
        }
        sheetBody.addView(rows, KynthosUi.matchWidth());
        d.show();
    }

    private void refreshList() {
        listContainer.removeAllViews();

        int matches = 0;
        String q = searchQuery.toLowerCase(java.util.Locale.US);

        for (SettingItem item : SETTINGS) {
            String v = getVerdict(item.key, item.verdict);

            if (!"ALL".equals(filterVerdict) && !v.equals(filterVerdict)) continue;
            if (!"ALL".equals(filterSection) && !item.section.equals(filterSection)) continue;

            if (!q.isEmpty()) {
                String searchTarget = (item.title + " " + item.key + " " + item.why + " " + item.section).toLowerCase(java.util.Locale.US);
                if (!searchTarget.contains(q)) continue;
            }

            matches++;

            String badgeText = "KEEP".equals(v) ? "Kept" : "FOLD".equals(v) ? "Kynthos decides" : "Removed";
            int badgeColor = "KEEP".equals(v) ? KynthosUi.OK : "FOLD".equals(v) ? KynthosUi.ACCENT : KynthosUi.MUTED;

            TextView badge = KynthosBlocks.text(this, badgeText, 2.9f, badgeColor, KynthosUi.Weight.MEDIUM);
            badge.setPadding(KynthosBlocks.cqw(this, 2f), KynthosBlocks.cqw(this, 0.8f), KynthosBlocks.cqw(this, 2f), KynthosBlocks.cqw(this, 0.8f));
            badge.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 2, this));

            LinearLayout r = KynthosBlocks.row(this, listContainer, item.title, item.key, badge);
            r.setOnClickListener(x -> openSheet(item));
        }

        if (countView != null) {
            countView.setText(matches + " of " + SETTINGS.size());
        }

        if (matches == 0) {
            TextView empty = KynthosBlocks.text(this, "No settings match your filter.", 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            empty.setPadding(0, KynthosBlocks.cqw(this, 4f), 0, KynthosBlocks.cqw(this, 4f));
            empty.setGravity(Gravity.CENTER);
            listContainer.addView(empty, KynthosUi.matchWidth());
        }
    }

    private void openSheet(SettingItem p) {
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);

        SetBlocks.sheetTitle(this, sheetBody, p.title);
        TextView keyView = KynthosBlocks.text(this, p.key, 3f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        keyView.setPadding(0, 0, 0, KynthosBlocks.cqw(this, 2f));
        sheetBody.addView(keyView);

        String v = getVerdict(p.key, p.verdict);

        sheetBody.addView(infoLine("Section", p.section));
        sheetBody.addView(infoLine("Type", p.type.replace("Preference", "")));
        sheetBody.addView(infoLine("Default", p.defVal));
        sheetBody.addView(infoLine("Does today", p.what));
        sheetBody.addView(infoLine("Lives in", "KEEP".equals(v) ? p.home : "FOLD".equals(v) ? "Kynthos decides" : "Removed"));
        sheetBody.addView(infoLine("Why", p.why));

        // Vote row
        TextView voteLabel = KynthosBlocks.text(this, "Your verdict", 3.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        voteLabel.setPadding(0, KynthosBlocks.cqw(this, 3f), 0, KynthosBlocks.cqw(this, 1.5f));
        sheetBody.addView(voteLabel);

        LinearLayout voteRow = KynthosUi.row(this);
        String[][] votes = {{"KEEP", "Keep it"}, {"FOLD", "Kynthos decides"}, {"DROP", "Remove it"}};
        for (String[] vote : votes) {
            String code = vote[0];
            String text = vote[1];
            TextView btn = KynthosBlocks.button(this, text, code.equals(v));
            btn.setOnClickListener(x -> {
                saveOverride(p.key, code);
                d.dismiss();
                KynthosBlocks.toast(this, p.title + ": " + text);
                refreshList();
            });
            LinearLayout.LayoutParams bp = KynthosUi.grow();
            bp.setMarginEnd(KynthosBlocks.cqw(this, 1.5f));
            btn.setLayoutParams(bp);
            voteRow.addView(btn);
        }
        sheetBody.addView(voteRow, KynthosUi.matchWidth());

        if ("KEEP".equals(v)) {
            TextView openBtn = KynthosBlocks.button(this, "Open in all settings", false);
            openBtn.setOnClickListener(x -> {
                d.dismiss();
                startActivity(new Intent(this, app.kynthos.stream.preferences.StreamSettings.class));
            });
            LinearLayout.LayoutParams op = KynthosUi.matchWidth();
            op.topMargin = KynthosBlocks.cqw(this, 3f);
            sheetBody.addView(openBtn, op);
        }

        d.show();
    }

    private View infoLine(String label, String value) {
        LinearLayout row = KynthosUi.row(this);
        row.setPadding(0, KynthosBlocks.cqw(this, 1f), 0, KynthosBlocks.cqw(this, 1f));
        row.addView(KynthosBlocks.text(this, label, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.MEDIUM), KynthosUi.wrap());
        TextView val = KynthosBlocks.text(this, value, 3.1f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        val.setGravity(Gravity.END);
        row.addView(val, KynthosUi.grow());
        return row;
    }

    private String getVerdict(String key, String fallback) {
        SharedPreferences p = getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE);
        return p.getString(key, fallback);
    }

    private void saveOverride(String key, String verdict) {
        getSharedPreferences(PREFS_OVERRIDES, Context.MODE_PRIVATE).edit().putString(key, verdict).apply();
    }

    private static List<SettingItem> createSettings() {
        List<SettingItem> list = new ArrayList<>();
        list.add(new SettingItem("list_resolution", "Video resolution", "Video Settings", "ListPreference", "1920x1080", "Selects video stream width and height", "KEEP", "Free typing: lives on the Custom quality page.", "Quality: Custom"));
        list.add(new SettingItem("list_fps", "Video frame rate", "Video Settings", "ListPreference", "60", "Selects target stream frame rate (30, 60, 90, 120 FPS)", "KEEP", "Free typing: lives on the Custom quality page.", "Quality: Custom"));
        list.add(new SettingItem("seekbar_bitrate_kbps", "Video bitrate", "Video Settings", "SeekBarPreference", "20000", "Configures video stream bandwidth limit in Kbps", "KEEP", "Free typing: lives on the Custom quality page.", "Quality: Custom"));
        list.add(new SettingItem("seekbar_metered_bitrate_kbps", "Video bitrate on metered networks", "Video Settings", "SeekBarPreference", "0", "Sets video bitrate limit when connected to metered networks", "KEEP", "Free typing: lives on the Custom quality page.", "Quality: Custom"));
        list.add(new SettingItem("frame_pacing", "Video frame pacing", "Video Settings", "ListPreference", "cap-fps", "Balances video latency vs frame smoothness via pacing algorithm", "KEEP", "Free typing: lives on the Custom quality page.", "Quality: Custom"));
        list.add(new SettingItem("pref_low_latency_frame_balance", "LFR (Experimental)", "Video Settings", "CheckBoxPreference", "false", "Minimizes video delay by dropping queued display frames", "FOLD", "Kynthos frame pacing engine decides frame dropping automatically", "Automatic"));
        list.add(new SettingItem("checkbox_ultra_low_latency", "Ultra Low Latency (experimental)", "Video Settings", "CheckBoxPreference", "true", "Enables vendor-specific low latency decoder mode on supported chips", "KEEP", "Advanced decoder flag beneficial for Snapdragon and Dimensity chips", "Advanced: video"));
        list.add(new SettingItem("checkbox_forceTightThresholds", "Tight Vsync (Experimental)", "Video Settings", "CheckBoxPreference", "false", "Uses tighter VSYNC presentation thresholds to reduce latency", "KEEP", "Advanced tuning for users prioritizing minimum latency", "Advanced: video"));
        list.add(new SettingItem("checkbox_use_virtual_display", "Use Virtual Display", "Video Settings", "CheckBoxPreference", "false", "Requests a virtual host display matching client resolution and FPS", "KEEP", "Enables seamless remote resolution matching on streaming hosts that support it", "Advanced: display"));
        list.add(new SettingItem("checkbox_auto_orientation", "Auto Orientation", "Video Settings", "CheckBoxPreference", "false", "Matches stream orientation to device orientation at launch", "KEEP", "Useful for devices rotated between portrait and landscape", "Advanced: display"));
        list.add(new SettingItem("checkbox_auto_invert_video_resolution", "Auto Invert Resolution", "Video Settings", "CheckBoxPreference", "true", "Swaps stream width and height automatically when in portrait mode", "KEEP", "Allows portrait-oriented streaming for handhelds and phones", "Advanced: display"));
        list.add(new SettingItem("checkbox_enable_hdr", "Enable HDR (Experimental)", "Video Settings", "CheckBoxPreference", "false", "Enables 10-bit HDR video streaming on supported displays and GPUs", "KEEP", "User toggle for high dynamic range color when supported", "Quality"));
        list.add(new SettingItem("checkbox_full_range", "Full colour range", "Video Settings", "CheckBoxPreference", "false", "Uses all 256 brightness levels so blacks look deeper", "KEEP", "Advanced color calibration option", "Quality"));
        list.add(new SettingItem("list_audio_config", "Surround sound configuration", "Audio Settings", "ListPreference", "2", "Selects audio output channel configuration (Stereo, 5.1, or 7.1)", "KEEP", "Lets users configure surround sound for external audio systems", "Sound and controls"));
        list.add(new SettingItem("checkbox_host_audio", "Play audio on PC", "Host Settings", "CheckBoxPreference", "false", "Plays audio simultaneously through host PC speakers and client", "KEEP", "Useful when streaming near the host PC or sharing audio with others", "Sound and controls"));
        list.add(new SettingItem("checkbox_enable_rumble", "Enable Rumble", "Gamepad Settings", "CheckBoxPreference", "true", "Enables force feedback rumble on supported physical gamepads", "KEEP", "Essential haptic feedback option for controller gaming", "Sound and controls"));
        list.add(new SettingItem("checkbox_vibrate_fallback", "Emulate rumble support with vibration", "Gamepad Settings", "CheckBoxPreference", "false", "Vibrates device phone motor when gamepad does not support rumble", "KEEP", "Provides vibration feedback on mobile telescopic controllers", "Sound and controls"));
        list.add(new SettingItem("checkbox_mouse_emulation", "Mouse emulation via gamepad", "Gamepad Settings", "CheckBoxPreference", "false", "Long-press Start to control mouse pointer using analog stick", "KEEP", "Convenient mouse navigation when operating without a touchscreen", "Sound and controls"));
        list.add(new SettingItem("mouse_mode_list", "Touchscreen Mode", "Input Settings", "ListPreference", "2", "Selects touchscreen behavior: Multi-touch, Single-touch, or Trackpad", "KEEP", "Core interaction mode toggle for touchscreens and trackpads", "Sound and controls"));
        list.add(new SettingItem("checkbox_show_onscreen_controls", "Show on-screen controls", "On-screen Controls Settings", "CheckBoxPreference", "false", "Displays touch virtual gamepad overlay buttons on screen", "FOLD", "Replaced by the single On-screen controls menu (Auto, Always on, Always off).", "Automatic"));
        list.add(new SettingItem("checkbox_enable_quit_dialog", "Back Menu", "UI Settings", "CheckBoxPreference", "true", "Shows in-stream menu on back button for keyboard, stats, and quit", "KEEP", "Core navigation menu providing in-stream controls and exit options", "Sound and controls"));
        list.add(new SettingItem("checkbox_full_screen", "Enable Full Screen", "UI Settings", "CheckBoxPreference", "true", "Hides Android status bar and navigation bar in immersive fullscreen", "KEEP", "Maximizes stream screen real estate and hides distracting UI bars", "Advanced: display"));
        list.add(new SettingItem("checkbox_disable_warnings", "Disable warning messages", "UI Settings", "CheckBoxPreference", "false", "Suppresses on-screen network performance and connection warning toasts", "KEEP", "Prevents distracting warning popups during intentional low-bandwidth play", "Advanced: diagnostics"));
        list.add(new SettingItem("checkbox_enable_post_stream_toast", "Show latency message after streaming", "UI Settings", "CheckBoxPreference", "true", "Displays toast summarizing average stream latency when stream terminates", "KEEP", "Provides quick post-session connection quality and latency summary", "Advanced: diagnostics"));
        list.add(new SettingItem("checkbox_enable_pip", "Enable Picture-in-Picture observer mode", "UI Settings", "CheckBoxPreference", "false", "Enables Android Picture-in-Picture mode when switching apps", "KEEP", "Allows continuous stream monitoring in a floating window while multitasking", "Advanced: display"));
        list.add(new SettingItem("checkbox_small_icon_mode", "Use small box art", "UI Settings", "SmallIconCheckboxPreference", "", "Displays smaller app box art tiles in the classic app grid", "DROP", "Legacy grid UI setting unused by Kynthos dedicated launcher", "Removed"));
        list.add(new SettingItem("checkbox_enable_sops", "Optimize game settings", "Host Settings", "CheckBoxPreference", "true", "Allows GeForce Experience server to optimize in-game graphics settings", "DROP", "Legacy NVIDIA GameStream GFE feature irrelevant to modern Sunshine hosts", "Removed"));
        list.add(new SettingItem("checkbox_resume_without_confirm", "Quick Resume", "UI Settings", "CheckBoxPreference", "true", "Immediately resumes running stream without displaying confirmation dialog", "DROP", "Kynthos manages session resumption directly in launcher workflow", "Removed"));
        list.add(new SettingItem("checkbox_enable_floating_button", "Floating Button", "UI Settings", "CheckBoxPreference", "false", "Displays floating on-screen overlay button to open in-stream menu", "DROP", "The floating button opens the classic stream menu. Kynthos has its own stream menu.", "Removed"));
        return list;
    }
}
