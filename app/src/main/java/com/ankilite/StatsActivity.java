package com.ankilite;

import android.app.Activity;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.TimeZone;

/** Statistics for one deck (with subdecks) or all decks. Data is built here; assets/stats.html draws it. */
public class StatsActivity extends Activity {
    static final int DAYS = 90; // history and forecast length; the page shows 30 or 90

    private String json = "{}";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Settings.load(this);
        long did = getIntent().getLongExtra("did", 0);
        String name = getIntent().getStringExtra("name");
        setTitle(did == 0 ? "Statistics: all decks" : "Statistics: " + name);
        SQLiteDatabase db = Db.get(this).getReadableDatabase();
        String in = did == 0 ? null : Repo.deckClause(db, did, name);
        try {
            json = build(db, in).toString();
        } catch (JSONException e) {
            json = "{\"error\":\"" + e.getMessage() + "\"}";
        }

        WebView web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.setBackgroundColor(Settings.night ? 0xFF191919 : 0xFFFFFFFF);
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public String data() { return json; }
        }, "ankilite");
        web.setWebViewClient(new WebViewClient());
        web.loadUrl("file:///android_asset/stats.html");
        setContentView(web);
    }

    private static int count(SQLiteDatabase db, String sql) {
        return Repo.count(db, sql);
    }

    private JSONObject build(SQLiteDatabase db, String in) throws JSONException {
        long now = System.currentTimeMillis();
        long dayStart = Sched.dayStart(now);
        String cards = in == null ? "" : " AND did IN " + in;
        String revs = in == null ? "" : " AND did IN " + in;
        // Day number of a timestamp in local time, with the "next day starts at" hour applied
        long offset = TimeZone.getDefault().getOffset(now) - Settings.dayStartHour * Sched.HOUR;
        long today = (long) Math.floor((now + offset) / (double) Sched.DAY); // Math.floorDiv needs Android 7
        String dayOf = "((at + " + offset + ") / " + Sched.DAY + ")";

        JSONObject o = new JSONObject();
        o.put("night", Settings.night);
        o.put("days", DAYS);

        // ---- today
        JSONObject t = new JSONObject();
        Cursor c = db.rawQuery("SELECT count(*), coalesce(sum(ms),0), coalesce(sum(ease=1),0), coalesce(sum(type=0),0)"
                + " FROM revlog WHERE at>=" + dayStart + revs, null);
        try {
            if (c.moveToFirst()) {
                t.put("cards", c.getInt(0)); t.put("ms", c.getLong(1));
                t.put("again", c.getInt(2)); t.put("newCards", c.getInt(3));
            }
        } finally { c.close(); }

        // streak: consecutive study days ending today (or yesterday, if nothing studied yet today)
        int streak = 0;
        c = db.rawQuery("SELECT DISTINCT " + dayOf + " d FROM revlog WHERE 1" + revs + " ORDER BY d DESC", null);
        try {
            long expect = today;
            boolean first = true;
            while (c.moveToNext()) {
                long d = c.getLong(0);
                if (first && d == today - 1) expect = today - 1;
                first = false;
                if (d == expect) { streak++; expect--; } else if (d < expect) break;
            }
        } finally { c.close(); }
        t.put("streak", streak);
        t.put("totalReviews", count(db, "SELECT count(*) FROM revlog WHERE 1" + revs));
        o.put("today", t);

        // ---- card counts
        JSONObject k = new JSONObject();
        k.put("new", count(db, "SELECT count(*) FROM cards WHERE susp=0 AND type=0" + cards));
        k.put("learning", count(db, "SELECT count(*) FROM cards WHERE susp=0 AND type IN (1,3)" + cards));
        k.put("young", count(db, "SELECT count(*) FROM cards WHERE susp=0 AND type=2 AND ivl<21" + cards));
        k.put("mature", count(db, "SELECT count(*) FROM cards WHERE susp=0 AND type=2 AND ivl>=21" + cards));
        k.put("suspended", count(db, "SELECT count(*) FROM cards WHERE susp=1" + cards));
        o.put("counts", k);

        // ---- forecast: review cards due per day (overdue counts as today)
        int[] fc = new int[DAYS];
        c = db.rawQuery("SELECT max(0, (due - " + dayStart + ") / " + Sched.DAY + ") d, count(*) FROM cards"
                + " WHERE susp=0 AND type=2 AND due < " + (dayStart + DAYS * Sched.DAY) + cards + " GROUP BY d", null);
        try {
            while (c.moveToNext()) { int d = c.getInt(0); if (d >= 0 && d < DAYS) fc[d] += c.getInt(1); }
        } finally { c.close(); }
        o.put("forecast", arr(fc));

        // ---- history: answers per day by kind, oldest first (index DAYS-1 = today)
        int[] learn = new int[DAYS], review = new int[DAYS], relearn = new int[DAYS];
        long[] ms = new long[DAYS];
        long from = today - DAYS + 1;
        c = db.rawQuery("SELECT " + dayOf + " d, type, count(*), sum(ms) FROM revlog"
                + " WHERE at >= " + (from * Sched.DAY - offset) + revs + " GROUP BY d, type", null);
        try {
            while (c.moveToNext()) {
                int i = (int) (c.getLong(0) - from);
                if (i < 0 || i >= DAYS) continue;
                int type = c.getInt(1), n = c.getInt(2);
                if (type == Sched.REVIEW) review[i] += n;
                else if (type == Sched.RELEARNING) relearn[i] += n;
                else learn[i] += n;
                ms[i] += c.getLong(3);
            }
        } finally { c.close(); }
        JSONObject h = new JSONObject();
        h.put("learn", arr(learn)); h.put("review", arr(review)); h.put("relearn", arr(relearn));
        JSONArray msa = new JSONArray();
        for (long v : ms) msa.put(v);
        h.put("ms", msa);
        o.put("history", h);

        // ---- answer buttons over the last 30 and 90 days, by card maturity
        JSONObject b = new JSONObject();
        for (int period : new int[]{30, DAYS}) {
            JSONArray rows = new JSONArray();
            String[][] kinds = {{"Learning", "type IN (0,1,3)"}, {"Young", "type=2 AND lastIvl<21"}, {"Mature", "type=2 AND lastIvl>=21"}};
            long since = (today - period + 1) * Sched.DAY - offset;
            for (String[] kind : kinds) {
                JSONObject r = new JSONObject();
                r.put("kind", kind[0]);
                JSONArray eases = new JSONArray();
                c = db.rawQuery("SELECT coalesce(sum(ease=1),0), coalesce(sum(ease=2),0), coalesce(sum(ease=3),0),"
                        + " coalesce(sum(ease=4),0) FROM revlog WHERE at >= " + since + " AND " + kind[1] + revs, null);
                try {
                    if (c.moveToFirst()) for (int e = 0; e < 4; e++) eases.put(c.getInt(e));
                } finally { c.close(); }
                r.put("eases", eases);
                rows.put(r);
            }
            b.put(String.valueOf(period), rows);
        }
        o.put("buttons", b);
        return o;
    }

    private static JSONArray arr(int[] a) {
        JSONArray j = new JSONArray();
        for (int v : a) j.put(v);
        return j;
    }
}
