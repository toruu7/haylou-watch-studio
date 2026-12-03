package com.yingsheng.hayloufun.hr;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal zero-dependency read-only ContentProvider serving staged merged .fit files
 * from filesDir/ready_to_upload/ to the embedded Strava WebView file chooser so
 * Chromium's sandboxed renderer on Android 14-17 receives clean content:// URIs with
 * exact .fit display name and byte length.
 */
public final class MergedFitProvider extends ContentProvider {

    public static final String AUTHORITY = "com.yingsheng.hayloufun.hr.fitprovider";

    public static Uri uriForFileName(String fileName) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(XossSyncStore.sanitizeFileName(fileName))
                .build();
    }

    public static Uri uriForShareCard(String pngFileName) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("card")
                .appendPath(XossSyncStore.sanitizeFileName(pngFileName))
                .build();
    }

    public static Uri uriForGpxExport(String gpxFileName) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("gpx")
                .appendPath(XossSyncStore.sanitizeFileName(gpxFileName))
                .build();
    }

    public static File getGpxExportDir(android.content.Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "gpx_exports");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolveFile(Uri uri) throws FileNotFoundException {
        if (getContext() == null || uri == null) {
            throw new FileNotFoundException("Invalid URI");
        }
        java.util.List<String> segs = uri.getPathSegments();
        if (segs == null || segs.isEmpty()) {
            throw new FileNotFoundException("Empty path");
        }
        File dir;
        String name;
        if (segs.size() == 2 && "card".equals(segs.get(0))) {
            dir = RideCardExporter.getShareCardsDir(getContext());
            name = segs.get(1);
        } else if (segs.size() == 2 && "gpx".equals(segs.get(0))) {
            dir = getGpxExportDir(getContext());
            name = segs.get(1);
        } else if (segs.size() == 1) {
            dir = XossSyncStore.getReadyDir(getContext());
            name = segs.get(0);
        } else {
            throw new FileNotFoundException("Unsupported path");
        }
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new FileNotFoundException("Invalid filename");
        }
        File target = new File(dir, name);
        if (!target.isFile()) {
            throw new FileNotFoundException("Staged file not found: " + name);
        }
        return target;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = resolveFile(uri);
            String[] cols = (projection != null && projection.length > 0)
                    ? projection
                    : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor cur = new MatrixCursor(cols, 1);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                    row[i] = f.getName();
                } else if (OpenableColumns.SIZE.equals(cols[i])) {
                    row[i] = f.length();
                } else {
                    row[i] = null;
                }
            }
            cur.addRow(row);
            return cur;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override
    public String getType(Uri uri) {
        if (uri != null && uri.getLastPathSegment() != null) {
            String low = uri.getLastPathSegment().toLowerCase(java.util.Locale.US);
            if (low.endsWith(".png")) return "image/png";
            if (low.endsWith(".gpx")) return "application/gpx+xml";
        }
        return "application/octet-stream";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolveFile(uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}
