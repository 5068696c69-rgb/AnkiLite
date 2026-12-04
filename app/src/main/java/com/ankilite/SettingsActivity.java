package com.ankilite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** A plain list of settings; tapping a row edits it. Built in code, no XML. */
public class SettingsActivity extends Activity {
    private static final int HEADER = 0, INT = 1, BOOL = 2, STEPS = 3, CHOICE = 4, LINK = 5;

    private static final class Item {
        int kind;
        String key, title, help, unit;
        int def, min, max;
        boolean defBool;
        String[] choices;
    }

    private final List<Item> items = new ArrayList<>();
    private long did;          // != 0: options of one deck (overrides of the app-wide settings)
    private SharedPreferences prefs;
    private BaseAdapter adapter;

    private void header(String title) {
        Item i = new Item(); i.kind = HEADER; i.title = title; items.add(i);
    }

    private void number(String key, String title, String unit, int def, int min, int max, String help) {
        Item i = new Item(); i.kind = INT; i.key = key; i.title = title; i.unit = unit;
        i.def = def; i.min = min; i.max = max; i.help = help; items.add(i);
    }

    private void toggle(String key, String title, boolean def, String help) {
        Item i = new Item(); i.kind = BOOL; i.key = key; i.title = title; i.defBool = def; i.help = help; items.add(i);
    }

    private void choice(String key, String title, int def, String help, String... choices) {
        Item i = new Item(); i.kind = CHOICE; i.key = key; i.title = title; i.def = def; i.help = help;
        i.choices = choices; items.add(i);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        did = getIntent().getLongExtra("did", 0);
        setTitle(did == 0 ? "Settings" : "Deck options: " + getIntent().getStringExtra("name"));
        prefs = Settings.prefs(this);

        header("Daily limits (per deck)");
        number(Settings.NEW_PER_DAY, "New cards per day", "", 20, 0, 9999, "New cards introduced each day.");
        number(Settings.REV_PER_DAY, "Maximum reviews per day", "", 200, 0, 99999, "Review cards shown each day.");

        header("Scheduling");
        Item steps = new Item(); steps.kind = STEPS; steps.key = Settings.LEARN_STEPS; steps.title = "Learning steps";
        steps.help = "Delays for new cards, separated by spaces. Minutes by default; "
                + "add h or d for hours or days, e.g. \"1 10\" or \"10m 1h 1d\".";
        items.add(steps);
        number(Settings.GRAD_IVL, "Graduating interval", "days", 1, 1, 365, "Interval after the last learning step.");
        number(Settings.EASY_IVL, "Easy interval", "days", 4, 1, 365, "Interval when a new card is answered Easy.");
        number(Settings.RELEARN_MIN, "Relearning step", "minutes", 10, 1, 1440, "Delay after forgetting a review card.");
        number(Settings.MAX_IVL, "Maximum interval", "days", 36500, 1, 36500, "Reviews are never spaced further apart than this.");
        choice(Settings.NEW_ORDER, "New card order", 0, null, "In order added", "Random");
        number(Settings.DAY_START, "Next day starts at", "o'clock", 4, 0, 23, "Hour (0–23) when the daily limits reset.");
        number(Settings.LEARN_AHEAD, "Learn ahead limit", "minutes", 20, 0, 1440,
                "When nothing else is due, show learning cards due within this many minutes.");
        choice(Settings.SCHEDULER, "Scheduler", 0,
                "SM-2 is Anki's classic algorithm. FSRS predicts when you'll forget and usually needs fewer reviews.",
                "SM-2 (classic)", "FSRS");
        number(Settings.RETENTION, "Desired retention (FSRS)", "%", 90, 70, 99,
                "How likely you should be to remember a card when it comes due. Higher means more reviews.");
        toggle(Settings.BURY_NEW, "Bury related new cards", true,
                "Hide a note's other new cards until tomorrow, e.g. the reverse card of a word you just learned.");
        toggle(Settings.BURY_REVIEW, "Bury related review cards", true,
                "Hide a note's other review cards until tomorrow.");
        number(Settings.LEECH_THRESHOLD, "Leech threshold", "lapses", 8, 1, 99,
                "A card you've forgotten this many times is a leech (and again every half as many lapses after).");
        choice(Settings.LEECH_ACTION, "Leech action", 0, null, "Suspend card and tag it \"leech\"", "Only tag it \"leech\"");

        header("Display & audio");
        toggle(Settings.NIGHT, "Night mode", false, "Dark cards. Uses the deck's own dark theme when it has one.");
        number(Settings.TEXT_ZOOM, "Card text size", "%", 100, 50, 300, "Scales all text on the cards.");
        toggle(Settings.AUTOPLAY, "Play audio automatically", true, "Off: audio plays only when you tap ▶.");
        toggle(Settings.SCREEN_ON, "Keep screen on while studying", false, null);
        toggle(Settings.SWIPE, "Swipe to answer", true,
                "Swipe sideways to show the answer; then swipe left for Again, right for Good.");
        toggle(Settings.VOLUME_KEYS, "Volume keys answer", false,
                "Volume down: show answer, then Good. Volume up: Again.");

        header("Reminder");
        toggle(Settings.REMINDER, "Daily reminder", false, "A notification when cards are due.");
        number(Settings.REMINDER_HOUR, "Reminder time", "o'clock", 18, 0, 23, "Hour of the day (0–23).");

        header("Downloads");
        Item link = new Item(); link.kind = LINK; link.key = Settings.CATALOG; link.title = "Deck list address";
        link.help = "Where \"Get decks\" loads its list from (a JSON file). Leave empty for the default list.";
        items.add(link);

        ListView list = new ListView(this);
        adapter = new BaseAdapter() {
            @Override public int getCount() { return items.size(); }
            @Override public Object getItem(int p) { return items.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int p) { return items.get(p).kind == HEADER ? 0 : 1; }
            @Override public boolean isEnabled(int p) { return items.get(p).kind != HEADER; }

            @Override
            public View getView(int p, View convert, ViewGroup parent) { return row(items.get(p)); }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> a, View v, int p, long id) { edit(items.get(p)); }
        });
        if (did != 0) {
            keepPerDeckOnly();
            TextView note = new TextView(this);
            note.setText("These apply when you study this deck. Values marked \"app-wide\" follow Settings; "
                    + "long-press an option to make it follow Settings again.");
            note.setPadding(dp(16), dp(12), dp(16), dp(4));
            list.addHeaderView(note, null, false);
            list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                @Override
                public void onItemClick(AdapterView<?> a, View v, int p, long id) { edit(items.get(p - 1)); }
            });
            final AdapterView.OnItemLongClickListener reset = new AdapterView.OnItemLongClickListener() {
                @Override
                public boolean onItemLongClick(AdapterView<?> a, View v, int p, long id) {
                    if (p == 0) return false;
                    Item it = items.get(p - 1);
                    if (it.kind == HEADER) return false;
                    prefs.edit().remove(k(it)).apply();
                    adapter.notifyDataSetChanged();
                    Toast.makeText(SettingsActivity.this, it.title + ": follows Settings again", Toast.LENGTH_SHORT).show();
                    return true;
                }
            };
            list.setOnItemLongClickListener(reset);
        }
        setContentView(list);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (did == 0) Reminders.schedule(this); // apply reminder changes
    }

    @Override
    public boolean onCreateOptionsMenu(android.view.Menu menu) {
        if (did != 0) menu.add(0, 1, 0, "Reset all to app-wide settings");
        return did != 0;
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item.getItemId() == 1) {
            Settings.clearDeckOptions(this, did);
            adapter.notifyDataSetChanged();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /** Deck mode: only the options a deck can override, without empty section headers. */
    private void keepPerDeckOnly() {
        java.util.Set<String> per = new java.util.HashSet<>(java.util.Arrays.asList(Settings.PER_DECK));
        List<Item> kept = new ArrayList<>();
        Item header = null;
        for (Item it : items) {
            if (it.kind == HEADER) { header = it; continue; }
            if (!per.contains(it.key)) continue;
            if (header != null) { kept.add(header); header = null; }
            kept.add(it);
        }
        items.clear();
        items.addAll(kept);
    }

    // ---------- values: in deck mode a deck's own value, else the app-wide one ----------

    private String k(Item it) { return did == 0 ? it.key : Settings.deckKey(did, it.key); }

    private boolean own(Item it) { return did != 0 && prefs.contains(k(it)); }

    private int getInt(Item it) {
        int global = prefs.getInt(it.key, it.def);
        return own(it) ? prefs.getInt(k(it), global) : global;
    }

    private boolean getBool(Item it) {
        boolean global = prefs.getBoolean(it.key, it.defBool);
        return own(it) ? prefs.getBoolean(k(it), global) : global;
    }

    private String getStr(Item it, String def) {
        String global = prefs.getString(it.key, def);
        return own(it) ? prefs.getString(k(it), global) : global;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private View row(Item it) {
        if (it.kind == HEADER) {
            TextView h = new TextView(this);
            h.setText(it.title);
            h.setTextSize(14);
            h.setTextColor(0xFF1565C0);
            h.setPadding(dp(16), dp(20), dp(16), dp(6));
            return h;
        }
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(it.title);
        t.setTextSize(17);
        t.setTextColor(Color.BLACK);
        texts.addView(t);
        String sum = summary(it);
        if (sum != null) {
            TextView s = new TextView(this);
            s.setText(sum);
            s.setTextSize(14);
            texts.addView(s);
        }
        r.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        if (it.kind == BOOL) {
            CheckBox cb = new CheckBox(this);
            cb.setChecked(getBool(it));
            cb.setClickable(false);
            cb.setFocusable(false);
            r.addView(cb);
        }
        return r;
    }

    private String summary(Item it) {
        String s = summaryValue(it);
        if (did == 0 || it.kind == HEADER) return s;
        String tag = own(it) ? "this deck" : "app-wide";
        return s == null ? tag : s + "   (" + tag + ")";
    }

    private String summaryValue(Item it) {
        switch (it.kind) {
            case INT: {
                int v = getInt(it);
                return v + (it.unit.isEmpty() ? "" : it.unit.equals("%") ? "%" : " " + it.unit);
            }
            case STEPS: return getStr(it, Settings.DEFAULT_STEPS);
            case LINK: {
                String v = getStr(it, Settings.DEFAULT_CATALOG);
                return v.equals(Settings.DEFAULT_CATALOG) ? "Default list" : v;
            }
            case CHOICE: {
                int v = getInt(it);
                return it.choices[Math.max(0, Math.min(v, it.choices.length - 1))];
            }
            default: return it.help;
        }
    }

    private void edit(final Item it) {
        if (it.kind == BOOL) {
            prefs.edit().putBoolean(k(it), !getBool(it)).apply();
            adapter.notifyDataSetChanged();
            return;
        }
        if (it.kind == CHOICE) {
            new AlertDialog.Builder(this).setTitle(it.title)
                    .setSingleChoiceItems(it.choices, getInt(it), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            prefs.edit().putInt(k(it), w).apply();
                            adapter.notifyDataSetChanged();
                            d.dismiss();
                        }
                    }).show();
            return;
        }
        final EditText et = new EditText(this);
        if (it.kind == INT) {
            et.setInputType(InputType.TYPE_CLASS_NUMBER);
            et.setText(String.valueOf(getInt(it)));
        } else if (it.kind == LINK) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            et.setText(getStr(it, Settings.DEFAULT_CATALOG));
        } else {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            et.setText(getStr(it, Settings.DEFAULT_STEPS));
        }
        et.setSelection(et.getText().length());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        if (it.help != null) {
            TextView h = new TextView(this);
            h.setText(it.kind == INT ? it.help + "\n(" + it.min + "–" + it.max + ")" : it.help);
            box.addView(h);
        }
        box.addView(et);
        new AlertDialog.Builder(this).setTitle(it.title).setView(box)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String s = et.getText().toString().trim();
                        if (it.kind == INT) {
                            try {
                                int n = Integer.parseInt(s);
                                prefs.edit().putInt(k(it), Math.max(it.min, Math.min(it.max, n))).apply();
                            } catch (NumberFormatException e) {
                                Toast.makeText(SettingsActivity.this, "Not a number", Toast.LENGTH_SHORT).show();
                            }
                        } else if (it.kind == LINK) {
                            if (s.isEmpty()) prefs.edit().remove(k(it)).apply();
                            else if (s.matches("(?i)https?://\\S+")) prefs.edit().putString(k(it), s).apply();
                            else Toast.makeText(SettingsActivity.this, "Enter a link starting with https://",
                                    Toast.LENGTH_LONG).show();
                        } else if (Settings.validSteps(s)) {
                            prefs.edit().putString(k(it), s.replaceAll("[\\s,]+", " ")).apply();
                        } else {
                            Toast.makeText(SettingsActivity.this, "Use numbers like \"1 10\" or \"10m 1h 1d\"",
                                    Toast.LENGTH_LONG).show();
                        }
                        adapter.notifyDataSetChanged();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }
}
