package app.kynthos.home;

import android.app.Activity;

/**
 * Probes one paired PC's live status and battery/laptop flag off the UI thread.
 */
final class PcProbe {
    interface Listener {
        void onResult(String stateWord, LaptopStatus.Tone tone);
    }

    /** Called later with the number of games on a PC that answered and has its host running. */
    interface CountListener {
        void onCount(int games);
    }

    private PcProbe() {}

    static void check(Activity a, String pcId, Listener listener) {
        check(a, pcId, listener, null);
    }

    static void check(Activity a, String pcId, Listener listener, CountListener counts) {
        KynthosConfig cfg = KynthosConfig.loadForPc(a, pcId);
        if (cfg == null) {
            listener.onResult(PcsLogic.probeStateWord(false, false, false), LaptopStatus.Tone.BAD);
            return;
        }
        new Thread(() -> {
            boolean answered = false;
            boolean hostAnswering = false;
            try {
                KynthosApi quick = KynthosApi.quickForPc(a, pcId, cfg);
                KynthosApi.Status st = quick.status();
                if (st != null) {
                    answered = true;
                    hostAnswering = st.apollo_reachable;
                    KynthosPcs.Pc known = KynthosPcs.find(a, pcId);
                    if (known != null && !known.laptop) {
                        try {
                            KynthosApi.PcInfo info = quick.pcInfo();
                            if (PcsLogic.hasBattery(info)) {
                                KynthosPcs.setLaptop(a, pcId, true);
                            } else if (!PcsLogic.hasBatteryField(info) && PcsLogic.hasBattery(quick.power())) {
                                KynthosPcs.setLaptop(a, pcId, true);
                            }
                        } catch (Exception ignored) {
                            // Older PC app or unreachable /pc/info.
                        }
                    }
                }
            } catch (Exception ignored) {
                // Unreachable or sleeping.
            }
            boolean asleep = !answered && KynthosWake.asleepFor(a, pcId, cfg);
            String word = PcsLogic.probeStateWord(answered, hostAnswering, asleep);
            LaptopStatus.Tone tone = PcsLogic.probeTone(answered, hostAnswering, asleep);
            a.runOnUiThread(() -> {
                if (!a.isFinishing() && !a.isDestroyed()) {
                    listener.onResult(word, tone);
                }
            });
            if (counts != null && answered && hostAnswering) {
                try {
                    int n = KynthosApi.quickForPc(a, pcId, cfg).optional().library().size();
                    a.runOnUiThread(() -> {
                        if (!a.isFinishing() && !a.isDestroyed()) counts.onCount(n);
                    });
                } catch (Exception ignored) {
                    // No count shown when the game list does not load.
                }
            }
        }, "kynthos-pc-probe").start();
    }
}
