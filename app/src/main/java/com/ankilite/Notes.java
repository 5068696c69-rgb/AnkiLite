package com.ankilite;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Creating and changing notes, and making their cards. */
final class Notes {
    private static final Pattern CLOZE_NUM = Pattern.compile("\\{\\{c(\\d+)::");
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");

    static final class NoteType {
        long id;
        String name;
        int kind; // 0 normal, 1 cloze
        List<String> fields = new ArrayList<>();
    }

    static List<NoteType> noteTypes(SQLiteDatabase db) {
        List<NoteType> out = new ArrayList<>();
        Cursor c = db.rawQuery("SELECT id, name, kind FROM notetypes ORDER BY name", null);
        try {
            while (c.moveToNext()) {
                NoteType t = new NoteType();
                t.id = c.getLong(0); t.name = c.getString(1); t.kind = c.getInt(2);
                t.fields = fieldNames(db, t.id);
                out.add(t);
            }
        } finally { c.close(); }
        return out;
    }

    static List<String> fieldNames(SQLiteDatabase db, long mid) {
        List<String> f = new ArrayList<>();
        Cursor c = db.rawQuery("SELECT name FROM fields WHERE ntid=" + mid + " ORDER BY ord", null);
        try { while (c.moveToNext()) f.add(c.getString(0)); } finally { c.close(); }
        return f;
    }

    /** A fresh id, unique in the table (ms timestamps, like Anki). */
    static long newId(SQLiteDatabase db, String table) {
        long now = System.currentTimeMillis();
        long max = 0;
        Cursor c = db.rawQuery("SELECT max(id) FROM " + table, null);
        try { if (c.moveToFirst() && !c.isNull(0)) max = c.getLong(0); } finally { c.close(); }
        return Math.max(now, max + 1);
    }

    /** The standard note types, created on first use. Returns its id. */
    static long builtIn(SQLiteDatabase db, String which) {
        Cursor c = db.rawQuery("SELECT id FROM notetypes WHERE name=?", new String[]{which});
        try { if (c.moveToFirst()) return c.getLong(0); } finally { c.close(); }
        long id = newId(db, "notetypes");
        String css = ".card {\n font-family: arial;\n font-size: 20px;\n text-align: center;\n color: black;\n background-color: white;\n}\n";
        boolean cloze = which.equals("Cloze");
        db.execSQL("INSERT INTO notetypes(id, name, kind, css) VALUES(?,?,?,?)",
                new Object[]{id, which, cloze ? 1 : 0, cloze ? css + ".cloze {\n font-weight: bold;\n color: blue;\n}\n" : css});
        String[] fields = cloze ? new String[]{"Text", "Back Extra"} : new String[]{"Front", "Back"};
        for (int i = 0; i < fields.length; i++) {
            db.execSQL("INSERT INTO fields(ntid, ord, name) VALUES(?,?,?)", new Object[]{id, i, fields[i]});
        }
        if (cloze) {
            template(db, id, 0, "Cloze", "{{cloze:Text}}", "{{cloze:Text}}<br>\n{{Back Extra}}");
        } else {
            template(db, id, 0, "Card 1", "{{Front}}", "{{FrontSide}}\n\n<hr id=answer>\n\n{{Back}}");
            if (which.startsWith("Basic (and reversed")) {
                template(db, id, 1, "Card 2", "{{Back}}", "{{FrontSide}}\n\n<hr id=answer>\n\n{{Front}}");
            }
        }
        return id;
    }

    private static void template(SQLiteDatabase db, long nt, int ord, String name, String q, String a) {
        db.execSQL("INSERT INTO templates(ntid, ord, name, qfmt, afmt) VALUES(?,?,?,?,?)", new Object[]{nt, ord, name, q, a});
    }

    static long deckId(SQLiteDatabase db, String name) {
        Cursor c = db.rawQuery("SELECT id FROM decks WHERE name=?", new String[]{name});
        try { if (c.moveToFirst()) return c.getLong(0); } finally { c.close(); }
        long id = newId(db, "decks");
        db.execSQL("INSERT INTO decks(id, name) VALUES(?,?)", new Object[]{id, name});
        return id;
    }

    static String join(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) { if (i > 0) sb.append('\u001f'); sb.append(values.get(i)); }
        return sb.toString();
    }

    /** Adds a note and its cards; returns the number of cards made (0 = nothing to study, note not added). */
    static int add(SQLiteDatabase db, long mid, long did, List<String> values, String tags) {
        long nid = newId(db, "notes");
        db.beginTransaction();
        try {
            db.execSQL("INSERT INTO notes(id, mid, flds, tags) VALUES(?,?,?,?)", new Object[]{nid, mid, join(values), tags.trim()});
            int made = generateCards(db, nid, mid, did, values);
            if (made == 0) return 0; // rolled back: no card would show anything
            db.setTransactionSuccessful();
            return made;
        } finally { db.endTransaction(); }
    }

    /** Saves edited fields and tags; makes cards that the change enables (e.g. a new cloze number). */
    static int update(SQLiteDatabase db, long nid, List<String> values, String tags) {
        long mid = 0, did = 0;
        Cursor c = db.rawQuery("SELECT n.mid, (SELECT did FROM cards WHERE nid=n.id LIMIT 1) FROM notes n WHERE n.id=" + nid, null);
        try { if (c.moveToFirst()) { mid = c.getLong(0); did = c.isNull(1) ? 0 : c.getLong(1); } } finally { c.close(); }
        db.beginTransaction();
        try {
            db.execSQL("UPDATE notes SET flds=?, tags=? WHERE id=?", new Object[]{join(values), tags.trim(), nid});
            int made = did == 0 ? 0 : generateCards(db, nid, mid, did, values);
            db.setTransactionSuccessful();
            return made;
        } finally { db.endTransaction(); }
    }

    static void delete(SQLiteDatabase db, long nid) {
        db.beginTransaction();
        try {
            db.execSQL("DELETE FROM revlog WHERE cid IN (SELECT id FROM cards WHERE nid=" + nid + ")");
            db.execSQL("DELETE FROM cards WHERE nid=" + nid);
            db.execSQL("DELETE FROM notes WHERE id=" + nid);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    /** Creates the cards a note should have and doesn't yet. Like Anki: a card exists when its front shows something. */
    private static int generateCards(SQLiteDatabase db, long nid, long mid, long did, List<String> values) {
        TreeSet<Integer> want = new TreeSet<>();
        int kind = Repo.count(db, "SELECT kind FROM notetypes WHERE id=" + mid);
        if (kind == 1) {
            for (String v : values) {
                Matcher m = CLOZE_NUM.matcher(v);
                while (m.find()) want.add(Integer.parseInt(m.group(1)) - 1);
            }
        } else {
            List<String> names = fieldNames(db, mid);
            Map<String, String> filled = new HashMap<>(), empty = new HashMap<>();
            for (int i = 0; i < names.size(); i++) {
                filled.put(names.get(i), i < values.size() ? values.get(i) : "");
                empty.put(names.get(i), "");
            }
            Cursor t = db.rawQuery("SELECT ord, qfmt FROM templates WHERE ntid=" + mid + " ORDER BY ord", null);
            try {
                while (t.moveToNext()) {
                    String q = t.isNull(1) ? "" : t.getString(1);
                    String a = text(TemplateRenderer.render(q, filled, t.getInt(0), false, null));
                    String b = text(TemplateRenderer.render(q, empty, t.getInt(0), false, null));
                    if (!a.equals(b)) want.add(t.getInt(0));
                }
            } finally { t.close(); }
        }
        int made = 0;
        for (int ord : want) {
            if (Repo.count(db, "SELECT count(*) FROM cards WHERE nid=" + nid + " AND ord=" + ord) > 0) continue;
            db.execSQL("INSERT INTO cards(id, nid, did, ord) VALUES(?,?,?,?)", new Object[]{newId(db, "cards"), nid, did, ord});
            made++;
        }
        return made;
    }

    private static String text(String html) {
        return TAGS.matcher(html).replaceAll("").replaceAll("\\s+", "");
    }
}
