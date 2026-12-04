package com.ankilite;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes decks as an Anki package in the classic format (schema 11: collection.anki2 + media),
 * which Anki desktop, AnkiDroid and AnkiLite can all import.
 */
final class Exporter {
    private static final Pattern MEDIA_REF = Pattern.compile(
            "\\[sound:([^\\]]+)\\]|<img[^>]*?src\\s*=\\s*[\"']?([^\"'>\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");

    /**
     * @param in        deck clause "(id,...)" or null for every deck
     * @param schedule  include due dates, intervals and review history
     */
    static String export(Context ctx, OutputStream out, String in, boolean schedule, boolean media,
                         ApkgImporter.Progress pr) throws Exception {
        Settings.load(ctx);
        SQLiteDatabase src = Db.get(ctx).getReadableDatabase();
        File colFile = new File(ctx.getCacheDir(), "export.anki2");
        deleteDb(colFile);
        SQLiteDatabase col = SQLiteDatabase.openOrCreateDatabase(colFile, null);
        Set<String> mediaFiles = new LinkedHashSet<>();
        int notes, cards;
        try {
            pr.on("Writing collection…");
            createSchema(col);
            col.beginTransaction();
            try {
                long now = System.currentTimeMillis();
                // Anki counts review due dates in days since the collection was created: pick a day far back
                long crtMs = Sched.dayStart(now) - 3650L * Sched.DAY;
                String cardWhere = in == null ? "1" : "did IN " + in;
                writeCol(src, col, cardWhere, crtMs / 1000, now);
                notes = writeNotes(src, col, cardWhere, mediaFiles, now);
                cards = writeCards(src, col, cardWhere, schedule, crtMs, now);
                if (schedule) writeRevlog(src, col, cardWhere);
                col.setTransactionSuccessful();
            } finally {
                col.endTransaction();
            }
        } finally {
            col.close();
        }

        ZipOutputStream zip = new ZipOutputStream(out);
        int written = 0;
        try {
            zip.putNextEntry(new ZipEntry("collection.anki2"));
            InputStream fi = new FileInputStream(colFile);
            try { Backup.pipe(fi, zip); } finally { fi.close(); }
            zip.closeEntry();
            JSONObject map = new JSONObject();
            if (media) {
                File dir = Db.mediaDir(ctx);
                for (String name : mediaFiles) {
                    File f = new File(dir, name.replace('/', '_'));
                    if (!f.isFile()) continue;
                    String key = String.valueOf(written++);
                    map.put(key, name);
                    zip.putNextEntry(new ZipEntry(key));
                    InputStream mi = new FileInputStream(f);
                    try { Backup.pipe(mi, zip); } finally { mi.close(); }
                    zip.closeEntry();
                    if (written % 50 == 0) pr.on("Adding media… " + written + "/" + mediaFiles.size());
                }
            }
            zip.putNextEntry(new ZipEntry("media"));
            zip.write(map.toString().getBytes("UTF-8"));
            zip.closeEntry();
        } finally {
            zip.close();
            deleteDb(colFile);
        }
        return "Exported " + notes + " notes, " + cards + " cards" + (media ? " and " + written + " media files." : ".");
    }

    private static void createSchema(SQLiteDatabase db) {
        String[] ddl = {
                "CREATE TABLE col (id integer primary key, crt integer not null, mod integer not null, scm integer not null,"
                        + " ver integer not null, dty integer not null, usn integer not null, ls integer not null,"
                        + " conf text not null, models text not null, decks text not null, dconf text not null, tags text not null)",
                "CREATE TABLE notes (id integer primary key, guid text not null, mid integer not null, mod integer not null,"
                        + " usn integer not null, tags text not null, flds text not null, sfld integer not null,"
                        + " csum integer not null, flags integer not null, data text not null)",
                "CREATE TABLE cards (id integer primary key, nid integer not null, did integer not null, ord integer not null,"
                        + " mod integer not null, usn integer not null, type integer not null, queue integer not null,"
                        + " due integer not null, ivl integer not null, factor integer not null, reps integer not null,"
                        + " lapses integer not null, left integer not null, odue integer not null, odid integer not null,"
                        + " flags integer not null, data text not null)",
                "CREATE TABLE revlog (id integer primary key, cid integer not null, usn integer not null, ivl integer not null,"
                        + " lastIvl integer not null, factor integer not null, time integer not null, type integer not null)",
                "CREATE TABLE graves (usn integer not null, oid integer not null, type integer not null)",
                "CREATE INDEX ix_notes_usn on notes (usn)", "CREATE INDEX ix_cards_usn on cards (usn)",
                "CREATE INDEX ix_revlog_usn on revlog (usn)", "CREATE INDEX ix_cards_nid on cards (nid)",
                "CREATE INDEX ix_cards_sched on cards (did, queue, due)", "CREATE INDEX ix_revlog_cid on revlog (cid)",
                "CREATE INDEX ix_notes_csum on notes (csum)"};
        for (String s : ddl) db.execSQL(s);
        db.setVersion(0);
    }

    private static void writeCol(SQLiteDatabase src, SQLiteDatabase col, String cardWhere, long crt, long now)
            throws JSONException {
        long nowS = now / 1000;
        // note types used by the exported cards
        JSONObject models = new JSONObject();
        Cursor c = src.rawQuery("SELECT id, name, kind, css FROM notetypes WHERE id IN"
                + " (SELECT DISTINCT mid FROM notes WHERE id IN (SELECT nid FROM cards WHERE " + cardWhere + "))", null);
        long firstModel = 0;
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                if (firstModel == 0) firstModel = id;
                JSONObject m = new JSONObject();
                m.put("id", id); m.put("name", c.getString(1)); m.put("type", c.getInt(2));
                m.put("css", c.isNull(3) ? "" : c.getString(3));
                m.put("mod", nowS); m.put("usn", -1); m.put("sortf", 0); m.put("did", 1);
                m.put("latexPre", "\\documentclass[12pt]{article}\n\\special{papersize=3in,5in}\n\\usepackage[utf8]{inputenc}\n"
                        + "\\usepackage{amssymb,amsmath}\n\\pagestyle{empty}\n\\setlength{\\parindent}{0in}\n\\begin{document}\n");
                m.put("latexPost", "\\end{document}");
                m.put("latexsvg", false);
                m.put("tags", new JSONArray()); m.put("vers", new JSONArray());
                JSONArray flds = new JSONArray();
                Cursor f = src.rawQuery("SELECT ord, name FROM fields WHERE ntid=" + id + " ORDER BY ord", null);
                try {
                    while (f.moveToNext()) {
                        JSONObject fo = new JSONObject();
                        fo.put("name", f.getString(1)); fo.put("ord", f.getInt(0)); fo.put("sticky", false);
                        fo.put("rtl", false); fo.put("font", "Arial"); fo.put("size", 20); fo.put("media", new JSONArray());
                        flds.put(fo);
                    }
                } finally { f.close(); }
                m.put("flds", flds);
                JSONArray tmpls = new JSONArray(), req = new JSONArray();
                Cursor t = src.rawQuery("SELECT ord, name, qfmt, afmt FROM templates WHERE ntid=" + id + " ORDER BY ord", null);
                try {
                    while (t.moveToNext()) {
                        JSONObject to = new JSONObject();
                        to.put("name", t.getString(1)); to.put("ord", t.getInt(0));
                        to.put("qfmt", t.isNull(2) ? "" : t.getString(2)); to.put("afmt", t.isNull(3) ? "" : t.getString(3));
                        to.put("did", JSONObject.NULL); to.put("bqfmt", ""); to.put("bafmt", "");
                        tmpls.put(to);
                        req.put(new JSONArray().put(t.getInt(0)).put("any").put(new JSONArray().put(0)));
                    }
                } finally { t.close(); }
                m.put("tmpls", tmpls);
                m.put("req", req);
                models.put(String.valueOf(id), m);
            }
        } finally { c.close(); }

        JSONObject decks = new JSONObject();
        decks.put("1", deck(1, "Default", nowS));
        c = src.rawQuery("SELECT id, name FROM decks WHERE id IN (SELECT DISTINCT did FROM cards WHERE " + cardWhere + ")", null);
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                // parent decks must exist too ("A::B" needs "A")
                String name = c.getString(1);
                decks.put(String.valueOf(id), deck(id, name, nowS));
            }
        } finally { c.close(); }
        addMissingParents(decks, nowS);

        JSONObject dconf = new JSONObject();
        JSONObject d = new JSONObject();
        d.put("id", 1); d.put("name", "Default"); d.put("mod", 0); d.put("usn", 0); d.put("maxTaken", 60);
        d.put("autoplay", true); d.put("timer", 0); d.put("replayq", true); d.put("dyn", false);
        JSONArray steps = new JSONArray();
        for (long s : Settings.learnSteps) steps.put(s / (double) Sched.MIN);
        d.put("new", new JSONObject().put("delays", steps)
                .put("ints", new JSONArray().put(Settings.gradIvl).put(Settings.easyIvl).put(0))
                .put("initialFactor", 2500).put("order", 1).put("perDay", Settings.newPerDay).put("bury", false));
        d.put("rev", new JSONObject().put("perDay", Settings.revPerDay).put("ease4", 1.3).put("ivlFct", 1)
                .put("maxIvl", Settings.maxIvl).put("hardFactor", 1.2).put("bury", false));
        d.put("lapse", new JSONObject().put("delays", new JSONArray().put(Settings.relearn / (double) Sched.MIN))
                .put("mult", 0).put("minInt", 1).put("leechFails", 8).put("leechAction", 1));
        dconf.put("1", d);

        JSONObject conf = new JSONObject();
        conf.put("nextPos", 1); conf.put("estTimes", true); conf.put("activeDecks", new JSONArray().put(1));
        conf.put("sortType", "noteFld"); conf.put("timeLim", 0); conf.put("sortBackwards", false);
        conf.put("addToCur", true); conf.put("curDeck", 1); conf.put("newSpread", 0); conf.put("dueCounts", true);
        conf.put("curModel", firstModel); conf.put("collapseTime", 1200);

        col.execSQL("INSERT INTO col VALUES(1,?,?,?,11,0,0,0,?,?,?,?,'{}')", new Object[]{
                crt, now, now, conf.toString(), models.toString(), decks.toString(), dconf.toString()});
    }

    private static JSONObject deck(long id, String name, long nowS) throws JSONException {
        JSONObject d = new JSONObject();
        d.put("id", id); d.put("name", name); d.put("desc", ""); d.put("mod", nowS); d.put("usn", -1);
        d.put("dyn", 0); d.put("conf", 1); d.put("collapsed", false); d.put("browserCollapsed", false);
        d.put("extendNew", 0); d.put("extendRev", 0);
        for (String k : new String[]{"newToday", "revToday", "lrnToday", "timeToday"}) d.put(k, new JSONArray().put(0).put(0));
        return d;
    }

    private static void addMissingParents(JSONObject decks, long nowS) throws JSONException {
        Set<String> names = new LinkedHashSet<>();
        JSONArray keys = decks.names();
        for (int i = 0; keys != null && i < keys.length(); i++) names.add(decks.getJSONObject(keys.getString(i)).getString("name"));
        long fake = 1000;
        for (String n : new ArrayList<>(names)) {
            String[] parts = n.split("::");
            String path = "";
            for (int i = 0; i < parts.length - 1; i++) {
                path = i == 0 ? parts[0] : path + "::" + parts[i];
                if (names.add(path)) {
                    long id = Math.abs(path.hashCode()) + 2000000000L + fake++;
                    decks.put(String.valueOf(id), deck(id, path, nowS));
                }
            }
        }
    }

    private static int writeNotes(SQLiteDatabase src, SQLiteDatabase col, String cardWhere, Set<String> media, long now)
            throws Exception {
        SQLiteStatement st = col.compileStatement("INSERT INTO notes VALUES(?,?,?,?,-1,?,?,?,?,0,'')");
        Cursor c = src.rawQuery("SELECT id, mid, flds, tags, guid FROM notes WHERE id IN (SELECT nid FROM cards WHERE "
                + cardWhere + ")", null);
        int n = 0;
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String flds = c.isNull(2) ? "" : c.getString(2);
                String sfld = TAGS.matcher(flds.split("\u001f", -1)[0]).replaceAll("");
                String tags = c.isNull(3) ? "" : c.getString(3).trim();
                st.clearBindings();
                st.bindLong(1, id);
                st.bindString(2, c.isNull(4) ? guid(id) : c.getString(4));
                st.bindLong(3, c.getLong(1));
                st.bindLong(4, now / 1000);
                st.bindString(5, tags.isEmpty() ? "" : " " + tags + " ");
                st.bindString(6, flds);
                st.bindString(7, sfld);
                st.bindLong(8, checksum(sfld));
                st.executeInsert();
                Matcher m = MEDIA_REF.matcher(flds);
                while (m.find()) media.add(m.group(1) != null ? m.group(1) : m.group(2));
                n++;
            }
        } finally { c.close(); st.close(); }
        // media referenced directly in templates (e.g. fonts like _font.ttf, images in the card design)
        Cursor t = src.rawQuery("SELECT qfmt || afmt FROM templates", null);
        try {
            while (t.moveToNext()) {
                Matcher m = MEDIA_REF.matcher(t.isNull(0) ? "" : t.getString(0));
                while (m.find()) { String f = m.group(1) != null ? m.group(1) : m.group(2); if (!f.contains("{{")) media.add(f); }
            }
        } finally { t.close(); }
        Cursor css = src.rawQuery("SELECT css FROM notetypes", null);
        Pattern url = Pattern.compile("url\\([\"']?(_[^\"')]+)[\"']?\\)");
        try {
            while (css.moveToNext()) {
                Matcher m = url.matcher(css.isNull(0) ? "" : css.getString(0));
                while (m.find()) media.add(m.group(1));
            }
        } finally { css.close(); }
        return n;
    }

    private static int writeCards(SQLiteDatabase src, SQLiteDatabase col, String cardWhere, boolean schedule,
                                  long crtMs, long now) {
        SQLiteStatement st = col.compileStatement("INSERT INTO cards VALUES(?,?,?,?,?,-1,?,?,?,?,?,?,?,?,0,0,0,?)");
        Cursor c = src.rawQuery("SELECT id, nid, did, ord, type, due, ivl, ease, reps, lapses, step, susp, bury, stab, diff"
                + " FROM cards WHERE " + cardWhere + " ORDER BY nid, ord", null);
        int n = 0, today = Sched.dayKey(now);
        long dayEnd = Sched.dayStart(now) + Sched.DAY;
        int steps = Settings.learnSteps.length;
        try {
            while (c.moveToNext()) {
                int type = c.getInt(4);
                long due = c.getLong(5);
                int queue, left = 0;
                long ankiDue;
                if (!schedule || type == Sched.NEW) {
                    type = 0; queue = 0; ankiDue = ++n;
                } else if (type == Sched.REVIEW) {
                    queue = 2;
                    ankiDue = Math.max(0, Math.round((due - crtMs) / (double) Sched.DAY));
                    n++;
                } else { // learning / relearning
                    int remaining = type == Sched.LEARNING ? Math.max(1, steps - c.getInt(10)) : 1;
                    left = remaining * 1000 + remaining;
                    if (due < dayEnd) { queue = 1; ankiDue = due / 1000; }
                    else { queue = 3; ankiDue = Math.round((due - crtMs) / (double) Sched.DAY); }
                    n++;
                }
                if (schedule && c.getInt(11) == 1) queue = -1;
                else if (schedule && c.getInt(12) == today && queue >= 0) queue = -2;
                st.clearBindings();
                st.bindLong(1, c.getLong(0));
                st.bindLong(2, c.getLong(1));
                st.bindLong(3, c.getLong(2));
                st.bindLong(4, c.getInt(3));
                st.bindLong(5, now / 1000);
                st.bindLong(6, type);
                st.bindLong(7, queue);
                st.bindLong(8, ankiDue);
                st.bindLong(9, schedule ? c.getInt(6) : 0);
                st.bindLong(10, schedule && type != 0 ? c.getInt(7) : 0);
                st.bindLong(11, schedule ? c.getInt(8) : 0);
                st.bindLong(12, schedule ? c.getInt(9) : 0);
                st.bindLong(13, left);
                double s = c.getDouble(13), d = c.getDouble(14);
                st.bindString(14, schedule && s > 0 ? "{\"s\":" + round(s) + ",\"d\":" + round(d) + "}" : "");
                st.executeInsert();
            }
        } finally { c.close(); st.close(); }
        return n;
    }

    private static void writeRevlog(SQLiteDatabase src, SQLiteDatabase col, String cardWhere) {
        SQLiteStatement st = col.compileStatement("INSERT OR IGNORE INTO revlog VALUES(?,?,-1,?,?,?,?,?)");
        Cursor c = src.rawQuery("SELECT at, cid, ease, type, ivl, lastIvl, ms FROM revlog WHERE " + cardWhere
                + " ORDER BY at", null);
        long last = 0;
        try {
            while (c.moveToNext()) {
                long id = Math.max(c.getLong(0), last + 1); // ids must be unique
                last = id;
                int type = c.getInt(3);
                st.clearBindings();
                st.bindLong(1, id);
                st.bindLong(2, c.getLong(1));
                st.bindLong(3, c.getInt(2));
                st.bindLong(4, c.getInt(4));
                st.bindLong(5, c.getInt(5));
                st.bindLong(6, 2500);
                st.bindLong(7, c.getInt(6));
                st.bindLong(8, type == Sched.REVIEW ? 1 : type == Sched.RELEARNING ? 2 : 0);
                st.executeInsert();
            }
        } finally { c.close(); st.close(); }
    }

    private static double round(double v) { return Math.round(v * 1000) / 1000.0; }

    /** Stable guid for notes created in AnkiLite (no Anki guid). */
    private static String guid(long noteId) {
        return "al" + Long.toString(noteId & Long.MAX_VALUE, 36);
    }

    private static long checksum(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"));
            return ((h[0] & 0xffL) << 24) | ((h[1] & 0xffL) << 16) | ((h[2] & 0xffL) << 8) | (h[3] & 0xffL);
        } catch (Exception e) {
            return 0;
        }
    }

    private static void deleteDb(File f) {
        for (String s : new String[]{"", "-journal", "-wal", "-shm"}) new File(f.getPath() + s).delete();
    }
}
