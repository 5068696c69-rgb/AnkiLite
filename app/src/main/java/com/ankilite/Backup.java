package com.ankilite;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Iterator;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Full backups of AnkiLite's own data: the database (decks, cards, progress, history),
 * the settings and optionally the media files, in one .zip.
 */
final class Backup {
    private static final String DB_ENTRY = "ankilite.db", SETTINGS_ENTRY = "settings.json", MEDIA_DIR = "media/";

    static String create(Context ctx, OutputStream out, boolean media, ApkgImporter.Progress pr) throws IOException {
        File db = ctx.getDatabasePath("ankilite.db");
        int files = 0;
        ZipOutputStream zip = new ZipOutputStream(out);
        try {
            pr.on("Saving database…");
            synchronized (Db.class) {
                Db.closeInstance(); // a closed database file is consistent and safe to copy
                if (db.exists()) addFile(zip, DB_ENTRY, db);
            }
            zip.putNextEntry(new ZipEntry(SETTINGS_ENTRY));
            zip.write(settingsJson(ctx).getBytes("UTF-8"));
            zip.closeEntry();
            if (media) {
                File[] list = Db.mediaDir(ctx).listFiles();
                if (list != null) for (File f : list) {
                    if (!f.isFile()) continue;
                    addFile(zip, MEDIA_DIR + f.getName(), f);
                    if (++files % 50 == 0) pr.on("Saving media… " + files + "/" + list.length);
                }
            }
        } finally {
            zip.close();
        }
        return "Backup saved" + (media ? " with " + files + " media files." : " (without media files).");
    }

    /** Replaces all AnkiLite data with the backup. Media files in the backup are added; others are kept. */
    static String restore(Context ctx, InputStream in, ApkgImporter.Progress pr) throws IOException {
        File tmp = new File(ctx.getCacheDir(), "restore.db");
        tmp.delete();
        String settings = null;
        int media = 0;
        File mediaDir = Db.mediaDir(ctx);
        ZipInputStream zip = new ZipInputStream(in);
        try {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String name = e.getName();
                if (name.equals(DB_ENTRY)) {
                    pr.on("Reading database…");
                    copy(zip, tmp);
                } else if (name.equals(SETTINGS_ENTRY)) {
                    settings = new String(readAll(zip), "UTF-8");
                } else if (name.startsWith(MEDIA_DIR) && !e.isDirectory()) {
                    String file = name.substring(MEDIA_DIR.length());
                    if (file.isEmpty() || file.contains("/") || file.contains("\\") || file.startsWith("..")) continue;
                    copy(zip, new File(mediaDir, file));
                    if (++media % 50 == 0) pr.on("Restoring media… " + media);
                }
            }
        } finally {
            zip.close();
        }
        if (!tmp.exists()) throw new IOException("This file is not an AnkiLite backup.");
        checkDatabase(tmp);

        pr.on("Restoring…");
        synchronized (Db.class) {
            Db.closeInstance();
            File db = ctx.getDatabasePath("ankilite.db");
            for (String suffix : new String[]{"-wal", "-shm", "-journal"}) new File(db.getPath() + suffix).delete();
            copyFile(tmp, db);
            tmp.delete();
        }
        Db.get(ctx).getWritableDatabase(); // upgrades an older backup to the current database version
        if (settings != null) restoreSettings(ctx, settings);
        return "Backup restored" + (media > 0 ? " with " + media + " media files." : ".");
    }

    private static void checkDatabase(File f) throws IOException {
        SQLiteDatabase db;
        try {
            db = SQLiteDatabase.openDatabase(f.getPath(), null, SQLiteDatabase.OPEN_READONLY);
        } catch (Exception e) {
            f.delete();
            throw new IOException("The backup's database is damaged.");
        }
        try {
            if (db.getVersion() > Db.VERSION) {
                throw new IOException("This backup was made by a newer AnkiLite. Update the app first.");
            }
            Cursor c = db.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name IN ('cards','notes','decks')", null);
            try {
                if (!c.moveToFirst() || c.getInt(0) < 3) throw new IOException("This file is not an AnkiLite backup.");
            } finally { c.close(); }
        } catch (IOException e) {
            db.close();
            f.delete();
            throw e;
        }
        db.close();
    }

    private static String settingsJson(Context ctx) {
        JSONObject j = new JSONObject();
        try {
            for (Map.Entry<String, ?> en : Settings.prefs(ctx).getAll().entrySet()) {
                Object v = en.getValue();
                JSONObject item = new JSONObject();
                item.put("t", v instanceof Integer ? "i" : v instanceof Boolean ? "b" : v instanceof Long ? "l"
                        : v instanceof Float ? "f" : "s");
                item.put("v", v);
                j.put(en.getKey(), item);
            }
        } catch (Exception ignored) { }
        return j.toString();
    }

    private static void restoreSettings(Context ctx, String json) {
        try {
            JSONObject j = new JSONObject(json);
            SharedPreferences.Editor ed = Settings.prefs(ctx).edit().clear();
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject item = j.getJSONObject(k);
                String t = item.getString("t");
                if (t.equals("i")) ed.putInt(k, item.getInt("v"));
                else if (t.equals("b")) ed.putBoolean(k, item.getBoolean("v"));
                else if (t.equals("l")) ed.putLong(k, item.getLong("v"));
                else if (t.equals("f")) ed.putFloat(k, (float) item.getDouble("v"));
                else ed.putString(k, item.getString("v"));
            }
            ed.apply();
        } catch (Exception ignored) {
            // settings are optional; the data itself is restored
        }
    }

    // ---------- helpers ----------

    private static void addFile(ZipOutputStream zip, String name, File f) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        InputStream in = new FileInputStream(f);
        try { pipe(in, zip); } finally { in.close(); }
        zip.closeEntry();
    }

    private static void copy(InputStream in, File dest) throws IOException {
        OutputStream out = new FileOutputStream(dest);
        try { pipe(in, out); } finally { out.close(); }
    }

    private static void copyFile(File src, File dest) throws IOException {
        InputStream in = new FileInputStream(src);
        try { copy(in, dest); } finally { in.close(); }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        pipe(in, bo);
        return bo.toByteArray();
    }

    static void pipe(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
