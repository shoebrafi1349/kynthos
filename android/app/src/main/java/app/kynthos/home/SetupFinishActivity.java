package app.kynthos.home;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;

/**
 * The last step of first run, right after this device paired with Kynthos on the PC: connects the
 * device to the PC's screen sharing (no PIN to type), then, on a TV only, asks whether Kynthos
 * should be the TV's home screen (round-12-first-run.html, screen 7c).
 */
public class SetupFinishActivity extends Activity {
    static final String EXTRA_ADDED_ID = "app.kynthos.home.ADDED_ID";
    static final String EXTRA_ADDED_NAME = "app.kynthos.home.ADDED_NAME";
    private static final int ASK_HOME_ROLE = 73;

    private SetupView view;
    private KynthosConfig config;
    private volatile boolean closed;
    private boolean addMode;
    private String addedId;
    private String addedName;
    private String returnClass;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        addMode = AddPcHelper.isAddMode(getIntent());
        addedId = getIntent().getStringExtra(EXTRA_ADDED_ID);
        addedName = getIntent().getStringExtra(EXTRA_ADDED_NAME);
        returnClass = AddPcHelper.returnClass(getIntent());
        config = addMode ? KynthosConfig.loadForPc(this, addedId) : KynthosConfig.load(this);
        if (config == null) {
            if (addMode) {
                finish();
            } else {
                FirstRun.start(this);
            }
            return;
        }
        view = new SetupView(this);
        connect();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        closed = true;
    }

    private void connect() {
        view.clear();
        view.title("Connecting to your PC");
        view.desc("Getting this device ready to play games from your PC. This takes a few seconds.");
        view.waitRow("Almost there...");
        new Thread(() -> {
            KynthosHostPair.Outcome outcome = KynthosHostPair.run(this, config, deviceName());
            runOnUiThread(() -> {
                if (closed) return;
                if (outcome.ok) {
                    afterConnected();
                } else {
                    showProblem(outcome.message);
                }
            });
        }, "kynthos-host-pair").start();
    }

    private String deviceName() {
        return DeviceName.get(this);
    }

    private void showProblem(String message) {
        view.clear();
        view.title("Almost connected");
        view.desc("Kynthos found your PC, but this device could not finish connecting to it.");
        view.warn(message, 3);
        view.button("Try again", true, this::connect);
        view.button("Continue anyway", false, this::continueWithoutSharing);
        view.hints("OK", "select");
        view.focusFirst();
    }

    /** Ends first run, but remembers that screen sharing is not connected so the Streaming page offers it again. */
    private void continueWithoutSharing() {
        if (addMode) KynthosConfig.setHostPairMissingFor(this, addedId, true);
        else KynthosConfig.setHostPairMissing(this, true);
        openApp();
    }

    private void afterConnected() {
        if (addMode) {
            KynthosConfig.setHostPairMissingFor(this, addedId, false);
            openApp();
            return;
        }
        KynthosConfig.setHostPairMissing(this, false);
        if (view.tv) {
            askHomeScreen();
        } else {
            openApp();
        }
    }

    // ---------------------------------------------------------------- TV home screen (7c)

    private void askHomeScreen() {
        view.clear();
        view.title("Use Kynthos as your TV's home screen?");
        view.desc("When you press Home on your remote, Kynthos opens, with your games first. You can change this any time in Settings.");
        view.button("Yes, make Kynthos my home screen", true, this::makeHome);
        view.button("Not now", false, this::openApp);
        view.note("Android will ask you to allow this. Choose \"Allow\".", 3);
        view.hints("OK", "select");
        view.focusFirst();
    }

    private void makeHome() {
        // The home entry exists only on TVs; it has to be switched on before Android can offer it.
        ComponentName entry = new ComponentName(this, "app.kynthos.home.LauncherHome");
        try {
            getPackageManager().setComponentEnabledSetting(entry,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        } catch (RuntimeException ignored) {
            // The next screen still works; Kynthos just will not be offered as the home screen.
        }
        HomeKeyEnable.ensureEnabled(this);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager roles = getSystemService(RoleManager.class);
                if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    if (roles.isRoleHeld(RoleManager.ROLE_HOME)) {
                        openApp();
                    } else {
                        startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), ASK_HOME_ROLE);
                    }
                    return;
                }
            }
            startActivityForResult(new Intent(Settings.ACTION_HOME_SETTINGS), ASK_HOME_ROLE);
        } catch (RuntimeException e) {
            openApp();
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == ASK_HOME_ROLE) openApp();
    }

    private void openApp() {
        if (addMode) {
            AddPcHelper.setPendingAddedToast(addedName != null && !addedName.isEmpty() ? addedName : config.name);
            startActivity(new Intent().setClassName(this, returnClass)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
            return;
        }
        // The last first-run step is over (finished or skipped): never offer it again, and drop the
        // setup screens from the stack so Back from the home screen cannot return to "Find your PC".
        config.withSetupDone().save(this);
        startActivity(FirstRun.asNewTask(this, KynthosActivity.class));
        finish();
    }
}
