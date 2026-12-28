package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Lights phase 1 DTOs matching the shared JSON snake_case contract. Plain Java plus Gson so
 * parsing of both new PC responses and older nullable responses is unit tested.
 */
final class LightsModels {
    private static final Gson GSON = new Gson();

    private LightsModels() {}

    static final class LightsState {
        boolean available;
        /** "kynthos", "vendor", or "none". */
        String owner;
        boolean openrgb_installed;
        boolean on;
        /** "off" | "signal" | "screen_match" | "game" | "manual" | "schedule" | "default". */
        String source;
        String source_label;
        Look now;
        List<EffectInfo> effects;
        List<LightsPartInfo> parts;
        List<Profile> profiles;
        String default_profile_id;
        Look manual;
        List<Schedule> schedules;
        boolean schedules_paused;
        Daylight daylight;
        boolean games_auto;
        List<Signal> signals;
        boolean screen_match;
        /** Currently pulsing phase 2 signal, or null when none is active. */
        ActiveSignal active_signal;
    }

    static final class EffectInfo {
        String id;
        String name;
        int slots_min;
        int slots_max;
        boolean has_speed;
        List<String> styles;
    }

    static final class LightsPartInfo {
        String id;
        String name;
        String default_name;
        /** "gpu" | "header" | "onboard" | "device". */
        String kind;
        boolean hidden;
    }

    static final class Look {
        String effect;
        int brightness;
        int speed;
        String wave_style;
        Map<String, PartLook> parts;
    }

    static final class PartLook {
        boolean on;
        List<String> colors;
    }

    static final class Profile {
        String id;
        String name;
        Look look;
        boolean built_in;
    }

    static final class Schedule {
        String id;
        String name;
        /** 0 = Monday .. 6 = Sunday. */
        List<Integer> days;
        /** "HH:MM" | "sunset". */
        String start;
        /** "HH:MM" | "sunrise". */
        String end;
        /** Profile id, or null for lights off. */
        String profile_id;
    }

    static final class Signal {
        /** "download_done" | "pc_hot" | "stream_joined". */
        String id;
        String name;
        String color;
        boolean enabled;
    }

    /** Phase 2 pulsing signal currently active on the PC lights. */
    static final class ActiveSignal {
        /** "download_done" | "pc_hot" | "stream_joined". */
        String id;
        String name;
        String color;
        /** Unix epoch milliseconds when the signal fired. */
        long since_ms;
    }

    static final class Daylight {
        String city_id;
        String city_name;
        String sunrise;
        String sunset;
    }

    static final class City {
        String id;
        String name;
        String country;
        double lat;
        double lon;
        String tz;
    }

    static LightsState parseState(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            LightsState s = GSON.fromJson(json, LightsState.class);
            if (s == null || (s.owner == null && s.effects == null && s.parts == null && s.profiles == null)) {
                return null;
            }
            if (!LightsSignalLogic.isValidActiveSignal(s.active_signal)) {
                s.active_signal = null;
            }
            return s;
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    static List<City> parseCities(String json) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyList();
        try {
            City[] arr = GSON.fromJson(json, City[].class);
            return arr == null ? Collections.emptyList() : Arrays.asList(arr);
        } catch (JsonSyntaxException e) {
            return Collections.emptyList();
        }
    }
}
