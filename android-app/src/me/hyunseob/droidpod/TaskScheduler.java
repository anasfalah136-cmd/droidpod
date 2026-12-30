package me.hyunseob.droidpod;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;
import java.util.List;

/** Schedules AlarmManager wakeups and posts high-priority notifications when scheduled tasks are due. */
final class TaskScheduler {
    private static final String TAG = "DroidPod";
    static final String CHANNEL_ID = "droidpod_tasks";
    private static final int ALARM_REQ = 4100;
    private static final int NOTIF_BASE = 42000;

    private TaskScheduler() {}

    static void createChannel(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, ctx.getString(R.string.channel_tasks_name), NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription(ctx.getString(R.string.channel_tasks_desc));
        nm.createNotificationChannel(ch);
    }

    static void tickIfDue(Context ctx) {
        if (ctx == null) return;
        if (System.currentTimeMillis() < TaskStore.peekNextDueAtMs()) return;
        checkDue(ctx);
    }

    static void checkDue(Context ctx) {
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        List<TaskItem> fired = TaskStore.fireDueTasks(ctx, now);
        for (TaskItem item : fired) {
            postNotification(ctx, item);
        }
        if (!fired.isEmpty()) reschedule(ctx);
    }

    static void reschedule(Context ctx) {
        if (ctx == null) return;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = alarmIntent(ctx);
            long nextAt = TaskStore.earliestNextTriggerMs(ctx);
            if (nextAt <= 0L) {
                am.cancel(pi);
                return;
            }
            long at = Math.max(nextAt, System.currentTimeMillis() + 250L);
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                return;
            }
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } catch (SecurityException se) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Exception e) {
            Log.w(TAG, "TaskScheduler reschedule failed: " + e.getClass().getSimpleName());
        }
    }

    static void postNotification(Context ctx, TaskItem item) {
        if (ctx == null || item == null) return;
        createChannel(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        String title = item.title.isEmpty() ? ctx.getString(R.string.app_name) : item.title;
        String body = item.message.isEmpty() ? title : item.message;

        Intent open = new Intent(ctx, MainActivity.class);
        open.putExtra(MainActivity.EXTRA_OPEN_TASKS, true);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int reqBase = ALARM_REQ + 1 + notificationOffset(item.id) * 2;
        PendingIntent contentPi = PendingIntent.getActivity(ctx, reqBase,
                open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent done = new Intent(ctx, TaskAlarmReceiver.class)
                .setAction(TaskAlarmReceiver.ACTION_DONE)
                .putExtra(TaskAlarmReceiver.EXTRA_TASK_ID, item.id);
        PendingIntent donePi = PendingIntent.getBroadcast(ctx, reqBase + 1,
                done, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL_ID)
                : new Notification.Builder(ctx);
        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(Notification.PRIORITY_HIGH);
        }
        Notification notif = b.setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setSmallIcon(R.drawable.ic_stat_droidpod)
                .setContentIntent(contentPi)
                .addAction(new Notification.Action.Builder(null, ctx.getString(R.string.tasks_action_done), donePi).build())
                .setAutoCancel(true)
                .build();
        nm.notify(notificationId(item.id), notif);
    }

    static void cancelNotification(Context ctx, String id) {
        if (ctx == null || id == null || id.isEmpty()) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(notificationId(id));
    }

    private static PendingIntent alarmIntent(Context ctx) {
        Intent i = new Intent(ctx, TaskAlarmReceiver.class).setAction(TaskAlarmReceiver.ACTION_ALARM);
        return PendingIntent.getBroadcast(ctx, ALARM_REQ, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static int notificationOffset(String id) {
        return Math.floorMod(id.hashCode(), 10000);
    }

    static int notificationId(String id) {
        return NOTIF_BASE + notificationOffset(id);
    }
}
