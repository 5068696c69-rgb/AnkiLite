package com.ankilite;

import java.util.Calendar;
import java.util.Locale;

/** SM-2 style scheduler (like Anki's classic scheduler). Pure Java, no Android dependencies. */
final class Sched {
    static final long MIN = 60_000L;
    static final long HOUR = 60 * MIN;
    static final long DAY = 24 * HOUR;
    // learning steps, intervals and day start come from Settings (call Settings.load first)
    private static long cutoff() { return Settings.dayStartHour * HOUR; }

    // card types
    static final int NEW = 0, LEARNING = 1, REVIEW = 2, RELEARNING = 3;

    static final class State {
        int type;
        long due;   // epoch ms
        int ivl;    // days
        int ease = 2500; // permille
        int step;
        int lapses;
        int reps;

        State copy() {
            State s = new State();
            s.type = type; s.due = due; s.ivl = ivl; s.ease = ease;
            s.step = step; s.lapses = lapses; s.reps = reps;
            return s;
        }
    }

    /** btn: 1=Again 2=Hard 3=Good 4=Easy */
    static State answer(State s, int btn, long now, long dayStart) {
        State r = s.copy();
        r.reps++;
        if (r.ease <= 0) r.ease = 2500;
        final long[] LEARN = Settings.learnSteps;
        final long RELEARN = Settings.relearn;
        if (s.type == NEW || s.type == LEARNING) {
            int step = s.type == NEW ? 0 : Math.min(s.step, LEARN.length - 1);
            switch (btn) {
                case 1:
                    r.type = LEARNING; r.step = 0; r.due = now + LEARN[0];
                    break;
                case 2:
                    r.type = LEARNING; r.step = step;
                    r.due = now + (step == 0 && LEARN.length > 1 ? (LEARN[0] + LEARN[1]) / 2 : LEARN[step]);
                    break;
                case 3:
                    if (step + 1 >= LEARN.length) graduate(r, Settings.gradIvl, dayStart);
                    else { r.type = LEARNING; r.step = step + 1; r.due = now + LEARN[step + 1]; }
                    break;
                default:
                    graduate(r, Settings.easyIvl, dayStart);
            }
        } else if (s.type == RELEARNING) {
            if (btn <= 2) {
                r.due = now + RELEARN;
            } else {
                r.type = REVIEW; r.step = 0;
                r.ivl = Math.min(Settings.maxIvl, Math.max(1, s.ivl) + (btn == 4 ? 1 : 0));
                r.due = dayStart + r.ivl * DAY;
            }
        } else { // REVIEW
            int ivl = Math.max(1, s.ivl);
            int ease = r.ease;
            switch (btn) {
                case 1:
                    r.lapses++;
                    r.ease = Math.max(1300, ease - 200);
                    r.type = RELEARNING; r.step = 0; r.ivl = 1;
                    r.due = now + RELEARN;
                    return r;
                case 2:
                    r.ivl = Math.max(ivl + 1, (int) Math.round(ivl * 1.2));
                    r.ease = Math.max(1300, ease - 150);
                    break;
                case 3:
                    r.ivl = Math.max(ivl + 1, (int) Math.round(ivl * ease / 1000.0));
                    break;
                default:
                    int good = Math.max(ivl + 1, (int) Math.round(ivl * ease / 1000.0));
                    r.ivl = Math.max(good + 1, (int) Math.round(ivl * ease / 1000.0 * 1.3));
                    r.ease = ease + 150;
            }
            r.ivl = Math.max(1, Math.min(r.ivl, Settings.maxIvl));
            r.due = dayStart + r.ivl * DAY;
        }
        return r;
    }

    private static void graduate(State r, int ivl, long dayStart) {
        r.type = REVIEW; r.step = 0; r.ivl = Math.min(ivl, Settings.maxIvl); r.due = dayStart + ivl * DAY;
    }

    static String label(State after, long now) {
        if (after.type == LEARNING || after.type == RELEARNING) {
            long m = Math.max(1, Math.round((after.due - now) / (double) MIN));
            if (m < 60) return m + "m";
            if (m < 24 * 60) return Math.round(m / 60.0) + "h";
            return Math.round(m / (24 * 60.0)) + "d";
        }
        int d = after.ivl;
        if (d < 30) return d + "d";
        if (d < 365) return String.format(Locale.US, "%.1fmo", d / 30.0);
        return String.format(Locale.US, "%.1fy", d / 365.0);
    }

    /** Start of the current study day (the "next day starts at" hour, local time), epoch ms. */
    static long dayStart(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now - cutoff());
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis() + cutoff();
    }

    static int dayKey(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now - cutoff());
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR);
    }
}
