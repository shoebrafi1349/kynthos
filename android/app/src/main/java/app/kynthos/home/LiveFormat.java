package app.kynthos.home;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Locale;

/**
 * Pure formatting helpers for the Live chip, the Live details sheet, and incoming PC messages.
 */
final class LiveFormat {
    private LiveFormat() {}

    static String chipText(String gameTitle, Double fps) {
        String game = nonEmpty(gameTitle, "Stream");
        if (fps != null && fps > 0) {
            return "Live: " + game + ", " + Math.round(fps) + " fps";
        }
        return "Live: " + game;
    }

    static String chipText(KynthosApi.LiveView live, KynthosApi.CurrentSession session) {
        String title = gameTitle(live, session);
        Double fps = live != null ? live.fps : null;
        return chipText(title, fps);
    }

    static String gameTitle(KynthosApi.LiveView live, KynthosApi.CurrentSession session) {
        if (live != null && !isBlank(live.game_title)) {
            return live.game_title.trim();
        }
        if (session != null && !isBlank(session.app_name)) {
            return session.app_name.trim();
        }
        return "Stream";
    }

    static String deviceName(KynthosApi.LiveView live, KynthosApi.CurrentSession session) {
        if (live != null && !isBlank(live.device)) {
            return live.device.trim();
        }
        if (session != null && !isBlank(session.device)) {
            return session.device.trim();
        }
        return "another device";
    }

    static String routeText(String route) {
        if ("home".equalsIgnoreCase(route)) return "Home Wi-Fi";
        if ("away".equalsIgnoreCase(route)) return "Away (Tailscale)";
        return "-";
    }

    static String bitrateText(Double bitrateKbps) {
        if (bitrateKbps == null || bitrateKbps <= 0) return "-";
        return String.format(Locale.US, "%.1f Mbps", bitrateKbps / 1000.0);
    }

    static String fpsText(Double fps) {
        if (fps == null || fps <= 0) return "-";
        return Math.round(fps) + " fps";
    }

    static String resolutionText(Integer width, Integer height) {
        if (width == null || height == null || width <= 0 || height <= 0) return "-";
        return width + "x" + height;
    }

    static String durationText(long seconds) {
        if (seconds < 0) return "-";
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    static String endConfirmTitle(String gameTitle, String device) {
        String game = nonEmpty(gameTitle, "Stream");
        if (!isBlank(device) && !"another device".equals(device.trim())) {
            return "Stop " + game + " on " + device.trim() + "?";
        }
        return "Stop " + game + "?";
    }

    static String pcMessageToast(String pcName, String text) {
        String name = nonEmpty(pcName, "PC");
        String body = text == null ? "" : text.trim();
        return "Message from " + name + ": " + body;
    }

    static boolean isMessageForDevice(String toDevice, String thisDevice) {
        if (isBlank(toDevice) || isBlank(thisDevice)) return false;
        return toDevice.trim().equals(thisDevice.trim());
    }

    /**
     * Parses a pc::message event payload and returns the toast text when to_device matches thisDevice,
     * or null otherwise.
     */
    static String messageToastForDevice(String eventDataJson, String pcName, String thisDevice) {
        if (isBlank(eventDataJson)) return null;
        try {
            JsonObject o = JsonParser.parseString(eventDataJson).getAsJsonObject();
            String toDevice = o.has("to_device") && !o.get("to_device").isJsonNull() ? o.get("to_device").getAsString() : "";
            String text = o.has("text") && !o.get("text").isJsonNull() ? o.get("text").getAsString() : "";
            if (!isMessageForDevice(toDevice, thisDevice) || isBlank(text)) return null;
            return pcMessageToast(pcName, text);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String nonEmpty(String s, String fallback) {
        return isBlank(s) ? fallback : s.trim();
    }
}
