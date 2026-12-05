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
        Settings.load(ctx); // learning steps and day start, for converting scheduling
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

    private static boolean hasColumn(SQLiteDatabase db, String table, String column) {
        Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")", null);
        try {
            while (c.moveToNext()) if (column.equalsIgnoreCase(c.getString(1))) return true;
            return false;
        } finally { c.close(); }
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

    /**
     * Copies cards with their scheduling (due date, interval, ease, lapses, suspended, FSRS memory state).
     * Cards already in AnkiLite keep their AnkiLite progress (INSERT OR IGNORE).
     */
    private static int copyCards(SQLiteDatabase src, SQLiteDatabase dst) {
        long crtMs = 0;
        Cursor k = src.rawQuery("SELECT crt FROM col", null);
        try { if (k.moveToFirst()) crtMs = k.getLong(0) * 1000; } finally { k.close(); }
        int steps = Settings.learnSteps.length;

        SQLiteStatement st = dst.compileStatement("INSERT OR IGNORE INTO cards(id, nid, did, ord, type, due, ivl, ease,"
                + " reps, lapses, step, susp, stab, diff) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
        Cursor c = src.rawQuery("SELECT id, nid, CASE WHEN odid != 0 THEN odid ELSE did END, ord, type, queue,"
                + " CASE WHEN odid != 0 AND odue != 0 THEN odue ELSE due END, ivl, factor, reps, lapses, left, data FROM cards", null);
        int n = 0;
        try {
            while (c.moveToNext()) {
                int type = c.getInt(4), queue = c.getInt(5);
                long due = c.getLong(6);
                int ivl = Math.max(0, c.getInt(7)), factor = c.getInt(8), left = c.getInt(11);
                long dueMs = 0;
                int step = 0;
                if (type == 2) {
                    // review: days since the collection was created
                    dueMs = Sched.dayStart(crtMs + due * Sched.DAY + Sched.HOUR);
                } else if (type == 1 || type == 3) {
                    // learning: epoch seconds (queue 1), or a day number for day-long steps (queue 3)
                    dueMs = queue == 3 ? Sched.dayStart(crtMs + due * Sched.DAY + Sched.HOUR) : due * 1000;
                    step = type == 1 ? Math.max(0, Math.min(steps - 1, steps - left % 1000)) : 0;
                } else {
                    type = 0;
                }
                double s = 0, d = 0;
                String data = c.isNull(12) ? "" : c.getString(12);
                if (data.startsWith("{")) {
                    try {
                        JSONObject j = new JSONObject(data);
                        s = j.optDouble("s", 0); d = j.optDouble("d", 0);
                        if (Double.isNaN(s)) s = 0;
                        if (Double.isNaN(d)) d = 0;
                    } catch (Exception ignored) { }
                }
                st.clearBindings();
                st.bindLong(1, c.getLong(0));
                st.bindLong(2, c.getLong(1));
                st.bindLong(3, c.getLong(2));
                st.bindLong(4, c.getLong(3));
                st.bindLong(5, type);
                st.bindLong(6, dueMs);
                st.bindLong(7, type == 2 || type == 3 ? Math.max(1, ivl) : 0);
                st.bindLong(8, factor > 0 ? factor : 2500);
                st.bindLong(9, c.getInt(9));
                st.bindLong(10, c.getInt(10));
                st.bindLong(11, step);
                st.bindLong(12, queue == -1 ? 1 : 0);
                st.bindDouble(13, s);
                st.bindDouble(14, d);
                st.executeInsert();
                n++;
            }
        } finally { c.close(); st.close(); }
        copyRevlog(src, dst);
        return n;
    }

    /** Review history, for statistics. Anki's revlog ids (ms timestamps) keep re-imports from duplicating it. */
    private static void copyRevlog(SQLiteDatabase src, SQLiteDatabase dst) {
        if (!hasTable(src, "revlog")) return;
        // Some exporters write a revlog without the standard columns; history is optional, so skip it then.
        for (String col : new String[]{"ease", "type", "ivl", "lastIvl", "time"}) {
            if (!hasColumn(src, "revlog", col)) return;
        }
        if (!hasColumn(src, "cards", "odid")) return;
        SQLiteStatement st = dst.compileStatement("INSERT OR IGNORE INTO revlog(id, at, cid, did, ease, type, ivl, lastIvl, ms)"
                + " VALUES(?,?,?,?,?,?,?,?,?)");
        Cursor c = src.rawQuery("SELECT r.id, r.cid, r.ease, r.type, r.ivl, r.lastIvl, r.time,"
                + " CASE WHEN c.odid != 0 THEN c.odid ELSE c.did END FROM revlog r JOIN cards c ON c.id = r.cid", null);
        try {
            while (c.moveToNext()) {
                int ease = c.getInt(2), type = c.getInt(3);
                if (ease < 1 || ease > 4 || type > 3) continue; // manual reschedules etc.
                // Anki: 0 learn, 1 review, 2 relearn, 3 early review -> card type before answering
                int ours = type == 0 ? Sched.LEARNING : type == 2 ? Sched.RELEARNING : Sched.REVIEW;
                st.clearBindings();
                st.bindLong(1, c.getLong(0));
                st.bindLong(2, c.getLong(0));
                st.bindLong(3, c.getLong(1));
                st.bindLong(4, c.getLong(7));
                st.bindLong(5, ease);
                st.bindLong(6, ours);
                st.bindLong(7, Math.max(0, c.getInt(4)));
                st.bindLong(8, Math.max(0, c.getInt(5)));
                st.bindLong(9, Math.max(0, Math.min(60000, c.getLong(6))));
                st.executeInsert();
            }
        } finally { c.close(); st.close(); }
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
