package com.ankilite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Lists downloadable decks from a JSON catalog (Settings → Deck list address).
 * Format: {"decks": [{"name": "...", "description": "...", "url": "...", "cards": 33, "size": "40 KB"}]}
 * "url" may be relative to the catalog's own address. Picking a deck returns its link to MainActivity.
 */
public class CatalogActivity extends Activity {
    static final String EXTRA_URL = "url";

    private static final class Entry {
        String name, description, url, info;
    }

    private final List<Entry> entries = new ArrayList<>();
    private BaseAdapter adapter;
    private TextView message;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Get decks");
        Settings.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        message = new TextView(this);
        message.setGravity(Gravity.CENTER);
        message.setTextSize(16);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        message.setPadding(pad, pad, pad, pad);
        root.addView(message, new LinearLayout.LayoutParams(-1, -2));

        ListView list = new ListView(this);
        adapter = new BaseAdapter() {
            @Override public int getCount() { return entries.size(); }
            @Override public Object getItem(int p) { return entries.get(p); }
            @Override public long getItemId(int p) { return p; }

            @Override
            public View getView(int p, View convert, ViewGroup parent) {
                View v = convert != null ? convert
                        : getLayoutInflater().inflate(android.R.layout.simple_list_item_2, parent, false);
                Entry e = entries.get(p);
                ((TextView) v.findViewById(android.R.id.text1)).setText(e.name);
                TextView t2 = (TextView) v.findViewById(android.R.id.text2);
                t2.setText(e.info.isEmpty() ? e.description
                        : e.description.isEmpty() ? e.info : e.description + "\n" + e.info);
                t2.setTextColor(Color.GRAY);
                return v;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> a, View v, int p, long id) { confirm(entries.get(p)); }
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        load();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Refresh").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) { load(); return true; }
        return super.onOptionsItemSelected(item);
    }

    private void load() {
        final String catalog = Settings.catalogUrl;
        entries.clear();
        adapter.notifyDataSetChanged();
        message.setVisibility(View.VISIBLE);
        message.setText("Loading deck list…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Entry> found = new ArrayList<>();
                String err = null;
                try {
                    JSONObject j = new JSONObject(DeckDownloader.fetchText(catalog));
                    JSONArray a = j.getJSONArray("decks");
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject d = a.getJSONObject(i);
                        String url = d.optString("url", "");
                        if (url.isEmpty()) continue;
                        Entry e = new Entry();
                        e.name = d.optString("name", "Deck");
                        e.description = d.optString("description", "");
                        e.url = new URL(new URL(catalog), url).toString(); // relative links are fine
                        StringBuilder info = new StringBuilder();
                        if (d.has("cards")) info.append(d.optInt("cards")).append(" cards");
                        String size = d.optString("size", "");
                        if (!size.isEmpty()) info.append(info.length() > 0 ? "  ·  " : "").append(size);
                        e.info = info.toString();
                        found.add(e);
                    }
                } catch (java.net.UnknownHostException e) {
                    err = "No internet connection.";
                } catch (org.json.JSONException e) {
                    err = "The deck list at this address isn't in the expected format.";
                } catch (Exception e) {
                    err = e.getMessage() != null ? e.getMessage() : e.toString();
                }
                final String error = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        entries.clear();
                        entries.addAll(found);
                        adapter.notifyDataSetChanged();
                        if (error != null) {
                            message.setText("Couldn't load the deck list.\n\n" + error
                                    + "\n\nAddress: " + catalog + "\n(Change it in Settings → Deck list address.)");
                        } else if (found.isEmpty()) {
                            message.setText("The deck list is empty.");
                        } else {
                            message.setVisibility(View.GONE);
                        }
                    }
                });
            }
        }).start();
    }

    private void confirm(final Entry e) {
        new AlertDialog.Builder(this).setTitle(e.name)
                .setMessage((e.description.isEmpty() ? "" : e.description + "\n\n")
                        + (e.info.isEmpty() ? "" : e.info + "\n\n") + "Download and import this deck?")
                .setPositiveButton("Download", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        setResult(RESULT_OK, new Intent().putExtra(EXTRA_URL, e.url));
                        finish();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }
}
