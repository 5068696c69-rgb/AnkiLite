package com.ankilite;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.List;

/** Database queries for studying. */
final class Repo {
    static final class Card {
        long id, nid, did;
        int ord;
        Sched.State st = new Sched.State();
    }

    /** "(id1,id2,...)" for the deck and all its subdecks. */
    static String deckClause(SQLiteDatabase db, long did, String name) {
        String like = name.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "::%";
        Cursor c = db.rawQuery("SELECT id FROM decks WHERE id=? OR name LIKE ? ESCAPE '\\'",
                new String[]{String.valueOf(did), like});
        List<Long> ids = new ArrayList<>();
        try { while (c.moveToNext()) ids.add(c.getLong(0)); } finally { c.close(); }
        if (!ids.contains(did)) ids.add(did);
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < ids.size(); i++) { if (i > 0) sb.append(','); sb.append(ids.get(i)); }
        return sb.append(')').toString();
    }

    static int count(SQLiteDatabase db, String sql) {
        Cursor c = db.rawQuery(sql, null);
        try { return c.moveToFirst() ? c.getInt(0) : 0; } finally { c.close(); }
    }

    static int newDoneToday(SQLiteDatabase db, long did, int day) {
        return count(db, "SELECT coalesce(sum(n),0) FROM daily WHERE did=" + did + " AND day=" + day);
    }

    static void decNewDone(SQLiteDatabase db, long did, int day) {
        db.execSQL("UPDATE daily SET n = max(0, n - 1) WHERE did=? AND day=?", new Object[]{did, day});
    }

    static void incNewDone(SQLiteDatabase db, long did, int day) {
        db.execSQL("INSERT OR IGNORE INTO daily(did, day, n) VALUES(?,?,0)", new Object[]{did, day});
        db.execSQL("UPDATE daily SET n = n + 1 WHERE did=? AND day=?", new Object[]{did, day});
    }

    /** {new, learning, review, total} */
    static int[] counts(SQLiteDatabase db, String in, int newRemaining, int revRemaining, long dayEnd) {
        int nw = Math.min(Math.max(0, newRemaining), count(db, "SELECT count(*) FROM cards WHERE susp=0 AND type=0 AND did IN " + in));
        int lrn = count(db, "SELECT count(*) FROM cards WHERE susp=0 AND type IN (1,3) AND due<" + dayEnd + " AND did IN " + in);
        int rev = Math.min(Math.max(0, revRemaining),
                count(db, "SELECT count(*) FROM cards WHERE susp=0 AND type=2 AND due<" + dayEnd + " AND did IN " + in));
        int total = count(db, "SELECT count(*) FROM cards WHERE did IN " + in);
        return new int[]{nw, lrn, rev, total};
    }

    private static final String COLS = "SELECT id, nid, did, ord, type, due, ivl, ease, step, lapses, reps FROM cards WHERE susp=0 AND ";

    static Card next(SQLiteDatabase db, String in, int newRemaining, int revRemaining, long now, long dayEnd) {
        Card c = one(db, COLS + "type IN (1,3) AND due<=" + now + " AND did IN " + in + " ORDER BY due LIMIT 1");
        if (c == null && revRemaining > 0) c = one(db, COLS + "type=2 AND due<" + dayEnd + " AND did IN " + in + " ORDER BY due, random() LIMIT 1");
        if (c == null && newRemaining > 0) c = one(db, COLS + "type=0 AND did IN " + in
                + (Settings.randomNew ? " ORDER BY random() LIMIT 1" : " ORDER BY nid, ord LIMIT 1"));
        // learn ahead so the session doesn't stall on a short learning step
        if (c == null) c = one(db, COLS + "type IN (1,3) AND due<=" + (now + Settings.learnAheadMin * Sched.MIN) + " AND did IN " + in + " ORDER BY due LIMIT 1");
        return c;
    }

    /** Any card by id, suspended or not (for previews). */
    static Card byId(SQLiteDatabase db, long cid) {
        return one(db, "SELECT id, nid, did, ord, type, due, ivl, ease, step, lapses, reps FROM cards WHERE id=" + cid);
    }

    static void setSuspended(SQLiteDatabase db, long cid, boolean susp) {
        db.execSQL("UPDATE cards SET susp=? WHERE id=?", new Object[]{susp ? 1 : 0, cid});
    }

    /** Back to a new card, progress cleared. */
    static void forget(SQLiteDatabase db, long cid) {
        db.execSQL("UPDATE cards SET type=0, due=0, ivl=0, ease=2500, step=0, lapses=0, reps=0 WHERE id=?", new Object[]{cid});
    }

    private static Card one(SQLiteDatabase db, String sql) {
        Cursor q = db.rawQuery(sql, null);
        try {
            if (!q.moveToFirst()) return null;
            Card c = new Card();
            c.id = q.getLong(0); c.nid = q.getLong(1); c.did = q.getLong(2); c.ord = q.getInt(3);
            c.st.type = q.getInt(4); c.st.due = q.getLong(5); c.st.ivl = q.getInt(6); c.st.ease = q.getInt(7);
            c.st.step = q.getInt(8); c.st.lapses = q.getInt(9); c.st.reps = q.getInt(10);
            return c;
        } finally { q.close(); }
    }

    /** Records one answer for statistics. answerMs is capped at 60 s, like Anki. */
    /** Returns the new revlog row id (so the answer can be undone). */
    static long log(SQLiteDatabase db, Card card, int ease, Sched.State after, long now, long answerMs) {
        ContentValues v = new ContentValues();
        v.put("at", now); v.put("cid", card.id); v.put("did", card.did); v.put("ease", ease);
        v.put("type", card.st.type); v.put("ivl", after.type == Sched.REVIEW ? after.ivl : 0);
        v.put("lastIvl", card.st.ivl); v.put("ms", Math.max(0, Math.min(60000, answerMs)));
        return db.insert("revlog", null, v);
    }

    static void unlog(SQLiteDatabase db, long revlogId) {
        db.execSQL("DELETE FROM revlog WHERE id=?", new Object[]{revlogId});
    }

    static void save(SQLiteDatabase db, long cardId, Sched.State s) {
        ContentValues v = new ContentValues();
        v.put("type", s.type); v.put("due", s.due); v.put("ivl", s.ivl); v.put("ease", s.ease);
        v.put("step", s.step); v.put("lapses", s.lapses); v.put("reps", s.reps);
        db.update("cards", v, "id=?", new String[]{String.valueOf(cardId)});
    }

    static void deleteDeck(SQLiteDatabase db, String in) {
        db.beginTransaction();
        try {
            db.execSQL("DELETE FROM cards WHERE did IN " + in);
            db.execSQL("DELETE FROM revlog WHERE did IN " + in);
            db.execSQL("DELETE FROM decks WHERE id IN " + in);
            db.execSQL("DELETE FROM notes WHERE id NOT IN (SELECT nid FROM cards)");
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
}
