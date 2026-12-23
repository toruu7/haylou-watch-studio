package com.yingsheng.hayloufun.hr;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Private internal storage + automatic MediaStore Downloads backup for Watch 4S HR sessions.
 * External backups in Downloads/XOSS_Merged/hr_backups/ survive uninstalling both apps.
 */
public final class HrSessionStore {

    private static final String DIR_NAME = "hr_sessions";
    private static final int MAX_SESSIONS = 60;

    private HrSessionStore() {}

    private static File getDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /**
     * Saves a session received by broadcast, keyed by startTimeMs. A stored session is only replaced by one with
     * more readings. Returns true if new or updated.
     */
    public static synchronized boolean save(Context ctx, HrAligner.HrSession session) {
        return saveInternal(ctx, session, true);
    }

    public static synchronized boolean saveImported(Context ctx, HrAligner.HrSession session) {
        return saveInternal(ctx, session, false);
    }

    private static boolean saveInternal(Context ctx, HrAligner.HrSession session, boolean writeBackup) {
        if (session == null || session.startTimeMs <= 0L || session.heartrate.length == 0) {
            return false;
        }
        File dir = getDir(ctx);
        File file = new File(dir, "hr_" + session.startTimeMs + ".json");
        if (file.exists()) {
            HrAligner.HrSession existing = readFile(file);
            if (existing != null
                    && existing.endTimeMs == session.endTimeMs
                    && existing.sportType == session.sportType
                    && existing.heartrate.length == session.heartrate.length
                    && Arrays.equals(existing.heartrate, session.heartrate)) {
                return false;
            }
            if (writeBackup && !HrExportGuard.mayReplace(existing, session)) {
                return false;
            }
        }
        byte[] jsonBytes = session.toJson().getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(jsonBytes);
        } catch (IOException e) {
            return false;
        }
        if (writeBackup) {
            backupToDownloadsBestEffort(ctx, session, jsonBytes);
        }
        pruneOld(dir);
        return true;
    }

    private static void backupToDownloadsBestEffort(Context ctx, HrAligner.HrSession session, byte[] jsonBytes) {
        if (Build.VERSION.SDK_INT < 29) return;
        try {
            String dateTag = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date(session.startTimeMs));
            String fname = "hr_" + dateTag + "_" + session.startTimeMs + ".json";
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fname);
            cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/XOSS_Merged/hr_backups");
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return;
            try (OutputStream os = ctx.getContentResolver().openOutputStream(uri)) {
                if (os != null) os.write(jsonBytes);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, done, null, null);
        } catch (Exception ignored) {
        }
    }

    public static synchronized List<HrAligner.HrSession> loadAll(Context ctx) {
        File dir = getDir(ctx);
        File[] files = dir.listFiles();
        List<HrAligner.HrSession> out = new ArrayList<>();
        if (files == null) return out;
        for (File f : files) {
            if (!f.getName().endsWith(".json")) continue;
            HrAligner.HrSession s = readFile(f);
            if (s != null) out.add(s);
        }
        Collections.sort(out, new Comparator<HrAligner.HrSession>() {
            @Override
            public int compare(HrAligner.HrSession a, HrAligner.HrSession b) {
                return Long.compare(b.startTimeMs, a.startTimeMs);
            }
        });
        return out;
    }

    public static synchronized boolean delete(Context ctx, long startTimeMs) {
        File file = new File(getDir(ctx), "hr_" + startTimeMs + ".json");
        return file.exists() && file.delete();
    }

    private static HrAligner.HrSession readFile(File f) {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) {
                baos.write(buf, 0, n);
            }
            return HrAligner.HrSession.fromJson(new String(baos.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return null;
        }
    }

    private static void pruneOld(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= MAX_SESSIONS) return;
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        for (int i = MAX_SESSIONS; i < files.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }
}
