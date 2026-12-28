package app.kynthos.home;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Asks a TV for the name its owner gave it (the name it shows when casting). */
final class TvName {
    private static final int MAX_BYTES = 16_384;
    private static final int MAX_NAME = 40;

    private TvName() {}

    /** The TV's own name, or "" when it does not say. Blocking: call off the main thread. */
    static String ask(String host) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + host + ":8008/setup/eureka_info?params=name").openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(1500);
            c.setInstanceFollowRedirects(false);
            if (c.getResponseCode() != 200) return "";
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) > 0 && out.size() < MAX_BYTES) out.write(buf, 0, n);
            }
            return parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return "";
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** The name in the TV's answer, cut to a length that fits a row, or "". Pure. */
    static String parse(String json) {
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            String name = o.get("name").getAsString().trim();
            return name.length() > MAX_NAME ? name.substring(0, MAX_NAME) : name;
        } catch (RuntimeException e) {
            return "";
        }
    }
}
