package app.kynthos.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.TextView;

import java.io.IOException;

/**
 * "Can't find your PC?" (round-12-first-run.html, screen 6c): the three things to check, a way
 * to type the PC's address, a way back to the list, and what to do when away from home. The
 * phone and the TV share it.
 */
public class CantFindActivity extends Activity {
    private SetupView view;
    private TextView message;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        view = new SetupView(this);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Back from the away-from-home app: the button and the line under it may have changed.
        if (view != null) render();
    }

    private void render() {
        view.clear();
        view.title("Can't find your PC?");
        view.desc("Try these, in order:");
        view.step(1, "Is your PC on and awake?", "A sleeping PC can't be found.");
        view.step(2, "Is Kynthos open on the PC?", "Look for it in the system tray.");
        view.step(3, "Same Wi-Fi?", "Both devices need the same network name.");
        view.step(4, "Away from home?", Tailscale.vpnOn(this)
                ? "The away-from-home connection is on. Type your PC's address, or scan the code on your PC."
                : "Connect through the internet instead: open the away-from-home app, sign in, then come back.");
        message = view.warn("", 3);
        message.setVisibility(android.view.View.GONE);
        view.button("Type my PC's address", false, this::askAddress);
        view.button(Tailscale.installed(this) ? "Open the away-from-home app" : "Get the away-from-home app",
                false, () -> Tailscale.openOrInstall(this));
        view.button("Other way: address and code", false,
                () -> startActivity(AddPcHelper.forward(getIntent(),
                        new Intent(this, PairActivity.class).putExtra(PairActivity.EXTRA_OTHER_WAY, true))));
        view.button("Try again", true, this::finish);
        view.hints("OK", "select", "Back", "go back");
        view.focusFirst();
    }

    private void showMessage(String text) {
        message.setText(text);
        message.setVisibility(text.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    // ---------------------------------------------------------------- Type my PC's address

    private void askAddress() {
        if (view.tv) {
            TvDialog.askAddress(this, "Your PC", "Type your PC's address",
                    "In the Kynthos app on your PC, it is under \"Connect a device\". It looks like 192.168.1.20.",
                    "Continue", this::checkAddress);
            return;
        }
        EditText input = new EditText(this);
        input.setHint("For example 192.168.1.20");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        int pad = KynthosUi.dp(this, 20);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle("Type your PC's address")
                .setMessage("In the Kynthos app on your PC, it is under \"Connect a device\".")
                .setView(box)
                .setPositiveButton("Continue", (d, w) -> checkAddress(input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void checkAddress(String typed) {
        String[] parts = SetupText.splitAddress(typed);
        if (parts == null) {
            showMessage("That does not look like an address. It looks like 192.168.1.20.");
            return;
        }
        showMessage("");
        String host = parts[0];
        int port = Integer.parseInt(parts[1]);
        if (!KynthosAddress.isAcceptableTypedTarget(host)) {
            showMessage("That address is not on your home network. It looks like 192.168.1.20.");
            return;
        }
        new Thread(() -> {
            try {
                // A home address is read once with the pinned probe (KynthosApi.helloTyped); its
                // fingerprint then rides along as the pin and the matching number checks the PC.
                // EXTRA_TYPED: no code is asked for or sent on this path (trust on first use).
                KynthosApi.Hello hello = KynthosApi.helloTyped(host, port);
                runOnUiThread(() -> startActivity(AddPcHelper.forward(getIntent(), new Intent(this, CodeEntryActivity.class)
                        .putExtra(CodeEntryActivity.EXTRA_TYPED, true)
                        .putExtra(CodeEntryActivity.EXTRA_HOST, host)
                        // The typed port stays: the probe's apiPort comes from a PC we do not trust yet.
                        .putExtra(CodeEntryActivity.EXTRA_PORT, port)
                        .putExtra(CodeEntryActivity.EXTRA_ID, KynthosPcInfo.cleanId(hello.hostId) == null ? "" : KynthosPcInfo.cleanId(hello.hostId))
                        .putExtra(CodeEntryActivity.EXTRA_NAME, KynthosPcInfo.cleanName(hello.hostName))
                        .putExtra(CodeEntryActivity.EXTRA_FP, hello.fp == null ? "" : hello.fp))));
            } catch (IOException e) {
                final boolean unsafe = SetupText.NEEDS_PICKED_PC.equals(e.getMessage());
                runOnUiThread(() -> showMessage(unsafe ? SetupText.NEEDS_PICKED_PC
                        : "No Kynthos PC answered at that address. Check the numbers, and that Kynthos is open on the PC."));
            }
        }, "kynthos-hello").start();
    }
}
