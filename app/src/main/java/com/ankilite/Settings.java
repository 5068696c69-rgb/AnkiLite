package com.ankilite;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** All user settings, read from SharedPreferences "settings". Call load() before using the fields. */
final class Settings {
    // keys
    static final String NEW_PER_DAY = "newPerDay", REV_PER_DAY = "revPerDay",
            LEARN_STEPS = "learnSteps", GRAD_IVL = "gradIvl", EASY_IVL = "easyIvl",
            RELEARN_MIN = "relearnMin", MAX_IVL = "maxIvl", NEW_ORDER = "newOrder",
            DAY_START = "dayStartHour", LEARN_AHEAD = "learnAheadMin",
            NIGHT = "nightMode", TEXT_ZOOM = "textZoom", AUTOPLAY = "autoplay", SCREEN_ON = "keepScreenOn",
            CATALOG = "catalogUrl", BURY_NEW = "buryNew", BURY_REVIEW = "buryReview",
            LEECH_THRESHOLD = "leechThreshold", LEECH_ACTION = "leechAction",
            SCHEDULER = "scheduler", RETENTION = "retention", SWIPE = "swipe", VOLUME_KEYS = "volumeKeys",
            REMINDER = "reminder", REMINDER_HOUR = "reminderHour";

    static final String DEFAULT_STEPS = "1 10";
    /** The deck list shipped with the app; anyone can host their own (see README). */
    static final String DEFAULT_CATALOG =
            "https://raw.githubusercontent.com/5068696c69-rgb/AnkiLite/main/catalog/decks.json";

    // values
    static int newPerDay, revPerDay, gradIvl, easyIvl, maxIvl, dayStartHour, learnAheadMin, textZoom;
    static long[] learnSteps;
    static long relearn;
    static boolean randomNew, night, autoplay, keepScreenOn;
    static String catalogUrl;
    static boolean buryNew, buryReview, fsrs, leechSuspend;
    static int leechThreshold;
    static double retention; // FSRS desired retention, 0.70–0.99
    static boolean swipe, volumeKeys, reminder;
    static int reminderHour;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** Settings that a deck can override (Deck options); the rest are app-wide. */
    static final String[] PER_DECK = {NEW_PER_DAY, REV_PER_DAY, LEARN_STEPS, GRAD_IVL, EASY_IVL, RELEARN_MIN, MAX_IVL,
            NEW_ORDER, RETENTION, BURY_NEW, BURY_REVIEW, LEECH_THRESHOLD, LEECH_ACTION};

    /** Preference key of a deck's own value for a setting. */
    static String deckKey(long did, String key) { return "d" + did + "." + key; }

    static boolean hasDeckOptions(Context c, long did) {
        SharedPreferences p = prefs(c);
        for (String k : PER_DECK) if (p.contains(deckKey(did, k))) return true;
        return false;
    }

    static void clearDeckOptions(Context c, long did) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : PER_DECK) e.remove(deckKey(did, k));
        e.apply();
    }

    // a deck's own value if it has one, else the app-wide value
    private static int i(SharedPreferences p, long did, String k, int def) {
        return did != 0 && p.contains(deckKey(did, k)) ? p.getInt(deckKey(did, k), def) : p.getInt(k, def);
    }
    private static boolean b(SharedPreferences p, long did, String k, boolean def) {
        return did != 0 && p.contains(deckKey(did, k)) ? p.getBoolean(deckKey(did, k), def) : p.getBoolean(k, def);
    }
    private static String s(SharedPreferences p, long did, String k, String def) {
        return did != 0 && p.contains(deckKey(did, k)) ? p.getString(deckKey(did, k), def) : p.getString(k, def);
    }

    static void load(Context c) {
        load(c, 0);
    }

    /** Loads the settings as they apply to one deck (did = 0: app-wide values only). */
    static void load(Context c, long did) {
        SharedPreferences p = prefs(c);
        newPerDay = i(p, did, NEW_PER_DAY, 20);
        revPerDay = i(p, did, REV_PER_DAY, 200);
        learnSteps = parseSteps(s(p, did, LEARN_STEPS, DEFAULT_STEPS));
        gradIvl = i(p, did, GRAD_IVL, 1);
        easyIvl = i(p, did, EASY_IVL, 4);
        relearn = i(p, did, RELEARN_MIN, 10) * Sched.MIN;
        maxIvl = i(p, did, MAX_IVL, 36500);
        randomNew = i(p, did, NEW_ORDER, 0) == 1;
        dayStartHour = p.getInt(DAY_START, 4);
        learnAheadMin = p.getInt(LEARN_AHEAD, 20);
        night = p.getBoolean(NIGHT, false);
        textZoom = p.getInt(TEXT_ZOOM, 100);
        autoplay = p.getBoolean(AUTOPLAY, true);
        keepScreenOn = p.getBoolean(SCREEN_ON, false);
        catalogUrl = p.getString(CATALOG, DEFAULT_CATALOG);
        buryNew = b(p, did, BURY_NEW, true);
        buryReview = b(p, did, BURY_REVIEW, true);
        leechThreshold = i(p, did, LEECH_THRESHOLD, 8);
        leechSuspend = i(p, did, LEECH_ACTION, 0) == 0;
        fsrs = p.getInt(SCHEDULER, 0) == 1;
        swipe = p.getBoolean(SWIPE, true);
        volumeKeys = p.getBoolean(VOLUME_KEYS, false);
        reminder = p.getBoolean(REMINDER, false);
        reminderHour = p.getInt(REMINDER_HOUR, 18);
        retention = Math.max(70, Math.min(99, i(p, did, RETENTION, 90))) / 100.0;
    }

    /** "1 10 1h 1d" -> minutes, hours or days; returns null if nothing valid. */
    static long[] parseSteps(String s) {
        List<Long> out = new ArrayList<>();
        for (String t : s.trim().toLowerCase().split("[\\s,]+")) {
            if (t.isEmpty()) continue;
            long unit = Sched.MIN;
            char last = t.charAt(t.length() - 1);
            if (last == 'm' || last == 'h' || last == 'd' || last == 's') {
                unit = last == 's' ? 1000L : last == 'h' ? Sched.HOUR : last == 'd' ? Sched.DAY : Sched.MIN;
                t = t.substring(0, t.length() - 1);
            }
            try {
                double v = Double.parseDouble(t);
                if (v > 0) out.add(Math.max(1000L, Math.round(v * unit)));
            } catch (NumberFormatException ignored) { }
        }
        if (out.isEmpty()) return parseSteps(DEFAULT_STEPS);
        long[] a = new long[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    static boolean validSteps(String s) {
        for (String t : s.trim().toLowerCase().split("[\\s,]+")) {
            if (t.isEmpty()) continue;
            if (!t.matches("\\d+(\\.\\d+)?[smhd]?")) return false;
        }
        return !s.trim().isEmpty();
    }

    // ---------- reviews done today (per deck), for the review limit ----------

    static int revDoneToday(Context c, long did, int day) {
        SharedPreferences p = prefs(c);
        return p.getInt("revday_" + did, -1) == day ? p.getInt("revn_" + did, 0) : 0;
    }

    static void decRevDone(Context c, long did, int day) {
        int n = revDoneToday(c, did, day);
        if (n > 0) prefs(c).edit().putInt("revn_" + did, n - 1).apply();
    }

    static void incRevDone(Context c, long did, int day) {
        int n = revDoneToday(c, did, day) + 1;
        prefs(c).edit().putInt("revday_" + did, day).putInt("revn_" + did, n).apply();
    }
}
