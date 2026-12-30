package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.SystemClock;
import java.time.ZoneId;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * Tests the Task Scheduler, checklist engine, notification triggers,
 * DeviceInfo telemetry, DeviceControl settings/volume actions, and expanded apps/notifications.
 */
@RunWith(RobolectricTestRunner.class)
public class TaskSchedulerAndPowerTest {
    private Context ctx;
    private RpcDispatcher rpc;

    @Before
    public void setUp() {
        TestApp.reset();
        TestApp.allow(true, true, true, true);
        ctx = TestApp.app();
        rpc = new RpcDispatcher(ctx);
        TaskStore.clearForTest(ctx);
    }

    private JSONObject dispatch(String action, JSONObject params) {
        return rpc.dispatch(action, params, SystemClock.uptimeMillis() + 5000L, "test-client", 30000L);
    }

    @Test
    public void taskScheduleCalculations() throws Exception {
        ZoneId utc = ZoneId.of("UTC");
        long t1 = TaskSchedule.parseTriggerAt("2026-06-15T12:00:00Z", utc);
        assertTrue(t1 > 0L);

        long t2 = TaskSchedule.parseTriggerAt(1781438400000L, utc);
        assertEquals(1781438400000L, t2);

        assertEquals(1, TaskSchedule.parseDayOfWeek("mon").intValue());
        assertEquals(7, TaskSchedule.parseDayOfWeek("Sunday").intValue());
        assertEquals(3, TaskSchedule.parseDayOfWeek(3).intValue());

        assertEquals(TaskItem.UNIT_MINUTES, TaskSchedule.normalizeIntervalUnit("min"));
        assertEquals(TaskItem.UNIT_HOURS, TaskSchedule.normalizeIntervalUnit("hours"));
        assertEquals(TaskItem.UNIT_DAYS, TaskSchedule.normalizeIntervalUnit("d"));

        assertEquals(TaskItem.SEASON_SPRING, TaskSchedule.normalizeSeason("spring"));
        assertEquals(TaskItem.SEASON_AUTUMN, TaskSchedule.normalizeSeason("fall"));

        String currentSeason = TaskSchedule.currentSeason(System.currentTimeMillis(), utc);
        assertNotNull(currentSeason);
        assertFalse(currentSeason.isEmpty());

        TaskItem item = new TaskItem();
        item.kind = TaskItem.KIND_TIMED;
        item.scheduleMode = TaskItem.MODE_INTERVAL;
        item.intervalValue = 15;
        item.intervalUnit = TaskItem.UNIT_MINUTES;
        item.enabled = true;

        long now = 1000000L;
        long next = TaskSchedule.computeNextTrigger(item, now, utc, false);
        assertEquals(now + 15 * 60 * 1000L, next);

        TaskSchedule.advanceAfterTrigger(item, next, utc);
        assertEquals(next, item.lastTriggeredAt);
        assertEquals(1, item.triggerCount);
        assertEquals(next + 15 * 60 * 1000L, item.nextTriggerAt);

        TaskItem onceItem = new TaskItem();
        onceItem.kind = TaskItem.KIND_TIMED;
        onceItem.scheduleMode = TaskItem.MODE_ONCE;
        onceItem.triggerAt = now + 5000L;
        onceItem.enabled = true;
        TaskSchedule.advanceAfterTrigger(onceItem, now + 5000L, utc);
        assertFalse(onceItem.enabled);
        assertEquals(0L, onceItem.nextTriggerAt);
    }

    @Test
    public void taskStoreCrudAndRpcDispatch() throws Exception {
        // 1. Create a checklist task
        JSONObject createChecklist = new JSONObject()
                .put("action", "create")
                .put("title", "Buy Groceries")
                .put("message", "Milk, Bread, Apples");
        JSONObject r1 = dispatch("tasks", createChecklist);
        assertEquals("sent", r1.getString("outcome"));
        JSONObject t1 = r1.getJSONObject("task");
        String id1 = t1.getString("id");
        assertTrue(id1.startsWith("t_"));
        assertEquals("Buy Groceries", t1.getString("title"));
        assertEquals("checklist", t1.getString("kind"));
        assertFalse(t1.getBoolean("checked"));

        // 2. Create a timed task with interval
        JSONObject createTimed = new JSONObject()
                .put("action", "create")
                .put("title", "Drink Water")
                .put("schedule_mode", "interval")
                .put("interval_value", 30)
                .put("interval_unit", "minutes");
        JSONObject r2 = dispatch("tasks", createTimed);
        assertEquals("sent", r2.getString("outcome"));
        JSONObject t2 = r2.getJSONObject("task");
        String id2 = t2.getString("id");
        assertEquals("timed", t2.getString("kind"));
        assertEquals("interval", t2.getString("schedule_mode"));
        assertTrue(t2.getLong("next_trigger_at") > System.currentTimeMillis());

        // 3. List tasks
        JSONObject listAll = dispatch("tasks", new JSONObject().put("action", "list"));
        assertEquals(2, listAll.getInt("count"));
        JSONArray tasksArr = listAll.getJSONArray("tasks");
        assertEquals(2, tasksArr.length());

        // Filter list by kind
        JSONObject listChecklist = dispatch("tasks", new JSONObject().put("action", "list").put("kind", "checklist"));
        assertEquals(1, listChecklist.getInt("count"));
        assertEquals(id1, listChecklist.getJSONArray("tasks").getJSONObject(0).getString("id"));

        // 4. Get by id
        JSONObject get1 = dispatch("tasks", new JSONObject().put("action", "get").put("id", id1));
        assertEquals("Buy Groceries", get1.getJSONObject("task").getString("title"));

        // 5. Check item
        JSONObject check1 = dispatch("tasks", new JSONObject().put("action", "check").put("id", id1).put("checked", true));
        assertEquals("sent", check1.getString("outcome"));
        assertTrue(check1.getJSONObject("task").getBoolean("checked"));

        // 6. Update item
        JSONObject update1 = dispatch("tasks", new JSONObject().put("action", "update").put("id", id1).put("title", "Buy Organic Groceries"));
        assertEquals("sent", update1.getString("outcome"));
        assertEquals("Buy Organic Groceries", update1.getJSONObject("task").getString("title"));

        // 7. Delete item
        JSONObject del1 = dispatch("tasks", new JSONObject().put("action", "delete").put("id", id1));
        assertEquals("sent", del1.getString("outcome"));
        assertTrue(del1.getBoolean("deleted"));

        // Verify deleted
        JSONObject getDeleted = dispatch("tasks", new JSONObject().put("action", "get").put("id", id1));
        assertEquals("not_sent", getDeleted.getString("outcome"));
        assertEquals("scheduler_task_not_found", getDeleted.getString("error_code"));
    }

    @Test
    public void schedulerAlarmAndNotificationFlow() throws Exception {
        TaskScheduler.createChannel(ctx);

        long now = System.currentTimeMillis();
        JSONObject createDue = new JSONObject()
                .put("action", "create")
                .put("title", "Medication Reminder")
                .put("message", "Take evening vitamins")
                .put("schedule_mode", "once")
                .put("trigger_at", now + 100L);
        JSONObject res = dispatch("tasks", createDue);
        String taskId = res.getJSONObject("task").getString("id");

        Thread.sleep(150L);

        // Fire due tasks
        TaskScheduler.checkDue(ctx);

        // Verify notification posted
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        var shadowNm = shadowOf(nm);
        int notifId = TaskScheduler.notificationId(taskId);
        var notif = shadowNm.getNotification(notifId);
        assertNotNull(notif);

        // Simulate user clicking "Done" action broadcast
        Intent doneIntent = new Intent(ctx, TaskAlarmReceiver.class)
                .setAction(TaskAlarmReceiver.ACTION_DONE)
                .putExtra(TaskAlarmReceiver.EXTRA_TASK_ID, taskId);
        new TaskAlarmReceiver().onReceive(ctx, doneIntent);

        // Task should now be checked
        TaskItem item = TaskStore.find(ctx, taskId);
        assertNotNull(item);
        assertTrue(item.checked);
    }

    @Test
    public void deviceInfoAndDeviceControl() throws Exception {
        JSONObject info = dispatch("device_info", new JSONObject());
        assertFalse(info.has("error_code"));
        assertTrue(info.has("battery"));
        assertTrue(info.has("audio"));
        assertTrue(info.has("display"));
        assertTrue(info.has("storage"));
        assertTrue(info.has("memory"));
        assertTrue(info.has("network"));
        assertTrue(info.has("power"));
        assertTrue(info.has("time"));
        assertTrue(info.has("system"));

        JSONObject time = info.getJSONObject("time");
        assertTrue(time.has("now_ms"));
        assertTrue(time.has("season"));

        // Test volume control
        JSONObject vol = dispatch("device_control", new JSONObject()
                .put("action", "set_volume")
                .put("stream", "music")
                .put("percent", 50));
        assertEquals("sent", vol.getString("outcome"));
        assertEquals("music", vol.getString("stream"));

        // Test ringer mode
        JSONObject ringer = dispatch("device_control", new JSONObject()
                .put("action", "set_ringer_mode")
                .put("mode", "normal"));
        assertEquals("sent", ringer.getString("outcome"));

        // Test mute/unmute
        JSONObject mute = dispatch("device_control", new JSONObject()
                .put("action", "mute")
                .put("stream", "music"));
        assertEquals("sent", mute.getString("outcome"));
        assertTrue(mute.getBoolean("muted"));

        JSONObject unmute = dispatch("device_control", new JSONObject()
                .put("action", "unmute")
                .put("stream", "music"));
        assertEquals("sent", unmute.getString("outcome"));
        assertFalse(unmute.getBoolean("muted"));

        // Test open settings
        JSONObject settings = dispatch("device_control", new JSONObject()
                .put("action", "open_settings")
                .put("panel", "display"));
        assertEquals("sent", settings.getString("outcome"));
    }

    @Test
    public void expandedAppsAndNotifications() throws Exception {
        // Expanded list_apps
        JSONObject apps = dispatch("list_apps", new JSONObject().put("all", true));
        assertFalse(apps.has("error_code"));
        assertTrue(apps.has("apps"));
        assertTrue(apps.getInt("count") >= 0);

        // Dismiss notification with all:true
        JSONObject dismissAll = dispatch("dismiss_notification", new JSONObject().put("all", true));
        assertEquals("sent", dismissAll.getString("outcome"));
        assertTrue(dismissAll.has("dismissed_count"));
    }
}
