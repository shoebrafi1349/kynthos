package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

import java.io.IOException;

/**
 * Connects this device to the PC it picked (round-12-first-run.html, screens 6b, 7b and 4c).
 * <ul>
 *   <li>Phone: type the 6 numbers shown on the PC (or scan the QR code), then Connect.</li>
 *   <li>TV: asks the PC to allow it (no code is made or sent) and shows the 6 digit number once the
 *       PC has the request; "Enter the PC's code instead" opens the same number pad the phone has,
 *       driven by the D-pad.</li>
 * </ul>
 * Every way ends the same: the screen shows the matching number (6 digits for a request, 4 for a
 * typed or scanned PC code), the person checks that the PC shows the same one and clicks Allow on
 * the PC ({@link PairFlow}).
 */
public class CodeEntryActivity extends Activity {
    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_ID = "id";
    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_ALT = "alt";
    /** The PC's certificate fingerprint from its announcement, for the pinned home-network connection. */
    public static final String EXTRA_FP = "fp";
    /**
     * Set when the address was typed by hand. The certificate was learned on first contact (trust on
     * first use), so no code is asked for or sent: the person only checks the number on the PC.
     */
    public static final String EXTRA_TYPED = "typed";

    private static final int CODE_LENGTH = 6;
    private static final int ASK_SCAN = 72;

    private final Handler main = new Handler(Looper.getMainLooper());
    private SetupView view;
    private String host;
    private String alt;
    /** The addresses the scanned link listed (empty when the address was typed). */
    private java.util.List<Endpoint> linkEndpoints = new java.util.ArrayList<>();
    private int port;
    private int altPort;
    private String hostId;
    private String pcName;
    private String fp;
    private boolean typed;
    private final StringBuilder digits = new StringBuilder();
    private TextView[] boxes;
    private TextView message;
    private volatile boolean busy;
    /** Bumped whenever a request is replaced or abandoned, so an old waiting loop stops. */
    private volatile int waitRound;
    /** When the TV first asked (the polite "PC not ready yet" retries run from here). */
    private long tvRequestStartedAt;
    /** When the last request was sent; a new one waits at least SetupText.MIN_REQUEST_GAP_MS after it. */
    private static volatile long lastRequestAt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        host = in.getStringExtra(EXTRA_HOST);
        alt = orEmpty(in.getStringExtra(EXTRA_ALT));
        port = in.getIntExtra(EXTRA_PORT, PairLink.DEFAULT_PORT);
        altPort = port;
        hostId = orEmpty(in.getStringExtra(EXTRA_ID));
        pcName = orEmpty(in.getStringExtra(EXTRA_NAME));
        fp = orEmpty(in.getStringExtra(EXTRA_FP));
        if (host == null || host.isEmpty()) {
            finish();
            return;
        }
        typed = in.getBooleanExtra(EXTRA_TYPED, false);
        view = new SetupView(this);
        if (typed) {
            showTypedWait();
        } else if (view.tv) {
            showTvRequest();
        } else {
            showEnter();
        }
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        waitRound++;
        main.removeCallbacksAndMessages(null);
    }

    // ---------------------------------------------------------------- Type the PC's code

    private void showEnter() {
        waitRound++;
        busy = false;
        digits.setLength(0);
        view.clear();
        view.title("Enter the code");
        view.desc("Type the 6 numbers shown on your PC, on the \"Connect a device\" screen in the Kynthos app.");
        boxes = view.codeBoxes(CODE_LENGTH);
        view.keypad(this::onKey);
        message = view.warn("", 2);
        message.setVisibility(android.view.View.GONE);
        if (!view.tv) {
            view.note("Or scan the QR code on your PC", 3);
            view.button("Scan the QR code", false, this::scan);
        }
        view.button("Connect", true, this::connectWithTyped);
        if (view.tv) {
            view.button("Back to the list", false, this::finish);
            view.hints("OK", "select", "Back", "go back");
        }
        view.focusFirst();
    }

    /** A typed address: ask the PC without any code; the number to check appears once it has the request. */
    private void showTypedWait() {
        view.clear();
        view.title("Check the number");
        view.desc(SetupText.typedCheckText(host, port));
        message = view.note("Connecting...", 3);
        view.button("Cancel", false, () -> {
            waitRound++;
            finish();
        });
        view.hints("Back", "cancel");
        view.focusFirst();
        runFlow(hostsToTry(), portsToTry(), hostId, fp, null, false);
    }

    private void onKey(int key) {
        if (busy) return;
        if (key == SetupView.KEY_DELETE) {
            if (digits.length() > 0) digits.setLength(digits.length() - 1);
        } else if (key == SetupView.KEY_CLEAR) {
            digits.setLength(0);
        } else if (digits.length() < CODE_LENGTH) {
            digits.append(key);
        }
        view.showCode(boxes, digits.toString());
        showMessage("");
        if (digits.length() == CODE_LENGTH) connectWithTyped();
    }

    private void showMessage(String text) {
        if (message == null) return;
        message.setText(text);
        message.setVisibility(text.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private void connectWithTyped() {
        if (busy) return;
        if (digits.length() != CODE_LENGTH) {
            showMessage("Type all 6 numbers first.");
            return;
        }
        startWork("Connecting...");
        runFlow(hostsToTry(), portsToTry(), hostId, fp, digits.toString(), false);
    }

    private String[] hostsToTry() {
        return alt.isEmpty() || alt.equals(host) ? new String[]{host} : new String[]{host, alt};
    }

    private int[] portsToTry() {
        return hostsToTry().length == 1 ? new int[]{port} : new int[]{port, altPort};
    }

    // ---------------------------------------------------------------- QR code (phone)

    private void scan() {
        startActivityForResult(new Intent(this, QrScanActivity.class), ASK_SCAN);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != ASK_SCAN || result != RESULT_OK || data == null) return;
        PairLink link = PairLink.parse(data.getStringExtra(QrScanActivity.EXTRA_LINK));
        if (link == null || !link.isAcceptable()) {
            showMessage("That QR code is not for a PC on your network. Scan the one Kynthos shows on your PC.");
            return;
        }
        connectWithLink(link);
    }

    private void connectWithLink(PairLink link) {
        if (busy) return;
        startWork("Connecting...");
        host = link.host;
        alt = link.hostsToTry().length > 1 ? link.alt : "";
        linkEndpoints = link.endpoints;
        port = link.port;
        altPort = link.altPort;
        hostId = link.id;
        pcName = link.displayName();
        fp = link.fp;
        PairTargets targets = link.targets(new RouteHost(getApplicationContext()).net());
        runFlow(targets.hosts, targets.ports, link.id, link.fp, link.code, false);
    }

    // ---------------------------------------------------------------- Ask the PC, check the number

    /**
     * Asks the PC to allow this device (the typed code, the scanned code or, with {@code tvRequest}, no
     * code at all), shows the matching number once the PC has the request, and waits for Allow.
     */
    private void runFlow(String[] hosts, int[] toPorts, String expectedId, String pinFp, String typedCode, boolean tvRequest) {
        final int round = ++waitRound;
        lastRequestAt = System.currentTimeMillis();
        final String kind = view.tv ? "tv" : "phone";
        final PairFlow.Plan plan = PairFlow.planFor(typed, tvRequest, typedCode);
        final String code = plan.code;
        new Thread(() -> {
            try {
                PairFlow.Outcome done = PairFlow.run(hosts, toPorts, expectedId, pinFp, code, plan.byRequest, deviceName(), kind,
                        new PairFlow.Events() {
                            @Override
                            public void onNumber(String number) {
                                main.post(() -> {
                                    if (round != waitRound) return;
                                    if (tvRequest && !typed) {
                                        drawTvNumber(number);
                                    } else {
                                        showNumber(number);
                                    }
                                });
                            }

                            @Override
                            public boolean isCancelled() {
                                return round != waitRound;
                            }
                        });
                if (round == waitRound) finishPaired(done, pinFp);
            } catch (IOException | RuntimeException e) {
                final IOException ended = e instanceof IOException
                        ? (IOException) e : new IOException(SetupText.UNREACHABLE, e);
                main.post(() -> {
                    if (round == waitRound) onFlowEnded(ended, tvRequest);
                });
            }
        }, "kynthos-pair").start();
    }

    private void onFlowEnded(IOException e, boolean tvRequest) {
        busy = false;
        if (tvRequest && SetupText.isWaitingForPcSession(e)
                && SetupText.mayRetrySession(System.currentTimeMillis() - tvRequestStartedAt)) {
            // The PC is not on "Connect a device" yet: ask again. No request was created, so nothing is lost.
            if (message != null) message.setText(SetupText.WAITING_FOR_PC_SESSION);
            final int round = waitRound;
            main.postDelayed(() -> {
                if (!isFinishing() && round == waitRound) {
                    runFlow(hostsToTry(), portsToTry(), hostId, fp, null, true);
                }
            }, SetupText.retryDelayMs(System.currentTimeMillis() - lastRequestAt));
            return;
        }
        String text = SetupText.explainPairError(e);
        if (typed) {
            android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (!tvRequest) {
            showEnter();
            showMessage(text);
            return;
        }
        // A refused or timed-out request is never repeated by itself: a repeat costs a strike on the PC.
        if (message != null) message.setText(e instanceof PairFlow.Declined ? text + " " + SetupText.TV_REFUSED_HINT : text);
    }

    /** Screen 4c: the same numbers the PC shows (grouped); the person clicks Allow on the PC. */
    private void showNumber(String number) {
        view.clear();
        view.title("Check the number");
        view.desc(typed ? SetupText.typedCheckText(host, port) : view.tv
                ? "Your PC should show the same number. Then click Allow on the PC with your mouse."
                : "Your PC should be showing the same number. If it isn't, tap Cancel.");
        view.numberBoxes(number);
        message = view.note(view.tv ? "Waiting for the PC..." : "Waiting for you to tap Allow on your PC...", 3);
        view.button("Cancel", false, () -> {
            waitRound++;
            if (typed || view.tv) {
                // Never start a new request from Cancel: the PC counts a replaced request as a strike.
                finish();
            } else {
                showEnter();
            }
        });
        view.hints("Back", "cancel");
        view.focusFirst();
    }

    // ---------------------------------------------------------------- The TV's request (no code)

    private void showTvRequest() {
        drawTvWait();
        tvRequestStartedAt = System.currentTimeMillis();
        final int round = waitRound;
        long gap = SetupText.msUntilNewRequestAllowed(tvRequestStartedAt - lastRequestAt);
        if (gap <= 0) {
            runFlow(hostsToTry(), portsToTry(), hostId, fp, null, true);
            return;
        }
        main.postDelayed(() -> {
            if (!isFinishing() && round == waitRound) {
                runFlow(hostsToTry(), portsToTry(), hostId, fp, null, true);
            }
        }, gap);
    }

    /** Before the PC has the request: nothing to compare yet. */
    private void drawTvWait() {
        view.clear();
        view.title("Connect to your PC");
        view.desc("On your PC, open the Kynthos app and choose \"Connect a device\". If a code is already shown there, enter it here instead.");
        message = view.note("Waiting for your PC...", 3);
        view.button("Enter the PC's code instead", false, this::showEnter);
        view.hints("Back", "go back");
        view.focusFirst();
    }

    /** The 6 digit number to compare, once the PC has the request (grouped as "293 680" by the boxes). */
    private void drawTvNumber(String number) {
        view.clear();
        view.title("Check the number");
        view.desc(SetupText.TV_NUMBER_CHECK);
        view.numberBoxes(number);
        message = view.note("Waiting for your PC to accept...", 3);
        view.button("Enter the PC's code instead", false, () -> {
            waitRound++;
            showEnter();
        });
        view.hints("Back", "go back");
        view.focusFirst();
    }

    // ---------------------------------------------------------------- Done or failed

    private String deviceName() {
        return DeviceName.get(this);
    }

    private void startWork(String text) {
        busy = true;
        main.post(() -> showMessage(text));
    }

    /**
     * Saves the pairing and moves on to connecting this device to the PC's screen sharing. The saved
     * pairing is marked as not finished until that last step is over, so closing the app in between
     * resumes it. The setup screens are dropped from the stack: Back cannot return to "Find your PC".
     */
    private void finishPaired(PairFlow.Outcome done, String pinFp) {
        KynthosApi.PairPoll p = done.poll;
        String usedHost = done.host;
        String id = p.hostId == null || p.hostId.isEmpty() ? hostId : p.hostId;
        String name = p.hostName == null || p.hostName.isEmpty() ? pcName : KynthosPcInfo.cleanName(p.hostName);
        String other = alt.equals(usedHost) ? host : alt;
        String keepFp = done.fp.isEmpty() ? KynthosPin.normalize(pinFp) : done.fp;
        KynthosConfig fresh = new KynthosConfig(usedHost, done.port, p.token, id, name, other.equals(usedHost) ? "" : other, keepFp, false);
        if (AddPcHelper.isAddMode(getIntent())) {
            KynthosPcs.Pc added = AddPcHelper.saveAddedPairing(this, fresh);
            PairSave.rememberEndpoints(this, fresh, p, linkEndpoints);
            waitRound++;
            Intent finishIntent = AddPcHelper.forward(getIntent(), new Intent(this, SetupFinishActivity.class))
                    .putExtra(SetupFinishActivity.EXTRA_ADDED_ID, added == null ? "" : added.id)
                    .putExtra(SetupFinishActivity.EXTRA_ADDED_NAME, added == null ? name : added.name);
            runOnUiThread(() -> {
                startActivity(finishIntent);
                finish();
            });
            return;
        }
        fresh.save(this);
        PairSave.rememberEndpoints(this, fresh, p, linkEndpoints);
        waitRound++;
        runOnUiThread(() -> {
            startActivity(FirstRun.asNewTask(this, SetupFinishActivity.class));
            finish();
        });
    }
}
