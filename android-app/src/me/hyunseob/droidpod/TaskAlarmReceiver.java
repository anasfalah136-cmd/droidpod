package me.hyunseob.droidpod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Handles scheduled task alarms and the notification "Done" action. Non-exported. */
public class TaskAlarmReceiver extends BroadcastReceiver {
    static final String ACTION_ALARM = "me.hyunseob.droidpod.ACTION_TASK_ALARM";
    static final String ACTION_DONE = "me.hyunseob.droidpod.ACTION_TASK_DONE";
    static final String EXTRA_TASK_ID = "task_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (ACTION_ALARM.equals(action)) {
            TaskScheduler.checkDue(context);
        } else if (ACTION_DONE.equals(action)) {
            String id = intent.getStringExtra(EXTRA_TASK_ID);
            if (id != null && !id.isEmpty()) {
                try {
                    TaskStore.check(context, id, true);
                } catch (Exception ignored) {
                }
                TaskScheduler.cancelNotification(context, id);
                TaskScheduler.reschedule(context);
            }
        }
    }
}
