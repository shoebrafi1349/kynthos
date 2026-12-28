package app.kynthos.home;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Locale;

/**
 * The words of each notification, apart from Android (KynthosAlerts shows them). Pure: an event name and
 * its JSON data in, a title and a text out, so every message is unit tested.
 */
final class AlertText {
    private AlertText() {}

    /** One notification's words. {@code own}: shown on its own channel. {@code solve}: tapping it opens the check. */
    static final class Message {
        final boolean own;
        final String title;
        final String text;
        final boolean solve;

        Message(boolean own, String title, String text, boolean solve) {
            this.own = own;
            this.title = title;
            this.text = text;
            this.solve = solve;
        }
    }

    /** The message for a PC event, or null when the event is not one that notifies. */
    static Message message(String event, String data) {
        if (event == null) return null;
        switch (event) {
            case "download::job_completed":
                return pc(nested(data, "metadata", "game_title", "Kynthos"), "Download finished. Installing on the PC.");
            case "download::attention":
                return pc(field(data, "game_title"), "failed".equals(field(data, "kind"))
                        ? "Download failed after 24 hours." : "Download keeps failing. Open Kynthos to decide.");
            case "ddl::challenge":
                return new Message(false, "Verification needed", field(data, "host") + " wants a quick check on the PC.", true);
            case "apollo::needs_exe":
                return pc(field(data, "title"), "Installed. Pick which exe to stream, on the PC.");
            case "inbox::added":
                return pc("Sent to this phone", field(data, "title"));
            default:
                return null;
        }
    }


    /** "Laptop is hot" with the temperature, for the hourly check. */
    static Message hot(float celsius) {
        return pc("Laptop is hot", String.format(Locale.US, "CPU %.0f°C. Check the vents or ease off.", celsius));
    }

    /** "Laptop battery low" with the charge, for the hourly check. */
    static Message batteryLow(int percent) {
        return pc("Laptop battery low", percent + "% and not plugged in.");
    }

    private static Message pc(String title, String text) {
        return new Message(false, title, text, false);
    }

    /** A string field of a JSON object, or "" when missing, null or the JSON is damaged. */
    static String field(String json, String key) {
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String nested(String json, String parent, String key, String fallback) {
        try {
            return JsonParser.parseString(json).getAsJsonObject().getAsJsonObject(parent).get(key).getAsString();
        } catch (Exception e) {
            return fallback;
        }
    }
}
