package com.ankilite;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_IMPORT = 1, REQ_CATALOG = 2, REQ_EXPORT = 3, REQ_BACKUP = 4, REQ_RESTORE = 5;
    private static final int MENU_IMPORT = 1, MENU_SETTINGS = 2, MENU_SAMPLE = 3, MENU_DOWNLOAD = 4,
            MENU_CATALOG = 5, MENU_BROWSE = 6, MENU_STATS = 7, MENU_BACKUP = 8, MENU_ADD = 9;

    /** Long-running work with a progress dialog; returns the message shown when done. */
    interface Job { String run(ApkgImporter.Progress pr) throws Exception; }

    // choices made before the system file picker opens
    private String exportIn;
    private boolean exportSchedule = true, exportMedia = true, backupMedia = true;

    static final class DeckRow {
        long id;
        String name;
        int[] counts;
    }

    private final List<DeckRow> rows = new ArrayList<>();
    private ArrayAdapter<DeckRow> adapter;
    private TextView empty;
    private android.widget.EditText search;
    private int deckCount;
    private boolean importing;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        empty = new TextView(this);
        empty.setText("No decks yet.\n\nTap ⋮ (top right) → Import .apkg\nor open an .apkg file with AnkiLite.");
        empty.setTextSize(18);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(40, 120, 40, 40);
        root.addView(empty, new LinearLayout.LayoutParams(-1, -2));

        // deck name filter, shown once there are more than a handful of decks
        search = new android.widget.EditText(this);
        search.setHint("Search decks");
        search.setSingleLine(true);
        search.setVisibility(View.GONE);
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) { refresh(); }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        int m = (int) (8 * getResources().getDisplayMetrics().density);
        slp.setMargins(m, m, m, 0);
        root.addView(search, slp);

        ListView list = new ListView(this);
        adapter = new ArrayAdapter<DeckRow>(this, android.R.layout.simple_list_item_2, android.R.id.text1, rows) {
            @Override
            public View getView(int pos, View convert, ViewGroup parent) {
                View v = super.getView(pos, convert, parent);
                DeckRow r = getItem(pos);
                ((TextView) v.findViewById(android.R.id.text1)).setText(r.name);
                ((TextView) v.findViewById(android.R.id.text2)).setText(
                        "New " + r.counts[0] + "   Learn " + r.counts[1] + "   Due " + r.counts[2] + "   (" + r.counts[3] + " cards)");
                return v;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                DeckRow r = rows.get(pos);
                Intent i = new Intent(MainActivity.this, StudyActivity.class);
                i.putExtra("did", r.id);
                i.putExtra("name", r.name);
                startActivity(i);
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                deckActions(rows.get(pos));
                return true;
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, -1));
        setContentView(root);

        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 0);
        }
        SampleDeck.addOnFirstRun(this);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            Uri u = intent.getData();
            intent.setData(null);
            startImport(u);
        } else if (intent != null && Intent.ACTION_SEND.equals(intent.getAction())) {
            // a link shared from the browser or another app
            String url = DeckDownloader.findUrl(intent.getCharSequenceExtra(Intent.EXTRA_TEXT));
            intent.setAction(null);
            if (url != null) askDownload(url);
            else new AlertDialog.Builder(this).setMessage("No link found in what was shared.")
                    .setPositiveButton("OK", null).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        Settings.load(this);
        SQLiteDatabase db = Db.get(this).getReadableDatabase();
        long now = System.currentTimeMillis();
        long dayEnd = Sched.dayStart(now) + Sched.DAY;
        int day = Sched.dayKey(now);
        rows.clear();
        deckCount = 0;
        String filter = search == null ? "" : BrowserActivity.fold(search.getText().toString().trim());
        Cursor c = db.rawQuery("SELECT id, name FROM decks ORDER BY name", null);
        try {
            while (c.moveToNext()) {
                DeckRow r = new DeckRow();
                r.id = c.getLong(0);
                r.name = c.getString(1);
                String in = Repo.deckClause(db, r.id, r.name);
                Settings.load(this, r.id); // the deck's own limits
                r.counts = Repo.counts(db, in, Settings.newPerDay - Repo.newDoneToday(db, r.id, day),
                        Settings.revPerDay - Settings.revDoneToday(this, r.id, day), dayEnd);
                if (r.counts[3] == 0) continue;
                deckCount++;
                if (filter.isEmpty() || BrowserActivity.fold(r.name).contains(filter)) rows.add(r);
            }
        } finally { c.close(); }
        Settings.load(this);
        adapter.notifyDataSetChanged();
        boolean searching = search.getText().length() > 0;
        search.setVisibility(deckCount > 6 || searching ? View.VISIBLE : View.GONE);
        empty.setText(deckCount == 0
                ? "No decks yet.\n\nTap ⋮ (top right) → Import .apkg, Get decks or Add cards,\nor open an .apkg file with AnkiLite."
                : "No deck matches \"" + search.getText() + "\".");
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        Reminders.updateWidgets(this);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, MENU_IMPORT, 0, "Import .apkg").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, MENU_ADD, 1, "Add cards");
        menu.add(0, MENU_CATALOG, 1, "Get decks");
        menu.add(0, MENU_DOWNLOAD, 2, "Download deck from link");
        menu.add(0, MENU_BROWSE, 3, "Browse cards");
        menu.add(0, MENU_STATS, 3, "Statistics");
        menu.add(0, MENU_SAMPLE, 4, "Add sample deck");
        menu.add(0, MENU_BACKUP, 4, "Backup & export");
        menu.add(0, MENU_SETTINGS, 5, "Settings");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_IMPORT) { pickFile(); return true; }
        if (item.getItemId() == MENU_CATALOG) {
            startActivityForResult(new Intent(this, CatalogActivity.class), REQ_CATALOG);
            return true;
        }
        if (item.getItemId() == MENU_BROWSE) { browse(0, null); return true; }
        if (item.getItemId() == MENU_ADD) { startActivity(new Intent(this, NoteEditorActivity.class)); return true; }
        if (item.getItemId() == MENU_STATS) { stats(0, null); return true; }
        if (item.getItemId() == MENU_DOWNLOAD) { askDownload(null); return true; }
        if (item.getItemId() == MENU_SAMPLE) { confirmSample(); return true; }
        if (item.getItemId() == MENU_BACKUP) { backupMenu(); return true; }
        if (item.getItemId() == MENU_SETTINGS) { startActivity(new Intent(this, SettingsActivity.class)); return true; }
        return super.onOptionsItemSelected(item);
    }

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (ActivityNotFoundException e) {
            Intent g = new Intent(Intent.ACTION_GET_CONTENT);
            g.addCategory(Intent.CATEGORY_OPENABLE);
            g.setType("*/*");
            startActivityForResult(Intent.createChooser(g, "Choose .apkg file"), REQ_IMPORT);
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_IMPORT && res == RESULT_OK && data != null && data.getData() != null) {
            startImport(data.getData());
        } else if ((req == REQ_EXPORT || req == REQ_BACKUP || req == REQ_RESTORE)
                && res == RESULT_OK && data != null && data.getData() != null) {
            fileResult(req, data.getData());
        } else if (req == REQ_CATALOG && res == RESULT_OK && data != null
                && data.getStringExtra(CatalogActivity.EXTRA_URL) != null) {
            startImport(null, data.getStringExtra(CatalogActivity.EXTRA_URL));
        }
    }

    private void startImport(Uri uri) {
        startImport(uri, null);
    }

    /** Shows a link box, prefilled with the given link or a link on the clipboard. */
    private void askDownload(String url) {
        if (url == null) {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                    url = DeckDownloader.findUrl(cm.getPrimaryClip().getItemAt(0).coerceToText(this));
                }
            } catch (Exception ignored) { }
        }
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        et.setHint("https://…/deck.apkg");
        if (url != null) et.setText(url);
        et.setSelection(et.getText().length());
        TextView help = new TextView(this);
        help.setText("Link to an .apkg or .colpkg file. Google Drive, Dropbox and GitHub share links work too.");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(help);
        box.addView(et);
        new AlertDialog.Builder(this).setTitle("Download deck").setView(box)
                .setPositiveButton("Download", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String u = et.getText().toString().trim();
                        if (!u.isEmpty()) startImport(null, u);
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** Imports from uri, or first downloads url and imports that. */
    private void startImport(final Uri uri, final String url) {
        if (importing) return;
        importing = true;
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage(url != null ? "Connecting…" : "Importing…");
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                ApkgImporter.Progress pr = new ApkgImporter.Progress() {
                    @Override
                    public void on(final String m) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() { pd.setMessage(m); }
                        });
                    }
                };
                java.io.File downloaded = null;
                try {
                    Uri src = uri;
                    if (url != null) {
                        downloaded = DeckDownloader.download(getApplicationContext(), url, pr);
                        src = Uri.fromFile(downloaded);
                    }
                    msg = ApkgImporter.run(getApplicationContext(), src, pr);
                } catch (java.net.UnknownHostException e) {
                    msg = "Download failed: no internet connection, or the address is wrong.";
                } catch (java.net.SocketTimeoutException e) {
                    msg = "Download failed: the server took too long to answer. Try again.";
                } catch (javax.net.ssl.SSLException e) {
                    msg = "Download failed: secure connection error (" + e.getMessage() + ").\n\n"
                            + "Old Android versions can't open some secure sites. "
                            + "Download the file in your browser and open it with AnkiLite instead.";
                } catch (java.io.IOException e) {
                    msg = (url != null && downloaded == null ? "" : "Import failed:\n") + e.getMessage();
                } catch (Throwable t) {
                    msg = "Import failed:\n" + t;
                } finally {
                    if (downloaded != null) downloaded.delete();
                }
                final String result = msg;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        importing = false;
                        try { pd.dismiss(); } catch (Exception ignored) { }
                        new AlertDialog.Builder(MainActivity.this).setMessage(result)
                                .setPositiveButton("OK", null).show();
                        refresh();
                    }
                });
            }
        }).start();
    }

    private void browse(long did, String name) {
        Intent i = new Intent(this, BrowserActivity.class);
        i.putExtra("did", did);
        i.putExtra("name", name);
        startActivity(i);
    }

    private void stats(long did, String name) {
        Intent i = new Intent(this, StatsActivity.class);
        i.putExtra("did", did);
        i.putExtra("name", name);
        startActivity(i);
    }

    private void deckActions(final DeckRow r) {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        labels.add("Browse cards"); actions.add(new Runnable() { public void run() { browse(r.id, r.name); } });
        labels.add("Statistics"); actions.add(new Runnable() { public void run() { stats(r.id, r.name); } });
        labels.add("Add cards to this deck"); actions.add(new Runnable() { public void run() {
            startActivity(new Intent(MainActivity.this, NoteEditorActivity.class).putExtra("deck", r.name));
        } });
        labels.add("Custom study"); actions.add(new Runnable() { public void run() {
            CustomStudy.show(MainActivity.this, r.id, r.name, new Runnable() { public void run() { refresh(); } });
        } });
        labels.add(Settings.hasDeckOptions(this, r.id) ? "Deck options (customized)" : "Deck options");
        actions.add(new Runnable() { public void run() {
            Intent i = new Intent(MainActivity.this, SettingsActivity.class);
            i.putExtra("did", r.id);
            i.putExtra("name", r.name);
            startActivity(i);
        } });
        labels.add("Export deck (.apkg)"); actions.add(new Runnable() { public void run() {
            SQLiteDatabase db = Db.get(MainActivity.this).getReadableDatabase();
            askExport(Repo.deckClause(db, r.id, r.name), r.name.replace("::", " - "), false);
        } });
        labels.add("Delete deck"); actions.add(new Runnable() { public void run() { confirmDelete(r); } });
        new AlertDialog.Builder(this).setTitle(r.name)
                .setItems(labels.toArray(new String[0]), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) { actions.get(w).run(); }
                }).show();
    }

    // ---------- backup, restore, export ----------

    private void backupMenu() {
        new AlertDialog.Builder(this).setTitle("Backup & export")
                .setItems(new String[]{"Create backup", "Restore a backup", "Export all decks (.colpkg)"},
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                if (w == 0) askBackup();
                                else if (w == 1) confirmRestore();
                                else askExport(null, "AnkiLite collection", true);
                            }
                        }).show();
    }

    private void askBackup() {
        final boolean[] on = {true};
        new AlertDialog.Builder(this).setTitle("Create backup")
                .setMultiChoiceItems(new String[]{"Include media files (pictures and audio; can be large)"}, on,
                        new android.content.DialogInterface.OnMultiChoiceClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w, boolean c) { on[w] = c; }
                        })
                .setPositiveButton("Choose where to save", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        backupMedia = on[0];
                        String date = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
                        createDocument(REQ_BACKUP, "application/zip", "AnkiLite backup " + date + ".zip");
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void confirmRestore() {
        new AlertDialog.Builder(this).setTitle("Restore a backup?")
                .setMessage("All decks, progress and settings in AnkiLite are replaced by the backup. "
                        + "Make a backup of the current state first if you might want it back.")
                .setPositiveButton("Choose backup", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        startActivityForResult(i, REQ_RESTORE);
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** in = deck clause, or null for all decks (.colpkg). */
    private void askExport(final String in, final String name, final boolean all) {
        final boolean[] on = {true, true};
        new AlertDialog.Builder(this).setTitle(all ? "Export all decks" : "Export \"" + name + "\"")
                .setMultiChoiceItems(new String[]{"Include progress and review history", "Include media files"}, on,
                        new android.content.DialogInterface.OnMultiChoiceClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w, boolean c) { on[w] = c; }
                        })
                .setPositiveButton("Choose where to save", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        exportIn = in; exportSchedule = on[0]; exportMedia = on[1];
                        createDocument(REQ_EXPORT, "application/octet-stream", name + (all ? ".colpkg" : ".apkg"));
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void createDocument(int req, String type, String fileName) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(type);
        i.putExtra(Intent.EXTRA_TITLE, fileName.replaceAll("[\\\\/:*?\"<>|]", "_"));
        try {
            startActivityForResult(i, req);
        } catch (ActivityNotFoundException e) {
            new AlertDialog.Builder(this).setMessage("This phone has no file picker for saving files.")
                    .setPositiveButton("OK", null).show();
        }
    }

    private void fileResult(final int req, final Uri uri) {
        final android.content.Context app = getApplicationContext();
        runJob(req == REQ_RESTORE ? "Restoring…" : req == REQ_BACKUP ? "Creating backup…" : "Exporting…", new Job() {
            @Override
            public String run(ApkgImporter.Progress pr) throws Exception {
                if (req == REQ_RESTORE) {
                    java.io.InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new java.io.IOException("Could not open the file.");
                    try { return Backup.restore(app, in, pr); } finally { in.close(); }
                }
                java.io.OutputStream out = getContentResolver().openOutputStream(uri, "w");
                if (out == null) throw new java.io.IOException("Could not write the file.");
                try {
                    return req == REQ_BACKUP ? Backup.create(app, out, backupMedia, pr)
                            : Exporter.export(app, out, exportIn, exportSchedule, exportMedia, pr);
                } finally { out.close(); }
            }
        });
    }

    private void runJob(String start, final Job job) {
        if (importing) return;
        importing = true;
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage(start);
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    msg = job.run(new ApkgImporter.Progress() {
                        @Override
                        public void on(final String m) {
                            runOnUiThread(new Runnable() { public void run() { pd.setMessage(m); } });
                        }
                    });
                } catch (Throwable t) {
                    msg = "Failed:\n" + (t.getMessage() != null ? t.getMessage() : t.toString());
                }
                final String result = msg;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        importing = false;
                        try { pd.dismiss(); } catch (Exception ignored) { }
                        new AlertDialog.Builder(MainActivity.this).setMessage(result).setPositiveButton("OK", null).show();
                        refresh();
                    }
                });
            }
        }).start();
    }

    private void confirmSample() {
        new AlertDialog.Builder(this).setTitle("Add sample deck?")
                .setMessage("Adds \"" + SampleDeck.NAME + "\" for trying the app. If it is already there, "
                        + "it is reset and its progress is lost. Your other decks are not touched.")
                .setPositiveButton("Add", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        SampleDeck.add(MainActivity.this);
                        refresh();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void confirmDelete(final DeckRow r) {
        new AlertDialog.Builder(this).setTitle("Delete deck?")
                .setMessage("Delete \"" + r.name + "\" and its subdecks, including your progress?")
                .setPositiveButton("Delete", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        SQLiteDatabase db = Db.get(MainActivity.this).getWritableDatabase();
                        Repo.deleteDeck(db, Repo.deckClause(db, r.id, r.name));
                        refresh();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }
}
