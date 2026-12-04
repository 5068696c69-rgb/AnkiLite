package com.ankilite;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;
import android.widget.RemoteViews;

import java.util.Calendar;

/** Daily study reminder (notification) and the home-screen widget, which share the "cards due" count. */
final class Reminders {
    private static final String CHANNEL = "reminders";
    private static final int FLAG_IMMUTABLE = 0x04000000; // PendingIntent.FLAG_IMMUTABLE (Android 6+)

    /** {reviews and learning cards due today, new cards available} across all decks (ignores daily limits). */
    static int[] due(Context ctx) {
        Settings.load(ctx);
        SQLiteDatabase db = Db.get(ctx).getReadableDatabase();
        long dayEnd = Sched.dayStart(System.currentTimeMillis()) + Sched.DAY;
        String active = Repo.active();
        int due = Repo.count(db, "SELECT count(*) FROM cards WHERE " + active + " AND type IN (1,2,3) AND due<" + dayEnd);
        int fresh = Repo.count(db, "SELECT count(*) FROM cards WHERE " + active + " AND type=0");
        return new int[]{due, fresh};
    }

    private static int flags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? FLAG_IMMUTABLE : 0);
    }

    private static PendingIntent openApp(Context ctx) {
        Intent i = new Intent(ctx, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(ctx, 0, i, flags());
    }

    /** Sets (or cancels) the daily alarm from the settings. Call after changing them and after boot. */
    static void schedule(Context ctx) {
        Settings.load(ctx);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 1,
                new Intent(ctx, Receiver.class).setAction("com.ankilite.REMIND"), flags());
        if (am == null) return;
        am.cancel(pi);
        if (!Settings.reminder) return;
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, Settings.reminderHour);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_YEAR, 1);
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, c.getTimeInMillis(), AlarmManager.INTERVAL_DAY, pi);
    }

    static void notifyIfDue(Context ctx) {
        int[] d = due(ctx);
        if (d[0] == 0 && d[1] == 0) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Study reminders", NotificationManager.IMPORTANCE_DEFAULT));
            b = new Notification.Builder(ctx, CHANNEL);
        } else {
            b = new Notification.Builder(ctx);
        }
        String text = d[0] > 0 ? d[0] + (d[0] == 1 ? " card is" : " cards are") + " due today." : "New cards are waiting.";
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Time to study")
                .setContentText(text)
                .setContentIntent(openApp(ctx))
                .setAutoCancel(true);
        nm.notify(1, b.build());
    }

    /** Refreshes every AnkiLite widget on the home screen. */
    static void updateWidgets(Context ctx) {
        AppWidgetManager wm = AppWidgetManager.getInstance(ctx);
        ComponentName cn = new ComponentName(ctx, Widget.class);
        if (wm == null || wm.getAppWidgetIds(cn).length == 0) return;
        int[] d = due(ctx);
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget);
        v.setTextViewText(R.id.widget_count, String.valueOf(d[0]));
        v.setTextViewText(R.id.widget_label, d[0] == 0 && d[1] > 0 ? "due · new waiting" : "due today");
        v.setOnClickPendingIntent(R.id.widget_root, openApp(ctx));
        wm.updateAppWidget(cn, v);
    }

    /** Alarm and boot events. */
    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
                schedule(ctx);
                updateWidgets(ctx);
            } else {
                notifyIfDue(ctx);
                updateWidgets(ctx);
            }
        }
    }

    /** Home-screen widget: cards due today; tap to open AnkiLite. */
    public static class Widget extends AppWidgetProvider {
        @Override
        public void onUpdate(Context ctx, AppWidgetManager wm, int[] ids) {
            updateWidgets(ctx);
        }
    }
}
