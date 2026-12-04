package com.ankilite;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;

/** AnkiLite's own simple database. Imported decks are copied into it. */
final class Db extends SQLiteOpenHelper {
    static final int VERSION = 4;
    private static Db instance;

    /** Closes the database so its file can be copied or replaced (backup/restore). Reopens on next get(). */
    static synchronized void closeInstance() {
        if (instance != null) { instance.close(); instance = null; }
    }

    static synchronized Db get(Context ctx) {
        if (instance == null) instance = new Db(ctx.getApplicationContext());
        return instance;
    }

    static File mediaDir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "media");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private Db(Context ctx) {
        super(ctx, "ankilite.db", null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE decks(id INTEGER PRIMARY KEY, name TEXT NOT NULL)");
        db.execSQL("CREATE TABLE notetypes(id INTEGER PRIMARY KEY, name TEXT, kind INTEGER NOT NULL DEFAULT 0, css TEXT)");
        db.execSQL("CREATE TABLE fields(ntid INTEGER NOT NULL, ord INTEGER NOT NULL, name TEXT, PRIMARY KEY(ntid, ord))");
        db.execSQL("CREATE TABLE templates(ntid INTEGER NOT NULL, ord INTEGER NOT NULL, name TEXT, qfmt TEXT, afmt TEXT, PRIMARY KEY(ntid, ord))");
        db.execSQL("CREATE TABLE notes(id INTEGER PRIMARY KEY, mid INTEGER NOT NULL, flds TEXT, tags TEXT, guid TEXT)");
        db.execSQL("CREATE TABLE cards(id INTEGER PRIMARY KEY, nid INTEGER NOT NULL, did INTEGER NOT NULL, ord INTEGER NOT NULL,"
                + " type INTEGER NOT NULL DEFAULT 0, due INTEGER NOT NULL DEFAULT 0, ivl INTEGER NOT NULL DEFAULT 0,"
                + " ease INTEGER NOT NULL DEFAULT 2500, reps INTEGER NOT NULL DEFAULT 0, lapses INTEGER NOT NULL DEFAULT 0,"
                + " step INTEGER NOT NULL DEFAULT 0, susp INTEGER NOT NULL DEFAULT 0,"
                + " bury INTEGER NOT NULL DEFAULT 0, stab REAL NOT NULL DEFAULT 0, diff REAL NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX ix_cards_sched ON cards(did, type, due)");
        db.execSQL("CREATE INDEX ix_cards_nid ON cards(nid)");
        db.execSQL("CREATE TABLE daily(did INTEGER NOT NULL, day INTEGER NOT NULL, n INTEGER NOT NULL, PRIMARY KEY(did, day))");
        createRevlog(db);
    }

    /** One row per answer, for statistics. type = card type before answering; ivl/lastIvl in days. */
    private static void createRevlog(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE revlog(id INTEGER PRIMARY KEY, at INTEGER NOT NULL, cid INTEGER NOT NULL,"
                + " did INTEGER NOT NULL, ease INTEGER NOT NULL, type INTEGER NOT NULL, ivl INTEGER NOT NULL,"
                + " lastIvl INTEGER NOT NULL, ms INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX ix_revlog_at ON revlog(at)");
        db.execSQL("CREATE INDEX ix_revlog_did ON revlog(did, at)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        // v2: suspended cards (card browser)
        if (oldV < 2) db.execSQL("ALTER TABLE cards ADD COLUMN susp INTEGER NOT NULL DEFAULT 0");
        // v3: review history (statistics)
        if (oldV < 3) createRevlog(db);
        // v4: buried until (day key), FSRS memory state, Anki note guid (for export)
        if (oldV < 4) {
            db.execSQL("ALTER TABLE cards ADD COLUMN bury INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE cards ADD COLUMN stab REAL NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE cards ADD COLUMN diff REAL NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE notes ADD COLUMN guid TEXT");
        }
    }
}
