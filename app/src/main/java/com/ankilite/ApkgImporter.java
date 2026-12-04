package com.ankilite;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;

import com.github.luben.zstd.ZstdInputStream;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Imports .apkg / .colpkg files in every format current Anki produces:
 *  - modern:  collection.anki21b (zstd, schema 18) + zstd media + protobuf media list
 *  - legacy:  collection.anki21 / collection.anki2 (schema 11) + JSON media list
 */
final class ApkgImporter {
    interface Progress { void on(String msg); }

    static String run(Context ctx, Uri uri, Progress pr) throws Exception {
        File cache = ctx.getCacheDir();
        File apkg = new File(cache, "import.apkg");
        File col = new File(cache, "import.db");
        deleteDb(col);

        pr.on("Copying file…");
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("Could not open the file.");
        try {
            OutputStream out = new FileOutputStream(apkg);
            try { copy(in, out); } finally { out.close(); }
        } finally { in.close(); }

        ZipFile zip;
        try {
            zip = new ZipFile(apkg);
        } catch (IOException e) {
            throw new IOException("This file is not an Anki deck (.apkg).");
        }
        try {
            ZipEntry e = zip.getEntry("collection.anki21b");
            if (e == null) e = zip.getEntry("collection.anki21");
            if (e == null) e = zip.getEntry("collection.anki2");
            if (e == null) throw new IOException("No Anki collection found inside this file.");

            pr.on("Unpacking collection…");
            extract(zip, e, col);

            SQLiteDatabase src = SQLiteDatabase.openDatabase(col.getPath(), null,
                    SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            SQLiteDatabase dst = Db.get(ctx).getWritableDatabase();
            int notes, cards;
            dst.beginTransaction();
            try {
                pr.on("Importing note types and decks…");
                if (hasTable(src, "notetypes")) importModernMeta(src, dst);
                else importLegacyMeta(src, dst);
                pr.on("Importing notes…");
                notes = copyNotes(src, dst);
                pr.on("Importing cards…");
                cards = copyCards(src, dst);
                dst.setTransactionSuccessful();
            } finally {
                dst.endTransaction();
                src.close();
            }

            pr.on("Importing media…");
            int media = importMedia(ctx, zip, pr);
            return "Imported " + notes + " notes, " + cards + " cards and " + media + " media files.";
        } finally {
            zip.close();
            apkg.delete();
            deleteDb(col);
        }
    }

    // ---------- collection ----------

    private static boolean hasTable(SQLiteDatabase db, String name) {
        Cursor c = db.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name=?", new String[]{name});
        try { return c.moveToFirst() && c.getInt(0) > 0; } finally { c.close(); }
    }

    /** Schema 18 (Anki 2.1.28+): separate tables with protobuf configs. */
    private static void importModernMeta(SQLiteDatabase src, SQLiteDatabase dst) {
        Cursor c = src.rawQuery("SELECT id, name, config FROM notetypes", null);
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                byte[] cfg = c.getBlob(2);
                // Notetype.Config: 1 = kind (0 normal, 1 cloze), 3 = css
                putNotetype(dst, id, c.getString(1), (int) Proto.varint(cfg, 1, 0), Proto.str(cfg, 3, ""));
            }
        } finally { c.close(); }

        c = src.rawQuery("SELECT ntid, ord, name FROM fields", null);
        try {
            while (c.moveToNext()) putField(dst, c.getLong(0), c.getInt(1), c.getString(2));
        } finally { c.close(); }

        c = src.rawQuery("SELECT ntid, ord, name, config FROM templates", null);
        try {
            while (c.moveToNext()) {
                byte[] cfg = c.getBlob(3);
                // Template.Config: 1 = question format, 2 = answer format
                putTemplate(dst, c.getLong(0), c.getInt(1), c.getString(2),
                        Proto.str(cfg, 1, ""), Proto.str(cfg, 2, ""));
            }
        } finally { c.close(); }

        c = src.rawQuery("SELECT id, name FROM decks", null);
        try {
            while (c.moveToNext()) putDeck(dst, c.getLong(0), c.getString(1).replace("\u001f", "::"));
        } finally { c.close(); }
    }

    /** Schema 11: JSON in the col table. */
    private static void importLegacyMeta(SQLiteDatabase src, SQLiteDatabase dst) throws Exception {
        Cursor c = src.rawQuery("SELECT models, decks FROM col", null);
        String modelsJson, decksJson;
        try {
            if (!c.moveToFirst()) throw new IOException("Empty collection.");
            modelsJson = c.getString(0);
            decksJson = c.getString(1);
        } finally { c.close(); }

        JSONObject models = new JSONObject(modelsJson);
        Iterator<String> it = models.keys();
        while (it.hasNext()) {
            String key = it.next();
            JSONObject m = models.getJSONObject(key);
            long id = m.optLong("id", Long.parseLong(key));
            putNotetype(dst, id, m.optString("name"), m.optInt("type", 0), m.optString("css", ""));
            JSONArray flds = m.optJSONArray("flds");
            if (flds != null) for (int i = 0; i < flds.length(); i++) {
                JSONObject f = flds.getJSONObject(i);
                putField(dst, id, f.optInt("ord", i), f.optString("name"));
            }
            JSONArray tmpls = m.optJSONArray("tmpls");
            if (tmpls != null) for (int i = 0; i < tmpls.length(); i++) {
                JSONObject t = tmpls.getJSONObject(i);
                putTemplate(dst, id, t.optInt("ord", i), t.optString("name"), t.optString("qfmt"), t.optString("afmt"));
            }
        }

        JSONObject decks = new JSONObject(decksJson);
        it = decks.keys();
        while (it.hasNext()) {
            String key = it.next();
            JSONObject d = decks.getJSONObject(key);
            putDeck(dst, d.optLong("id", Long.parseLong(key)), d.optString("name"));
        }
    }

    private static void putNotetype(SQLiteDatabase dst, long id, String name, int kind, String css) {
        ContentValues v = new ContentValues();
        v.put("id", id); v.put("name", name); v.put("kind", kind); v.put("css", css);
        dst.insertWithOnConflict("notetypes", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        String[] a = {String.valueOf(id)};
        dst.delete("fields", "ntid=?", a);
        dst.delete("templates", "ntid=?", a);
    }

    private static void putField(SQLiteDatabase dst, long ntid, int ord, String name) {
        ContentValues v = new ContentValues();
        v.put("ntid", ntid); v.put("ord", ord); v.put("name", name);
        dst.insertWithOnConflict("fields", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void putTemplate(SQLiteDatabase dst, long ntid, int ord, String name, String q, String a) {
        ContentValues v = new ContentValues();
        v.put("ntid", ntid); v.put("ord", ord); v.put("name", name); v.put("qfmt", q); v.put("afmt", a);
        dst.insertWithOnConflict("templates", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void putDeck(SQLiteDatabase dst, long id, String name) {
        ContentValues v = new ContentValues();
        v.put("id", id); v.put("name", name);
        dst.insertWithOnConflict("decks", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static int copyNotes(SQLiteDatabase src, SQLiteDatabase dst) {
        SQLiteStatement st = dst.compileStatement("INSERT OR REPLACE INTO notes(id, mid, flds, tags, guid) VALUES(?,?,?,?,?)");
        Cursor c = src.rawQuery("SELECT id, mid, flds, tags, guid FROM notes", null);
        int n = 0;
        try {
            while (c.moveToNext()) {
                st.clearBindings();
                st.bindLong(1, c.getLong(0));
                st.bindLong(2, c.getLong(1));
                st.bindString(3, c.isNull(2) ? "" : c.getString(2));
                st.bindString(4, c.isNull(3) ? "" : c.getString(3));
                if (c.isNull(4)) st.bindNull(5); else st.bindString(5, c.getString(4));
                st.executeInsert();
                n++;
            }
        } finally { c.close(); st.close(); }
        return n;
    }

    private static int copyCards(SQLiteDatabase src, SQLiteDatabase dst) {
        // Keep existing progress if the same deck is imported again (INSERT OR IGNORE).
        SQLiteStatement st = dst.compileStatement("INSERT OR IGNORE INTO cards(id, nid, did, ord) VALUES(?,?,?,?)");
        Cursor c = src.rawQuery("SELECT id, nid, CASE WHEN odid != 0 THEN odid ELSE did END, ord FROM cards", null);
        int n = 0;
        try {
            while (c.moveToNext()) {
                st.clearBindings();
                st.bindLong(1, c.getLong(0));
                st.bindLong(2, c.getLong(1));
                st.bindLong(3, c.getLong(2));
                st.bindLong(4, c.getLong(3));
                st.executeInsert();
                n++;
            }
        } finally { c.close(); st.close(); }
        return n;
    }

    // ---------- media ----------

    private static int importMedia(Context ctx, ZipFile zip, Progress pr) throws Exception {
        ZipEntry me = zip.getEntry("media");
        if (me == null) return 0;
        byte[] raw = readAll(maybeZstd(zip.getInputStream(me)));

        Map<String, String> map = new LinkedHashMap<>(); // zip entry name -> real file name
        int k = 0;
        while (k < raw.length && Character.isWhitespace(raw[k])) k++;
        if (k < raw.length && raw[k] == '{') {
            JSONObject j = new JSONObject(new String(raw, "UTF-8"));
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                String key = it.next();
                map.put(key, j.getString(key));
            }
        } else if (raw.length > 0) {
            // MediaEntries { repeated MediaEntry entries = 1; }
            // MediaEntry { string name = 1; uint32 size = 2; bytes sha1 = 3; optional uint32 legacy_zip_filename = 255; }
            List<byte[]> entries = Proto.repeated(raw, 1);
            for (int i = 0; i < entries.size(); i++) {
                byte[] en = entries.get(i);
                long legacy = Proto.varint(en, 255, -1);
                map.put(String.valueOf(legacy >= 0 ? legacy : i), Proto.str(en, 1, null));
            }
        }

        File dir = Db.mediaDir(ctx);
        int n = 0, total = map.size();
        for (Map.Entry<String, String> en : map.entrySet()) {
            String name = en.getValue();
            if (name == null || name.isEmpty()) continue;
            ZipEntry ze = zip.getEntry(en.getKey());
            if (ze == null) continue;
            String safe = name.replace('/', '_').replace('\\', '_');
            extract(zip, ze, new File(dir, safe));
            n++;
            if (n % 25 == 0) pr.on("Importing media… " + n + "/" + total);
        }
        return n;
    }

    // ---------- helpers ----------

    private static void extract(ZipFile zip, ZipEntry e, File dest) throws IOException {
        InputStream in = maybeZstd(zip.getInputStream(e));
        try {
            OutputStream out = new FileOutputStream(dest);
            try { copy(in, out); } finally { out.close(); }
        } finally { in.close(); }
    }

    /** Transparently decompresses zstd data (magic 28 B5 2F FD). */
    private static InputStream maybeZstd(InputStream raw) throws IOException {
        BufferedInputStream b = new BufferedInputStream(raw, 1 << 16);
        b.mark(8);
        byte[] h = new byte[4];
        int got = 0;
        while (got < 4) {
            int r = b.read(h, got, 4 - got);
            if (r < 0) break;
            got += r;
        }
        b.reset();
        if (got == 4 && (h[0] & 0xff) == 0x28 && (h[1] & 0xff) == 0xB5 && (h[2] & 0xff) == 0x2F && (h[3] & 0xff) == 0xFD) {
            return new ZstdInputStream(b);
        }
        return b;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            copy(in, o);
            return o.toByteArray();
        } finally { in.close(); }
    }

    private static void deleteDb(File f) {
        f.delete();
        new File(f.getPath() + "-journal").delete();
        new File(f.getPath() + "-wal").delete();
        new File(f.getPath() + "-shm").delete();
    }
}
