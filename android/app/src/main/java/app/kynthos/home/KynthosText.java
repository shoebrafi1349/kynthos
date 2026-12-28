package app.kynthos.home;

/** Small text helpers shared by the Kynthos screens. */
final class KynthosText {
    private KynthosText() {}

    static final String PC_NO_ANSWER = "The PC did not answer. Check it is on and on the same network.";
    static final String SOMETHING_WENT_WRONG = "Something went wrong. Try again in a moment.";

    /**
     * Plain words for a failed call to the PC: never exception text, which can hold addresses or
     * Java class names. The PC's own error line is kept (it is written for people) unless it is only
     * an HTTP status.
     */
    static String failureWords(Throwable e) {
        if (e instanceof KynthosApi.ApiException) {
            String m = e.getMessage();
            boolean readable = m != null && !m.trim().isEmpty() && !m.startsWith("HTTP ");
            return readable ? m : SOMETHING_WENT_WRONG;
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.UnknownHostException
                    || t instanceof java.net.ConnectException
                    || t instanceof java.net.NoRouteToHostException
                    || t instanceof java.net.SocketTimeoutException) {
                return PC_NO_ANSWER;
            }
        }
        return SOMETHING_WENT_WRONG;
    }

    static final String PC_NOT_REACHABLE = "The PC is not reachable.";
    static final String GETTING_READY = "Getting ready. Try again in a moment.";

    /** What Play says when no host id is known yet: the PC is down, or the first answer is still coming. */
    static String playBlockedText(boolean pcDown) {
        return pcDown ? PC_NOT_REACHABLE : GETTING_READY;
    }

    /**
     * Game titles carry the edition, version and DLC count, e.g.
     * "Onimusha: Way of the Sword – Premium Deluxe Edition v01.000.001 + 24 DLCs".
     * Cards show only the game's name; the details page shows the full title.
     */
    static String cleanTitle(String title) {
        if (title == null) {
            return "";
        }
        String t = title;
        int dash = indexOfAny(t, ", v", " v0", " v1", " v2", " v3", " v4", " v5", " v6", " v7", " v8", " v9", " Build ", " + ");
        if (dash > 0) {
            t = t.substring(0, dash);
        }
        // Only an edition after a dash goes. A subtitle ("Hollow Knight - Silksong") is part of the name.
        int split = Math.max(t.lastIndexOf(" – "), t.lastIndexOf(" - "));
        if (split > 0 && EDITION.matcher(t.substring(split + 3)).find()) {
            t = t.substring(0, split);
        }
        return t.trim().replace(" – ", ": ").replace(" - ", ": ");
    }

    private static final java.util.regex.Pattern EDITION = java.util.regex.Pattern.compile(
            "\\b(edition|bundle|dlcs?|update|repack|collection|director's cut|remastered|goty|v\\d)",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * A library or Apollo name as a sentence says it: "Black Myth - Wukong" ->
     * "Black Myth: Wukong" (cleanTitle would cut it at the dash).
     */
    static String spokenTitle(String title) {
        return title == null ? "" : title.trim().replace(" - ", ": ");
    }

    /** "from 39.1 GB [Selective Download]" -> "from 39.1 GB". */
    static String size(String size) {
        if (size == null) {
            return null;
        }
        int bracket = size.indexOf(" [");
        return (bracket > 0 ? size.substring(0, bracket) : size).trim();
    }

    /** 3725 -> "1 h 2 min"; 300 -> "5 min". */
    static String duration(long seconds) {
        long minutes = Math.max(0, seconds) / 60;
        if (minutes < 60) {
            return minutes + " min";
        }
        return (minutes / 60) + " h " + (minutes % 60) + " min";
    }

    /** 1.5e9 -> "1.4 GB" (binary units, like Windows shows). */
    static String bytes(long n) {
        double gb = n / 1073741824.0;
        if (gb >= 1) {
            return String.format(java.util.Locale.US, gb >= 100 ? "%.0f GB" : "%.1f GB", gb);
        }
        if (n >= 1048576) {
            return String.format(java.util.Locale.US, "%.0f MB", n / 1048576.0);
        }
        return n >= 1024 ? String.format(java.util.Locale.US, "%.0f KB", n / 1024.0) : n + " B";
    }

    private static int indexOfAny(String s, String... needles) {
        int best = -1;
        for (String n : needles) {
            int i = s.indexOf(n);
            if (i > 0 && (best < 0 || i < best)) {
                best = i;
            }
        }
        return best;
    }
}
