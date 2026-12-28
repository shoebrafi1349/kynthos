package app.kynthos.home;

import android.content.Context;
import android.view.Display;
import android.view.WindowManager;

import java.util.List;

/**
 * Whether the phone is on the PC's own hotspot, and whether its screen can show 1440p at 120 Hz. Both decide if
 * Auto may offer 1440p 120 fps (StreamPlan). The rules are pure so they are unit tested.
 */
final class Hotspot {
    /** A 120 Hz panel reports 120 (some report 119.88 or 120.0x). */
    private static final float MIN_HZ = 119f;
    /** The short edge that counts as 1440p. */
    static final int QHD_SHORT_EDGE = 1440;

    /** The key this connection's own quality is kept under, next to home, away and mobile. */
    static final String KEY = "hotspot";

    private Hotspot() {}

    /** True when one of the phone's networks holds the address of a hotspot endpoint of the PC. */
    static boolean onHotspot(List<Endpoint> eps, List<HomeRoute.Link> links) {
        if (eps == null || links == null) return false;
        for (Endpoint e : eps) {
            if (!Endpoint.HOTSPOT.equals(e.role)) continue;
            for (HomeRoute.Link l : links) {
                if (e.containsDevice(l.ip)) return true;
            }
        }
        return false;
    }

    /** One display mode: its size and refresh rate. */
    static final class Mode {
        final int width;
        final int height;
        final float hz;

        Mode(int width, int height, float hz) {
            this.width = width;
            this.height = height;
            this.hz = hz;
        }
    }

    /** True when some mode is 120 Hz at a short edge of 1440 or more. */
    static boolean supports120At1440(List<Mode> modes) {
        if (modes == null) return false;
        for (Mode m : modes) {
            if (Math.min(m.width, m.height) >= QHD_SHORT_EDGE && m.hz >= MIN_HZ) return true;
        }
        return false;
    }

    /** True when 1440p 120 fps may be offered: on the PC hotspot, with a screen that can show it. */
    static boolean offers120(boolean onHotspot, boolean screen120At1440) {
        return onHotspot && screen120At1440;
    }

    // ---- On the phone ----

    /** The phone is on the in-use PC's hotspot right now. */
    static boolean onPcHotspot(Context c) {
        String pc = KynthosPcs.inUseId(c);
        if (pc == null) return false;
        return onHotspot(EndpointStore.load(c, pc), HomeRoute.deviceLinks(c));
    }

    /** The phone's panel has a 120 Hz mode at 1440p (the S24 Ultra does). */
    static boolean screenSupports120At1440(Context c) {
        WindowManager wm = c.getSystemService(WindowManager.class);
        if (wm == null) return false;
        Display.Mode[] modes = wm.getDefaultDisplay().getSupportedModes();
        java.util.List<Mode> out = new java.util.ArrayList<>();
        for (Display.Mode m : modes) out.add(new Mode(m.getPhysicalWidth(), m.getPhysicalHeight(), m.getRefreshRate()));
        return supports120At1440(out);
    }

    /** True when Auto may use 1440p 120 fps as its top step on this phone now. */
    static boolean offers120(Context c) {
        if (KynthosTv.isTv(c)) return false;
        return offers120(onPcHotspot(c), screenSupports120At1440(c));
    }
}
