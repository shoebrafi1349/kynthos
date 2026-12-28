package app.kynthos.home;

/**
 * "This PC has a new security key": the PC we paired with (same pc id) now shows a different
 * certificate than the one this phone pinned. That happens when the PC app makes a new key, for
 * example after a reinstall. Nothing here trusts the new certificate: it only decides what to
 * tell the person, who then pairs again and confirms on the PC. No Android in here, so it is
 * unit tested.
 */
final class KeyChange {
    private KeyChange() {}

    /**
     * True when the PC at the address is the same PC (its id equals the paired id) but its certificate
     * is none of the ones this phone pinned. Any missing or malformed piece answers false, so an
     * unknown device or an unreadable answer never shows the "new key" page.
     */
    static boolean isNewKey(String pairedId, String pinnedFp, String pinnedLanFp, String seenId, String seenFp) {
        String paired = KynthosPcInfo.cleanId(pairedId);
        String seen = KynthosPcInfo.cleanId(seenId);
        if (paired == null || paired.isEmpty() || seen == null || !paired.equals(seen)) return false;
        String shown = KynthosPin.normalize(seenFp);
        if (shown.isEmpty()) return false;
        String pinned = KynthosPin.normalize(pinnedFp);
        String pinnedLan = KynthosPin.normalize(pinnedLanFp);
        if (pinned.isEmpty() && pinnedLan.isEmpty()) return false;
        return !shown.equals(pinned) && !shown.equals(pinnedLan);
    }

    /** The page title, with the PC's name ("Your PC" when it has none). */
    static String title(String pcName) {
        String name = pcName == null || pcName.trim().isEmpty() ? "Your PC" : pcName.trim();
        return name + " has a new security key";
    }

    static final String BODY = "Pair it again to keep using it. You will confirm on the PC.";
    static final String PAIR_AGAIN = "Pair again";
}
