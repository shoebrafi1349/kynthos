package app.kynthos.home;

import android.view.KeyEvent;

import java.util.List;

/**
 * What the Only TV screens need from the TV: its state, remote keys, its apps. Nothing in the app
 * speaks to the TV yet, so {@link TvRemotes#get} hands out a stand-in that says "not set up".
 * When the real link exists (the TV's own remote service, or a relay on the PC), implement this
 * interface and return it from TvRemotes; no screen changes.
 *
 * Every callback runs on the main thread. On a problem {@code result} is null and {@code problem}
 * holds a plain sentence for the person.
 */
interface TvRemote {
    /** The keys the remote sends, as Android key codes. */
    enum Key {
        UP(KeyEvent.KEYCODE_DPAD_UP), DOWN(KeyEvent.KEYCODE_DPAD_DOWN), LEFT(KeyEvent.KEYCODE_DPAD_LEFT),
        RIGHT(KeyEvent.KEYCODE_DPAD_RIGHT), OK(KeyEvent.KEYCODE_DPAD_CENTER), BACK(KeyEvent.KEYCODE_BACK),
        HOME(KeyEvent.KEYCODE_HOME), MUTE(KeyEvent.KEYCODE_VOLUME_MUTE), VOLUME_UP(KeyEvent.KEYCODE_VOLUME_UP),
        VOLUME_DOWN(KeyEvent.KEYCODE_VOLUME_DOWN), POWER(KeyEvent.KEYCODE_SLEEP),
        PLAY_PAUSE(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), PREVIOUS(KeyEvent.KEYCODE_MEDIA_PREVIOUS),
        NEXT(KeyEvent.KEYCODE_MEDIA_NEXT),
        /** The remote's gear key: opens the Kynthos quick panel on the TV (QuickPanelLogic.isQuickKey takes 176). */
        QUICK(KeyEvent.KEYCODE_SETTINGS);

        final int keyCode;

        Key(int keyCode) {
            this.keyCode = keyCode;
        }
    }

    enum State { ON, OFF, UNREACHABLE, UNKNOWN }

    /** The TV card on her home screen. */
    final class Status {
        final String name;
        final State state;
        /** The TV's volume as {level, max}, or null when it has not said. */
        final int[] volume;
        /** What is playing on the TV (its Family home player), "" when nothing is. */
        final String title;
        final String artist;

        Status(String name, State state) {
            this(name, state, null, "", "");
        }

        Status(String name, State state, int[] volume, String title, String artist) {
            this.name = name;
            this.state = state;
            this.volume = volume;
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
        }

        Status withNow(int[] volume, String title, String artist) {
            return new Status(name, state, volume == null ? this.volume : volume,
                    title == null || title.isEmpty() ? this.title : title,
                    title == null || title.isEmpty() ? this.artist : artist);
        }
    }

    /** An app installed on the TV. */
    final class TvApp {
        final String id;
        final String label;

        TvApp(String id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    interface Done<T> {
        void done(T result, String problem);
    }

    void status(Done<Status> done);

    void sendKey(Key key, Done<Boolean> done);

    /** Holds a key down or lets it go (a real long press). A link that cannot sends a plain press when it goes down. */
    default void holdKey(Key key, boolean down, Done<Boolean> done) {
        if (down) sendKey(key, done);
        else if (done != null) done.done(Boolean.TRUE, null);
    }

    void listApps(Done<List<TvApp>> done);

    void openApp(TvApp app, Done<Boolean> done);

    /**
     * What the TV says about itself (its volume and the track on its Family home player), as a
     * Status; null when it has not said. The default has nothing to add.
     */
    default void extras(Done<Status> done) {
        if (done != null) done.done(null, null);
    }

    /** The TV's last reported volume as {level, max}, or null when it has not said. */
    default int[] volume() {
        return null;
    }

    /** Whether the TV said its sound is off. */
    default boolean muted() {
        return false;
    }

    /** What text field the TV has open, or null when none is open. */
    default void currentTextField(Done<String> done) {
        if (done != null) done.done(null, null);
    }
}
