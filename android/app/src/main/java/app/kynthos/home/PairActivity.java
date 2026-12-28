package app.kynthos.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.IOException;

/**
 * Opened by the {@code fitremote://pair} link in Kynthos's QR code (the phone camera hands the
 * link here), and as the "Other way" from "Can't find your PC": an address typed by hand (no
 * code is sent, the person checks the number on the PC). With neither, it hands over to the first-run flow ("Find your PC").
 */
public class PairActivity extends Activity {
    /** Set to open the address-and-code form instead of the first-run flow. */
    public static final String EXTRA_OTHER_WAY = "other_way";

    /** Set to pair the already-known PC again (its key changed): same address and pc id, a new pin and token. */
    public static final String EXTRA_REPAIR = "repair";

    /** The intent that starts "Pair again" for the PC this device is connected to. */
    static Intent repairIntent(android.content.Context context) {
        return new Intent(context, PairActivity.class).putExtra(EXTRA_REPAIR, true);
    }

    /** The pc id the repair must end up with; empty when this is not a repair. */
    private String repairId = "";

    private void startRepair() {
        KynthosConfig c = KynthosConfig.load(this);
        android.util.Log.i("KynthosPair", "repair start: config " + (c == null ? "null" : "host=" + c.host + " id=" + c.hostId));
        if (c == null || c.hostId.isEmpty()) {
            android.util.Log.w("KynthosPair", "repair: no saved PC with an id, opening first run");
            FirstRun.start(this);
            return;
        }
        repairId = c.hostId;
        String[] hosts = c.altHost.isEmpty() ? new String[]{c.host} : new String[]{c.host, c.altHost};
        int[] ports = c.altHost.isEmpty() ? new int[]{c.port} : new int[]{c.port, c.port};
        pair(hosts, ports, "", c.hostId, c.name, "", true, new java.util.ArrayList<Endpoint>());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        Uri data = getIntent().getData();
        PairLink link = data == null ? null : PairLink.parse(data.toString());
        if (getIntent().getBooleanExtra(EXTRA_REPAIR, false)) {
            startRepair();
        } else if (link != null) {
            confirm(link);
        } else if (getIntent().getBooleanExtra(EXTRA_OTHER_WAY, false)) {
            askManually();
        } else {
            FirstRun.start(this);
        }
    }

    private void askManually() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        EditText host = new EditText(this);
        host.setHint("Your PC's address, e.g. 192.168.1.20");
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(host);

        new AlertDialog.Builder(this)
                .setTitle("Connect to your PC")
                .setMessage("On your PC, open the Kynthos app and choose Connect a device. It shows the address. You will check a number on the PC, then press Allow there.")
                .setView(box)
                .setPositiveButton("Connect", (d, w) -> {
                    String[] parts = SetupText.splitAddress(host.getText().toString());
                    if (parts == null) {
                        Toast.makeText(this, "That does not look like an address.", Toast.LENGTH_LONG).show();
                        finish();
                        return;
                    }
                    if (!KynthosAddress.isAcceptableTypedTarget(parts[0])) {
                        Toast.makeText(this, "That address is not on your home network.", Toast.LENGTH_LONG).show();
                        finish();
                        return;
                    }
                    pair(new String[]{parts[0]}, new int[]{Integer.parseInt(parts[1])}, "", "", "", "", true,
                            new java.util.ArrayList<Endpoint>());
                })
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    /**
     * Anyone can make a pairing link, so the person sees which PC it points at before anything is
     * sent: its name and address, and, when this device is already connected to a PC, that
     * connecting replaces it.
     */
    private void confirm(PairLink link) {
        if (!link.isAcceptable()) {
            Toast.makeText(this, "That link is not for a PC on your network.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        String shown = link.displayName();
        String where = shown.isEmpty() ? "this PC" : shown;
        StringBuilder message = new StringBuilder();
        message.append("Address: ").append(addressText(link.host, link.port)).append("\n\n");
        message.append("This lets this device control and start games on ").append(where).append(".");
        KynthosConfig saved = KynthosConfig.load(this);
        if (AddPcHelper.isAddMode(getIntent())) {
            message.append("\n\nYour other PCs stay paired.");
        } else if (saved != null) {
            String current = saved.name.isEmpty() ? saved.host : saved.name;
            message.append("\n\nThis device is connected to ").append(current)
                    .append(" now. Connecting will replace it.");
        }
        message.append("\n\nOnly continue if you opened this from Kynthos on your own PC.");
        new AlertDialog.Builder(this)
                .setTitle("Connect to " + where + "?")
                .setMessage(message.toString())
                .setPositiveButton("Connect", (d, w) -> pair(link, link.code, link.id, shown, link.fp, false))
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    private static String addressText(String host, int port) {
        return port == PairLink.DEFAULT_PORT ? host : host + ":" + port;
    }

    /**
     * Asks the PC at each address in turn (a PC with an id must answer with that id), shows the number
     * to compare, and once the person clicks Allow on the PC saves the pairing and carries on to
     * connecting the PC's screen sharing. With {@code lookUp} (an address typed by hand) the PC's
     * certificate fingerprint is read from the PC itself, so the number is the only check.
     */
    private void pair(PairLink link, String code, String expectedId, String expectedName, String linkFp,
                      boolean lookUp) {
        PairTargets targets = link.targets(new RouteHost(getApplicationContext()).net());
        pair(targets.hosts, targets.ports, code, expectedId, expectedName, linkFp, lookUp, link.endpoints);
    }

    private void pair(String[] hosts, int[] ports, String code, String expectedId, String expectedName, String linkFp,
                      boolean lookUp, java.util.List<Endpoint> linkEndpoints) {
        if (hosts.length == 0 || ports.length == 0 || hosts[0].isEmpty() || (!lookUp && !code.matches("\\d{6}"))) {
            android.util.Log.w("KynthosPair", "pair: missing address or code, closing");
            Toast.makeText(this, lookUp ? "Enter the address" : "Enter the address and the 6-digit code", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        final String deviceName = DeviceName.get(this);
        final boolean[] cancelled = {false};
        new Thread(() -> {
            try {
                String id = expectedId;
                String fp = linkFp;
                if (lookUp) {
                    KynthosApi.Hello found = KynthosApi.helloTyped(hosts[0], ports[0]);
                    String foundId = KynthosPcInfo.cleanId(found.hostId);
                    id = foundId == null ? "" : foundId;
                    if (!repairId.isEmpty() && !repairId.equals(id)) {
                        throw new IOException("That is a different PC. Pair it from the PC list instead.");
                    }
                    fp = found.fp == null ? "" : found.fp;
                }
                final String pinFp = fp;
                // A typed address never sends a code: it asks and the person confirms the number.
                PairFlow.Plan plan = PairFlow.planFor(lookUp, false, code);
                PairFlow.Outcome done = PairFlow.run(hosts, ports, id, pinFp, plan.code, plan.byRequest, deviceName, app.kynthos.stream.BuildConfig.IS_TV ? "tv" : "phone",
                        new PairFlow.Events() {
                            @Override
                            public void onNumber(String number) {
                                runOnUiThread(() -> showNumber(number, cancelled));
                            }

                            @Override
                            public boolean isCancelled() {
                                return cancelled[0];
                            }
                        });
                savePairing(done, hosts, id, expectedName, pinFp, linkEndpoints);
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("KynthosPair", "pair failed (cancelled=" + cancelled[0] + ")", e);
                if (cancelled[0]) return;
                final IOException ended = e instanceof IOException
                        ? (IOException) e : new IOException(SetupText.UNREACHABLE, e);
                if (SetupText.isWaitingForPcSession(ended) && !isFinishing()) {
                    // The PC only answers while "Connect a device" is open there: wait for the person, not a toast.
                    runOnUiThread(() -> askToOpenConnect(() -> pair(hosts, ports, code, expectedId, expectedName,
                            linkFp, lookUp, linkEndpoints)));
                    return;
                }
                runOnUiThread(() -> {
                    dismissNumber();
                    Toast.makeText(this, SetupText.explainPairError(ended), Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        }, "kynthos-pair-link").start();
    }

    /** The PC has no pairing session open: say what to do on the PC, then ask again when the person is ready. */
    private void askToOpenConnect(Runnable tryAgain) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Open Kynthos on your PC")
                .setMessage("Your PC only lets a device pair while Connect a device is open inside the Kynthos app (not Windows Settings). On your PC, open the Kynthos app and choose Connect a device, then tap Try again.")
                .setPositiveButton("Try again", (d, w) -> tryAgain.run())
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    private AlertDialog numberDialog;

    /** The same numbers the PC shows (6 digits for a request, grouped); the person clicks Allow on the PC. */
    private void showNumber(String number, boolean[] cancelled) {
        if (isFinishing()) return;
        numberDialog = new AlertDialog.Builder(this)
                .setTitle("Check the number")
                .setMessage(PairNumber.grouped(number)
                        + "\n\nYour PC should be showing the same number. If it isn't, tap Cancel."
                        + "\n\nWaiting for you to tap Allow on your PC...")
                .setNegativeButton(android.R.string.cancel, (d, w) -> {
                    cancelled[0] = true;
                    finish();
                })
                .setOnCancelListener(d -> {
                    cancelled[0] = true;
                    finish();
                })
                .show();
    }

    private void dismissNumber() {
        if (numberDialog != null && numberDialog.isShowing()) numberDialog.dismiss();
    }

    /**
     * Saves the pairing (marked as not finished until the screen-sharing step is over, so closing the
     * app in between resumes it) and drops the earlier screens from the stack.
     */
    private void savePairing(PairFlow.Outcome done, String[] hosts, String expectedId,
                             String expectedName, String pinFp, java.util.List<Endpoint> linkEndpoints) {
        KynthosApi.PairPoll p = done.poll;
        String other = "";
        for (String h : hosts) {
            if (!h.equals(done.host)) other = h;
        }
        String id = p.hostId == null || p.hostId.isEmpty() ? expectedId : p.hostId;
        String name = p.hostName == null || p.hostName.isEmpty() ? expectedName : KynthosPcInfo.cleanName(p.hostName);
        String keepFp = done.fp.isEmpty() ? KynthosPin.normalize(pinFp) : done.fp;
        // Pairing again keeps the PC as it was set up: nothing of first run is repeated.
        KynthosConfig fresh = new KynthosConfig(done.host, done.port, p.token, id, name, other, keepFp, !repairId.isEmpty());
        // Anything built from the old pairing (route picks, clients pinned to the old key) is stale now.
        KynthosRoute.reset(id);
        KynthosRoute.reset(repairId);
        PairGeneration.bump();
        if (!repairId.isEmpty()) {
            fresh.save(this);
            PairSave.rememberEndpoints(this, fresh, p, linkEndpoints);
            runOnUiThread(() -> {
                dismissNumber();
                Toast.makeText(this, "Paired again.", Toast.LENGTH_LONG).show();
                finish();
            });
            return;
        }
        if (AddPcHelper.isAddMode(getIntent())) {
            KynthosPcs.Pc added = AddPcHelper.saveAddedPairing(this, fresh);
            PairSave.rememberEndpoints(this, fresh, p, linkEndpoints);
            Intent finishIntent = AddPcHelper.forward(getIntent(), new Intent(this, SetupFinishActivity.class))
                    .putExtra(SetupFinishActivity.EXTRA_ADDED_ID, added == null ? "" : added.id)
                    .putExtra(SetupFinishActivity.EXTRA_ADDED_NAME, added == null ? name : added.name);
            runOnUiThread(() -> {
                dismissNumber();
                startActivity(finishIntent);
                finish();
            });
            return;
        }
        fresh.save(this);
        PairSave.rememberEndpoints(this, fresh, p, linkEndpoints);
        runOnUiThread(() -> {
            dismissNumber();
            startActivity(FirstRun.asNewTask(this, SetupFinishActivity.class));
            finish();
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        dismissNumber();
    }
}
