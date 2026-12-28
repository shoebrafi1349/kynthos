package app.kynthos.home;

/**
 * What the calm "Your PC is not answering" page (round 16, 3b) shows: which cause it is, whether
 * Wake my PC is offered, and which button takes the focus. Pure, so it is unit tested; the view is
 * {@link PcOffView}.
 */
final class PcOffState {
    /** ASLEEP: the PC cannot be reached but a wake is possible. TAILSCALE_OFF keeps its own panel. */
    enum Cause { TAILSCALE_OFF, ASLEEP, NOT_ANSWERING }

    enum Focus { WAKE, TRY_AGAIN }

    static final String TITLE = "Your PC is not answering";
    static final String BODY = "It may be asleep, off, or not on this network. Kynthos will keep checking.";
    /** The page asks the PC again on its own this often. */
    static final long RECHECK_MS = 20_000;

    final Cause cause;
    final boolean showWake;
    final Focus focusStart;

    private PcOffState(Cause cause, boolean showWake) {
        this.cause = cause;
        this.showWake = showWake;
        this.focusStart = showWake ? Focus.WAKE : Focus.TRY_AGAIN;
    }

    /** True for an address on Tailscale's range (100.64.0.0/10, the same rule as {@link KynthosAddress#isAwayNetwork}). */
    static boolean isTailscaleAddress(String host) {
        return host != null && KynthosAddress.isAwayNetwork(host.trim());
    }

    /** True when the two states show different words or buttons, so the page must be rebuilt. */
    boolean differsFrom(PcOffState other) {
        return other == null || cause != other.cause || showWake != other.showWake;
    }

    /**
     * @param vpnUp         Tailscale's VPN is up on this device (see {@link Tailscale#up})
     * @param savedHost     the PC address Kynthos has saved
     * @param canWake       a MAC is saved, so a wake packet can be built
     * @param onHomeNetwork the TV is on Wi-Fi or Ethernet (a wake packet goes nowhere otherwise)
     */
    static PcOffState decide(boolean vpnUp, String savedHost, boolean canWake, boolean onHomeNetwork) {
        if (!vpnUp && isTailscaleAddress(savedHost)) return new PcOffState(Cause.TAILSCALE_OFF, false);
        boolean wake = canWake && onHomeNetwork;
        return new PcOffState(wake ? Cause.ASLEEP : Cause.NOT_ANSWERING, wake);
    }

    /** Left or Right between Wake my PC and Try again; with only one button the focus stays. */
    static Focus move(Focus now, boolean right, boolean showWake) {
        if (!showWake) return Focus.TRY_AGAIN;
        return right ? Focus.TRY_AGAIN : Focus.WAKE;
    }
}
