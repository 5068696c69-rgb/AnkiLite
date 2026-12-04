package com.ankilite;

import java.util.Calendar;
import java.util.Locale;

/** Schedulers: SM-2 (Anki's classic) and FSRS-5 (Settings.fsrs). Pure Java, no Android dependencies. */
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
        double stab; // FSRS stability in days, 0 = unknown
        double diff; // FSRS difficulty 1..10

        State copy() {
            State s = new State();
            s.type = type; s.due = due; s.ivl = ivl; s.ease = ease;
            s.step = step; s.lapses = lapses; s.reps = reps; s.stab = stab; s.diff = diff;
            return s;
        }
    }

    /** btn: 1=Again 2=Hard 3=Good 4=Easy */
    static State answer(State s, int btn, long now, long dayStart) {
        return Settings.fsrs ? fsrs(s, btn, now, dayStart) : sm2(s, btn, now, dayStart);
    }

    private static State sm2(State s, int btn, long now, long dayStart) {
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
        r.type = REVIEW; r.step = 0; r.ivl = Math.max(1, Math.min(ivl, Settings.maxIvl)); r.due = dayStart + r.ivl * DAY;
    }

    // ---------------------------------------------------------------- FSRS-5

    /** FSRS-5 default parameters (the open-source FSRS defaults, as used by Anki). */
    private static final double[] W = {0.40255, 1.18385, 3.173, 15.69105, 7.1949, 0.5345, 1.4604, 0.0046, 1.54575,
            0.1192, 1.01925, 1.9395, 0.11, 0.29605, 2.2698, 0.2315, 2.9898, 0.51655, 0.6621};
    private static final double DECAY = -0.5, FACTOR = 19.0 / 81.0;

    /** Probability of recall after t days with stability s. */
    static double retrievability(double t, double s) {
        return Math.pow(1 + FACTOR * t / s, DECAY);
    }

    /** Interval (days) at which recall probability falls to the desired retention. */
    private static int fsrsInterval(double s) {
        double days = s / FACTOR * (Math.pow(Settings.retention, 1 / DECAY) - 1);
        return (int) Math.max(1, Math.min(Settings.maxIvl, Math.round(days)));
    }

    private static double clampD(double d) { return Math.max(1, Math.min(10, d)); }
    private static double initS(int g) { return Math.max(0.1, W[g - 1]); }
    private static double initD(int g) { return clampD(W[4] - Math.exp(W[5] * (g - 1)) + 1); }

    private static double nextD(double d, int g) {
        double dp = d - W[6] * (g - 3) * (10 - d) / 9;          // linear damping
        return clampD(W[7] * initD(4) + (1 - W[7]) * dp);      // mean reversion
    }

    private static double recallS(double d, double s, double r, int g) {
        double hard = g == 2 ? W[15] : 1, easy = g == 4 ? W[16] : 1;
        return s * (1 + Math.exp(W[8]) * (11 - d) * Math.pow(s, -W[9]) * (Math.exp(W[10] * (1 - r)) - 1) * hard * easy);
    }

    private static double forgetS(double d, double s, double r) {
        return Math.min(s, W[11] * Math.pow(d, -W[12]) * (Math.pow(s + 1, W[13]) - 1) * Math.exp(W[14] * (1 - r)));
    }

    /** Same-day (learning step) review. */
    private static double shortS(double s, int g) {
        return Math.max(0.1, s * Math.exp(W[17] * (g - 3 + W[18])));
    }

    /** Days since the last review of a review card, from its interval and due date. */
    private static double elapsed(State s, long dayStart) {
        long untilDue = Math.round((s.due - dayStart) / (double) DAY);
        return Math.max(0, s.ivl - untilDue);
    }

    private static State fsrs(State s, int btn, long now, long dayStart) {
        State r = s.copy();
        r.reps++;
        if (r.ease <= 0) r.ease = 2500;
        final long[] LEARN = Settings.learnSteps;
        if (r.stab <= 0 && s.type != NEW) {
            // card studied before FSRS: estimate a memory state from its SM-2 history
            r.stab = Math.max(0.5, s.ivl);
            r.diff = clampD(5 + (2500 - r.ease) / 300.0);
        }

        if (s.type == NEW || s.type == LEARNING) {
            if (s.type == NEW) { r.stab = initS(btn); r.diff = initD(btn); }
            else { r.stab = shortS(r.stab, btn); r.diff = nextD(r.diff, btn); }
            int step = s.type == NEW ? 0 : Math.min(s.step, LEARN.length - 1);
            switch (btn) {
                case 1: r.type = LEARNING; r.step = 0; r.due = now + LEARN[0]; break;
                case 2:
                    r.type = LEARNING; r.step = step;
                    r.due = now + (step == 0 && LEARN.length > 1 ? (LEARN[0] + LEARN[1]) / 2 : LEARN[step]);
                    break;
                case 3:
                    if (step + 1 >= LEARN.length) graduate(r, fsrsInterval(r.stab), dayStart);
                    else { r.type = LEARNING; r.step = step + 1; r.due = now + LEARN[step + 1]; }
                    break;
                default:
                    graduate(r, fsrsInterval(r.stab), dayStart);
            }
        } else if (s.type == RELEARNING) {
            r.stab = shortS(r.stab, btn);
            r.diff = nextD(r.diff, btn);
            if (btn <= 2) r.due = now + Settings.relearn;
            else graduate(r, fsrsInterval(r.stab), dayStart);
        } else { // REVIEW
            double t = elapsed(s, dayStart);
            double ret = retrievability(t, r.stab);
            if (btn == 1) {
                r.lapses++;
                r.stab = forgetS(r.diff, r.stab, ret);
                r.diff = nextD(r.diff, 1);
                r.type = RELEARNING; r.step = 0; r.ivl = 1;
                r.due = now + Settings.relearn;
                return r;
            }
            // intervals for Hard, Good and Easy, kept in order (Hard <= Good < Easy)
            int[] ivl = new int[5];
            for (int g = 2; g <= 4; g++) ivl[g] = fsrsInterval(recallS(r.diff, r.stab, ret, g));
            ivl[2] = Math.min(ivl[2], ivl[3]);
            ivl[3] = Math.max(ivl[3], ivl[2] + 1);
            ivl[4] = Math.max(ivl[4], ivl[3] + 1);
            r.stab = recallS(r.diff, r.stab, ret, btn);
            r.diff = nextD(r.diff, btn);
            r.ivl = Math.max(1, Math.min(ivl[btn], Settings.maxIvl));
            r.due = dayStart + r.ivl * DAY;
        }
        return r;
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
