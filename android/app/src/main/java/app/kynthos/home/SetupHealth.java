package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The PC's Setup and health checklist (GET /pc/setup-health, POST /pc/setup-health/check,
 * POST /pc/setup-health/fix). Plain Java plus Gson so every rule and model shape is unit tested.
 */
final class SetupHealth {
    private static final Gson GSON = new Gson();

    static final String STATUS_READY = "ready";
    static final String STATUS_NEEDS = "needs";
    static final String STATUS_PROBLEM = "problem";
    static final String STATUS_OPTIONAL = "optional";

    enum Tone { OK, WARN, PROBLEM }

    private SetupHealth() {}

    static final class Report {
        String checked_at;
        int ready;
        int total;
        List<Item> items;
    }

    static final class Item {
        String id;
        String title;
        String status;
        boolean optional;
        String summary;
        String purpose;
        List<String> steps;
        List<Link> links;
        Fix fix;
        JsonObject detail;
    }

    static final class Link {
        String label;
        String url;
    }

    static final class Fix {
        String label;
        boolean admin;
    }

    /** Parses a Report JSON string; returns null when empty or unreadable. */
    static Report fromJson(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        return GSON.fromJson(json, Report.class);
    }

    /** The pill word for an item's status: Ready, Needs setup, Problem or Optional. */
    static String pillWord(String status) {
        if (STATUS_READY.equals(status)) return "Ready";
        if (STATUS_NEEDS.equals(status)) return "Needs setup";
        if (STATUS_PROBLEM.equals(status)) return "Problem";
        return "Optional";
    }

    /** The ring's centre number, e.g. "7/9". */
    static String ringText(Report r) {
        if (r == null) return "0/0";
        return Math.max(0, r.ready) + "/" + Math.max(0, r.total);
    }

    /** Fraction (0 to 1) of items ready for the ring arc. */
    static float ringProgress(Report r) {
        if (r == null || r.total <= 0) return 0f;
        return Math.max(0f, Math.min(1f, (float) r.ready / r.total));
    }

    /** Overall ring tone: PROBLEM if any item is a problem, WARN if any needs setup, else OK. */
    static Tone overallTone(Report r) {
        if (r == null || r.items == null) return Tone.OK;
        boolean needs = false;
        for (Item item : r.items) {
            if (item == null) continue;
            if (STATUS_PROBLEM.equals(item.status)) return Tone.PROBLEM;
            if (STATUS_NEEDS.equals(item.status)) needs = true;
        }
        return needs ? Tone.WARN : Tone.OK;
    }

    /** The row value word on the PC tab and per-PC sheet: "7 of 9 ready", or "check" before loaded. */
    static String rowValue(Report r) {
        if (r == null) return "check";
        return Math.max(0, r.ready) + " of " + Math.max(0, r.total) + " ready";
    }

    /** "Checked at 18:42", or empty when checked_at is missing. */
    static String checkedAtText(Report r) {
        if (r == null || r.checked_at == null || r.checked_at.trim().isEmpty()) return "";
        return "Checked at " + r.checked_at.trim();
    }

    /** Required items in the order the PC sent them. */
    static List<Item> requiredItems(Report r) {
        return filterByOptional(r, false);
    }

    /** Optional items in the order the PC sent them. */
    static List<Item> optionalItems(Report r) {
        return filterByOptional(r, true);
    }

    private static List<Item> filterByOptional(Report r, boolean wantOptional) {
        if (r == null || r.items == null) return Collections.emptyList();
        List<Item> out = new ArrayList<>();
        for (Item item : r.items) {
            if (item != null && item.optional == wantOptional) out.add(item);
        }
        return out;
    }

    /** Finds the item with {@code id}, or null. */
    static Item findItem(Report r, String id) {
        if (r == null || r.items == null || id == null) return null;
        for (Item item : r.items) {
            if (item != null && id.equals(item.id)) return item;
        }
        return null;
    }
}
