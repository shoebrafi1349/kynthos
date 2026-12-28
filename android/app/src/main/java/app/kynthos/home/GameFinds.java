package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Models, JSON parsers and pure decision/display helpers for PC game discovery,
 * missing-game handling and Games settings. Plain Java plus Gson so every rule
 * and model shape is unit tested.
 */
final class GameFinds {
    private static final Gson GSON = new Gson();

    static final String STEP_HOST = "host";
    static final String STEP_ART = "art";
    static final String STEP_READY = "ready";
    static final String STEP_FAILED = "failed";

    static final String STORE_STEAM = "steam";
    static final String STORE_EPIC = "epic";
    static final String STORE_GOG = "gog";
    static final String STORE_HOYOPLAY = "hoyoplay";
    static final String STORE_XBOX = "xbox";
    static final String STORE_EA = "ea";
    static final String STORE_FOLDER = "folder";

    private GameFinds() {}

    static final class FoundState {
        boolean host_ready;
        boolean scanning;
        String last_scan;
        List<Find> finds;
        List<AddProgress> adding;
    }

    static final class Find {
        String id;
        String title;
        String store;
        String folder;
        String cover;
    }

    static final class AddProgress {
        String id;
        String title;
        String step;
        String message;
        String game_key;
    }

    static final class GamesSettings {
        List<StoreRow> stores;
        List<String> folders;
        List<HiddenFind> hidden;
    }

    static final class StoreRow {
        String id;
        String name;
        boolean installed;
        boolean enabled;
        String path;
    }

    static final class HiddenFind {
        String id;
        String title;
        String store;
    }

    /** Parses a FoundState JSON string; returns null when empty or unreadable. */
    static FoundState parseFoundState(String json) {
        if (isBlank(json)) return null;
        try {
            return GSON.fromJson(json, FoundState.class);
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    /** Parses an AddProgress JSON string; returns null when empty or unreadable. */
    static AddProgress parseAddProgress(String json) {
        if (isBlank(json)) return null;
        try {
            return GSON.fromJson(json, AddProgress.class);
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    /** Parses a GamesSettings JSON string; returns null when empty or unreadable. */
    static GamesSettings parseGamesSettings(String json) {
        if (isBlank(json)) return null;
        try {
            return GSON.fromJson(json, GamesSettings.class);
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    /** Human-readable name for a store id. */
    static String storeDisplayName(String store) {
        if (isBlank(store)) return "";
        switch (store.trim()) {
            case STORE_STEAM: return "Steam";
            case STORE_EPIC: return "Epic Games";
            case STORE_XBOX: return "Xbox app";
            case STORE_EA: return "EA app";
            case STORE_GOG: return "GOG Galaxy";
            case STORE_HOYOPLAY: return "HoYoPlay";
            case STORE_FOLDER: return "Custom folder";
            default: return store.trim();
        }
    }

    /** Display name for a StoreRow, preferring the PC's own label when present. */
    static String storeRowName(StoreRow row) {
        if (row == null) return "";
        if (!isBlank(row.name)) return row.name.trim();
        return storeDisplayName(row.id);
    }

    /** Subtitle for a store row in Settings: "Not installed", its path, or empty. */
    static String storeSubtitle(StoreRow row) {
        if (row == null) return "";
        if (!row.installed) return "Not installed";
        return isBlank(row.path) ? "" : row.path.trim();
    }

    /** Plain words for an add step. */
    static String stepLabel(String step) {
        if (isBlank(step)) return "Adding...";
        switch (step.trim()) {
            case STEP_HOST: return "Adding to streaming host";
            case STEP_ART: return "Getting cover and art";
            case STEP_READY: return "Ready to play";
            case STEP_FAILED: return "Could not add";
            default: return "Adding...";
        }
    }

    /** 0 for host, 1 for art, 2 for ready, -1 for failed or unknown. */
    static int stepIndex(String step) {
        if (isBlank(step)) return -1;
        switch (step.trim()) {
            case STEP_HOST: return 0;
            case STEP_ART: return 1;
            case STEP_READY: return 2;
            default: return -1;
        }
    }

    /** Status sentence for an AddProgress item: its own message when present, else the step label. */
    static String stepStatusText(AddProgress progress) {
        if (progress == null) return "";
        if (!isBlank(progress.message)) return progress.message.trim();
        return stepLabel(progress.step);
    }

    static boolean isAddingInFlight(AddProgress progress) {
        if (progress == null) return false;
        return STEP_HOST.equals(progress.step) || STEP_ART.equals(progress.step);
    }

    static boolean isReady(AddProgress progress) {
        return progress != null && STEP_READY.equals(progress.step);
    }

    static boolean isFailed(AddProgress progress) {
        return progress != null && STEP_FAILED.equals(progress.step);
    }

    /** True when at least one add is currently running ("host" or "art"). */
    static boolean hasActiveAdds(FoundState state) {
        if (state == null || state.adding == null) return false;
        for (AddProgress p : state.adding) {
            if (isAddingInFlight(p)) return true;
        }
        return false;
    }

    /** Non-null finds in order. */
    static List<Find> validFinds(FoundState state) {
        if (state == null || state.finds == null) return Collections.emptyList();
        List<Find> out = new ArrayList<>();
        for (Find f : state.finds) {
            if (f != null && !isBlank(f.id)) out.add(f);
        }
        return out;
    }

    /** Non-null adding items in order. */
    static List<AddProgress> validAdding(FoundState state) {
        if (state == null || state.adding == null) return Collections.emptyList();
        List<AddProgress> out = new ArrayList<>();
        for (AddProgress p : state.adding) {
            if (p != null && !isBlank(p.id)) out.add(p);
        }
        return out;
    }

    /** Count of waiting finds beyond the first one shown on the card. */
    static int extraFindsCount(FoundState state) {
        int count = validFinds(state).size();
        return Math.max(0, count - 1);
    }

    /** "+N more" text for extra waiting finds, or empty when 0 or 1 find waits. */
    static String moreFindsText(int extraCount) {
        return extraCount <= 0 ? "" : "+" + extraCount + " more";
    }

    /** "+N more" text directly from a FoundState. */
    static String moreFindsText(FoundState state) {
        return moreFindsText(extraFindsCount(state));
    }

    /** True when there is at least one waiting find or adding item to show on Play. */
    static boolean shouldShowCard(FoundState state) {
        return !validFinds(state).isEmpty() || !validAdding(state).isEmpty();
    }

    /**
     * Applies a single discovery::progress update onto the current FoundState,
     * removing any matching Find and updating or appending the AddProgress row.
     */
    static FoundState applyProgress(FoundState state, AddProgress progress) {
        if (progress == null || isBlank(progress.id)) return state;
        FoundState out = state == null ? new FoundState() : state;
        if (state == null) out.host_ready = true;
        if (out.finds == null) out.finds = new ArrayList<>();
        for (int i = out.finds.size() - 1; i >= 0; i--) {
            Find f = out.finds.get(i);
            if (f == null || progress.id.equals(f.id)) out.finds.remove(i);
        }
        if (out.adding == null) out.adding = new ArrayList<>();
        boolean replaced = false;
        for (int i = 0; i < out.adding.size(); i++) {
            AddProgress existing = out.adding.get(i);
            if (existing != null && progress.id.equals(existing.id)) {
                out.adding.set(i, progress);
                replaced = true;
                break;
            }
        }
        if (!replaced) out.adding.add(progress);
        return out;
    }

    /** "Last checked at 18:42", or empty when last_scan is missing. */
    static String lastScanText(FoundState state) {
        if (state == null || isBlank(state.last_scan)) return "";
        return "Last checked at " + state.last_scan.trim();
    }

    /** True when a library game's files are missing on the PC (synthetic app entries have no game_key). */
    static boolean isMissing(KynthosApi.LibraryEntry game) {
        return game != null && !isBlank(game.game_key) && !game.exe_exists;
    }

    /** Plain message shown when someone tries to play a game whose files are not on the PC. */
    static String missingPlayMessage(String title) {
        String clean = cleanDisplayTitle(title);
        return clean + " is not on this PC. Reinstall it or remove it from Kynthos.";
    }

    static String missingRemoveConfirmTitle(String title) {
        return "Remove " + cleanDisplayTitle(title) + " from Kynthos?";
    }

    static String missingRemoveConfirmBody() {
        return "Your play history is kept.";
    }

    private static String cleanDisplayTitle(String title) {
        String clean = KynthosText.cleanTitle(title);
        return clean.isEmpty() ? "This game" : clean;
    }

    /**
     * Picks the Play tab's hero game: the running game first, then the most recently played
     * installed game, falling back to the first game only when every game is missing.
     */
    static KynthosApi.LibraryEntry pickHero(List<KynthosApi.LibraryEntry> recent, String runningUuid) {
        if (recent == null || recent.isEmpty()) return null;
        if (!isBlank(runningUuid)) {
            for (KynthosApi.LibraryEntry g : recent) {
                if (g != null && runningUuid.equals(g.apollo_uuid)) return g;
            }
        }
        for (KynthosApi.LibraryEntry g : recent) {
            if (g != null && !isMissing(g)) return g;
        }
        for (KynthosApi.LibraryEntry g : recent) {
            if (g != null) return g;
        }
        return null;
    }

    static boolean isValidFoundCoverUrl(String url) {
        if (isBlank(url)) return false;
        String t = url.trim();
        return t.startsWith("https://") || t.startsWith("http://");
    }

    /** Encodes a single URL path segment in UTF-8 (Java 8 safe). */
    static String encodePathSegment(String value) {
        if (value == null) return "";
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return value;
        }
    }

    static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
