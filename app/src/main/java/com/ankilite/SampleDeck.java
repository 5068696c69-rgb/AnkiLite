package com.ankilite;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;

/**
 * A small built-in deck for trying the app and checking card rendering:
 * basic + reversed cards, cloze (with hint and nesting), furigana, hint:, conditionals,
 * stress marks, an image, a sound and a long card that scrolls.
 * Uses negative ids, which never clash with ids from imported Anki decks.
 */
final class SampleDeck {
    static final long DID = -1;
    static final String NAME = "AnkiLite sample deck";
    private static final long NT_BASIC = -11, NT_CLOZE = -12, NT_FEATURES = -13;
    private static final long FIRST_NOTE = -100;
    private static final String SOUND = "ankilite_sample_beep.wav";
    private static final String IMAGE = "ankilite_sample_picture.svg";
    private static final String FLAG = "sampleAdded";

    /** Adds the deck the first time the app runs. */
    static void addOnFirstRun(Context ctx) {
        if (Settings.prefs(ctx).getBoolean(FLAG, false)) return;
        add(ctx);
    }

    /** (Re)creates the deck from scratch; progress on it is reset. */
    static void add(Context ctx) {
        SQLiteDatabase db = Db.get(ctx).getWritableDatabase();
        db.beginTransaction();
        try {
            db.execSQL("DELETE FROM cards WHERE did=" + DID);
            db.execSQL("DELETE FROM notes WHERE id<0");
            db.execSQL("DELETE FROM daily WHERE did=" + DID);
            db.execSQL("DELETE FROM revlog WHERE did=" + DID);
            for (long nt : new long[]{NT_BASIC, NT_CLOZE, NT_FEATURES}) {
                db.execSQL("DELETE FROM fields WHERE ntid=" + nt);
                db.execSQL("DELETE FROM templates WHERE ntid=" + nt);
            }
            db.execSQL("INSERT OR REPLACE INTO decks(id, name) VALUES(?,?)", new Object[]{DID, NAME});

            String css = ".card{font-family:sans-serif;font-size:22px;text-align:center;}\n"
                    + ".small{font-size:16px;color:#666;}\n.night_mode .small{color:#aaa;}";

            notetype(db, NT_BASIC, "Sample Basic (and reversed)", 0, css, new String[]{"Front", "Back"});
            template(db, NT_BASIC, 0, "Card 1", "{{Front}}", "{{FrontSide}}<hr id=answer>{{Back}}");
            template(db, NT_BASIC, 1, "Card 2", "{{Back}}", "{{FrontSide}}<hr id=answer>{{Front}}");

            notetype(db, NT_CLOZE, "Sample Cloze", 1, css + "\n.cloze{font-weight:bold;color:#1565c0;}",
                    new String[]{"Text", "Extra"});
            template(db, NT_CLOZE, 0, "Cloze", "{{cloze:Text}}",
                    "{{cloze:Text}}{{#Extra}}<br><br><div class=small>{{Extra}}</div>{{/Extra}}");

            notetype(db, NT_FEATURES, "Sample Features", 0, css + "\nruby rt{font-size:60%;color:#1565c0;}",
                    new String[]{"Word", "Reading", "Meaning", "Hint", "Audio", "Picture", "Notes"});
            template(db, NT_FEATURES, 0, "Card 1",
                    "<div style='font-size:40px'>{{Word}}</div>{{Audio}}{{#Hint}}<br>{{hint:Hint}}{{/Hint}}",
                    "{{FrontSide}}<hr id=answer>{{#Reading}}<div style='font-size:28px'>{{furigana:Reading}}</div>{{/Reading}}"
                            + "{{Meaning}}{{#Picture}}<br>{{Picture}}{{/Picture}}"
                            + "{{^Notes}}<p class=small>(This note has no Notes field: shown by an \"if empty\" section)</p>{{/Notes}}"
                            + "{{#Notes}}<p class=small>{{Notes}}</p>{{/Notes}}");

            long id = FIRST_NOTE;
            // Basic + reversed: 2 cards each
            id = note(db, id, NT_BASIC, 2, "What is the capital of France?", "Paris");
            id = note(db, id, NT_BASIC, 2, "сло́во", "word <span class=small>(stress mark on о́)</span>");
            id = note(db, id, NT_BASIC, 2, "<b>Bold</b>, <i>italic</i>, <u>underline</u>",
                    "<table border=1 style='margin:auto;border-collapse:collapse'>"
                            + "<tr><th>Table</th><th>Cell</th></tr><tr><td>1</td><td>2</td></tr></table>");
            StringBuilder longText = new StringBuilder("<div style='text-align:left'><b>A long card</b> — scroll down to the end.");
            for (int i = 1; i <= 30; i++) longText.append("<p>Line ").append(i).append(" of 30</p>");
            longText.append("<p><b>The end.</b></p></div>");
            id = note(db, id, NT_BASIC, 1, "This card is long. Show the answer and scroll.", longText.toString());

            // Cloze: one card per cloze number
            id = note(db, id, NT_CLOZE, 2, "{{c1::Canberra}} is the capital of {{c2::Australia}}.", "Not Sydney!");
            id = note(db, id, NT_CLOZE, 1, "Water boils at {{c1::100::number}} °C at sea level.", "");
            id = note(db, id, NT_CLOZE, 2, "{{c1::Plants turn {{c2::sunlight}} into energy}} by photosynthesis.",
                    "Nested cloze: card 1 hides the whole phrase, card 2 only \"sunlight\".");

            // Features
            id = note(db, id, NT_FEATURES, 1, "日本語", "日本語[にほんご]", "Japanese (language)",
                    "It is spoken in Japan", "[sound:" + SOUND + "]", "<img src=\"" + IMAGE + "\">",
                    "Tap ▶ to play the sound again.");
            note(db, id, NT_FEATURES, 1, "猫", "猫[ねこ]", "cat", "", "", "", "");

            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        writeMedia(ctx);
        Settings.prefs(ctx).edit().putBoolean(FLAG, true).apply();
    }

    private static void notetype(SQLiteDatabase db, long id, String name, int kind, String css, String[] fields) {
        db.execSQL("INSERT OR REPLACE INTO notetypes(id, name, kind, css) VALUES(?,?,?,?)", new Object[]{id, name, kind, css});
        for (int i = 0; i < fields.length; i++) {
            db.execSQL("INSERT OR REPLACE INTO fields(ntid, ord, name) VALUES(?,?,?)", new Object[]{id, i, fields[i]});
        }
    }

    private static void template(SQLiteDatabase db, long nt, int ord, String name, String q, String a) {
        db.execSQL("INSERT OR REPLACE INTO templates(ntid, ord, name, qfmt, afmt) VALUES(?,?,?,?,?)",
                new Object[]{nt, ord, name, q, a});
    }

    /** Inserts a note and its cards (ords 0..cards-1); returns the next free note id. */
    private static long note(SQLiteDatabase db, long id, long nt, int cards, String... fields) {
        StringBuilder flds = new StringBuilder();
        for (int i = 0; i < fields.length; i++) { if (i > 0) flds.append('\u001f'); flds.append(fields[i]); }
        db.execSQL("INSERT INTO notes(id, mid, flds, tags) VALUES(?,?,?,?)", new Object[]{id, nt, flds.toString(), "sample"});
        for (int ord = 0; ord < cards; ord++) {
            // card ids: note id * 10 - ord, also negative and unique
            db.execSQL("INSERT INTO cards(id, nid, did, ord) VALUES(?,?,?,?)", new Object[]{id * 10 - ord, id, DID, ord});
        }
        return id - 1;
    }

    // ---------- media ----------

    private static void writeMedia(Context ctx) {
        File dir = Db.mediaDir(ctx);
        try {
            write(new File(dir, SOUND), beepWav());
            write(new File(dir, IMAGE), (
                    "<svg xmlns='http://www.w3.org/2000/svg' width='240' height='120' viewBox='0 0 240 120'>"
                            + "<rect width='240' height='120' rx='14' fill='#3949AB'/>"
                            + "<circle cx='60' cy='60' r='30' fill='#FFB300'/>"
                            + "<text x='150' y='70' font-family='sans-serif' font-size='26' fill='#fff' text-anchor='middle'>"
                            + "image</text></svg>").getBytes(Charset.forName("UTF-8")));
        } catch (IOException ignored) {
            // cards still work, just without the picture or sound
        }
    }

    private static void write(File f, byte[] data) throws IOException {
        FileOutputStream out = new FileOutputStream(f);
        try { out.write(data); } finally { out.close(); }
    }

    /** Two short tones (16-bit mono PCM WAV). */
    private static byte[] beepWav() {
        int rate = 22050, n = rate * 6 / 10;
        byte[] b = new byte[44 + n * 2];
        ascii(b, 0, "RIFF"); le32(b, 4, 36 + n * 2); ascii(b, 8, "WAVEfmt ");
        le32(b, 16, 16); le16(b, 20, 1); le16(b, 22, 1); le32(b, 24, rate); le32(b, 28, rate * 2);
        le16(b, 32, 2); le16(b, 34, 16); ascii(b, 36, "data"); le32(b, 40, n * 2);
        for (int i = 0; i < n; i++) {
            double t = i / (double) rate;
            double freq = t < 0.3 ? 660 : 880;
            double env = Math.min(1, Math.min(t % 0.3, 0.3 - t % 0.3) * 40); // short fade in/out, no clicks
            le16(b, 44 + i * 2, (int) (Math.sin(2 * Math.PI * freq * t) * env * 9000));
        }
        return b;
    }

    private static void ascii(byte[] b, int o, String s) { for (int i = 0; i < s.length(); i++) b[o + i] = (byte) s.charAt(i); }
    private static void le16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    private static void le32(byte[] b, int o, int v) { le16(b, o, v); le16(b, o + 2, v >> 16); }
}
