package com.ankilite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.text.InputType;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Add notes (no "nid" extra) or edit one (extra "nid"). Fields are edited as text;
 * HTML in a field (e.g. <b>bold</b>) is kept as it is.
 */
public class NoteEditorActivity extends Activity {
    private static final String[] BUILT_IN = {"Basic", "Basic (and reversed card)", "Cloze"};
    private static final String NEW_DECK = "New deck…";

    private SQLiteDatabase db;
    private long nid;
    private final List<Notes.NoteType> types = new ArrayList<>();
    private final List<String> typeLabels = new ArrayList<>();
    private final List<String> decks = new ArrayList<>();
    private Spinner typeSpin, deckSpin;
    private LinearLayout fieldBox;
    private final List<EditText> fieldEdits = new ArrayList<>();
    private EditText tagEdit;
    private long currentMid;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        db = Db.get(this).getWritableDatabase();
        nid = getIntent().getLongExtra("nid", 0);
        setTitle(nid == 0 ? "Add cards" : "Edit note");

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        if (nid == 0) {
            root.addView(label("Note type"));
            for (Notes.NoteType t : Notes.noteTypes(db)) { types.add(t); typeLabels.add(t.name); }
            for (String b : BUILT_IN) if (!typeLabels.contains(b)) { types.add(null); typeLabels.add(b); }
            typeSpin = new Spinner(this);
            typeSpin.setAdapter(adapter(typeLabels));
            int last = typeLabels.indexOf(Settings.prefs(this).getString("lastNoteType", "Basic"));
            typeSpin.setSelection(Math.max(0, last));
            typeSpin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { showFieldsForType(pos); }
                @Override public void onNothingSelected(AdapterView<?> p) { }
            });
            root.addView(typeSpin);

            root.addView(label("Deck"));
            Cursor c = db.rawQuery("SELECT name FROM decks WHERE id>0 OR id<0 ORDER BY name", null);
            try { while (c.moveToNext()) decks.add(c.getString(0)); } finally { c.close(); }
            decks.remove("Default");
            decks.add(0, "Default");
            decks.add(NEW_DECK);
            deckSpin = new Spinner(this);
            deckSpin.setAdapter(adapter(decks));
            String pre = getIntent().getStringExtra("deck");
            if (pre == null) pre = Settings.prefs(this).getString("lastDeck", "Default");
            deckSpin.setSelection(Math.max(0, decks.indexOf(pre)));
            root.addView(deckSpin);
        }

        fieldBox = new LinearLayout(this);
        fieldBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(fieldBox);

        root.addView(label("Tags (separated by spaces)"));
        tagEdit = new EditText(this);
        tagEdit.setSingleLine(true);
        tagEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        root.addView(tagEdit);
        setContentView(scroll);

        if (nid != 0) loadNote();
        else {
            tagEdit.setText(Settings.prefs(this).getString("lastTags", ""));
        }
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(13);
        t.setTextColor(0xFF1565C0);
        t.setPadding(0, dp(12), 0, dp(2));
        return t;
    }

    private ArrayAdapter<String> adapter(List<String> items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return a;
    }

    private void buildFields(List<String> names, List<String> values) {
        fieldBox.removeAllViews();
        fieldEdits.clear();
        for (int i = 0; i < names.size(); i++) {
            fieldBox.addView(label(names.get(i)));
            EditText e = new EditText(this);
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            e.setMinLines(1);
            e.setMaxLines(8);
            if (values != null && i < values.size()) e.setText(values.get(i));
            fieldBox.addView(e);
            fieldEdits.add(e);
        }
        if (!fieldEdits.isEmpty()) fieldEdits.get(0).requestFocus();
    }

    private void showFieldsForType(int pos) {
        List<String> keep = new ArrayList<>();
        for (EditText e : fieldEdits) keep.add(e.getText().toString());
        Notes.NoteType t = types.get(pos);
        List<String> names;
        if (t != null) { names = t.fields; currentMid = t.id; }
        else {
            String which = typeLabels.get(pos);
            names = new ArrayList<>();
            if (which.equals("Cloze")) { names.add("Text"); names.add("Back Extra"); }
            else { names.add("Front"); names.add("Back"); }
            currentMid = 0; // created when the first note is added
        }
        buildFields(names, keep);
        if (typeLabels.get(pos).equals("Cloze") || (t != null && t.kind == 1)) {
            Toast.makeText(this, "Mark blanks like {{c1::answer}}, {{c2::another}}", Toast.LENGTH_LONG).show();
        }
    }

    private void loadNote() {
        Cursor c = db.rawQuery("SELECT mid, flds, tags FROM notes WHERE id=" + nid, null);
        try {
            if (!c.moveToFirst()) { finish(); return; }
            currentMid = c.getLong(0);
            List<String> values = new ArrayList<>();
            for (String v : (c.isNull(1) ? "" : c.getString(1)).split("\u001f", -1)) values.add(v.replaceAll("(?i)<br\\s*/?>", "\n"));
            buildFields(Notes.fieldNames(db, currentMid), values);
            tagEdit.setText(c.isNull(2) ? "" : c.getString(2).trim());
        } finally { c.close(); }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, nid == 0 ? "Add" : "Save").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        if (nid != 0) menu.add(0, 2, 1, "Delete note");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) { save(); return true; }
        if (item.getItemId() == 2) { confirmDelete(); return true; }
        return super.onOptionsItemSelected(item);
    }

    private List<String> values() {
        List<String> v = new ArrayList<>();
        for (EditText e : fieldEdits) v.add(e.getText().toString().trim().replace("\n", "<br>"));
        return v;
    }

    private void save() {
        String tags = tagEdit.getText().toString().trim().replaceAll("\\s+", " ");
        List<String> v = values();
        if (nid != 0) {
            int made = Notes.update(db, nid, v, tags);
            Toast.makeText(this, made > 0 ? "Saved; " + made + " new card(s)" : "Saved", Toast.LENGTH_SHORT).show();
            setResult(RESULT_OK);
            finish();
            return;
        }
        int pos = typeSpin.getSelectedItemPosition();
        String deck = decks.get(deckSpin.getSelectedItemPosition());
        if (deck.equals(NEW_DECK)) { askDeckName(); return; }
        if (currentMid == 0) currentMid = Notes.builtIn(db, typeLabels.get(pos));
        long did = Notes.deckId(db, deck);
        int made = Notes.add(db, currentMid, did, v, tags);
        if (made == 0) {
            new AlertDialog.Builder(this).setMessage(
                    typeLabels.get(pos).equals("Cloze") || (types.get(pos) != null && types.get(pos).kind == 1)
                            ? "No card was made: add at least one blank like {{c1::answer}}."
                            : "No card was made: fill in the first field.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        Settings.prefs(this).edit().putString("lastNoteType", typeLabels.get(pos)).putString("lastDeck", deck)
                .putString("lastTags", tags).apply();
        Toast.makeText(this, "Added " + made + (made == 1 ? " card" : " cards"), Toast.LENGTH_SHORT).show();
        // ready for the next note: same type, deck and tags
        types.clear(); typeLabels.clear();
        for (Notes.NoteType t : Notes.noteTypes(db)) { types.add(t); typeLabels.add(t.name); }
        for (String b : BUILT_IN) if (!typeLabels.contains(b)) { types.add(null); typeLabels.add(b); }
        String chosen = Settings.prefs(this).getString("lastNoteType", "Basic");
        typeSpin.setAdapter(adapter(typeLabels));
        typeSpin.setSelection(Math.max(0, typeLabels.indexOf(chosen)));
        for (EditText e : fieldEdits) e.setText("");
        if (!fieldEdits.isEmpty()) fieldEdits.get(0).requestFocus();
    }

    private void askDeckName() {
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("e.g. Russian::Verbs");
        new AlertDialog.Builder(this).setTitle("New deck name").setView(et)
                .setPositiveButton("Create", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String name = et.getText().toString().trim();
                        if (name.isEmpty()) return;
                        Notes.deckId(db, name);
                        decks.add(decks.size() - 1, name);
                        deckSpin.setAdapter(adapter(decks));
                        deckSpin.setSelection(decks.indexOf(name));
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this).setTitle("Delete this note?")
                .setMessage("The note, all its cards and their history are deleted.")
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Notes.delete(db, nid);
                        setResult(RESULT_FIRST_USER);
                        finish();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }
}
