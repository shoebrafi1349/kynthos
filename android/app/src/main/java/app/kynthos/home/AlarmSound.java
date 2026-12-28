package app.kynthos.home;

import com.google.gson.JsonObject;

import java.util.Objects;

/**
 * Sound selection for a TV alarm (tone, Spotify playlist/track, or transferred phone file).
 */
public final class AlarmSound {
    public static final String SRC_TONE = "tone";
    public static final String SRC_SPOTIFY = "spotify";
    public static final String SRC_FILE = "file";

    public String src;
    public String name;
    public String uri;

    public AlarmSound() {
        this(SRC_TONE, "Morning light", null);
    }

    public AlarmSound(String src, String name) {
        this(src, name, null);
    }

    public AlarmSound(String src, String name, String uri) {
        this.src = src != null ? src : SRC_TONE;
        this.name = name != null ? name : "";
        this.uri = uri != null ? uri : "";
    }

    public AlarmSound copy() {
        return new AlarmSound(src, name, uri);
    }

    public String displayText() {
        if (SRC_SPOTIFY.equals(src)) {
            return "Spotify: " + name;
        } else if (SRC_FILE.equals(src)) {
            return "Phone file: " + name;
        }
        return name;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("src", src != null ? src : SRC_TONE);
        o.addProperty("name", name != null ? name : "");
        if (uri != null && !uri.isEmpty()) {
            o.addProperty("uri", uri);
        }
        return o;
    }

    public static AlarmSound fromJson(JsonObject o) {
        if (o == null) {
            return new AlarmSound();
        }
        String src = o.has("src") && !o.get("src").isJsonNull() ? o.get("src").getAsString() : SRC_TONE;
        String name = o.has("name") && !o.get("name").isJsonNull() ? o.get("name").getAsString() : "";
        String uri = o.has("uri") && !o.get("uri").isJsonNull() ? o.get("uri").getAsString() : null;
        return new AlarmSound(src, name, uri);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        AlarmSound that = (AlarmSound) o;
        return Objects.equals(src, that.src)
                && Objects.equals(name, that.name)
                && Objects.equals(uri, that.uri);
    }

    @Override
    public int hashCode() {
        return Objects.hash(src, name, uri);
    }
}
