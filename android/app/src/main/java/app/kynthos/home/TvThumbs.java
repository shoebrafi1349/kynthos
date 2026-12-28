package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The picture channel from the TV to the phone's pickers (round 67): a small JPEG of every album photo and every saved
 * sketch, put on the hub ({@code PUT /tv/thumb/{kind}/{ref}}, 320 px on the long side, at most 40 KB). {@link #sync}
 * runs with every wall push, so a new photo or sketch gets its thumbnail, a removed one loses it, and the first run
 * after an update is the one-time backfill. What was sent is remembered by file name and time, so nothing is sent
 * twice; if the hub no longer holds the first one (it forgets them when it restarts) everything is sent again.
 * The size and name rules are pure and unit tested.
 */
final class TvThumbs {
    static final String TAG = "TvThumbs";
    static final int MAX_PX = 320;
    static final int MAX_BYTES = 40 * 1024;
    static final int MAX_REF = 80;
    private static final String PREFS = "kynthos_thumbs";
    private static final String KEY_SENT = "sent";
    private static final long VERIFY_EVERY_MS = 5 * 60_000L;
    /** A pause between uploads, so a backfill stays well under the hub's per-second limit. */
    private static final long GAP_MS = 80L;
    private static final Object LOCK = new Object();
    private static long verifiedAt;

    private TvThumbs() {}

    /** The hub's rule for a thumbnail name: plain file-name characters, 1 to 80, no leading dot. */
    static boolean validRef(String ref) {
        if (ref == null || ref.isEmpty() || ref.length() > MAX_REF || ref.charAt(0) == '.') return false;
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    /** The size a w by h picture is shrunk to so its long side is {@link #MAX_PX} (never enlarged). */
    static int[] scaledSize(int w, int h) {
        if (w <= 0 || h <= 0) return new int[]{1, 1};
        int longSide = Math.max(w, h);
        if (longSide <= MAX_PX) return new int[]{w, h};
        float s = MAX_PX / (float) longSide;
        return new int[]{Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s))};
    }

    /** What a thumbnail is worth keeping at: lower the JPEG quality until the picture fits {@link #MAX_BYTES}. */
    static final int[] QUALITIES = {80, 70, 60, 50, 40, 30};

    /** The sketch paper colour a transparent picture is painted on before it becomes a JPEG. */
    static final int PAPER = 0xFFF4F1EA;

    /** The picture as a JPEG thumbnail, or null when no quality fits the size cap. */
    static byte[] encode(Bitmap source) {
        if (source == null) return null;
        int[] size = scaledSize(source.getWidth(), source.getHeight());
        Bitmap scaled = size[0] == source.getWidth() && size[1] == source.getHeight()
                ? source : Bitmap.createScaledBitmap(source, size[0], size[1], true);
        // JPEG has no transparency: a sketch drawn on a clear background turned black (2026-11-15). Paint it on
        // the sketch paper colour first. Photos have no alpha and are left as they are.
        Bitmap small = scaled;
        if (scaled.hasAlpha()) {
            small = Bitmap.createBitmap(scaled.getWidth(), scaled.getHeight(), Bitmap.Config.ARGB_8888);
            android.graphics.Canvas paper = new android.graphics.Canvas(small);
            paper.drawColor(PAPER);
            paper.drawBitmap(scaled, 0, 0, null);
            if (scaled != source) scaled.recycle();
        }
        try {
            for (int q : QUALITIES) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                if (!small.compress(Bitmap.CompressFormat.JPEG, q, out)) return null;
                if (out.size() <= MAX_BYTES) return out.toByteArray();
            }
            return null;
        } finally {
            if (small != source) small.recycle();
        }
    }

    /** One thing to have a thumbnail of: its kind, its ref and the file it comes from. */
    static final class Item {
        final String kind;
        final String ref;
        final File file;

        Item(String kind, String ref, File file) {
            this.kind = kind;
            this.ref = ref;
            this.file = file;
        }

        String key() {
            return kind + "/" + ref;
        }

        String stamp() {
            return file.lastModified() + ":" + file.length();
        }
    }

    /** What should have a thumbnail now: the album's photos and the kept sketches, valid names only. */
    static List<Item> wanted(Context c, KynthosWall wall) {
        List<Item> out = new ArrayList<>();
        for (KynthosWall.Photo p : wall.album) {
            File f = new File(WallStore.albumDir(c), p.ref);
            if (f.isFile() && validRef(p.ref)) out.add(new Item("album", p.ref, f));
        }
        for (File f : SketchStore.distinctList(c)) {
            String id = SketchStore.idOf(f);
            if (validRef(id)) out.add(new Item("sketch", id, f));
        }
        return out;
    }

    /** What is to be sent and what is to be removed, given the {@code sent} record (key to stamp). Pure. */
    static void plan(List<Item> wanted, Map<String, String> sent, List<Item> toSend, List<String> toRemove) {
        List<String> keys = new ArrayList<>();
        for (Item i : wanted) {
            keys.add(i.key());
            if (!i.stamp().equals(sent.get(i.key()))) toSend.add(i);
        }
        for (String k : sent.keySet()) if (!keys.contains(k)) toRemove.add(k);
    }

    // ------------------------------------------------------------ the record of what was sent

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static Map<String, String> loadSent(Context c) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            JsonElement e = JsonParser.parseString(prefs(c).getString(KEY_SENT, "{}"));
            if (!e.isJsonObject()) return out;
            for (Map.Entry<String, JsonElement> en : e.getAsJsonObject().entrySet()) {
                if (en.getValue().isJsonPrimitive()) out.put(en.getKey(), en.getValue().getAsString());
            }
        } catch (RuntimeException ex) {
            out.clear();
        }
        return out;
    }

    private static void saveSent(Context c, Map<String, String> sent) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, String> e : sent.entrySet()) o.addProperty(e.getKey(), e.getValue());
        prefs(c).edit().putString(KEY_SENT, o.toString()).apply();
    }

    // ------------------------------------------------------------ doing it

    private static Bitmap decode(File f) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= MAX_PX) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
    }

    /**
     * Brings the hub's thumbnails in line with the album and the sketches. Blocking, with network calls: run it off the
     * main thread (WallSync does). Throws when the hub cannot be reached; what was sent so far stays recorded.
     */
    static void sync(Context c, KynthosApi api) throws IOException {
        synchronized (LOCK) {
            Map<String, String> sent = loadSent(c);
            long now = System.currentTimeMillis();
            if (!sent.isEmpty() && now - verifiedAt > VERIFY_EVERY_MS) {
                verifiedAt = now;
                String first = sent.keySet().iterator().next();
                int slash = first.indexOf('/');
                if (slash > 0 && !api.tvThumbExists(first.substring(0, slash), first.substring(slash + 1))) {
                    sent.clear(); // the hub restarted and forgot them: send everything again
                }
            }
            List<Item> toSend = new ArrayList<>();
            List<String> toRemove = new ArrayList<>();
            plan(wanted(c, WallStore.load(c)), sent, toSend, toRemove);
            try {
                for (String key : toRemove) {
                    int slash = key.indexOf('/');
                    api.tvThumbDelete(key.substring(0, slash), key.substring(slash + 1));
                    sent.remove(key);
                }
                for (Item i : toSend) {
                    Bitmap b = decode(i.file);
                    byte[] jpeg = b == null ? null : encode(b);
                    if (b != null) b.recycle();
                    if (jpeg == null) {
                        Log.w(TAG, i.key() + " could not be made into a thumbnail");
                        sent.put(i.key(), i.stamp()); // do not try again until the file changes
                        continue;
                    }
                    api.tvThumbPut(i.kind, i.ref, jpeg);
                    sent.put(i.key(), i.stamp());
                    try {
                        Thread.sleep(GAP_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            } finally {
                saveSent(c, sent);
            }
        }
    }
}
