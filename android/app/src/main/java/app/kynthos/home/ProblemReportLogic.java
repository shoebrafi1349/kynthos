package app.kynthos.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds and cleans a phone-only "Report a problem" text (round 108).
 * Pure Java with no Android classes so every redaction and formatting rule is unit tested.
 */
final class ProblemReportLogic {
    private ProblemReportLogic() {}

    static final String PC_NOT_INCLUDED_LINE =
            "PC report: Not included (can be made on the PC in Settings > Help).";

    static final String MARK_PC = "[your PC]";
    static final String MARK_PHONE = "[your phone]";
    static final String MARK_WIFI = "[home Wi-Fi]";
    static final String MARK_ADDRESS = "[address]";
    static final String MARK_USER = "[user]";
    static final String MARK_EMAIL = "[email]";
    static final String MARK_TOKEN = "[token]";
    static final String MARK_CODE = "[code]";
    static final String MARK_QUERY = "?[removed]";

    static final String[] HIDDEN_KINDS = {
            "Your PCs' names",
            "Your phone's name",
            "Your Wi-Fi network name",
            "Network addresses, at home and away",
            "E-mail addresses",
            "Keys and passwords made by the app",
            "Pairing codes and PINs",
            "The last part of web links"
    };

    enum Reason {
        CANT_CONNECT("cantConnect", "Can't connect"),
        STUTTERS("stutters", "Picture stutters"),
        NO_SOUND("noSound", "No sound"),
        WONT_START("wontStart", "A game does not start"),
        OTHER("other", "Something else");

        final String id;
        final String label;

        Reason(String id, String label) {
            this.id = id;
            this.label = label;
        }

        static Reason fromId(String id) {
            if (id != null) {
                for (Reason r : values()) {
                    if (r.id.equals(id)) return r;
                }
            }
            return OTHER;
        }
    }

    static final class Parts {
        final boolean versions;
        final boolean phoneModel;
        final boolean lastStream;

        Parts(boolean versions, boolean phoneModel, boolean lastStream) {
            this.versions = versions;
            this.phoneModel = phoneModel;
            this.lastStream = lastStream;
        }

        static Parts allOn() {
            return new Parts(true, true, true);
        }
    }

    static final class Input {
        final Reason reason;
        final String note;
        final String appVersion;
        final String androidVersion;
        final String phoneModel;
        final String lastStreamFacts;
        final Parts parts;

        Input(Reason reason, String note, String appVersion, String androidVersion,
              String phoneModel, String lastStreamFacts, Parts parts) {
            this.reason = reason == null ? Reason.OTHER : reason;
            this.note = note == null ? "" : note;
            this.appVersion = appVersion == null ? "" : appVersion;
            this.androidVersion = androidVersion == null ? "" : androidVersion;
            this.phoneModel = phoneModel == null ? "" : phoneModel;
            this.lastStreamFacts = lastStreamFacts == null ? "" : lastStreamFacts;
            this.parts = parts == null ? Parts.allOn() : parts;
        }
    }

    static final class Known {
        static final Known EMPTY = new Known(Collections.emptyList(), "", "");

        final List<String> pcNames;
        final String phoneName;
        final String wifiName;

        Known(List<String> pcNames, String phoneName, String wifiName) {
            List<String> pcs = new ArrayList<>();
            if (pcNames != null) {
                for (String n : pcNames) {
                    if (n != null && !n.trim().isEmpty()) pcs.add(n.trim());
                }
            }
            this.pcNames = Collections.unmodifiableList(pcs);
            this.phoneName = phoneName == null ? "" : phoneName.trim();
            this.wifiName = wifiName == null ? "" : wifiName.trim();
        }
    }

    /** A replaced span in the cleaned output text ({@code start} inclusive, {@code end} exclusive). */
    static final class Span {
        final int start;
        final int end;
        final String replacement;

        Span(int start, int end, String replacement) {
            this.start = start;
            this.end = end;
            this.replacement = replacement;
        }
    }

    static final class CleanResult {
        final String text;
        final List<Span> spans;

        CleanResult(String text, List<Span> spans) {
            this.text = text;
            this.spans = spans;
        }
    }

    private static final class RawMatch {
        final int start;
        final int end;
        final String replacement;

        RawMatch(int start, int end, String replacement) {
            this.start = start;
            this.end = end;
            this.replacement = replacement;
        }
    }

    private static final class NamedTarget {
        final String value;
        final String replacement;

        NamedTarget(String value, String replacement) {
            this.value = value;
            this.replacement = replacement;
        }
    }

    // URL query string: either scheme://host.../path?query or /path?key=val
    private static final Pattern URL_WITH_SCHEME_QUERY = Pattern.compile(
            "[A-Za-z][A-Za-z0-9+.-]*://[^\\s?#]+([?#][^\\s<>\"')\\]]+)");
    private static final Pattern PATH_QUERY = Pattern.compile(
            "(?<![A-Za-z0-9])/[A-Za-z0-9._~/%-]+(\\?[^\\s#<>\"')\\]]*=[^\\s#<>\"')\\]]+)");
    private static final Pattern EMAIL = Pattern.compile(
            "(?<![\\p{L}\\p{M}\\p{N}._%+-])[\\p{L}\\p{M}\\p{N}._%+-]+@[\\p{L}\\p{M}\\p{N}.-]+\\.[\\p{L}\\p{M}]{2,}");
    private static final Pattern TS_NET = Pattern.compile(
            "(?<![A-Za-z0-9.-])(?:[A-Za-z0-9_-]+\\.)+(?:ts\\.net|local|lan|home|internal|arpa"
                    + "|duckdns\\.org|ddns\\.net|no-ip\\.(?:org|com|biz)|dynu\\.(?:net|com))(?![A-Za-z0-9-])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    // The names Windows gives a PC by itself.
    private static final Pattern WINDOWS_PC = Pattern.compile(
            "(?<![A-Za-z0-9-])(?:DESKTOP|LAPTOP|WIN)-[A-Za-z0-9]{4,}(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE);
    // The folder with a person's name in it: C:\\Users\\Name (spaces allowed before the next slash).
    private static final Pattern USER_FOLDER = Pattern.compile(
            "[\\\\/](?:Users|home)[\\\\/]+((?:[^\\\\/\\r\\n:*?\"<>|]+(?=[\\\\/]))|[^\\\\/\\s:*?\"<>|]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MAC_COLON = Pattern.compile(
            "(?<![0-9A-Fa-f:-])(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:])");
    private static final Pattern MAC_DASH = Pattern.compile(
            "(?<![0-9A-Fa-f-])(?:[0-9A-Fa-f]{2}-){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f-])");
    private static final Pattern IPV6_CANDIDATE = Pattern.compile(
            "(?<![A-Za-z0-9])[0-9A-Fa-f:.]+(?:%[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*)?(?![A-Za-z0-9])");
    private static final Pattern IPV4 = Pattern.compile(
            "(?<![0-9]|[0-9]\\.)(?:(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\\.){3}"
                    + "(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(?![0-9]|\\.[0-9])");
    private static final Pattern STD_TOKEN = Pattern.compile(
            "(?<![A-Za-z0-9+/])[A-Za-z0-9+/]{20,}={0,2}(?![A-Za-z0-9+/=])");
    private static final Pattern URL_SAFE_TOKEN = Pattern.compile(
            "(?<![A-Za-z0-9+/_-])[A-Za-z0-9+/_-]{20,}={0,2}(?![A-Za-z0-9+/_=-])");
    private static final Pattern CODE_AFTER_WORD = Pattern.compile(
            "\\b(?:code|pin|otp)\\b\\s*(?:is|was|[:=#-])?\\s*([0-9](?:[ -]?[0-9]){3,7})(?![0-9]|\\.[0-9])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CODE_BEFORE_WORD = Pattern.compile(
            "(?<![0-9]|[0-9]\\.)([0-9](?:[ -]?[0-9]){3,7})\\s*(?:is(?:\\s+(?:the|my|your))?)?\\s*\\b(?:code|pin|otp)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Builds the cleaned report text and replaced spans from {@code input} and {@code known}. */
    static CleanResult build(Input input, Known known) {
        Input in = input == null ? new Input(Reason.OTHER, "", "", "", "", "", Parts.allOn()) : input;
        List<String> lines = new ArrayList<>();
        lines.add("Problem: " + in.reason.label);
        String trimmedNote = in.note.trim();
        if (!trimmedNote.isEmpty()) {
            lines.add("Note: " + trimmedNote);
        }
        if (in.parts.versions) {
            String app = in.appVersion.trim().isEmpty() ? "unknown" : in.appVersion.trim();
            String os = in.androidVersion.trim().isEmpty() ? "unknown" : in.androidVersion.trim();
            lines.add("App and system: Kynthos " + app + " on Android " + os);
        }
        if (in.parts.phoneModel) {
            String model = in.phoneModel.trim().isEmpty() ? "unknown" : in.phoneModel.trim();
            lines.add("Phone: " + model);
        }
        if (in.parts.lastStream) {
            String facts = in.lastStreamFacts.trim();
            lines.add("Last stream: " + (facts.isEmpty() ? "No recent stream recorded." : facts));
        }
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) joined.append('\n');
            joined.append(lines.get(i));
        }
        CleanResult cleaned = clean(joined.toString(), known);
        // Our own sentence, added after the cleaning: a PC that is called "PC" must not blank it out.
        return new CleanResult(cleaned.text + "\n" + PC_NOT_INCLUDED_LINE, cleaned.spans);
    }

    /**
     * Replaces sensitive names, addresses, tokens, 6-digit codes next to code/PIN/OTP, and URL query
     * strings in {@code text}, returning the cleaned text and the replaced spans in the returned text.
     */
    static CleanResult clean(String text, Known known) {
        if (text == null || text.isEmpty()) {
            return new CleanResult("", Collections.emptyList());
        }
        Known k = known == null ? Known.EMPTY : known;
        List<RawMatch> accepted = new ArrayList<>();

        // 1. URL query strings (keeps scheme/host/path, hides ?query)
        addGroupMatches(URL_WITH_SCHEME_QUERY, 1, text, MARK_QUERY, accepted);
        addGroupMatches(PATH_QUERY, 1, text, MARK_QUERY, accepted);

        // 2. E-mail addresses
        addMatches(EMAIL, text, MARK_EMAIL, accepted);

        // 3. *.ts.net and home network names, Windows' own PC names, the name in a user folder
        addMatches(WINDOWS_PC, text, MARK_PC, accepted);
        addGroupMatches(USER_FOLDER, 1, text, MARK_USER, accepted);
        addMatches(TS_NET, text, MARK_ADDRESS, accepted);

        // 4. MAC addresses
        addMatches(MAC_COLON, text, MARK_ADDRESS, accepted);
        addMatches(MAC_DASH, text, MARK_ADDRESS, accepted);

        // 5. IPv6 addresses (before IPv4 so IPv4-mapped forms like ::ffff:192.168.1.1 become one span)
        addIpv6Matches(text, accepted);

        // 6. IPv4 addresses (four 0..255 octets; version numbers like 20.2.6 or 261223.1509 survive)
        addMatches(IPV4, text, MARK_ADDRESS, accepted);

        // 7. Known names: PC names, phone's own name, Wi-Fi name; longest first, <3 chars whole words only
        for (NamedTarget target : sortedNames(k)) {
            Pattern p = namePattern(target.value);
            addMatches(p, text, target.replacement, accepted);
        }

        // 8. Any run of 20 or more hex or base64 letters
        addMatches(STD_TOKEN, text, MARK_TOKEN, accepted);
        addUrlSafeTokenMatches(text, accepted);

        // 9. 6-digit codes next to the words code, PIN or OTP
        addGroupMatches(CODE_AFTER_WORD, 1, text, MARK_CODE, accepted);
        addGroupMatches(CODE_BEFORE_WORD, 1, text, MARK_CODE, accepted);

        Collections.sort(accepted, Comparator.comparingInt(m -> m.start));

        StringBuilder out = new StringBuilder(text.length());
        List<Span> spans = new ArrayList<>(accepted.size());
        int cursor = 0;
        for (RawMatch m : accepted) {
            out.append(text, cursor, m.start);
            int spanStart = out.length();
            out.append(m.replacement);
            int spanEnd = out.length();
            spans.add(new Span(spanStart, spanEnd, m.replacement));
            cursor = m.end;
        }
        out.append(text, cursor, text.length());
        return new CleanResult(out.toString(), Collections.unmodifiableList(spans));
    }

    private static List<NamedTarget> sortedNames(Known k) {
        List<NamedTarget> raw = new ArrayList<>();
        Set<String> seenLower = new LinkedHashSet<>();
        for (String pc : k.pcNames) {
            addTarget(raw, seenLower, pc, MARK_PC);
        }
        addTarget(raw, seenLower, k.phoneName, MARK_PHONE);
        if (!"<unknown ssid>".equalsIgnoreCase(k.wifiName)) {
            addTarget(raw, seenLower, k.wifiName, MARK_WIFI);
        }
        Collections.sort(raw, (a, b) -> Integer.compare(b.value.length(), a.value.length()));
        return raw;
    }

    private static void addTarget(List<NamedTarget> list, Set<String> seenLower, String name, String replacement) {
        if (name == null) return;
        String t = name.trim();
        if (t.isEmpty()) return;
        // A name inside a web address has its spaces written as %20 or +.
        for (String form : new String[]{t, t.replace(" ", "%20"), t.replace(' ', '+')}) {
            if (seenLower.add(form.toLowerCase(Locale.US))) {
                list.add(new NamedTarget(form, replacement));
            }
        }
    }

    private static Pattern namePattern(String name) {
        String quoted = Pattern.quote(name);
        if (name.length() < 3) {
            quoted = "(?<![A-Za-z0-9_])" + quoted + "(?![A-Za-z0-9_])";
        }
        return Pattern.compile(quoted, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static void addMatches(Pattern pattern, String text, String replacement, List<RawMatch> accepted) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            tryAccept(m.start(), m.end(), replacement, accepted);
        }
    }

    private static void addGroupMatches(Pattern pattern, int group, String text, String replacement,
                                        List<RawMatch> accepted) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            int s = m.start(group);
            int e = m.end(group);
            if (s >= 0 && e > s) {
                tryAccept(s, e, replacement, accepted);
            }
        }
    }

    private static void addUrlSafeTokenMatches(String text, List<RawMatch> accepted) {
        Matcher m = URL_SAFE_TOKEN.matcher(text);
        while (m.find()) {
            String tok = m.group();
            // Avoid matching plain lowercase hyphenated English phrases unless they look like tokens/UUIDs
            if (looksLikeToken(tok)) {
                tryAccept(m.start(), m.end(), MARK_TOKEN, accepted);
            }
        }
    }

    private static boolean looksLikeToken(String s) {
        if (s.indexOf('+') >= 0 || s.indexOf('/') >= 0 || s.indexOf('_') >= 0 || s.indexOf('=') >= 0) {
            return true;
        }
        boolean hasDigit = false;
        boolean hasUpper = false;
        boolean hasLower = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') hasDigit = true;
            else if (c >= 'A' && c <= 'Z') hasUpper = true;
            else if (c >= 'a' && c <= 'z') hasLower = true;
        }
        if (s.indexOf('-') < 0) return true;
        return hasDigit || (hasUpper && hasLower);
    }

    private static void addIpv6Matches(String text, List<RawMatch> accepted) {
        Matcher m = IPV6_CANDIDATE.matcher(text);
        while (m.find()) {
            int s = m.start();
            int e = m.end();
            String cand = text.substring(s, e);
            // "IP:fd7a::1" and "fd7a::1: timeout": punctuation next to it is not part of it.
            while (cand.endsWith(".") || (cand.endsWith(":") && !cand.endsWith("::"))) {
                cand = cand.substring(0, cand.length() - 1);
                e--;
            }
            if (cand.startsWith(":") && !cand.startsWith("::")) {
                cand = cand.substring(1);
                s++;
            }
            if (isIpv6(cand)) {
                tryAccept(s, e, MARK_ADDRESS, accepted);
            }
        }
    }

    static boolean isIpv6(String s) {
        if (s == null || s.length() < 3) return false;
        int pct = s.indexOf('%');
        String addr = pct >= 0 ? s.substring(0, pct) : s;
        if (pct >= 0) {
            String zone = s.substring(pct + 1);
            if (zone.isEmpty()) return false;
        }
        int colons = 0;
        for (int i = 0; i < addr.length(); i++) {
            if (addr.charAt(i) == ':') colons++;
        }
        if (colons < 2 || addr.contains(":::")) return false;
        int dbl = addr.indexOf("::");
        if (dbl < 0) {
            return countIpv6Groups(addr, false) == 8;
        }
        if (addr.indexOf("::", dbl + 2) >= 0) return false;
        String left = addr.substring(0, dbl);
        String right = addr.substring(dbl + 2);
        int leftGroups = left.isEmpty() ? 0 : countIpv6Groups(left, false);
        int rightGroups = right.isEmpty() ? 0 : countIpv6Groups(right, true);
        if (leftGroups < 0 || rightGroups < 0) return false;
        int total = leftGroups + rightGroups;
        return total >= 1 && total <= 7;
    }

    private static int countIpv6Groups(String part, boolean allowTrailingIpv4) {
        String[] segs = part.split(":", -1);
        int groups = 0;
        for (int i = 0; i < segs.length; i++) {
            String seg = segs[i];
            if (seg.isEmpty()) return -1;
            if (allowTrailingIpv4 && i == segs.length - 1 && seg.indexOf('.') >= 0) {
                if (!IPV4.matcher(seg).matches()) return -1;
                groups += 2;
            } else {
                if (seg.length() > 4) return -1;
                for (int k = 0; k < seg.length(); k++) {
                    char c = seg.charAt(k);
                    boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
                    if (!hex) return -1;
                }
                groups++;
            }
        }
        return groups;
    }

    /**
     * Marks a stretch as private. Where it overlaps one already marked the two become one, so the part
     * of a secret around a known name is never left readable.
     */
    private static void tryAccept(int start, int end, String replacement, List<RawMatch> accepted) {
        if (start >= end) return;
        int from = start;
        int to = end;
        String mark = replacement;
        int widest = end - start;
        for (int i = accepted.size() - 1; i >= 0; i--) {
            RawMatch old = accepted.get(i);
            if (from < old.end && old.start < to) {
                if (old.end - old.start >= widest) {
                    mark = old.replacement;
                    widest = old.end - old.start;
                }
                from = Math.min(from, old.start);
                to = Math.max(to, old.end);
                accepted.remove(i);
                i = accepted.size();
            }
        }
        accepted.add(new RawMatch(from, to, mark));
    }
}
