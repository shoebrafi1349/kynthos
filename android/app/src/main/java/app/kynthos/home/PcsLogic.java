package app.kynthos.home;

import com.google.gson.JsonObject;

/**
 * Pure decisions and copy for multi-PC UI (Play tab PC chip, Your PCs sheet, Settings, and laptop detection).
 * Kept free of Android UI types so it is unit tested.
 */
final class PcsLogic {
    private PcsLogic() {}

    /** Play tab PC chip is shown only when 2 or more PCs are paired. */
    static boolean shouldShowPlayChip(int pcCount) {
        return pcCount >= 2;
    }

    /** Short count summary for Settings ("none", "1 PC", "2 PCs"). */
    static String pcsSummary(int pcCount) {
        if (pcCount <= 0) return "none";
        if (pcCount == 1) return "1 PC";
        return pcCount + " PCs";
    }

    /** Plain state word for a PC from its Play-tab status. */
    static String stateWord(LaptopStatus.State state) {
        if (state == null) return "";
        switch (state) {
            case READY:
            case PLAYING_HERE:
            case ON_TV:
                return "Ready";
            case ASLEEP:
                return "Asleep";
            case WAKING:
                return "Waking";
            case HOST_STUCK:
                return "Host stuck";
            case OTHER_DEVICE:
                return "In use";
            case OFF:
            default:
                return "Can't reach";
        }
    }

    /** State word from a direct /status probe of a PC. */
    static String probeStateWord(boolean answered, boolean hostAnswering, boolean asleep) {
        if (answered) return hostAnswering ? "Ready" : "Host stuck";
        return asleep ? "Asleep" : "Can't reach";
    }

    /** Dot tone from a direct /status probe of a PC. */
    static LaptopStatus.Tone probeTone(boolean answered, boolean hostAnswering, boolean asleep) {
        if (answered) return hostAnswering ? LaptopStatus.Tone.OK : LaptopStatus.Tone.WARN;
        return asleep ? LaptopStatus.Tone.WARN : LaptopStatus.Tone.BAD;
    }

    /**
     * Status line inside the "Your PCs" sheet: "<stateWord> · <n> games" for any PC that is Ready and whose
     * library is known, otherwise just the state word (no count when unknown). {@code inUse} no longer matters.
     */
    static String sheetStatusLine(String stateWord, boolean inUse, boolean libraryKnown, int gameCount) {
        String word = stateWord == null ? "" : stateWord;
        if (libraryKnown && gameCount >= 0 && "Ready".equals(word)) {
            return word + " · " + gameCount + (gameCount == 1 ? " game" : " games");
        }
        return word;
    }

    /** True when {@code /pc/info} carried any battery field at all. */
    static boolean hasBatteryField(KynthosApi.PcInfo info) {
        if (info == null) return false;
        return info.has_battery != null || info.hasBattery != null
                || (info.battery != null && !info.battery.isJsonNull());
    }

    /** True when {@code /pc/info} says the PC has a battery (i.e. is a laptop). */
    static boolean hasBattery(KynthosApi.PcInfo info) {
        if (info == null) return false;
        if (Boolean.TRUE.equals(info.has_battery) || Boolean.TRUE.equals(info.hasBattery)) return true;
        if (info.battery != null && !info.battery.isJsonNull()) {
            if (info.battery.isJsonPrimitive() && info.battery.getAsJsonPrimitive().isBoolean()) {
                return info.battery.getAsBoolean();
            }
            if (info.battery.isJsonObject()) {
                JsonObject obj = info.battery.getAsJsonObject();
                if (obj.has("has_battery") && obj.get("has_battery").isJsonPrimitive()
                        && obj.get("has_battery").getAsJsonPrimitive().isBoolean()) {
                    return obj.get("has_battery").getAsBoolean();
                }
                if (obj.has("present") && obj.get("present").isJsonPrimitive()
                        && obj.get("present").getAsJsonPrimitive().isBoolean()) {
                    return obj.get("present").getAsBoolean();
                }
            }
        }
        return false;
    }

    /** True when {@code /pc/power} says the PC has a battery. */
    static boolean hasBattery(KynthosApi.Power power) {
        return power != null && power.has_battery;
    }

    static String forgetTitle(String pcName) {
        return "Forget " + pcName + "?";
    }

    static String forgetMessage() {
        return "You'll need to pair it again.";
    }

    static String nowUsingMessage(String pcName) {
        return "Now using " + pcName;
    }

    static String addedMessage(String pcName) {
        return pcName + " added";
    }
}
