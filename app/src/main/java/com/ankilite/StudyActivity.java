package com.ankilite;

import android.app.Activity;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class StudyActivity extends Activity {
    // [sound:file] from fields, and [anki:tts opts]text[/anki:tts] from the {{tts ...:Field}} filter
    private static final Pattern SOUND = Pattern.compile("\\[sound:(.+?)\\]|\\[anki:tts([^\\]]*)\\]([\\s\\S]*?)\\[/anki:tts\\]");
    private static final String TTS = "tts\u0001";

    private TextToSpeech tts;
    private boolean ttsReady;
    private String pendingTts;      // spoken once the engine is ready
    private String typed;           // what was typed into a {{type:}} box
    private static final String[] BTN_NAMES = {"Again", "Hard", "Good", "Easy"};
    private static final int[] BTN_COLORS = {0xFFC62828, 0xFF6D4C41, 0xFF2E7D32, 0xFF1565C0};

    private SQLiteDatabase db;
    private long did;
    private String in;
    private File mediaDir;
    private String baseUrl;

    private TextView status;
    private WebView web;
    private Button showBtn;
    private LinearLayout easeBar;
    private final Button[] easeBtns = new Button[4];

    private Repo.Card card;
    private long previewCid;        // != 0: preview a single card from the browser, no grading
    private boolean previewAnswer;
    private long shownAt;           // when the current question appeared, for answer times

    /** One answer that can be undone: the card as it was before, and what the answer changed. */
    private static final class UndoEntry {
        Repo.Card card;     // state before answering
        long revlogId;
        int day;
        String label;       // e.g. "Good"
        List<Long> buried = new ArrayList<>();
        boolean leechSuspended;
        String tagsBefore;  // set when the answer tagged the note as a leech
    }
    private static final int MAX_UNDO = 50;
    private final ArrayDeque<UndoEntry> undo = new ArrayDeque<>();
    private long forcedCid;         // show this card next (the one just undone)
    private ArrayDeque<Long> custom; // custom study session: the cards still to go
    private String customTitle;
    private String frontHtml;
    private String css;
    private List<String> frontSounds = new ArrayList<>();
    private final List<String> sounds = new ArrayList<>();

    private MediaPlayer player;
    private final ArrayDeque<String> queue = new ArrayDeque<>();

    private static final class NoteType {
        String name, css;
        int kind;
        List<String> fieldNames = new ArrayList<>();
    }
    private final Map<Long, NoteType> ntCache = new HashMap<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        db = Db.get(this).getWritableDatabase();
        did = getIntent().getLongExtra("did", 1);
        previewCid = getIntent().getLongExtra("previewCid", 0);
        String name = getIntent().getStringExtra("name");
        setTitle(name);
        long[] ids = getIntent().getLongArrayExtra("customIds");
        if (ids != null) {
            custom = new ArrayDeque<>();
            for (long id : ids) custom.add(id);
            customTitle = getIntent().getStringExtra("customTitle");
            setTitle(customTitle + ": " + name);
        }
        in = Repo.deckClause(db, did, name);
        mediaDir = Db.mediaDir(this);
        baseUrl = "file://" + mediaDir.getAbsolutePath() + "/";
        Settings.load(this, did); // this deck's options
        if (Settings.keepScreenOn) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        if (Settings.night) root.setBackgroundColor(0xFF2F2F31);

        status = new TextView(this);
        if (Settings.night) status.setTextColor(0xFFDDDDDD);
        status.setPadding(24, 8, 24, 8);
        status.setTextSize(14);
        root.addView(status);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(Settings.textZoom);
        if (Settings.night) web.setBackgroundColor(0xFF2F2F31);
        web.addJavascriptInterface(new Bridge(), "ankilite");
        web.setWebViewClient(new WebViewClient());
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1f));
        final GestureDetector swipes = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (!Settings.swipe || previewCid != 0 || card == null || e1 == null || e2 == null) return false;
                float dx = e2.getX() - e1.getX(), dy = e2.getY() - e1.getY();
                if (Math.abs(dx) < dp(80) || Math.abs(dx) < 2 * Math.abs(dy) || Math.abs(vx) < 600) return false;
                if (easeBar.getVisibility() != View.VISIBLE) showAnswer();
                else answer(dx < 0 ? 1 : 3);
                return true;
            }
        });
        web.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                swipes.onTouchEvent(e);
                return false; // scrolling and taps still reach the card
            }
        });
        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(int status) {
                ttsReady = status == TextToSpeech.SUCCESS;
                if (ttsReady && pendingTts != null) { String p = pendingTts; pendingTts = null; speak(p); }
            }
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { runOnUiThread(new Runnable() { public void run() { playNext(); } }); }
            @Override public void onError(String id) { onDone(id); }
        });

        showBtn = new Button(this);
        showBtn.setText("Show answer");
        showBtn.setTextSize(18);
        showBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (previewCid != 0 && previewAnswer) showQuestion(); else showAnswer();
            }
        });
        root.addView(showBtn, new LinearLayout.LayoutParams(-1, dp(64)));

        easeBar = new LinearLayout(this);
        easeBar.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int btn = i + 1;
            Button b = new Button(this);
            b.setTextColor(BTN_COLORS[i]);
            b.setAllCaps(false);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { answer(btn); }
            });
            easeBtns[i] = b;
            easeBar.addView(b, new LinearLayout.LayoutParams(0, dp(64), 1f));
        }
        root.addView(easeBar, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);

        showQuestion();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    // ---------- flow ----------

    private int newRemaining(long now) {
        return Settings.newPerDay - Repo.newDoneToday(db, did, Sched.dayKey(now));
    }

    private int revRemaining(long now) {
        return Settings.revPerDay - Settings.revDoneToday(this, did, Sched.dayKey(now));
    }

    private void updateStatus(long now) {
        if (custom != null) {
            status.setText(customTitle + ": " + custom.size() + " cards to go");
            return;
        }
        int[] c = Repo.counts(db, in, newRemaining(now), revRemaining(now), Sched.dayStart(now) + Sched.DAY);
        status.setText("New " + c[0] + "   Learn " + c[1] + "   Due " + c[2]);
    }

    private void showPreview(boolean answer) {
        stopAudio();
        previewAnswer = answer;
        card = Repo.byId(db, previewCid);
        easeBar.setVisibility(View.GONE);
        if (card == null) { finish(); return; }
        status.setText(answer ? "Preview: answer" : "Preview: question");
        String[] qa = render(card);
        sounds.clear();
        String body = soundButtons(qa[answer ? 1 : 0]);
        web.loadDataWithBaseURL(baseUrl, page(body, css, card.ord), "text/html", "utf-8", null);
        if (Settings.autoplay) playList(new ArrayList<>(sounds));
        showBtn.setText(answer ? "Show question" : "Show answer");
        showBtn.setVisibility(View.VISIBLE);
    }

    private void showQuestion() {
        if (previewCid != 0) { showPreview(false); return; }
        stopAudio();
        long now = System.currentTimeMillis();
        updateStatus(now);
        if (forcedCid != 0) { card = Repo.byId(db, forcedCid); forcedCid = 0; }
        else if (custom != null) { card = null; while (card == null && !custom.isEmpty()) card = Repo.byId(db, custom.poll()); }
        else card = Repo.next(db, in, newRemaining(now), revRemaining(now), now, Sched.dayStart(now) + Sched.DAY);
        easeBar.setVisibility(View.GONE);
        if (card == null) {
            showBtn.setVisibility(View.GONE);
            web.loadDataWithBaseURL(baseUrl, page("<div style='margin-top:30%'><h2>Congratulations!</h2>"
                    + "<p>You have finished this deck for now.</p></div>", "", 0), "text/html", "utf-8", null);
            return;
        }
        showBtn.setVisibility(View.VISIBLE);
        shownAt = System.currentTimeMillis();
        typed = null;
        String[] qa = render(card);
        frontHtml = qa[0];
        sounds.clear();
        String body = soundButtons(frontHtml);
        frontSounds = new ArrayList<>(sounds);
        web.loadDataWithBaseURL(baseUrl, page(body, css, card.ord), "text/html", "utf-8", null);
        if (Settings.autoplay) playList(frontSounds);
    }

    /** Reads a typed answer from the card (if it has a {{type:}} box), then shows the answer. */
    private void showAnswer() {
        if (previewCid != 0) { showPreview(true); return; }
        if (card == null) return;
        web.evaluateJavascript("(function(){var e=document.getElementById('typeans');return e?e.value:null;})()",
                new android.webkit.ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        String t = null;
                        try {
                            if (v != null && !v.equals("null")) t = new org.json.JSONArray("[" + v + "]").getString(0);
                        } catch (Exception ignored) { }
                        showAnswerTyped(t);
                    }
                });
    }

    private void showAnswerTyped(String typedText) {
        if (card == null || easeBar.getVisibility() == View.VISIBLE) return;
        typed = typedText;
        stopAudio();
        String back = render(card)[1];
        sounds.clear();
        String body = soundButtons(back);
        web.loadDataWithBaseURL(baseUrl, page(body, css, card.ord), "text/html", "utf-8", null);
        List<String> autoplay = new ArrayList<>();
        for (String f : sounds) if (!frontSounds.contains(f)) autoplay.add(f);
        if (Settings.autoplay) playList(autoplay);

        long now = System.currentTimeMillis();
        long dayStart = Sched.dayStart(now);
        for (int i = 0; i < 4; i++) {
            Sched.State after = Sched.answer(card.st, i + 1, now, dayStart);
            easeBtns[i].setText(BTN_NAMES[i] + "\n" + Sched.label(after, now));
        }
        showBtn.setVisibility(View.GONE);
        easeBar.setVisibility(View.VISIBLE);
    }

    private void answer(int btn) {
        if (card == null) return;
        long now = System.currentTimeMillis();
        Sched.State after = Sched.answer(card.st, btn, now, Sched.dayStart(now));
        int day = Sched.dayKey(now);
        UndoEntry u = new UndoEntry();
        u.card = card; u.day = day; u.label = BTN_NAMES[btn - 1];
        db.beginTransaction();
        try {
            Repo.save(db, card.id, after);
            u.revlogId = Repo.log(db, card, btn, after, now, now - shownAt);
            if (card.st.type == Sched.NEW) Repo.incNewDone(db, did, day);
            u.buried = Repo.burySiblings(db, card, now);
            leech(u, after, btn);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        if (card.st.type == Sched.REVIEW) Settings.incRevDone(this, did, day);
        undo.push(u);
        while (undo.size() > MAX_UNDO) undo.removeLast();
        // custom session: cards still in (re)learning come back later in the session
        if (custom != null && (after.type == Sched.LEARNING || after.type == Sched.RELEARNING) && !u.leechSuspended) {
            custom.add(card.id);
        }
        invalidateOptionsMenu();
        showQuestion();
    }

    /**
     * A review card forgotten leechThreshold times (and every half as many after that) is a leech:
     * tag its note "leech" and, depending on the setting, suspend it.
     */
    private void leech(UndoEntry u, Sched.State after, int btn) {
        if (u.card.st.type != Sched.REVIEW || btn != 1) return;
        int t = Settings.leechThreshold, n = after.lapses;
        if (n < t || (n - t) % Math.max(1, t / 2) != 0) return;
        String before = Repo.tags(db, u.card.nid);
        if (Repo.addTag(db, u.card.nid, "leech")) u.tagsBefore = before;
        if (Settings.leechSuspend) {
            Repo.setSuspended(db, u.card.id, true);
            u.leechSuspended = true;
        }
        final String msg = "Leech: you've forgotten this card " + n + " times."
                + (Settings.leechSuspend ? " It is suspended; find it in the browser under Suspended." : " It is tagged \"leech\".");
        runOnUiThread(new Runnable() {
            @Override public void run() { Toast.makeText(StudyActivity.this, msg, Toast.LENGTH_LONG).show(); }
        });
    }

    /** Puts the last answered card back exactly as it was and shows its question again. */
    private void undoLast() {
        UndoEntry u = undo.poll();
        if (u == null) return;
        db.beginTransaction();
        try {
            Repo.save(db, u.card.id, u.card.st);
            if (u.revlogId > 0) Repo.unlog(db, u.revlogId);
            if (u.card.st.type == Sched.NEW) Repo.decNewDone(db, did, u.day);
            Repo.unbury(db, u.buried);
            if (u.leechSuspended) Repo.setSuspended(db, u.card.id, false);
            if (u.tagsBefore != null) Repo.setTags(db, u.card.nid, u.tagsBefore);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        if (u.card.st.type == Sched.REVIEW) Settings.decRevDone(this, did, u.day);
        forcedCid = u.card.id;
        if (custom != null) custom.removeLastOccurrence(u.card.id);
        invalidateOptionsMenu();
        Toast.makeText(this, "Undid \"" + u.label + "\"", Toast.LENGTH_SHORT).show();
        showQuestion();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (previewCid != 0) return false;
        MenuItem m = menu.add(0, 1, 0, "Undo");
        m.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        m.setEnabled(!undo.isEmpty());
        menu.add(0, 2, 1, "Edit note");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) { undoLast(); return true; }
        if (item.getItemId() == 2 && card != null) {
            startActivityForResult(new android.content.Intent(this, NoteEditorActivity.class).putExtra("nid", card.nid), 7);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ---------- rendering ----------

    private NoteType noteType(long mid) {
        NoteType nt = ntCache.get(mid);
        if (nt != null) return nt;
        nt = new NoteType();
        Cursor c = db.rawQuery("SELECT name, kind, css FROM notetypes WHERE id=?", new String[]{String.valueOf(mid)});
        try {
            if (c.moveToFirst()) { nt.name = c.getString(0); nt.kind = c.getInt(1); nt.css = c.getString(2); }
        } finally { c.close(); }
        c = db.rawQuery("SELECT name FROM fields WHERE ntid=? ORDER BY ord", new String[]{String.valueOf(mid)});
        try { while (c.moveToNext()) nt.fieldNames.add(c.getString(0)); } finally { c.close(); }
        ntCache.put(mid, nt);
        return nt;
    }

    /** {questionHtml, answerHtml} */
    private String[] render(Repo.Card card) {
        long mid = 0;
        String flds = "", tags = "", deck = "";
        Cursor c = db.rawQuery("SELECT n.mid, n.flds, n.tags, (SELECT name FROM decks WHERE id=?) FROM notes n WHERE n.id=?",
                new String[]{String.valueOf(card.did), String.valueOf(card.nid)});
        try {
            if (c.moveToFirst()) {
                mid = c.getLong(0); flds = c.getString(1); tags = c.getString(2);
                deck = c.isNull(3) ? "" : c.getString(3);
            }
        } finally { c.close(); }

        NoteType nt = noteType(mid);
        css = nt.css == null ? "" : nt.css;
        boolean cloze = nt.kind == 1;

        String tname = "", qfmt = "", afmt = "";
        c = db.rawQuery("SELECT name, qfmt, afmt FROM templates WHERE ntid=? ORDER BY (ord=?) DESC, ord LIMIT 1",
                new String[]{String.valueOf(mid), String.valueOf(cloze ? 0 : card.ord)});
        try {
            if (c.moveToFirst()) { tname = c.getString(0); qfmt = c.getString(1); afmt = c.getString(2); }
        } finally { c.close(); }

        Map<String, String> fields = new HashMap<>();
        String[] vals = flds.split("\u001f", -1);
        for (int i = 0; i < nt.fieldNames.size(); i++) fields.put(nt.fieldNames.get(i), i < vals.length ? vals[i] : "");
        fields.put("Tags", tags == null ? "" : tags.trim());
        fields.put("Deck", deck);
        fields.put("Subdeck", deck.contains("::") ? deck.substring(deck.lastIndexOf("::") + 2) : deck);
        fields.put("Card", tname == null ? "" : tname);
        fields.put("Type", nt.name == null ? "" : nt.name);
        fields.put("CardFlag", "");

        if (qfmt == null || qfmt.isEmpty()) {
            return new String[]{"<p>This card's note type is missing. Re-import the deck.</p>", ""};
        }
        String q = TemplateRenderer.render(qfmt, fields, card.ord, false, null, TemplateRenderer.TYPE_INPUT, null);
        String front = TemplateRenderer.render(qfmt, fields, card.ord, false, null, TemplateRenderer.TYPE_HIDE, null);
        String a = TemplateRenderer.render(afmt, fields, card.ord, true, front, TemplateRenderer.TYPE_COMPARE, typed);
        return new String[]{q, a};
    }

    private String soundButtons(String html) {
        Matcher m = SOUND.matcher(html);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            if (m.group(1) != null) sounds.add(m.group(1));
            else sounds.add(TTS + m.group(2).trim() + "\u0001" + BrowserActivity.plain(m.group(3)));
            int idx = sounds.size() - 1;
            m.appendReplacement(sb, Matcher.quoteReplacement(
                    "<a class=\"replay-button\" href=\"#\" onclick=\"ankilite.play(" + idx + ");return false;\">"
                    + "<svg class=\"playImage\" viewBox=\"0 0 64 64\" version=\"1.1\">"
                    + "<circle cx=\"32\" cy=\"32\" r=\"29\"></circle>"
                    + "<path d=\"M56.502,32.301l-37.502,20.101l0.329,-40.804l37.173,20.703Z\"></path></svg></a>"));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String page(String body, String css, int ord) {
        return "<!DOCTYPE html><html class=\"mobile android\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<style>"
                + "html,body{margin:0;padding:0;}"
                + "body{padding:16px 12px 48px;word-wrap:break-word;overflow-wrap:break-word;}"
                + ".card{font-family:sans-serif;font-size:20px;text-align:center;color:#000;background:#fff;}"
                + ".card.night_mode{color:#eee;background:#2f2f31;}"
                + ".night_mode a{color:#8ab4f8;}"
                + ".night_mode .replay-button svg circle{fill:#2f2f31;stroke:#ccc;}"
                + ".night_mode .replay-button svg path{fill:#ccc;}"
                + "img{max-width:100%;height:auto;}"
                + ".cloze{font-weight:bold;color:#1565c0;}"
                + "hr#answer{margin:16px 0;}"
                + "input#typeans{width:90%;font-size:1em;padding:6px;margin-top:10px;box-sizing:border-box;}"
                + "code.typeAnswer{font-family:monospace;font-size:1em;}"
                + ".typeGood{background:#afa;color:#000;}.typeBad{background:#faa;color:#000;}"
                + ".typeMissed{background:#ddd;color:#000;}"
                // Same defaults as Anki's reviewer, so deck CSS that restyles .replay-button svg works
                + ".replay-button{text-decoration:none;display:inline-flex;vertical-align:middle;margin:3px;}"
                + ".replay-button svg{width:40px;height:40px;}"
                + ".replay-button svg circle{fill:#fff;stroke:#414141;}"
                + ".replay-button svg path{fill:#414141;}"
                + "</style><style>" + (css == null ? "" : css) + "</style></head>"
                + "<body class=\"card card" + (ord + 1) + (Settings.night ? " nightMode night_mode" : "") + "\"><div id=\"qa\">" + body + "</div></body></html>";
    }

    // ---------- audio ----------

    private final class Bridge {
        @JavascriptInterface
        public void play(final int idx) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (idx >= 0 && idx < sounds.size()) playList(Collections.singletonList(sounds.get(idx)));
                }
            });
        }

        /** Enter pressed in the type-in box. */
        @JavascriptInterface
        public void typedEnter(final String value) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() { if (previewCid == 0) showAnswerTyped(value); }
            });
        }
    }

    /** item = TTS + "lang_REGION speed=1.2" + \u0001 + text */
    private void speak(String item) {
        if (tts == null) { playNext(); return; }
        if (!ttsReady) { pendingTts = item; return; }
        String[] p = item.substring(TTS.length()).split("\u0001", 2);
        String text = p.length > 1 ? p[1] : "";
        float rate = 1f;
        for (String opt : p[0].split("\\s+")) {
            if (opt.startsWith("speed=")) {
                try { rate = Float.parseFloat(opt.substring(6)); } catch (NumberFormatException ignored) { }
            } else if (opt.matches("[a-zA-Z]{2,3}([_-][a-zA-Z0-9]{2,4})?")) {
                String[] lc = opt.split("[_-]");
                tts.setLanguage(lc.length > 1 ? new java.util.Locale(lc[0], lc[1]) : new java.util.Locale(lc[0]));
            }
        }
        tts.setSpeechRate(rate);
        Bundle params = new Bundle();
        if (text.isEmpty() || tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "ankilite") != TextToSpeech.SUCCESS) {
            playNext();
        }
    }

    private void playList(List<String> files) {
        stopAudio();
        queue.addAll(files);
        playNext();
    }

    private void playNext() {
        String f = queue.poll();
        if (f == null) return;
        if (f.startsWith(TTS)) { speak(f); return; }
        File file = new File(mediaDir, f.replace('/', '_'));
        if (!file.exists()) { playNext(); return; }
        try {
            final MediaPlayer mp = new MediaPlayer();
            player = mp;
            mp.setDataSource(file.getAbsolutePath());
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    m.release();
                    if (player == m) player = null;
                    playNext();
                }
            });
            mp.prepare();
            mp.start();
        } catch (Exception e) {
            if (player != null) { player.release(); player = null; }
            playNext();
        }
    }

    private void stopAudio() {
        queue.clear();
        pendingTts = null;
        if (tts != null && ttsReady) tts.stop();
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            player.release();
            player = null;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req != 7 || card == null) return;
        ntCache.clear();
        if (res == RESULT_OK) forcedCid = card.id;   // edited: show it again with the changes
        if (res == RESULT_OK || res == RESULT_FIRST_USER) showQuestion(); // deleted: next card
    }

    // Volume keys: down = show answer / Good, up = Again (when enabled in Settings)
    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (Settings.volumeKeys && previewCid == 0 && card != null
                && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) {
            if (e.getRepeatCount() == 0) {
                if (easeBar.getVisibility() != View.VISIBLE) showAnswer();
                else answer(code == KeyEvent.KEYCODE_VOLUME_DOWN ? 3 : 1);
            }
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (Settings.volumeKeys && previewCid == 0 && card != null
                && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) return true;
        return super.onKeyUp(code, e);
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopAudio();
        Reminders.updateWidgets(this);
    }

    @Override
    protected void onDestroy() {
        stopAudio();
        if (tts != null) tts.shutdown();
        web.destroy();
        super.onDestroy();
    }
}
