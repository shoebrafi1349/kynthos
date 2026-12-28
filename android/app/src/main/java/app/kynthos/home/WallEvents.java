package app.kynthos.home;

import com.google.gson.JsonObject;

import java.io.IOException;

/**
 * The phone's side of the Family wall (round 58), kept minimal: builds the {@code wall.*} and
 * {@code screensaver.set} messages and sends them with KynthosApi.tvEvent (the same channel as sketches).
 * Every message names the phone ({@code by}) so each card remembers who pinned it. Blocking: call from a
 * background thread. The phone's editor screens are a later piece; this is all they will call.
 */
final class WallEvents {
    private final KynthosApi api;
    private final String phoneName;

    WallEvents(KynthosApi api, String phoneName) {
        this.api = api;
        this.phoneName = phoneName;
    }

    static JsonObject addNote(String text, String by) {
        JsonObject d = base(by);
        d.addProperty("text", text);
        return d;
    }

    static JsonObject addReminder(String title, int year, int month, int day, String by) {
        JsonObject d = base(by);
        d.addProperty("title", title);
        d.addProperty("y", year);
        d.addProperty("m", month);
        d.addProperty("d", day);
        return d;
    }

    static JsonObject pin(String kind, String ref, String by) {
        JsonObject d = base(by);
        d.addProperty("kind", kind);
        d.addProperty("ref", ref);
        return d;
    }

    static JsonObject remove(String key, long id) {
        JsonObject d = new JsonObject();
        d.addProperty(key, id);
        return d;
    }

    private static JsonObject base(String by) {
        JsonObject d = new JsonObject();
        d.addProperty("by", KynthosWall.name(by));
        return d;
    }

    void send(String kind, JsonObject data) throws IOException {
        api.tvEvent(kind, data.toString());
    }

    void addNote(String text) throws IOException {
        send("wall.note.add", addNote(text, phoneName));
    }

    void removeNote(long id) throws IOException {
        send("wall.note.remove", remove("id", id));
    }

    void addReminder(String title, int year, int month, int day) throws IOException {
        send("wall.reminder.add", addReminder(title, year, month, day, phoneName));
    }

    void pin(String kind, String ref) throws IOException {
        send("wall.pin", pin(kind, ref, phoneName));
    }

    /** {@code settings} holds only the keys that changed (ScreensaverSettings.merge's keys). */
    void changeSettings(JsonObject settings) throws IOException {
        send("screensaver.set", settings);
    }
}
