package app.kynthos.home;

import android.app.Activity;

/**
 * What the Wall Studio's side panel needs from the screen that owns it (round 67): the layout and what the TV
 * shared, one way to change the layout (so Undo, the canvas and the live preview all follow), and the few things
 * that create something on the TV (a photo, a sketch, a note, a date) and place it when the TV has it.
 */
interface StudioHost {
    Activity activity();

    KynthosLayout layout();

    TvSettingsState state();

    StudioThumbs thumbs();

    /** The live values (song, PC status) the canvas draws; the panel uses them for its own words. */
    StudioLive live();

    /** A change from the panel: the old layout is kept for Undo, the canvas and the TV follow. */
    void edit(KynthosLayout next);

    default void edit(KynthosLayout.Widget w) {
        edit(layout().replace(w));
    }

    void select(String id);

    /** Draws the panel again (a pick changed what it shows). */
    void redrawPanel();

    /** The background's own photo ref and game key (they travel beside the layout). */
    String bgPhoto();

    String bgGame();

    void setBackground(String photoRef, String gameKey);

    /** "Add from this phone": the photo picker, the upload, then the new photo goes into the widget. */
    void addPhotoFor(String widgetId);

    /** "Draw a new one": Draw opens, and the sketch you send goes into the widget. */
    void drawSketchFor(String widgetId);

    /** "+ New note": pins it on the wall and points the widget at it. */
    void createNoteFor(String widgetId, String text);

    /** "Edit text": changes the note everywhere it shows. */
    void editNote(long id, String text);

    /** "+ New date": adds it to the wall; {@code pointAtIt} makes the widget show this date, not the next one. */
    void createDateFor(String widgetId, boolean pointAtIt, String title, int year, int month, int day);

    /** Deletes a note, a date or an album photo with an Undo in the notice (round 68); the TV hears it after 6 seconds. */
    void deleteNote(long id);

    void deleteDate(long id);

    void deletePhoto(String ref);

    /** Removes the widget with an Undo in the notice. */
    void remove(KynthosLayout.Widget w);

    void duplicate(KynthosLayout.Widget w);

    /** The notice bar of the Studio. */
    void notice(String text, NoticeLogic.Kind kind, String actionLabel, Runnable action);

    /** A TV-wide setting from the Look tab (the fonts pair): sent with an honest outcome, put back on failure. */
    void setTv(String key, String value);

    /** The text of a Text widget changed while typing: no history step per letter, the canvas and the TV follow. */
    void typed(String widgetId, String text);

    /** Puts back the layout the last "Start from" replaced (the TV keeps it for 10 minutes). */
    void undoTemplate();

    /** Asks before replacing the whole layout with a template. */
    void startFromTemplate(String template);
}
