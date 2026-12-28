package app.kynthos.home;

/**
 * The drawing board's backdrop choice (round-22): a game's art behind the drawing on the TV, or none. The choice
 * is a game key, {@link #NONE} for a plain board, or null while the person has not chosen (the TV keeps its own
 * default). It travels in the data of a board.clear event as {"bg": "<choice>"}; the PC allows up to
 * {@link #MAX_KEY} characters. Pure, unit tested.
 */
final class DrawBackdrop {
    /** The choice that means "no picture behind the drawing". */
    static final String NONE = "none";
    /** The longest bg string the PC accepts. */
    static final int MAX_KEY = 200;

    private DrawBackdrop() {}

    /** The data of a board.clear event for this choice, or null when there is nothing to say (not chosen yet). */
    static String clearData(String choice) {
        if (choice == null) return null;
        String key = choice.isEmpty() || choice.length() > MAX_KEY ? NONE : choice;
        return "{\"bg\":\"" + escape(key) + "\"}";
    }

    /** What the button says: "Backdrop" until chosen, then "Backdrop: Elden Ring" or "Backdrop: none". */
    static String buttonLabel(String choice, String title) {
        if (choice == null) return "Backdrop";
        if (NONE.equals(choice)) return "Backdrop: none";
        return title == null || title.isEmpty() ? "Backdrop" : "Backdrop: " + title;
    }

    private static String escape(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.toString();
    }
}
