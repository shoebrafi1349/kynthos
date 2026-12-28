package app.kynthos.home;

/**
 * What the TV tab's "On the TV now" card says and draws for the state the TV reported (round 68): the Family home,
 * the screensaver, an app, an HDMI input, or the TV off. Pure (no Android classes), so it is unit tested.
 */
final class TvNowLogic {
    enum Kind { HOME, SAVER, APP, HDMI, OFF }

    /** One state of the card: which mini screen to draw and the words beside it. */
    static final class Card {
        final Kind kind;
        final String title;
        /** The line under the title; "" for none (the Family home shows the playing track there instead). */
        final String sub;
        /** The mono tag on the mini screen ("SCREENSAVER", "HDMI 1"), or "". */
        final String tag;
        /** True for the amber "idle" dot and "On the TV now · idle" wording. */
        final boolean idle;
        /** True when the three media keys show. */
        final boolean media;

        Card(Kind kind, String title, String sub, String tag, boolean idle, boolean media) {
            this.kind = kind;
            this.title = title;
            this.sub = sub;
            this.tag = tag;
            this.idle = idle;
            this.media = media;
        }

        /** The same picture and words (so the mini screen need not be built again). */
        boolean sameLook(Card o) {
            return o != null && kind == o.kind && title.equals(o.title) && tag.equals(o.tag);
        }
    }

    static final String HOME_NAME = "Family home";
    static final String TV_OFF = "TV is off";

    private TvNowLogic() {}

    /**
     * The card for a TV state.
     *
     * @param tvOn      false when the TV is off or cannot be reached
     * @param screen    what the TV shows ({@link StudioLogic#screenName}): "Family home", "Screensaver", an app's name
     * @param hdmiLabel "HDMI 1" or "HDMI 2" while the TV is on an HDMI input, null while it is on Kynthos
     * @param hdmi1Name HDMI 1's own name, or "" (also "HDMI 1")
     */
    static Card card(boolean tvOn, String screen, String hdmiLabel, String hdmi1Name) {
        if (!tvOn) return new Card(Kind.OFF, TV_OFF, "switches wait until it is on", "", false, false);
        if (hdmiLabel != null) {
            String named = TvInputLogic.HDMI1_PLAIN.equals(hdmiLabel) ? TvInputLogic.cleanName(hdmi1Name) : "";
            String sub = named.isEmpty() ? "HDMI input" : named + " · HDMI input";
            return new Card(Kind.HDMI, hdmiLabel, sub, hdmiLabel, false, false);
        }
        String name = screen == null ? "" : screen;
        if (name.isEmpty() || HOME_NAME.equals(name)) return new Card(Kind.HOME, HOME_NAME, "", "", false, true);
        if (TvStateSync.SCREENSAVER.equals(name)) {
            return new Card(Kind.SAVER, "Screensaver", "the wall is up · any key on the remote wakes it",
                    "SCREENSAVER", true, true);
        }
        return new Card(Kind.APP, name, "an app on the TV", "", false, true);
    }

    /**
     * "HDMI 1" / "HDMI 2" (the input's label) while the TV is on an HDMI input, null while it is on Kynthos.
     * {@code overrideId} is the input a press just asked for and the TV has not confirmed, or null.
     */
    static String hdmiLabel(StudioSnapshot s, String overrideId) {
        java.util.List<StudioLogic.InputButton> buttons = StudioLogic.inputButtons(s);
        if (overrideId != null) {
            if (TvInputLogic.TO_KYNTHOS.equals(overrideId)) return null;
            for (StudioLogic.InputButton b : buttons) if (b.id.equals(overrideId)) return b.label;
            return overrideId;
        }
        for (StudioLogic.InputButton b : buttons) {
            if (b.on && !TvInputLogic.TO_KYNTHOS.equals(b.id)) return b.label;
        }
        if (!s.inputId.isEmpty() && !TvInputLogic.TO_KYNTHOS.equals(s.inputId)) {
            return s.inputIsHdmi1 ? TvInputLogic.HDMI1_PLAIN : s.inputLabel.isEmpty() ? s.inputId : s.inputLabel;
        }
        return null;
    }

    /** The first letter of an app's name for the tile shown until its icon arrives; "?" for an empty name. */
    static String initial(String name) {
        if (name == null) return "?";
        String n = name.trim();
        if (n.isEmpty()) return "?";
        return new String(Character.toChars(Character.toUpperCase(n.codePointAt(0))));
    }

    /** The status line beside the dot while the TV is on. */
    static String onLine(Card c) {
        return c.idle ? "On the TV now · idle" : "On the TV now";
    }
}
