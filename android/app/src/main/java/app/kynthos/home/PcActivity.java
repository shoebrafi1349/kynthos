package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * One PC page in the round 57 sub page frame (back button and title, the four tabs with PC lit): Live, Scaling and
 * display, Files on the PC, Streaming and Updates. Power is a bottom sheet, not a page, so that page name just opens it.
 */
public class PcActivity extends Activity {
    static final String EXTRA_PAGE = "app.kynthos.home.PC_PAGE";
    static final String LIVE = "live";
    static final String DISPLAY = "display";
    static final String FILES = "files";
    static final String POWER = "power";
    static final String STREAMING = "streaming";
    static final String UPDATES = "updates";
    /** Set when the page was opened from Settings: that tree has no tab bar. */
    static final String EXTRA_NO_TABS = "app.kynthos.home.PC_NO_TABS";
    /** The PC slot of the tab bar. */
    private static final int PC_SLOT = 3;

    /** Opens a PC page with the tab bar (PC lit). */
    static void open(android.app.Activity a, String page) {
        a.startActivity(new Intent(a, PcActivity.class).putExtra(EXTRA_PAGE, page));
    }

    /** Opens a page the way Settings does: the same page without the tab bar. */
    static void openFromSettings(android.app.Activity a, String page) {
        a.startActivity(new Intent(a, PcActivity.class).putExtra(EXTRA_PAGE, page).putExtra(EXTRA_NO_TABS, true));
    }

    private KynthosApi api;
    private PcPanel panel;
    private String page;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            finish();
            return;
        }
        PhoneTheme.ensure(this);
        api = new KynthosApi(config);
        page = getIntent().getStringExtra(EXTRA_PAGE);
        if (page == null) page = LIVE;
        if (POWER.equals(page)) {
            // Power is the sheet of the PC tab; nothing sits behind it here.
            setContentView(KynthosScreens.page(this));
            PowerSheet.open(this, api, "PC").setOnDismissListener(d -> finish());
            return;
        }
        panel = new PcPanel(this, api, page, () -> KynthosLaunch.openDesktop(this, api, Widgets.hostUuid(this)));
        setContentView(SubPage.wrap(this, title(page), panel.view(), getIntent().getBooleanExtra(EXTRA_NO_TABS, false) ? -1 : PC_SLOT));
    }

    private static String title(String page) {
        switch (page) {
            case LIVE: return "Live and sensors";
            case DISPLAY: return "Scaling and display";
            case FILES: return "Files on the PC";
            case STREAMING: return "Streaming and pairing";
            default: return "Updates";
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (panel == null) return;
        panel.refresh();
        panel.setLive(LIVE.equals(page));
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (panel != null) {
            panel.setLive(false);
            panel.stopWake();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PcPanel.PICK_FILES && resultCode == RESULT_OK && data != null) panel.onFilesPicked(data);
    }
}
