package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where the app learns about a newer build. A private build keeps asking the PC ({@code /kynthos/latest}). A public
 * build reads the newest GitHub Release of {@code BuildConfig.UPDATE_GITHUB_REPO} ("owner/name"); while that is
 * empty the public feed does nothing. Release assets are named {@code kynthos-<variant>-<abi>-<versionCode>.apk}
 * (for example {@code kynthos-phone-arm64-v8a-57.apk}); the tag is the version name, with or without a "v".
 */
interface UpdateFeed {
    /** The newest build for this CPU type and variant, or null when there is none. Blocking. */
    KynthosApi.KynthosLatest latest(String abi, String variant) throws IOException;

    /** Saves the newest build of this device's variant into {@code dest}. Blocking. */
    void download(String abi, File dest, KynthosApi.ByteProgress progress) throws IOException;

    /** The feed this build uses: GitHub Releases in a public build, else the PC behind {@code pc}. */
    static UpdateFeed choose(UpdateFeed pc) {
        return choose(pc, app.kynthos.stream.BuildConfig.PRIVATE_EXTRAS, app.kynthos.stream.BuildConfig.UPDATE_GITHUB_REPO);
    }

    static UpdateFeed choose(UpdateFeed pc, boolean privateExtras, String githubRepo) {
        if (privateExtras) return pc;
        return new Github(githubRepo);
    }

    /** True for "owner/name" made of letters, digits, dots, dashes and underscores. */
    static boolean validRepo(String repo) {
        return repo != null && repo.matches("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}");
    }

    /** One asset of a GitHub release: its file name, size and download address. */
    final class Asset {
        final String name;
        final long size;
        final String url;
        final long versionCode;

        Asset(String name, long size, String url, long versionCode) {
            this.name = name;
            this.size = size;
            this.url = url;
            this.versionCode = versionCode;
        }
    }

    /** The newest build parsed from a release, with the asset to download. */
    final class Parsed {
        final KynthosApi.KynthosLatest latest;
        final Asset asset;
        /** The release's SHA256SUMS.txt address, or null when it has none. */
        String sumsUrl;

        Parsed(KynthosApi.KynthosLatest latest, Asset asset) {
            this.latest = latest;
            this.asset = asset;
        }
    }

    /** GitHub Releases ("latest release" JSON of one repo). */
    final class Github implements UpdateFeed {
        private static final okhttp3.OkHttpClient HTTP = new okhttp3.OkHttpClient.Builder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .build();
        private final String repo;

        Github(String repo) {
            this.repo = repo == null ? "" : repo.trim();
        }

        @Override
        public KynthosApi.KynthosLatest latest(String abi, String variant) throws IOException {
            Parsed p = fetch(abi, variant);
            return p == null ? null : p.latest;
        }

        @Override
        public void download(String abi, File dest, KynthosApi.ByteProgress progress) throws IOException {
            Parsed p = fetch(abi, KynthosUpdate.variant());
            if (p == null) throw new IOException("No update is published");
            okhttp3.Request req = new okhttp3.Request.Builder().url(p.asset.url).get().build();
            try (okhttp3.Response res = HTTP.newCall(req).execute()) {
                okhttp3.ResponseBody body = res.body();
                if (!res.isSuccessful() || body == null) {
                    throw new KynthosApi.ApiException(res.code(), "Update download failed (HTTP " + res.code() + ")");
                }
                File tmp = new File(dest.getPath() + ".part");
                try (java.io.InputStream in = body.byteStream();
                     java.io.OutputStream out = new java.io.FileOutputStream(tmp)) {
                    byte[] buf = new byte[64 * 1024];
                    long total = Math.max(0, body.contentLength());
                    long done = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        done += n;
                        if (progress != null) progress.at(done, total);
                    }
                }
                UpdateVerify.verifyStrict(tmp, expectedHash(p));
                if (dest.exists() && !dest.delete() || !tmp.renameTo(dest)) {
                    throw new IOException("Could not save the update");
                }
            }
        }

        /** The APK's hash from the release's SHA256SUMS.txt, or null when there is none to read. */
        private String expectedHash(Parsed p) {
            if (p.sumsUrl == null) return null;
            okhttp3.Request req = new okhttp3.Request.Builder().url(p.sumsUrl).get().build();
            try (okhttp3.Response res = HTTP.newCall(req).execute()) {
                okhttp3.ResponseBody body = res.body();
                if (!res.isSuccessful() || body == null) return null;
                return UpdateVerify.hashFromSums(body.string(), p.asset.name);
            } catch (IOException e) {
                return null;
            }
        }

        private Parsed fetch(String abi, String variant) throws IOException {
            if (!validRepo(repo)) return null; // no public repo yet: nothing to look at
            okhttp3.Request req = new okhttp3.Request.Builder()
                    .url("https://api.github.com/repos/" + repo + "/releases/latest")
                    .header("Accept", "application/vnd.github+json").get().build();
            try (okhttp3.Response res = HTTP.newCall(req).execute()) {
                if (res.code() == 404) return null;
                okhttp3.ResponseBody body = res.body();
                if (!res.isSuccessful() || body == null) {
                    throw new KynthosApi.ApiException(res.code(), "Update check failed (HTTP " + res.code() + ")");
                }
                return parseRelease(body.string(), abi, variant);
            }
        }
    }

    Pattern ASSET_NAME = Pattern.compile("^kynthos-([a-z]+)-([A-Za-z0-9_]+(?:-[A-Za-z0-9_]+)?)-(\\d+)\\.apk$");

    /** The asset name's pieces, or null when it does not follow the naming rule. */
    static Asset parseAsset(JsonObject a, String abi, String variant) {
        String name = text(a, "name");
        String url = text(a, "browser_download_url");
        Matcher m = ASSET_NAME.matcher(name);
        if (!m.matches() || !m.group(1).equals(variant) || !m.group(2).equals(abi)) return null;
        if (!url.toLowerCase(Locale.ROOT).startsWith("https://")) return null;
        long size = a.has("size") && a.get("size").isJsonPrimitive() ? a.get("size").getAsLong() : 0;
        return new Asset(name, size, url, Long.parseLong(m.group(3)));
    }

    /** The newest build for {@code abi} and {@code variant} in a "latest release" answer, or null. */
    static Parsed parseRelease(String json, String abi, String variant) throws IOException {
        JsonObject release;
        try {
            JsonElement e = JsonParser.parseString(json);
            if (!e.isJsonObject()) throw new IOException("The release answer is not usable");
            release = e.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("The release answer is not usable");
        }
        if (release.has("draft") && release.get("draft").getAsBoolean()) return null;
        if (release.has("prerelease") && release.get("prerelease").getAsBoolean()) return null;
        JsonElement assets = release.get("assets");
        if (assets == null || !assets.isJsonArray()) return null;
        Asset best = null;
        String sumsUrl = null;
        JsonArray list = assets.getAsJsonArray();
        for (JsonElement el : list) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            String sumsLink = text(obj, "browser_download_url");
            if (UpdateVerify.SUMS_NAME.equals(text(obj, "name"))
                    && sumsLink.toLowerCase(Locale.ROOT).startsWith("https://")) {
                sumsUrl = sumsLink;
            }
            Asset a = parseAsset(el.getAsJsonObject(), abi, variant);
            if (a != null && (best == null || a.versionCode > best.versionCode)) best = a;
        }
        if (best == null) return null;
        KynthosApi.KynthosLatest latest = new KynthosApi.KynthosLatest();
        latest.version_code = best.versionCode;
        latest.version_name = versionName(text(release, "tag_name"));
        latest.size_bytes = best.size;
        latest.notes = text(release, "body");
        Parsed parsed = new Parsed(latest, best);
        parsed.sumsUrl = sumsUrl;
        return parsed;
    }

    /** "v1.2.3" becomes "1.2.3". */
    static String versionName(String tag) {
        String t = tag == null ? "" : tag.trim();
        return t.startsWith("v") || t.startsWith("V") ? t.substring(1) : t;
    }

    static String text(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }
}
