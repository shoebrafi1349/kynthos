package app.kynthos.home;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

/**
 * The name this device gives itself when it asks a PC to pair. Prefers the name the person set
 * in the phone's own settings ("Galaxy S24"), falls back to the model code, and never sends
 * anything the PC would have to clean up (length, control characters).
 */
final class DeviceName {
    static final int MAX_LENGTH = 40;
    private static final String FALLBACK = "My device";

    private DeviceName() {}

    static String get(Context context) {
        String named = null;
        try {
            named = Settings.Global.getString(context.getContentResolver(), "device_name");
        } catch (RuntimeException e) {
            // Some builds refuse the read; the model code below is good enough.
        }
        return choose(named, Build.MODEL);
    }

    /** The person's own name when it has any text, else the model, else a plain default. */
    static String choose(String named, String model) {
        String cleaned = clean(named);
        if (!cleaned.isEmpty()) return cleaned;
        cleaned = clean(model);
        return cleaned.isEmpty() ? FALLBACK : cleaned;
    }

    /** Trimmed, control characters removed, at most MAX_LENGTH characters. */
    static String clean(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < MAX_LENGTH; i++) {
            char c = raw.charAt(i);
            if (!Character.isISOControl(c)) out.append(c);
        }
        return out.toString().trim();
    }
}
