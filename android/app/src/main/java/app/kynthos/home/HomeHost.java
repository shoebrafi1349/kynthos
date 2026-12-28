package app.kynthos.home;

import android.app.Activity;
import android.view.View;
import android.widget.FrameLayout;

import java.util.List;

/**
 * What the two homes (FamilyHome, GamesHome) and the Tonight row need from the launcher activity,
 * so they stay in their own files and the activity does not grow. The activity implements it once.
 */
interface HomeHost {
    Activity activity();

    KynthosApi api();

    TvUi ui();

    /** The live Look (Comfort switches are read from it). */
    KynthosLook look();

    HomeViews views();

    LauncherStore store();

    TvKit kit();

    NowPlayingView nowPlaying();

    /** The launcher's root, where toasts go. */
    FrameLayout root();

    /** The games in the library, most recently played first, hidden ones and host tools already left out. */
    List<KynthosApi.LibraryEntry> games();

    KynthosApi.History history();

    /** The PC's name, or null when it has not answered yet. */
    String pcName();

    /** Whether the PC answered last time it was asked. */
    boolean pcOnline();

    void play(KynthosApi.LibraryEntry game);

    void openGamePage(KynthosApi.LibraryEntry game);

    /** Hold OK on a game: Play, Game details, quality, favorites, hide. */
    void openGameOptions(KynthosApi.LibraryEntry game);

    /** An app's card exactly as the Favorites row draws it (art, OK opens, hold OK options). */
    View appTile(String pkg);

    /** The same card as {@link #appTile(String)}, as an icon on its own colour when {@code icons} (a row's "Cards: Icon"). */
    default View appTile(String pkg, boolean icons) {
        return appTile(pkg);
    }

    /** Makes a card focusable with the launcher's focus look (slab or ring) and a grow of {@code grow}. */
    void styleFocus(View card, float grow);

    /** Draws the current home again (a background answer changed what it shows). */
    void redraw();

    /** A panel (row editor, app options, quick settings) is open over the home: it keeps the focus. */
    boolean panelOpen();

    /** The Windows Desktop tile's entry (round 64), or null while the host has no Windows Desktop: no tile then. */
    default KynthosApi.LibraryEntry desktopTile() {
        return null;
    }

    /** Hold OK on the Windows Desktop tile: sharper picture, quit the session. */
    default void openDesktopOptions() {
    }

    /** An app is being moved (hold OK, Move): Left and Right move it, OK finishes; the home leaves keys alone. */
    default boolean movingApp() {
        return false;
    }
}
