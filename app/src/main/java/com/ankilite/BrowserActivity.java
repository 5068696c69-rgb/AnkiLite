package com.ankilite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Card browser: search a deck's cards, preview them, suspend or reset them. did = 0 browses all decks. */
public class BrowserActivity extends Activity {
    private static final String[] FILTERS = {"All cards", "New", "Learning", "Due now", "Review", "Suspended"};
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");
    private static final Pattern SOUND = Pattern.compile("\\[sound:[^\\]]*\\]");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NUMBER = Pattern.compile("[\\d.,\\s]*");

    private static final class Row {
        long cid;
        String title, sub;
    }

    private SQLiteDatabase db;
    private String in; // deck clause, or null for all decks
    private EditText search;
    private Spinner filter;
    private TextView count;
    private final List<Row> rows = new ArrayList<>();
    private BaseAdapter adapter;
    private final Handler handler = new Handler();
    private volatile int generation; // newest search wins
    private final Runnable reload = new Runnable() {
        @Override public void run() { load(); }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Settings.load(this);
        db = Db.get(this).getWritableDatabase();
        long did = getIntent().getLongExtra("did", 0);
        String name = getIntent().getStringExtra("name");
        in = did == 0 ? null : Repo.deckClause(db, did, name);
        setTitle(did == 0 ? "Browse: all decks" : "Browse: " + name);

        int pad = dp(8);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        search = new EditText(this);
        search.setHint("Search, or tag:name (ignores case and stress marks)");
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                handler.removeCallbacks(reload);
                handler.postDelayed(reload, 300);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(pad, pad, pad, 0);
        root.addView(search, lp);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(pad, 0, pad * 2, 0);
        filter = new Spinner(this);
        ArrayAdapter<String> fa = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, FILTERS);
        fa.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        filter.setAdapter(fa);
        filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { load(); }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        bar.addView(filter, new LinearLayout.LayoutParams(0, -2, 1f));
        count = new TextView(this);
        bar.addView(count);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        ListView list = new ListView(this);
        adapter = new BaseAdapter() {
            @Override public int getCount() { return rows.size(); }
            @Override public Object getItem(int p) { return rows.get(p); }
            @Override public long getItemId(int p) { return rows.get(p).cid; }

            @Override
            public View getView(int p, View convert, ViewGroup parent) {
                View v = convert != null ? convert
                        : getLayoutInflater().inflate(android.R.layout.simple_list_item_2, parent, false);
                Row r = rows.get(p);
                TextView t1 = (TextView) v.findViewById(android.R.id.text1);
                TextView t2 = (TextView) v.findViewById(android.R.id.text2);
                t1.setText(r.title);
                t1.setSingleLine(true);
                t2.setText(r.sub);
                t2.setSingleLine(true);
                t2.setTextColor(r.sub.contains("Suspended") ? 0xFFB26A00 : Color.GRAY);
                return v;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> a, View v, int p, long id) { preview(rows.get(p)); }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> a, View v, int p, long id) { actions(rows.get(p)); return true; }
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load(); // states may have changed after a preview
    }

    @Override
    public boolean onCreateOptionsMenu(android.view.Menu menu) {
        menu.add(0, 1, 0, "Tags").setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item.getItemId() != 1) return super.onOptionsItemSelected(item);
        java.util.TreeSet<String> all = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Cursor c = db.rawQuery("SELECT DISTINCT tags FROM notes WHERE id IN (SELECT nid FROM cards"
                + (in == null ? "" : " WHERE did IN " + in) + ")", null);
        try {
            while (c.moveToNext()) {
                if (c.isNull(0)) continue;
                for (String t : c.getString(0).trim().split("\\s+")) if (!t.isEmpty()) all.add(t);
            }
        } finally { c.close(); }
        if (all.isEmpty()) {
            new AlertDialog.Builder(this).setMessage("No tags here yet. Add tags when editing a note.")
                    .setPositiveButton("OK", null).show();
            return true;
        }
        final String[] tags = all.toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("Show cards tagged")
                .setItems(tags, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        search.setText("tag:" + tags[w] + " ");
                        search.setSelection(search.getText().length());
                    }
                }).show();
        return true;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** Lowercase, no HTML, no sounds, no accents/stress marks: what search compares. */
    static String plain(String html) {
        String s = html.replaceAll("(?i)<br\\s*/?>|<div>|</div>|<p>", " ");
        s = TAGS.matcher(s).replaceAll("");
        s = SOUND.matcher(s).replaceAll("");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String fold(String s) {
        return MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("").toLowerCase(Locale.ROOT);
    }

    private String condition(int f, long now, long dayEnd) {
        switch (f) {
            case 1: return "c.susp=0 AND c.type=0";
            case 2: return "c.susp=0 AND c.type IN (1,3)";
            case 3: return "c.susp=0 AND ((c.type IN (1,3) AND c.due<=" + now + ") OR (c.type=2 AND c.due<" + dayEnd + "))";
            case 4: return "c.susp=0 AND c.type=2";
            case 5: return "c.susp=1";
            default: return "1";
        }
    }

    private void load() {
        final int gen = ++generation;
        final String q = fold(search.getText().toString().trim());
        final int f = filter.getSelectedItemPosition();
        count.setText("…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Row> found = query(q, f, gen);
                if (found == null) return; // a newer search started
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation) return;
                        rows.clear();
                        rows.addAll(found);
                        adapter.notifyDataSetChanged();
                        count.setText(found.size() + (found.size() == 1 ? " card" : " cards"));
                    }
                });
            }
        }).start();
    }

    private List<Row> query(String q, int f, int gen) {
        long now = System.currentTimeMillis();
        long dayStart = Sched.dayStart(now);
        int today = Sched.dayKey(now);
        // "tag:verbs tag:food* house" = tagged verbs and food… and containing "house"
        List<String> tagTerms = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (String w : q.split("\\s+")) {
            if (w.startsWith("tag:") && w.length() > 4) tagTerms.add(w.substring(4));
            else if (!w.isEmpty()) text.append(text.length() > 0 ? " " : "").append(w);
        }
        q = text.toString();
        String sql = "SELECT c.id, n.flds, c.ord, c.type, c.due, c.ivl, c.susp, nt.kind, t.name, c.bury, n.tags"
                + " FROM cards c JOIN notes n ON n.id=c.nid"
                + " LEFT JOIN notetypes nt ON nt.id=n.mid"
                + " LEFT JOIN templates t ON t.ntid=n.mid AND t.ord=c.ord"
                + " WHERE " + condition(f, now, dayStart + Sched.DAY)
                + (in == null ? "" : " AND c.did IN " + in)
                + " ORDER BY n.id, c.ord";
        List<Row> out = new ArrayList<>();
        Cursor c = db.rawQuery(sql, null);
        try {
            int i = 0;
            while (c.moveToNext()) {
                if (++i % 500 == 0 && gen != generation) return null;
                String[] fields = c.getString(1).split("\u001f", -1);
                if (!tagTerms.isEmpty()) {
                    String noteTags = " " + fold(c.isNull(10) ? "" : c.getString(10)) + " ";
                    boolean all = true;
                    for (String t : tagTerms) {
                        boolean m = t.endsWith("*")
                                ? noteTags.contains(" " + t.substring(0, t.length() - 1))
                                : noteTags.contains(" " + t + " ") || noteTags.contains(" " + t + "::");
                        if (!m) { all = false; break; }
                    }
                    if (!all) continue;
                }
                if (!q.isEmpty()) {
                    boolean hit = false;
                    for (String fl : fields) if (fold(plain(fl)).contains(q)) { hit = true; break; }
                    if (!hit) continue;
                }
                Row r = new Row();
                r.cid = c.getLong(0);
                // Title: the first two fields with real text (skips index numbers and sound-only fields)
                List<String> shown = new ArrayList<>(2);
                for (String fl : fields) {
                    String p = plain(fl);
                    if (p.isEmpty() || NUMBER.matcher(p).matches()) continue;
                    shown.add(p.length() > 80 ? p.substring(0, 80) + "…" : p);
                    if (shown.size() == 2) break;
                }
                r.title = shown.isEmpty() ? "(empty)" : shown.size() == 1 ? shown.get(0) : shown.get(0) + "  —  " + shown.get(1);
                int ord = c.getInt(2);
                String card = c.getInt(7) == 1 ? "Cloze " + (ord + 1) : c.isNull(8) ? "Card " + (ord + 1) : c.getString(8);
                r.sub = card + "  ·  " + state(c.getInt(3), c.getLong(4), c.getInt(5), now, dayStart)
                        + (c.getInt(6) == 1 ? "  ·  Suspended" : "")
                        + (c.getInt(9) == today && c.getInt(6) == 0 ? "  ·  Buried until tomorrow" : "");
                out.add(r);
            }
        } finally { c.close(); }
        return out;
    }

    private static String state(int type, long due, int ivl, long now, long dayStart) {
        if (type == Sched.NEW) return "New";
        if (type == Sched.LEARNING || type == Sched.RELEARNING) {
            String what = type == Sched.LEARNING ? "Learning" : "Relearning";
            if (due <= now) return what + ", due now";
            long m = Math.max(1, (due - now) / Sched.MIN);
            return what + ", due in " + (m < 60 ? m + "m" : m < 1440 ? (m / 60) + "h" : (m / 1440) + "d");
        }
        long days = (long) Math.floor((due - dayStart) / (double) Sched.DAY);
        String when = days < 0 ? "overdue " + (-days) + "d" : days == 0 ? "due today" : days == 1 ? "due tomorrow" : "due in " + days + "d";
        return "Review, " + when + ", interval " + ivl + "d";
    }

    private void preview(Row r) {
        Intent i = new Intent(this, StudyActivity.class);
        i.putExtra("previewCid", r.cid);
        i.putExtra("name", "Preview");
        startActivity(i);
    }

    private void actions(final Row r) {
        Repo.Card card = Repo.byId(db, r.cid);
        if (card == null) return;
        final boolean susp = r.sub.contains("Suspended");
        final long nid = card.nid;
        String[] items = {"Preview", "Edit note", susp ? "Unsuspend" : "Suspend (don't show when studying)", "Reset to new card"};
        new AlertDialog.Builder(this).setTitle(r.title)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (w == 0) preview(r);
                        else if (w == 1) startActivity(new Intent(BrowserActivity.this, NoteEditorActivity.class).putExtra("nid", nid));
                        else if (w == 2) { Repo.setSuspended(db, r.cid, !susp); load(); }
                        else confirmForget(r);
                    }
                }).show();
    }

    private void confirmForget(final Row r) {
        new AlertDialog.Builder(this).setTitle("Reset to new?")
                .setMessage("This card's progress is cleared and it becomes a new card again.")
                .setPositiveButton("Reset", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) { Repo.forget(db, r.cid); load(); }
                })
                .setNegativeButton("Cancel", null).show();
    }
}
