package app.kynthos.home;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Serves the cached game posters of Kynthos's TV home-screen rows to the
 * launcher, read-only. Only files in the poster cache, by plain name, are
 * reachable: no paths, nothing else in the app.
 */
public class TvArtProvider extends ContentProvider {
    private static final String DIR = "tv-art";

    static String authority(Context c) {
        return c.getPackageName() + ".kynthosart";
    }

    /** Poster names are letters, digits, '-', '_' and '.' only. */
    static String safeName(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    static File file(Context c, String name) {
        return new File(new File(c.getCacheDir(), DIR), safeName(name) + ".jpg");
    }

    static Uri uri(Context c, String name) {
        return Uri.parse("content://" + authority(c) + "/" + safeName(name) + ".jpg");
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new FileNotFoundException("Read-only");
        }
        String name = uri.getLastPathSegment();
        if (name == null || !name.equals(safeName(name)) || name.startsWith(".") || uri.getPathSegments().size() != 1) {
            throw new FileNotFoundException("Unknown poster");
        }
        Context c = getContext();
        if (c == null) {
            throw new FileNotFoundException("Not ready");
        }
        File f = new File(new File(c.getCacheDir(), DIR), name);
        if (!f.isFile()) {
            throw new FileNotFoundException(name);
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "image/jpeg";
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
