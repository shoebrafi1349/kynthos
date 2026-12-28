package app.kynthos.home;

import java.util.Locale;

/**
 * Where a donation goes (round 135). The page is reached from Settings only; nothing in the app asks for money.
 * The UPI link carries no amount: people type it in their UPI app, which also shows who they are paying.
 */
final class Support {
    static final String UPI_ID = "rafi.2000@yescred";
    static final String UPI_LINK = "upi://pay?pa=" + UPI_ID + "&pn=Rafi&cu=INR";
    static final String GITHUB_LINK = "https://github.com/sponsors/shoebrafi1349";

    static final String FREE = "Kynthos is free, with no ads. A donation helps with its upkeep and unlocks nothing: everyone gets the same app.";
    static final String UPI_HOW = "You type the amount in your UPI app. It shows who you are paying before you confirm.";
    static final String GITHUB_HOW = "By card, once or every month. Needs a free GitHub account.";

    private Support() {}

    /**
     * Whether UPI comes first. The SIM's country decides; without a SIM (a tablet, a TV) the region setting or the
     * time zone does. It only changes the order: both ways are always shown.
     */
    static boolean inIndia(String simCountry, String regionCountry, String timeZone) {
        if (simCountry != null && !simCountry.trim().isEmpty()) return "in".equals(simCountry.trim().toLowerCase(Locale.US));
        return "IN".equalsIgnoreCase(regionCountry) || "Asia/Kolkata".equals(timeZone) || "Asia/Calcutta".equals(timeZone);
    }
}
