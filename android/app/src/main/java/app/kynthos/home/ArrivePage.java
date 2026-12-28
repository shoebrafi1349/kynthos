package app.kynthos.home;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The "When I get home" page: on or off, the days, the latest time and the home Wi-Fi. */
final class ArrivePage {
    private static final int ASK_LOCATION = 98;
    private static final int[] QUICK = {21 * 60 + 30, 22 * 60, 23 * 60, 23 * 60 + 45};

    private ArrivePage() {}

    static void fill(WakeUnlockActivity a, LinearLayout body, Runnable redraw) {
        KynthosArrive.Rules r = KynthosArrive.rules(a);
        nameNetwork(a);

        LinearLayout top = a.card();
        SetBlocks.toggleRow(a, top, "Wake the PC when I get home", r.on, on -> {
            if (on && !KynthosArrive.hasNetwork(a) && !useThisWifi(a)) {
                KynthosBlocks.toast(a, "Join your home Wi-Fi first, then turn this on", NoticeLogic.Kind.ERROR, null, null);
                redraw.run();
                return;
            }
            r.on = on;
            KynthosArrive.save(a, r);
            if (on) askForNotices(a);
            redraw.run();
        });
        top.addView(SubPage.para(a, "When this phone joins your home Wi-Fi, Kynthos wakes the PC and tells you. It stays locked until you confirm "
                + "your fingerprint."), SubPage.top(a, 1));
        body.addView(top, KynthosUi.matchWidth());

        body.addView(KynthosBlocks.section(a, "Active days", null, null));
        LinearLayout days = KynthosUi.row(a);
        for (int i = 0; i < KynthosArrive.DAYS.length; i++) {
            final int bit = 1 << i;
            boolean on = (r.days & bit) != 0;
            TextView chip = KynthosBlocks.text(a, KynthosArrive.DAYS[i], 3.2f, on ? KynthosUi.TEXT : KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, KynthosBlocks.cqw(a, 2.6f), 0, KynthosBlocks.cqw(a, 2.6f));
            chip.setBackground(KynthosBlocks.shape(on ? KynthosUi.ACCENT_DIM : KynthosBlocks.GLASS, on ? KynthosUi.ACCENT : KynthosBlocks.LINE, 3, a));
            chip.setContentDescription(KynthosArrive.DAYS[i] + (on ? ", on" : ", off"));
            KynthosViews.focusable(chip);
            chip.setOnClickListener(v -> {
                r.days ^= bit;
                KynthosArrive.save(a, r);
                redraw.run();
            });
            LinearLayout.LayoutParams lp = KynthosUi.grow();
            if (i > 0) lp.setMarginStart(KynthosBlocks.cqw(a, 1.4f));
            days.addView(chip, lp);
        }
        body.addView(days, KynthosUi.matchWidth());

        LinearLayout rows = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, rows, "Not after", "Nothing is woken at night, before 05:00", KynthosBlocks.value(a, KynthosArrive.clock(r.until) + " ›"))
                .setOnClickListener(v -> openUntil(a, r, redraw));
        SetBlocks.toggleRow(a, rows, "Show the Wi-Fi's name", KynthosArrive.showsName(a) && mayReadName(a), on -> {
            KynthosArrive.setShowsName(a, on);
            if (on && !mayReadName(a)) {
                a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, ASK_LOCATION);
            } else {
                redraw.run();
            }
        });
        body.addView(rows, SubPage.top(a, 4));
        body.addView(SubPage.para(a, "Android asks for location permission so apps can read the Wi-Fi name. Kynthos only checks the network name, "
                + "never your location. Without it everything here still works: Kynthos knows your home network by its router."), SubPage.top(a, 2));

        LinearLayout net = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, net, "Pick your home network", homeLine(a), KynthosBlocks.value(a, "›")).setOnClickListener(v -> openNetwork(a, redraw));
        body.addView(net, SubPage.top(a, 4));
    }

    private static String homeLine(Context c) {
        if (!KynthosArrive.hasNetwork(c)) return "Not picked yet";
        String name = KynthosArrive.wifiName(c);
        String shown = name.isEmpty() ? "Your saved Wi-Fi" : name;
        return KynthosArrive.atHome(c) ? shown + ", connected now" : shown;
    }

    private static void openUntil(WakeUnlockActivity a, KynthosArrive.Rules r, Runnable redraw) {
        LinearLayout sheet = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(a, sheet);
        SetBlocks.sheetTitle(a, sheet, "Not after");
        sheet.addView(SubPage.para(a, "Do not wake " + ArriveJob.pcName(a) + " automatically after this time."));
        TextView time = KynthosBlocks.text(a, KynthosArrive.clock(r.until), 11f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        time.setGravity(Gravity.CENTER);
        sheet.addView(time, SubPage.top(a, 3));
        sheet.addView(SubPage.split(a, move(a, "- 1 hour", -60, r, time), move(a, "+ 1 hour", 60, r, time)), SubPage.top(a, 3));
        sheet.addView(SubPage.split(a, move(a, "- 15 min", -15, r, time), move(a, "+ 15 min", 15, r, time)), SubPage.top(a, 2));
        LinearLayout quick = KynthosUi.row(a);
        for (int minute : QUICK) {
            TextView b = KynthosBlocks.button(a, KynthosArrive.clock(minute), false);
            b.setOnClickListener(v -> {
                r.until = minute;
                time.setText(KynthosArrive.clock(minute));
            });
            LinearLayout.LayoutParams lp = KynthosUi.grow();
            if (minute != QUICK[0]) lp.setMarginStart(KynthosBlocks.cqw(a, 2));
            quick.addView(b, lp);
        }
        sheet.addView(quick, SubPage.top(a, 2));
        TextView done = KynthosBlocks.button(a, "Done", true);
        done.setOnClickListener(v -> d.dismiss());
        sheet.addView(done, SubPage.top(a, 4));
        d.setOnDismissListener(x -> {
            KynthosArrive.save(a, r);
            redraw.run();
        });
        d.show();
    }

    private static View move(Activity a, String label, int by, KynthosArrive.Rules r, TextView time) {
        TextView b = KynthosBlocks.button(a, label, false);
        b.setOnClickListener(v -> {
            r.until = KynthosArrive.moveUntil(r.until, by);
            time.setText(KynthosArrive.clock(r.until));
        });
        return b;
    }

    private static void openNetwork(WakeUnlockActivity a, Runnable redraw) {
        LinearLayout sheet = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(a, sheet);
        SetBlocks.sheetTitle(a, sheet, "Pick your home network");
        sheet.addView(SubPage.para(a, "Used if Android cannot read the Wi-Fi name automatically. Stand at home, join your Wi-Fi, then choose Use."));
        LinearLayout rows = KynthosBlocks.rows(a);
        if (KynthosArrive.hasNetwork(a)) {
            String name = KynthosArrive.wifiName(a);
            KynthosBlocks.row(a, rows, name.isEmpty() ? "Your saved Wi-Fi" : name, null, KynthosBlocks.value(a, "Selected"));
        }
        if (!KynthosArrive.atHome(a)) {
            boolean onWifi = !KynthosArrive.currentNetwork(a).isEmpty();
            String name = readName(a);
            LinearLayout row = KynthosBlocks.row(a, rows, !onWifi ? "This phone is not on Wi-Fi" : name.isEmpty() ? "The Wi-Fi this phone is on now" : name,
                    null, onWifi ? KynthosBlocks.value(a, "Use") : null);
            if (onWifi) {
                row.setOnClickListener(v -> {
                    useThisWifi(a);
                    ArriveJob.apply(a);
                    d.dismiss();
                    redraw.run();
                });
            }
        }
        sheet.addView(rows, SubPage.top(a, 3));
        d.show();
    }

    private static boolean useThisWifi(Context c) {
        String network = KynthosArrive.currentNetwork(c);
        if (network.isEmpty()) return false;
        KynthosArrive.setHome(c, network, readName(c));
        return true;
    }

    /** Fills in the home Wi-Fi's name once it may be read. */
    private static void nameNetwork(Context c) {
        if (!KynthosArrive.atHome(c)) return;
        String name = readName(c);
        if (!name.isEmpty() && !name.equals(KynthosArrive.wifiName(c))) KynthosArrive.rename(c, name);
    }

    static void permissionAnswered(WakeUnlockActivity a) {
        if (mayReadName(a) || !KynthosArrive.showsName(a)) return;
        KynthosArrive.setShowsName(a, false);
        KynthosBlocks.toast(a, "That is fine. Kynthos knows your home network by its router.");
    }

    private static boolean mayReadName(Context c) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                || c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** The name of the Wi-Fi the phone is on, or "" when Android does not tell. */
    @SuppressWarnings("deprecation") // the newer way needs a listener for the same answer
    private static String readName(Context c) {
        if (!KynthosArrive.showsName(c) || !mayReadName(c)) return "";
        WifiManager wifi = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
        String name = info == null || info.getSSID() == null ? "" : info.getSSID();
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) return name.substring(1, name.length() - 1);
        return ""; // "<unknown ssid>": location is switched off in Android
    }

    /** The wake is told with a notification, so ask for that once it is turned on. */
    private static void askForNotices(Activity a) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ASK_LOCATION + 1);
        }
    }
}
