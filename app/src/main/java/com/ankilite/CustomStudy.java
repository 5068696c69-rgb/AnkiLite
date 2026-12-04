package com.ankilite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * Custom study for one deck: raise today's limits, or start a one-off session of chosen cards
 * (forgotten recently, due soon, or with certain tags). Answers in a session schedule cards normally.
 */
final class CustomStudy {
    private static final int MAX_SESSION = 500;

    static void show(final Activity a, final long did, final String name, final Runnable refresh) {
        String[] items = {"Study more new cards today", "Study more reviews today", "Review cards I forgot recently",
                "Review ahead (cards due in the next days)", "Study cards with certain tags"};
        new AlertDialog.Builder(a).setTitle("Custom study: " + name)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        switch (w) {
                            case 0: askNumber(a, "Extra new cards for today", "Added to today's limit for this deck.", 10,
                                    new Num() { public void got(int n) { extraNew(a, did, n); refresh.run(); } });
                                break;
                            case 1: askNumber(a, "Extra reviews for today", "Added to today's review limit for this deck.", 50,
                                    new Num() { public void got(int n) { extraReviews(a, did, n); refresh.run(); } });
                                break;
                            case 2: askNumber(a, "Forgotten in the last … days", "Cards you answered Again.", 1,
                                    new Num() { public void got(int n) { forgotten(a, did, name, n); } });
                                break;
                            case 3: askNumber(a, "Due in the next … days", "Review cards that aren't due yet.", 1,
                                    new Num() { public void got(int n) { ahead(a, did, name, n); } });
                                break;
                            default: byTags(a, did, name);
                        }
                    }
                }).show();
    }

    interface Num { void got(int n); }

    private static void askNumber(Activity a, String title, String help, int def, final Num then) {
        final EditText et = new EditText(a);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(def));
        et.setSelection(et.getText().length());
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * a.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView h = new TextView(a);
        h.setText(help);
        box.addView(h);
        box.addView(et);
        new AlertDialog.Builder(a).setTitle(title).setView(box)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        try {
                            int n = Integer.parseInt(et.getText().toString().trim());
                            if (n > 0) then.got(Math.min(n, 9999));
                        } catch (NumberFormatException ignored) { }
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    // Limits count what was done today; doing "minus n" today raises the remaining amount by n.
    private static void extraNew(Activity a, long did, int n) {
        SQLiteDatabase db = Db.get(a).getWritableDatabase();
        int day = Sched.dayKey(System.currentTimeMillis());
        db.execSQL("INSERT OR IGNORE INTO daily(did, day, n) VALUES(?,?,0)", new Object[]{did, day});
        db.execSQL("UPDATE daily SET n = n - ? WHERE did=? AND day=?", new Object[]{n, did, day});
        Toast.makeText(a, n + " more new cards today", Toast.LENGTH_SHORT).show();
    }

    private static void extraReviews(Activity a, long did, int n) {
        int day = Sched.dayKey(System.currentTimeMillis());
        int done = Settings.revDoneToday(a, did, day);
        Settings.prefs(a).edit().putInt("revday_" + did, day).putInt("revn_" + did, done - n).apply();
        Toast.makeText(a, n + " more reviews today", Toast.LENGTH_SHORT).show();
    }

    private static void forgotten(Activity a, long did, String name, int days) {
        SQLiteDatabase db = Db.get(a).getReadableDatabase();
        String in = Repo.deckClause(db, did, name);
        long since = Sched.dayStart(System.currentTimeMillis()) - (days - 1) * Sched.DAY;
        start(a, did, name, "Forgotten cards", ids(db, "SELECT DISTINCT r.cid FROM revlog r JOIN cards c ON c.id=r.cid"
                + " WHERE r.ease=1 AND r.at>=" + since + " AND c.susp=0 AND c.did IN " + in + " ORDER BY r.at"));
    }

    private static void ahead(Activity a, long did, String name, int days) {
        SQLiteDatabase db = Db.get(a).getReadableDatabase();
        String in = Repo.deckClause(db, did, name);
        long dayEnd = Sched.dayStart(System.currentTimeMillis()) + Sched.DAY;
        start(a, did, name, "Review ahead", ids(db, "SELECT id FROM cards WHERE type=2 AND susp=0 AND due>=" + dayEnd
                + " AND due<" + (dayEnd + days * Sched.DAY) + " AND did IN " + in + " ORDER BY due"));
    }

    private static void byTags(final Activity a, final long did, final String name) {
        final SQLiteDatabase db = Db.get(a).getReadableDatabase();
        final String in = Repo.deckClause(db, did, name);
        TreeSet<String> all = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Cursor c = db.rawQuery("SELECT DISTINCT tags FROM notes WHERE id IN (SELECT nid FROM cards WHERE did IN " + in + ")", null);
        try {
            while (c.moveToNext()) {
                if (c.isNull(0)) continue;
                for (String t : c.getString(0).trim().split("\\s+")) if (!t.isEmpty()) all.add(t);
            }
        } finally { c.close(); }
        if (all.isEmpty()) {
            new AlertDialog.Builder(a).setMessage("The cards in this deck have no tags.").setPositiveButton("OK", null).show();
            return;
        }
        final String[] tags = all.toArray(new String[0]);
        final boolean[] on = new boolean[tags.length];
        new AlertDialog.Builder(a).setTitle("Study cards tagged")
                .setMultiChoiceItems(tags, on, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override public void onClick(DialogInterface d, int w, boolean c) { on[w] = c; }
                })
                .setPositiveButton("Start", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        List<String> chosen = new ArrayList<>();
                        for (int i = 0; i < tags.length; i++) if (on[i]) chosen.add(tags[i].toLowerCase(Locale.ROOT));
                        if (chosen.isEmpty()) return;
                        List<Long> ids = new ArrayList<>();
                        Cursor q = db.rawQuery("SELECT c.id, n.tags FROM cards c JOIN notes n ON n.id=c.nid WHERE c.susp=0"
                                + " AND c.did IN " + in + " ORDER BY c.type=0, c.due, n.id, c.ord", null);
                        try {
                            while (q.moveToNext() && ids.size() < MAX_SESSION) {
                                String t = " " + (q.isNull(1) ? "" : q.getString(1).toLowerCase(Locale.ROOT)) + " ";
                                for (String x : chosen) if (t.matches("(?s).*\\s" + java.util.regex.Pattern.quote(x) + "\\s.*")) {
                                    ids.add(q.getLong(0)); break;
                                }
                            }
                        } finally { q.close(); }
                        start(a, did, name, "Tagged " + android.text.TextUtils.join(", ", chosen), ids);
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private static List<Long> ids(SQLiteDatabase db, String sql) {
        List<Long> out = new ArrayList<>();
        Cursor c = db.rawQuery(sql + " LIMIT " + MAX_SESSION, null);
        try { while (c.moveToNext()) out.add(c.getLong(0)); } finally { c.close(); }
        return out;
    }

    private static void start(Activity a, long did, String name, String title, List<Long> ids) {
        if (ids.isEmpty()) {
            new AlertDialog.Builder(a).setMessage("No cards match.").setPositiveButton("OK", null).show();
            return;
        }
        long[] arr = new long[ids.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = ids.get(i);
        Intent i = new Intent(a, StudyActivity.class);
        i.putExtra("did", did);
        i.putExtra("name", name);
        i.putExtra("customIds", arr);
        i.putExtra("customTitle", title);
        a.startActivity(i);
    }
}
