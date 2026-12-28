package app.kynthos.home;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Album art that a media app gives as a web address (Spotify does), for the Now Playing card and sheet.
 * Local content and file addresses are read elsewhere (MediaListener); this takes only http and https.
 * The decisions (which addresses to try, whether a download is too big, how far to shrink it) are pure
 * and unit tested; {@link #fetch} does the network and must be called off the main thread.
 */
final class MediaArt {
    /** A cover bigger than this is refused, so a wrong address cannot fill the TV's memory. */
    static final int MAX_BYTES = 2 * 1024 * 1024;
    /** The longest side a cover is shrunk to: the card shows 6.4 and the sheet 13 percent of the screen width. */
    static final int TARGET_PX = 512;
    private static final int TIMEOUT_MS = 6000;
    private static final int CACHE_ENTRIES = 6;

    enum Scheme { HTTPS, HTTP, OTHER }

    /** Created on first use, so the pure rules below load in a plain JVM test. */
    private static final class Cache {
        static final LruCache<String, Bitmap> BY_ADDRESS = new LruCache<>(CACHE_ENTRIES);
    }

    private MediaArt() {}

    // ------------------------------------------------------------------ decisions (pure)

    static Scheme schemeOf(String uri) {
        if (uri == null) return Scheme.OTHER;
        String u = uri.trim().toLowerCase(Locale.US);
        if (u.startsWith("https://")) return Scheme.HTTPS;
        if (u.startsWith("http://")) return Scheme.HTTP;
        return Scheme.OTHER;
    }

    /**
     * True for an address this class loads: http or https with a host and no embedded login, and a
     * host that is not on this device or a home or private network (an app could otherwise point
     * the cover at the PC's own API or another LAN device).
     */
    static boolean isWebArt(String uri) {
        if (schemeOf(uri) == Scheme.OTHER) return false;
        try {
            URI u = new URI(uri.trim());
            String host = u.getHost();
            return host != null && !host.isEmpty() && u.getUserInfo() == null && !isPrivateHost(host);
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    /** localhost, a .local name, or a loopback, private, link-local or Tailscale (100.64/10) IP literal. */
    static boolean isPrivateHost(String host) {
        String h = host.trim().toLowerCase(Locale.US);
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        if (h.equals("localhost") || h.endsWith(".localhost") || h.endsWith(".local")) return true;
        if (h.contains(":")) {
            return h.equals("::1") || h.equals("::") || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80");
        }
        String[] p = h.split("\\.");
        if (p.length != 4) return false;
        int a;
        int b;
        try {
            a = Integer.parseInt(p[0]);
            b = Integer.parseInt(p[1]);
        } catch (NumberFormatException e) {
            return false;
        }
        return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b >= 16 && b <= 31)
                || (a == 192 && b == 168) || (a == 100 && b >= 64 && b <= 127);
    }

    /** The addresses to try, in order: https first (an http address is tried as https, then as given). */
    static List<String> candidates(String uri) {
        if (!isWebArt(uri)) return Collections.emptyList();
        String u = uri.trim();
        List<String> out = new ArrayList<>();
        if (schemeOf(u) == Scheme.HTTP) out.add("https://" + u.substring("http://".length()));
        out.add(u);
        return out;
    }

    /** A declared length over the cap is refused before any byte is read; an unknown length (-1) is allowed. */
    static boolean lengthAllowed(long declaredBytes, int maxBytes) {
        return declaredBytes <= maxBytes;
    }

    /** The power-of-two shrink that keeps the longer side at or above {@code targetPx}. */
    static int sampleSize(int width, int height, int targetPx) {
        int longest = Math.max(width, height);
        int sample = 1;
        while (longest / (sample * 2) >= targetPx) sample *= 2;
        return sample;
    }

    // ------------------------------------------------------------------ the network

    /** The cover at this address, or null on any failure. Blocks: never call it on the main thread. */
    static Bitmap fetch(String uri) {
        List<String> tries = candidates(uri);
        for (String u : tries) {
            Bitmap hit = Cache.BY_ADDRESS.get(u);
            if (hit != null) return hit;
        }
        for (String u : tries) {
            Bitmap b = download(u);
            if (b != null) {
                Cache.BY_ADDRESS.put(u, b);
                return b;
            }
        }
        return null;
    }

    private static Bitmap download(String address) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(address).openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(true);
            if (c.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            if (!lengthAllowed(c.getContentLengthLong(), MAX_BYTES)) return null;
            byte[] data = readCapped(c.getInputStream(), MAX_BYTES);
            return data == null ? null : decode(data);
        } catch (IOException | RuntimeException e) {
            return null; // no cover: the card keeps its plain tile
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** All the bytes, or null when the stream is longer than the cap. */
    private static byte[] readCapped(InputStream in, int cap) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = s.read(buf)) > 0; ) {
                if (out.size() + n > cap) return null;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static Bitmap decode(byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, TARGET_PX);
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }
}
