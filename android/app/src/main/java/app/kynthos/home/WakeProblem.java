package app.kynthos.home;

/** The problem cards of Wake and unlock: what happened, and what to do about it. Pure words. */
final class WakeProblem {
    enum Fix { NONE, SETUP_PAGE, FINGERPRINT_SETTINGS, TAILSCALE, TRY_AGAIN, CHECK }

    final String title;
    final String text;
    final String[] steps;
    final Fix fix;
    final String button;

    private WakeProblem(String title, String text, Fix fix, String button, String... steps) {
        this.title = title;
        this.text = text;
        this.fix = fix;
        this.button = button;
        this.steps = steps;
    }

    static WakeProblem didNotWake(String pc) {
        return new WakeProblem("PC did not wake", pc + " did not answer the wake signal. Wake-on-LAN may be turned off in "
                + "Windows or BIOS, or the cable is unplugged.", Fix.SETUP_PAGE, "Wake from sleep help");
    }

    static WakeProblem cannotWake(String pc) {
        return new WakeProblem("PC did not wake", pc + " says it cannot be woken from the phone. Turn on Wake-on-LAN, or keep it awake.",
                Fix.SETUP_PAGE, "Wake from sleep help");
    }

    static WakeProblem noAddress(String pc) {
        return new WakeProblem("This phone cannot wake " + pc + " yet", "It has not learned how to reach the PC while it sleeps. Switch the PC on, "
                + "open Kynthos here once, and it works from then on.", Fix.NONE, null);
    }

    static WakeProblem notSetUp(String pc) {
        return new WakeProblem("Unlock is not set up on this PC", "Wake and unlock is off by default. Turn it on once on " + pc
                + " so Windows keeps your password safe.", Fix.NONE, null,
                "Open Kynthos on " + pc + ".", "Choose Setup and health, then Wake and unlock.", "Press Turn on.");
    }

    /** @param number the check number, or "" */
    static WakeProblem notAllowed(String pc, String number) {
        return new WakeProblem("This phone is not allowed to unlock", "This phone is switched off in the PC phone list. Turn it on in Kynthos on "
                + pc + ", under Setup and health, Wake and unlock." + compare(number), Fix.TRY_AGAIN, "Try again");
    }

    static WakeProblem newKey(String pc, String number) {
        return new WakeProblem("The fingerprints on this phone changed", "So the PC does not trust this phone until you allow it again. In Kynthos on "
                + pc + ", open Setup and health, Wake and unlock, and turn this phone on." + compare(number), Fix.TRY_AGAIN, "Try again");
    }

    private static String compare(String number) {
        return number.isEmpty() ? "" : " First check that the PC shows this number: " + number + ".";
    }

    static WakeProblem stopped(String pc) {
        return new WakeProblem("Unlocking from this phone was turned off", "There were too many wrong tries. If that was you, turn this phone on again in Kynthos on "
                + pc + ", under Setup and health, Wake and unlock.", Fix.TRY_AGAIN, "Try again");
    }

    static WakeProblem newPassword(String pc) {
        return new WakeProblem("The Windows password changed", "Enter the new one once in Kynthos on " + pc
                + ", under Setup and health, Wake and unlock.", Fix.TRY_AGAIN, "Try again");
    }

    static WakeProblem noFingerprint() {
        return new WakeProblem("No fingerprint on this phone", "Unlocking needs your fingerprint every time. Add one in Android settings, then try again.",
                Fix.FINGERPRINT_SETTINGS, "Open Android settings");
    }

    static WakeProblem noBiometrics() {
        return new WakeProblem("This phone cannot unlock the PC", "Unlocking needs Android 11 or newer and a fingerprint reader. Wake only still works.",
                Fix.NONE, null);
    }

    static WakeProblem expired(String text) {
        return new WakeProblem("Pass expired: PC stayed locked", text.isEmpty() ? "It took longer than 2 minutes." : text, Fix.TRY_AGAIN, "Try again");
    }

    static WakeProblem failed(String text) {
        return new WakeProblem("The PC stayed locked", text.isEmpty() ? "Try again, or unlock it on the PC." : text, Fix.TRY_AGAIN, "Try again");
    }

    static WakeProblem away(String pc) {
        return new WakeProblem("Can't reach the PC from here", "You are away from your home Wi-Fi. Kynthos uses Tailscale to build a private, encrypted link back to "
                + pc + ".", Fix.TAILSCALE, "Check",
                "Install Tailscale on this phone and on the PC, and sign in to both with the same account.",
                "Turn Tailscale on here. A sleeping PC can only be woken from away when the wake helper at home is set up.");
    }

    /** The card for how a run ended, or null when nothing is wrong. */
    static WakeProblem of(WakeRun.Result r, String pc, String number) {
        switch (r.end) {
            case NO_WAKE: return didNotWake(pc);
            case NOT_SET_UP: return notSetUp(pc);
            case NEW_PASSWORD: return newPassword(pc);
            case NOT_ALLOWED: return notAllowed(pc, number);
            case NEW_KEY: return newKey(pc, number);
            case STOPPED: return stopped(pc);
            case EXPIRED: return expired(r.message);
            case NO_FINGERPRINT: return noFingerprint();
            case NO_BIOMETRICS: return noBiometrics();
            case FAILED: return failed(r.message);
            default: return null;
        }
    }
}
