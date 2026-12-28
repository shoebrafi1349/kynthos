package app.kynthos.home;

/** The wording of the PC power notifications (round-17 frames 4a and 4b). */
final class PowerText {
    static final String ACTION_OPEN = "OPEN KYNTHOS";
    static final String ACTION_MUTE = "MUTE THIS GAME";

    static final class Message {
        final String title;
        final String text;

        Message(String title, String text) {
            this.title = title;
            this.text = text;
        }
    }

    private PowerText() {}

    /** Frame 4a. */
    static Message chargerLost(Integer percent) {
        String onBattery = percent == null ? "The laptop is on battery." : "The laptop is on battery at " + percent + "%.";
        return new Message("Your PC lost its charger", onBattery + " Plug it in to keep streaming at full speed.");
    }

    /** Frame 4b; the time sentence is left out when the PC has no estimate. */
    static Message batteryLow(Integer percent, Integer minutesLeft) {
        String title = percent == null ? "Laptop battery is low" : "Laptop battery at " + percent + "%";
        String left = minutesLeft == null ? "" : "About " + minutesLeft + " minutes left at this rate. ";
        return new Message(title, left + "Plug in, or switch on Travel mode on the PC.");
    }

    static Message forEvent(PowerWatch.Event event, Integer percent, Integer minutesLeft) {
        return event == PowerWatch.Event.CHARGER_LOST ? chargerLost(percent) : batteryLow(percent, minutesLeft);
    }
}
