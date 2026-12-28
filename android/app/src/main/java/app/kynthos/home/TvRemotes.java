package app.kynthos.home;

import android.content.Context;

/**
 * Where the Only TV screens get their {@link TvRemote}: the phone talks to the Sharp Google TV
 * directly ({@link GoogleRemote}). Until the phone has been paired with the TV every call
 * answers "not set up" in plain words, and the TV card offers the set up screen.
 */
final class TvRemotes {
    static final String NOT_SET_UP = "The TV remote is not set up yet.";
    static final String TV_NAME = "Living room TV";

    private TvRemotes() {}

    /** The TV's own remote protocol, with the PC's copy of the TV's live state (volume, track) in front of it. */
    static TvRemote get(Context c) {
        return new PcStateRemote(c, new GoogleRemote(c));
    }
}
