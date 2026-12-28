package app.kynthos.home;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Easy controller pairing (round-3-tv.html): how to put each kind of pad in
 * pairing mode, a Bluetooth scan Kynthos runs itself, one press to pair, and
 * the paired pads with their player number, battery, a test and Forget.
 */
public class ControllersActivity extends Activity {
    private static final int ASK_BLUETOOTH = 51;
    private static final String[] PAD_NAMES = {"controller", "gamepad", "dualsense", "dualshock", "8bitdo", "xbox", "joy-con", "pro controller"};

    private TvUi ui;
    private BluetoothAdapter bt;
    private final Map<String, BluetoothDevice> found = new LinkedHashMap<>();
    private LinearLayout right;
    private TextView searching;
    private boolean scanning;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String action = i.getAction();
            if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null && isPad(d) && d.getBondState() != BluetoothDevice.BOND_BONDED) {
                    found.put(d.getAddress(), d);
                    renderRight();
                }
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                scanning = false;
                // Keep looking while the screen is open: pads stay in pairing mode for a while.
                if (!isFinishing()) startScan();
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null && d.getBondState() == BluetoothDevice.BOND_BONDED) found.remove(d.getAddress());
                renderRight();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new TvUi(this);
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        bt = bm == null ? null : bm.getAdapter();

        FrameLayout root = new FrameLayout(this);
        View bg = new View(this);
        if (KynthosTv.isTv(this)) {
            bg.setBackgroundColor(TvUi.PAGE);
        } else {
            GradientDrawable g = new GradientDrawable();
            g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
            g.setGradientRadius(ui.screenW * 0.7f);
            g.setGradientCenter(0.7f, 0.4f);
            g.setColors(new int[]{blend(TvUi.ACCENT_DEEP, TvUi.PAGE, 0.25f), blend(TvUi.ACCENT_DEEP, TvUi.PAGE, 0.08f), TvUi.PAGE});
            bg.setBackground(g);
        }
        root.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(topBar(), TvUi.at(ui.cq(4), ui.cq(2.2f), ui.screenW - ui.cq(8), ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(left(), TvUi.at(ui.cq(4), ui.cq(8), ui.cq(40), ViewGroup.LayoutParams.WRAP_CONTENT));
        right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setClipChildren(false); // the selected row grows past the column
        root.setClipChildren(false);
        root.addView(right, TvUi.atRight(ui.cq(4), ui.cq(8), ui.cq(30), ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        hp.setMargins(0, 0, ui.cq(4), ui.cq(2));
        root.addView(PadHints.row(this, ui, PadHints.REMOTE, PadHints.Action.SELECT, "pair or test",
                PadHints.Action.BACK, "back"), hp);
        setContentView(root);

        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        registerReceiver(receiver, f);
        if (hasBluetoothPermission()) startScan();
        else askBluetoothPermission();
        renderRight();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        unregisterReceiver(receiver);
        stopScan();
    }

    private static int blend(int a, int b, float t) {
        return Color.rgb(
                Math.round(Color.red(a) * t + Color.red(b) * (1 - t)),
                Math.round(Color.green(a) * t + Color.green(b) * (1 - t)),
                Math.round(Color.blue(a) * t + Color.blue(b) * (1 - t)));
    }

    // ---------------------------------------------------------------- Layout

    /** .tvtop: the logo and Kynthos, the "Controllers" tab, and the big clock. */
    private View topBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(app.kynthos.stream.R.mipmap.ic_kynthos_e1);
        bar.addView(logo, new LinearLayout.LayoutParams(ui.cq(2.6f), ui.cq(2.6f)));
        TextView wm = ui.text("Kynthos", 1.5f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wp.setMarginStart(ui.cq(0.8f));
        bar.addView(wm, wp);
        // The "Controllers" tab, underlined in the accent.
        LinearLayout tab = new LinearLayout(this);
        tab.setOrientation(LinearLayout.VERTICAL);
        TextView tabName = ui.text("Controllers", 1.2f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        tab.addView(tabName);
        tabName.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        View line = new View(this);
        line.setBackgroundColor(TvUi.ACCENT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(tabName.getMeasuredWidth(), ui.cq(0.2f)); // as wide as the name, or it pushes the clock off
        lp.topMargin = ui.cq(0.4f);
        tab.addView(line, lp);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(ui.cq(3.4f));
        bar.addView(tab, tp);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        LinearLayout time = new LinearLayout(this);
        time.setOrientation(LinearLayout.VERTICAL);
        time.setGravity(Gravity.END);
        Date now = new Date();
        TextView clock = ui.text(KynthosClock.now().toLowerCase(Locale.US), 2.65f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        clock.setGravity(Gravity.END);
        time.addView(clock);
        String dateText = new SimpleDateFormat("EEE d MMM", Locale.US).format(now);
        TextView date = ui.text(KynthosTv.isTv(this) ? dateText : dateText.toUpperCase(Locale.US),
                KynthosTv.isTv(this) ? 1.05f : 0.95f, TvUi.MUTED, KynthosUi.Weight.MEDIUM, 1);
        date.setGravity(Gravity.END);
        time.addView(date);
        bar.addView(time);
        return bar;
    }

    private View left() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(ui.text("Pair a controller", 2.8f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1));
        String[][] how = {
                {"Xbox", "hold the small pair button on top until the Xbox logo flashes fast"},
                {"PlayStation", "hold Create (Share) + PS until the light bar blinks"},
                {"Other / 8BitDo", "hold Start + the pair button, or see its manual"},
        };
        for (String[] h : how) {
            LinearLayout card = glass();
            TextView t = ui.text("", 1.15f, TvUi.TEXT, KynthosUi.Weight.REGULAR, 3);
            android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
            sb.append(h[0], new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0);
            int start = sb.length();
            sb.append(" · ").append(h[1]);
            sb.setSpan(new android.text.style.ForegroundColorSpan(TvUi.MUTED), start, sb.length(), 0);
            t.setText(sb);
            card.addView(t);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = ui.cq(1f);
            col.addView(card, lp);
        }
        LinearLayout status = new LinearLayout(this);
        status.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(TvUi.ACCENT);
        dot.setBackground(d);
        status.addView(dot, new LinearLayout.LayoutParams(ui.cq(0.7f), ui.cq(0.7f)));
        searching = ui.text("", 1.1f, TvUi.TEXT, KynthosUi.Weight.REGULAR, 1);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.setMarginStart(ui.cq(0.8f));
        status.addView(searching, sp);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stp.topMargin = ui.cq(1.6f);
        col.addView(status, stp);
        return col;
    }

    private LinearLayout glass() {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(ui.cq(1.2f), ui.cq(1f), ui.cq(1.2f), ui.cq(1f));
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(0.9f));
        d.setColor(TvUi.page(170));
        d.setStroke(Math.max(1, ui.cq(0.06f)), Color.argb(30, 255, 255, 255));
        card.setBackground(d);
        return card;
    }

    /** Found nearby, then Paired. */
    @SuppressLint("MissingPermission")
    private void renderRight() {
        right.removeAllViews();
        searching.setText(!hasBluetoothPermission() ? "Allow Bluetooth to search for pads"
                : bt == null ? "This TV has no Bluetooth" : "Searching… found " + found.size());
        right.addView(ui.text("Found nearby", 1.1f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1));
        if (found.isEmpty()) {
            right.addView(spaced(ui.text("Nothing yet: put a pad in pairing mode.", KynthosTv.isTv(this) ? 1.05f : 1f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 2), 0.8f));
        }
        for (BluetoothDevice d : found.values()) {
            right.addView(spaced(padRow("🎮", name(d), "press A / OK to pair", null, v -> pair(d)), 1f));
        }
        TextView paired = ui.text("Paired", 1.1f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        right.addView(spaced(paired, 2f));
        int player = 0;
        List<BluetoothDevice> pads = bondedPads();
        if (pads.isEmpty()) {
            right.addView(spaced(ui.text("None paired", KynthosTv.isTv(this) ? 1.05f : 1f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1), 0.8f));
        }
        for (BluetoothDevice d : pads) {
            InputDevice live = inputFor(name(d));
            String sub;
            String n = "–";
            if (live != null) {
                player++;
                n = String.valueOf(player);
                String battery = battery(live);
                sub = "player " + player + (battery == null ? "" : " · battery " + battery) + " · connected";
            } else {
                sub = "asleep · press its Home to wake";
            }
            View row = padRow(n, name(d), sub, live != null ? "Test" : "Forget",
                    live != null ? v -> test(live) : v -> forget(d));
            if (live == null) row.setAlpha(0.6f);
            right.addView(spaced(row, 1f));
        }
        if (right.getChildCount() > 0 && right.getChildAt(1) != null) right.getChildAt(1).requestFocus();
    }

    private View spaced(View v, float topCq) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.cq(topCq);
        v.setLayoutParams(lp);
        return v;
    }

    private View padRow(String badge, String title, String sub, String action, View.OnClickListener click) {
        LinearLayout row = glass();
        row.setFocusable(true);
        row.setClickable(true);
        boolean tv = KynthosTv.isTv(this);
        boolean activeBadge = badge.length() <= 1 && !"–".equals(badge);
        TextView b = ui.text(badge, badge.length() > 1 ? 1.6f : 1.1f,
                tv && activeBadge ? TvUi.ACCENT : TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
        b.setGravity(Gravity.CENTER);
        if (badge.length() <= 1) {
            GradientDrawable disc = new GradientDrawable();
            disc.setShape(GradientDrawable.OVAL);
            disc.setColor("–".equals(badge) ? Color.argb(40, 255, 255, 255) : tv ? TvUi.CHOSEN : TvUi.ACCENT_DEEP);
            b.setBackground(disc);
        }
        row.addView(b, new LinearLayout.LayoutParams(ui.cq(2.2f), ui.cq(2.2f)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(ui.text(title, 1.2f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        words.addView(ui.text(sub, tv ? 1.05f : 0.95f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.setMarginStart(ui.cq(1f));
        row.addView(words, wp);
        if (action != null) row.addView(ui.text(action, tv ? 1.05f : 0.95f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1));
        row.setOnClickListener(click);
        row.setOnFocusChangeListener((v, has) -> {
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(ui.cq(0.9f));
            d.setColor(TvUi.page(has ? 230 : 170));
            d.setStroke(has ? ui.cq(0.22f) : Math.max(1, ui.cq(0.06f)),
                    has ? (tv ? TvUi.ringColor() : TvUi.ACCENT) : Color.argb(30, 255, 255, 255));
            v.setBackground(d);
            TvUi.grow(v, has, 1.03f);
        });
        return row;
    }

    // ---------------------------------------------------------------- Bluetooth

    private boolean hasBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void askBluetoothPermission() {
        String[] perms = Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        requestPermissions(perms, ASK_BLUETOOTH);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == ASK_BLUETOOTH && hasBluetoothPermission()) startScan();
        renderRight();
    }

    @SuppressLint("MissingPermission")
    private void startScan() {
        if (bt == null || scanning || !hasBluetoothPermission()) return;
        if (!bt.isEnabled()) {
            KynthosTasks.toast(this, "Bluetooth is off on this TV");
            return;
        }
        scanning = bt.startDiscovery();
    }

    @SuppressLint("MissingPermission")
    private void stopScan() {
        if (bt != null && hasBluetoothPermission() && bt.isDiscovering()) bt.cancelDiscovery();
    }

    @SuppressLint("MissingPermission")
    private static String name(BluetoothDevice d) {
        String n = d.getName();
        return n == null || n.isEmpty() ? d.getAddress() : n;
    }

    /** A gamepad by its Bluetooth class (peripheral, joystick or gamepad), or by its name. */
    @SuppressLint("MissingPermission")
    /** Joystick (4) or gamepad (8). A TV remote is 12, which must never be listed: Forget would unpair it. */
    static boolean isPadClass(int deviceClass) {
        int kind = deviceClass & 0x3C;
        return kind == 0x04 || kind == 0x08;
    }

    private static boolean isPad(BluetoothDevice d) {
        BluetoothClass c = d.getBluetoothClass();
        if (c != null && c.getMajorDeviceClass() == BluetoothClass.Device.Major.PERIPHERAL
                && isPadClass(c.getDeviceClass())) {
            return true;
        }
        String n = d.getName() == null ? "" : d.getName().toLowerCase(Locale.US);
        for (String p : PAD_NAMES) if (n.contains(p)) return true;
        return false;
    }

    @SuppressLint("MissingPermission")
    private List<BluetoothDevice> bondedPads() {
        List<BluetoothDevice> out = new ArrayList<>();
        if (bt == null || !hasBluetoothPermission()) return out;
        for (BluetoothDevice d : bt.getBondedDevices()) if (isPad(d)) out.add(d);
        return out;
    }

    private static InputDevice inputFor(String name) {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && name.equals(d.getName())
                    && (d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) {
                return d;
            }
        }
        return null;
    }

    private static String battery(InputDevice d) {
        if (Build.VERSION.SDK_INT < 31) return null;
        android.hardware.BatteryState b = d.getBatteryState();
        return b != null && b.isPresent() && !Float.isNaN(b.getCapacity()) ? Math.round(b.getCapacity() * 100) + "%" : null;
    }

    @SuppressLint("MissingPermission")
    private void pair(BluetoothDevice d) {
        stopScan();
        if (!d.createBond()) KynthosTasks.toast(this, "The TV would not pair with " + name(d));
        else KynthosTasks.toast(this, "Pairing " + name(d) + "…");
    }

    /** Buzzes the pad, where it can, so you know which one it is. */
    private void test(InputDevice d) {
        boolean buzzed = false;
        if (Build.VERSION.SDK_INT >= 31) {
            android.os.VibratorManager vm = d.getVibratorManager();
            if (vm.getVibratorIds().length > 0) {
                vm.vibrate(android.os.CombinedVibration.createParallel(
                        android.os.VibrationEffect.createOneShot(400, android.os.VibrationEffect.DEFAULT_AMPLITUDE)));
                buzzed = true;
            }
        }
        KynthosTasks.toast(this, buzzed ? d.getName() + " should buzz now" : d.getName() + " is connected; press any button");
    }

    private String forgetAsked;
    private long forgetAskedAt;

    /** Asks for a second press, then unpairs through Android's hidden removeBond, else opens the TV's Bluetooth settings. */
    private void forget(BluetoothDevice d) {
        long now = android.os.SystemClock.uptimeMillis();
        if (!d.getAddress().equals(forgetAsked) || now - forgetAskedAt > 5000) {
            forgetAsked = d.getAddress();
            forgetAskedAt = now;
            KynthosTasks.toast(this, "Press Forget again to unpair " + name(d));
            return;
        }
        forgetAsked = null;
        try {
            Object ok = d.getClass().getMethod("removeBond").invoke(d);
            if (Boolean.TRUE.equals(ok)) {
                KynthosTasks.toast(this, "Forgot " + name(d));
                renderRight();
                return;
            }
        } catch (ReflectiveOperationException | SecurityException ignored) {
            // Not allowed on this TV; the settings page can do it.
        }
        QuickPanelActions.openBluetooth(this);
    }
}
