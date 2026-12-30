package me.hyunseob.droidpod;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Persistent atomic storage and CRUD index for DroidPod scheduled tasks and checklists. */
final class TaskStore {
    private static final String FILE_NAME = "tasks.json";
    private static final String TEMP_NAME = "tasks.json.tmp";
    private static final int MAX_TASKS = 500;

    private static final Object LOCK = new Object();
    private static boolean loaded;
    private static final List<TaskItem> items = new ArrayList<>();
    private static volatile long nextDueAtMs = Long.MAX_VALUE;

    private TaskStore() {}

    static long peekNextDueAtMs() {
        return nextDueAtMs;
    }

    static void clearForTest(Context ctx) {
        synchronized (LOCK) {
            items.clear();
            loaded = false;
            nextDueAtMs = Long.MAX_VALUE;
            if (ctx != null) {
                File f = new File(ctx.getFilesDir(), FILE_NAME);
                if (f.exists()) f.delete();
                File tmp = new File(ctx.getFilesDir(), TEMP_NAME);
                if (tmp.exists()) tmp.delete();
            }
        }
    }

    static List<TaskItem> all(Context ctx) {
        synchronized (LOCK) {
            ensureLoaded(ctx);
            List<TaskItem> copy = new ArrayList<>(items.size());
            for (TaskItem t : items) copy.add(t.copy());
            return copy;
        }
    }

    /** Returns [total, activeScheduled, activeChecklist, completed]. */
    static int[] summaryCounts(Context ctx) {
        synchronized (LOCK) {
            ensureLoaded(ctx);
            int total = items.size();
            int scheduled = 0;
            int checklist = 0;
            int done = 0;
            for (TaskItem t : items) {
                if (t.checked) {
                    done++;
                } else if (TaskItem.KIND_TIMED.equals(t.kind) && t.enabled && t.nextTriggerAt > 0L) {
                    scheduled++;
                } else if (TaskItem.KIND_CHECKLIST.equals(t.kind)) {
                    checklist++;
                }
            }
            return new int[] {total, scheduled, checklist, done};
        }
    }

    static long earliestNextTriggerMs(Context ctx) {
        synchronized (LOCK) {
            ensureLoaded(ctx);
            return recomputeNextDueLocked();
        }
    }

    static TaskItem find(Context ctx, String id) {
        if (id == null || id.trim().isEmpty()) return null;
        synchronized (LOCK) {
            ensureLoaded(ctx);
            TaskItem t = findLocked(id.trim());
            return t == null ? null : t.copy();
        }
    }

    static TaskItem create(Context ctx, JSONObject params, String caller) throws Exception {
        synchronized (LOCK) {
            ensureLoaded(ctx);
            if (items.size() >= MAX_TASKS) {
                throw BridgeException.notSent("storage_error", "Task limit (" + MAX_TASKS + ") reached.");
            }
            long now = System.currentTimeMillis();
            TaskItem item = TaskItem.createFromParams(params, caller, now, ZoneId.systemDefault());
            items.add(0, item);
            persistLocked(ctx);
            return item.copy();
        }
    }

    static TaskItem update(Context ctx, JSONObject params) throws Exception {
        String id = params.optString("id", "").trim();
        if (id.isEmpty()) throw BridgeException.notSent("invalid_args", "id is required.");
        synchronized (LOCK) {
            ensureLoaded(ctx);
            TaskItem existing = findLocked(id);
            if (existing == null) {
                throw BridgeException.notSent("scheduler_task_not_found", "No task with id \"" + id + "\".");
            }
            TaskItem draft = existing.copy();
            draft.updateFromParams(params, System.currentTimeMillis(), ZoneId.systemDefault());
            int idx = items.indexOf(existing);
            items.set(idx, draft);
            persistLocked(ctx);
            return draft.copy();
        }
    }

    static TaskItem check(Context ctx, String id, boolean checked) throws Exception {
        if (id == null || id.trim().isEmpty()) {
            throw BridgeException.notSent("invalid_args", "id is required.");
        }
        synchronized (LOCK) {
            ensureLoaded(ctx);
            TaskItem t = findLocked(id.trim());
            if (t == null) {
                throw BridgeException.notSent("scheduler_task_not_found", "No task with id \"" + id + "\".");
            }
            long now = System.currentTimeMillis();
            t.checked = checked;
            t.checkedAt = checked ? now : 0L;
            t.updatedAt = now;
            if (!checked && TaskItem.KIND_TIMED.equals(t.kind) && !TaskItem.MODE_NONE.equals(t.scheduleMode)) {
                t.recomputeSchedule(now, ZoneId.systemDefault(), false);
            } else if (checked) {
                t.nextTriggerAt = 0L;
            }
            persistLocked(ctx);
            return t.copy();
        }
    }

    static boolean delete(Context ctx, String id) throws Exception {
        if (id == null || id.trim().isEmpty()) {
            throw BridgeException.notSent("invalid_args", "id is required.");
        }
        synchronized (LOCK) {
            ensureLoaded(ctx);
            TaskItem t = findLocked(id.trim());
            if (t == null) {
                throw BridgeException.notSent("scheduler_task_not_found", "No task with id \"" + id + "\".");
            }
            items.remove(t);
            persistLocked(ctx);
            return true;
        }
    }

    static int deleteCompleted(Context ctx) {
        synchronized (LOCK) {
            ensureLoaded(ctx);
            int removed = 0;
            for (Iterator<TaskItem> it = items.iterator(); it.hasNext(); ) {
                if (it.next().checked) {
                    it.remove();
                    removed++;
                }
            }
            if (removed > 0) persistLocked(ctx);
            return removed;
        }
    }

    static List<TaskItem> fireDueTasks(Context ctx, long nowMs) {
        synchronized (LOCK) {
            ensureLoaded(ctx);
            List<TaskItem> due = new ArrayList<>();
            ZoneId tz = ZoneId.systemDefault();
            for (TaskItem t : items) {
                if (!t.enabled || t.checked || !TaskItem.KIND_TIMED.equals(t.kind)) continue;
                if (t.nextTriggerAt > 0L && t.nextTriggerAt <= nowMs) {
                    due.add(t.copy());
                    TaskSchedule.advanceAfterTrigger(t, nowMs, tz);
                }
            }
            if (!due.isEmpty()) persistLocked(ctx);
            else recomputeNextDueLocked();
            return due;
        }
    }

    static JSONObject rpcDispatch(Context ctx, JSONObject p, String caller) throws Exception {
        String op = p.optString("action", "").trim();
        if (op.isEmpty()) throw BridgeException.notSent("invalid_args", "action is required.");
        switch (op) {
            case "list":
                return rpcList(ctx, p);
            case "get": {
                TaskItem t = find(ctx, p.optString("id", ""));
                if (t == null) {
                    throw BridgeException.failed("scheduler_task_not_found", "Task not found.");
                }
                return new JSONObject().put("task", t.toJson());
            }
            case "create": {
                TaskItem created = create(ctx, p, caller);
                TaskScheduler.reschedule(ctx);
                return new JSONObject().put("outcome", BridgeException.SENT).put("task", created.toJson());
            }
            case "update": {
                TaskItem updated = update(ctx, p);
                TaskScheduler.reschedule(ctx);
                return new JSONObject().put("outcome", BridgeException.SENT).put("task", updated.toJson());
            }
            case "check": {
                boolean c = !p.has("checked") || p.isNull("checked") || p.optBoolean("checked", true);
                String id = p.optString("id", "").trim();
                TaskItem updated = check(ctx, id, c);
                if (c) TaskScheduler.cancelNotification(ctx, id);
                TaskScheduler.reschedule(ctx);
                return new JSONObject().put("outcome", BridgeException.SENT).put("task", updated.toJson());
            }
            case "delete": {
                String id = p.optString("id", "").trim();
                delete(ctx, id);
                TaskScheduler.cancelNotification(ctx, id);
                TaskScheduler.reschedule(ctx);
                return new JSONObject().put("outcome", BridgeException.SENT).put("deleted", true);
            }
            default:
                throw BridgeException.notSent("invalid_args", "Unknown tasks action: " + op);
        }
    }

    private static JSONObject rpcList(Context ctx, JSONObject p) throws JSONException {
        String kindFilter = p.optString("kind", "").trim().toLowerCase(Locale.US);
        String seasonFilter = p.optString("season", "").trim().toLowerCase(Locale.US);
        String query = p.optString("query", "").trim().toLowerCase(Locale.US);
        Boolean checkedFilter = p.has("checked") && !p.isNull("checked") ? p.optBoolean("checked") : null;
        Boolean enabledFilter = p.has("enabled") && !p.isNull("enabled") ? p.optBoolean("enabled") : null;

        JSONArray arr = new JSONArray();
        List<TaskItem> all = all(ctx);
        for (TaskItem t : all) {
            if (!kindFilter.isEmpty() && !kindFilter.equals(t.kind)) continue;
            if (!seasonFilter.isEmpty() && !seasonFilter.equals(t.season)) continue;
            if (checkedFilter != null && t.checked != checkedFilter) continue;
            if (enabledFilter != null && t.enabled != enabledFilter) continue;
            if (!query.isEmpty()) {
                if (!t.title.toLowerCase(Locale.US).contains(query)
                        && !t.message.toLowerCase(Locale.US).contains(query)
                        && !t.id.toLowerCase(Locale.US).contains(query)) {
                    continue;
                }
            }
            arr.put(t.toJson());
        }
        return new JSONObject().put("count", arr.length()).put("tasks", arr);
    }

    private static TaskItem findLocked(String id) {
        for (TaskItem t : items) {
            if (t.id.equals(id)) return t;
        }
        return null;
    }

    private static long recomputeNextDueLocked() {
        long min = Long.MAX_VALUE;
        for (TaskItem t : items) {
            if (t.enabled && !t.checked && TaskItem.KIND_TIMED.equals(t.kind) && t.nextTriggerAt > 0L) {
                if (t.nextTriggerAt < min) min = t.nextTriggerAt;
            }
        }
        nextDueAtMs = min;
        return min == Long.MAX_VALUE ? 0L : min;
    }

    private static void ensureLoaded(Context ctx) {
        if (loaded) return;
        loaded = true;
        items.clear();
        if (ctx == null) {
            recomputeNextDueLocked();
            return;
        }
        File file = new File(ctx.getFilesDir(), FILE_NAME);
        if (!file.exists()) {
            recomputeNextDueLocked();
            return;
        }
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) Math.min(file.length(), 4 * 1024 * 1024)];
            int read = 0;
            while (read < buf.length) {
                int r = in.read(buf, read, buf.length - read);
                if (r <= 0) break;
                read += r;
            }
            JSONObject root = new JSONObject(new String(buf, 0, read, StandardCharsets.UTF_8));
            JSONArray arr = root.optJSONArray("tasks");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.optJSONObject(i);
                    if (obj != null) items.add(TaskItem.fromJson(obj));
                }
            }
        } catch (Exception e) {
            Log.w("DroidPod", "TaskStore load failed: " + e.getClass().getSimpleName());
        }
        recomputeNextDueLocked();
    }

    private static void persistLocked(Context ctx) {
        recomputeNextDueLocked();
        if (ctx == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (TaskItem t : items) arr.put(t.toJson());
            JSONObject root = new JSONObject().put("tasks", arr);
            byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
            File dir = ctx.getFilesDir();
            File tmp = new File(dir, TEMP_NAME);
            File target = new File(dir, FILE_NAME);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(bytes);
                }
                tmp.delete();
            }
        } catch (IOException | JSONException e) {
            Log.w("DroidPod", "TaskStore persist failed: " + e.getClass().getSimpleName());
        }
    }
}
