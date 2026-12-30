package me.hyunseob.droidpod;

import java.security.SecureRandom;
import java.time.ZoneId;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

/** A scheduled reminder or checklist item managed by DroidPod and paired AI agents. */
final class TaskItem {
    static final String KIND_TIMED = "timed";
    static final String KIND_CHECKLIST = "checklist";

    static final String MODE_NONE = "none";
    static final String MODE_ONCE = "once";
    static final String MODE_INTERVAL = "interval";
    static final String MODE_CALENDAR = "calendar";
    static final String MODE_SEASON = "season";

    static final String UNIT_SECONDS = "seconds";
    static final String UNIT_MINUTES = "minutes";
    static final String UNIT_HOURS = "hours";
    static final String UNIT_DAYS = "days";
    static final String UNIT_WEEKS = "weeks";
    static final String UNIT_MONTHS = "months";
    static final String UNIT_YEARS = "years";

    static final String SEASON_SPRING = "spring";
    static final String SEASON_SUMMER = "summer";
    static final String SEASON_AUTUMN = "autumn";
    static final String SEASON_WINTER = "winter";

    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] ID_CHARS = "0123456789abcdefghijklmnopqrstuvwxyz".toCharArray();

    String id = "";
    String title = "";
    String message = "";
    String kind = KIND_CHECKLIST;
    String scheduleMode = MODE_NONE;
    long triggerAt;
    Integer year;
    Integer month;
    Integer day;
    Integer hour;
    Integer minute;
    Integer second;
    Integer dayOfWeek;
    int intervalValue;
    String intervalUnit = "";
    String season = "";
    boolean checked;
    long checkedAt;
    boolean enabled = true;
    long nextTriggerAt;
    long lastTriggeredAt;
    int triggerCount;
    long createdAt;
    long updatedAt;
    String createdBy = "";

    static String newId() {
        StringBuilder sb = new StringBuilder(10);
        sb.append("t_");
        for (int i = 0; i < 8; i++) {
            sb.append(ID_CHARS[RNG.nextInt(ID_CHARS.length)]);
        }
        return sb.toString();
    }

    TaskItem copy() {
        TaskItem c = new TaskItem();
        c.id = id;
        c.title = title;
        c.message = message;
        c.kind = kind;
        c.scheduleMode = scheduleMode;
        c.triggerAt = triggerAt;
        c.year = year;
        c.month = month;
        c.day = day;
        c.hour = hour;
        c.minute = minute;
        c.second = second;
        c.dayOfWeek = dayOfWeek;
        c.intervalValue = intervalValue;
        c.intervalUnit = intervalUnit;
        c.season = season;
        c.checked = checked;
        c.checkedAt = checkedAt;
        c.enabled = enabled;
        c.nextTriggerAt = nextTriggerAt;
        c.lastTriggeredAt = lastTriggeredAt;
        c.triggerCount = triggerCount;
        c.createdAt = createdAt;
        c.updatedAt = updatedAt;
        c.createdBy = createdBy;
        return c;
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("title", title);
        o.put("message", message);
        o.put("kind", kind);
        o.put("schedule_mode", scheduleMode);
        if (triggerAt > 0) o.put("trigger_at", triggerAt);
        if (year != null) o.put("year", year.intValue());
        if (month != null) o.put("month", month.intValue());
        if (day != null) o.put("day", day.intValue());
        if (hour != null) o.put("hour", hour.intValue());
        if (minute != null) o.put("minute", minute.intValue());
        if (second != null) o.put("second", second.intValue());
        if (dayOfWeek != null) o.put("day_of_week", dayOfWeek.intValue());
        if (intervalValue > 0) o.put("interval_value", intervalValue);
        if (!intervalUnit.isEmpty()) o.put("interval_unit", intervalUnit);
        if (!season.isEmpty()) o.put("season", season);
        o.put("checked", checked);
        if (checkedAt > 0) o.put("checked_at", checkedAt);
        o.put("enabled", enabled);
        if (nextTriggerAt > 0) o.put("next_trigger_at", nextTriggerAt);
        if (lastTriggeredAt > 0) o.put("last_triggered_at", lastTriggeredAt);
        o.put("trigger_count", triggerCount);
        o.put("created_at", createdAt);
        o.put("updated_at", updatedAt);
        if (!createdBy.isEmpty()) o.put("created_by", createdBy);
        return o;
    }

    static TaskItem fromJson(JSONObject o) {
        TaskItem t = new TaskItem();
        t.id = o.optString("id", "");
        t.title = o.optString("title", "");
        t.message = o.optString("message", "");
        t.kind = o.optString("kind", KIND_CHECKLIST);
        t.scheduleMode = o.optString("schedule_mode", MODE_NONE);
        t.triggerAt = o.optLong("trigger_at", 0L);
        if (o.has("year") && !o.isNull("year")) t.year = o.optInt("year");
        if (o.has("month") && !o.isNull("month")) t.month = o.optInt("month");
        if (o.has("day") && !o.isNull("day")) t.day = o.optInt("day");
        if (o.has("hour") && !o.isNull("hour")) t.hour = o.optInt("hour");
        if (o.has("minute") && !o.isNull("minute")) t.minute = o.optInt("minute");
        if (o.has("second") && !o.isNull("second")) t.second = o.optInt("second");
        if (o.has("day_of_week") && !o.isNull("day_of_week")) t.dayOfWeek = o.optInt("day_of_week");
        t.intervalValue = o.optInt("interval_value", 0);
        t.intervalUnit = o.optString("interval_unit", "");
        t.season = o.optString("season", "");
        t.checked = o.optBoolean("checked", false);
        t.checkedAt = o.optLong("checked_at", 0L);
        t.enabled = o.optBoolean("enabled", true);
        t.nextTriggerAt = o.optLong("next_trigger_at", 0L);
        t.lastTriggeredAt = o.optLong("last_triggered_at", 0L);
        t.triggerCount = o.optInt("trigger_count", 0);
        t.createdAt = o.optLong("created_at", 0L);
        t.updatedAt = o.optLong("updated_at", 0L);
        t.createdBy = o.optString("created_by", "");
        return t;
    }

    static TaskItem createFromParams(JSONObject p, String createdBy, long nowMs, ZoneId tz) throws BridgeException {
        TaskItem t = new TaskItem();
        t.id = newId();
        t.createdAt = nowMs;
        t.updatedAt = nowMs;
        t.createdBy = createdBy == null ? "" : createdBy;
        t.applyFields(p, true, nowMs, tz);
        return t;
    }

    void updateFromParams(JSONObject p, long nowMs, ZoneId tz) throws BridgeException {
        applyFields(p, false, nowMs, tz);
        updatedAt = nowMs;
    }

    private void applyFields(JSONObject p, boolean creating, long nowMs, ZoneId tz) throws BridgeException {
        if (p.has("title")) {
            if (p.isNull("title")) throw BridgeException.notSent("invalid_args", "title cannot be null.");
            String s = p.optString("title", "").trim();
            if (s.isEmpty()) throw BridgeException.notSent("invalid_args", "title is required.");
            if (s.length() > 160) throw BridgeException.notSent("invalid_args", "title must be at most 160 characters.");
            title = s;
        } else if (creating) {
            throw BridgeException.notSent("invalid_args", "title is required.");
        }

        if (p.has("message")) {
            if (p.isNull("message")) {
                message = "";
            } else {
                String m = p.optString("message", "").trim();
                if (m.length() > 2000) throw BridgeException.notSent("invalid_args", "message must be at most 2000 characters.");
                message = m;
            }
        }

        if (p.has("enabled") && !p.isNull("enabled")) {
            enabled = p.optBoolean("enabled", true);
        }
        if (p.has("checked") && !p.isNull("checked")) {
            boolean c = p.optBoolean("checked", false);
            checked = c;
            checkedAt = c ? nowMs : 0L;
        }

        boolean scheduleChanged = creating;
        if (p.has("trigger_at")) {
            scheduleChanged = true;
            triggerAt = p.isNull("trigger_at") ? 0L : TaskSchedule.parseTriggerAt(p.opt("trigger_at"), tz);
        }
        if (p.has("year")) { scheduleChanged = true; year = optBoundedInt(p, "year", 1970, 2200); }
        if (p.has("month")) { scheduleChanged = true; month = optBoundedInt(p, "month", 1, 12); }
        if (p.has("day")) { scheduleChanged = true; day = optBoundedInt(p, "day", 1, 31); }
        if (p.has("hour")) { scheduleChanged = true; hour = optBoundedInt(p, "hour", 0, 23); }
        if (p.has("minute")) { scheduleChanged = true; minute = optBoundedInt(p, "minute", 0, 59); }
        if (p.has("second")) { scheduleChanged = true; second = optBoundedInt(p, "second", 0, 59); }
        if (p.has("day_of_week")) {
            scheduleChanged = true;
            dayOfWeek = p.isNull("day_of_week") ? null : TaskSchedule.parseDayOfWeek(p.opt("day_of_week"));
        }
        if (p.has("interval_value")) {
            scheduleChanged = true;
            Integer iv = optBoundedInt(p, "interval_value", 1, 1_000_000);
            intervalValue = iv == null ? 0 : iv;
        }
        if (p.has("interval_unit")) {
            scheduleChanged = true;
            intervalUnit = p.isNull("interval_unit") ? "" : TaskSchedule.normalizeIntervalUnit(p.optString("interval_unit", ""));
        }
        if (p.has("season")) {
            scheduleChanged = true;
            season = p.isNull("season") ? "" : TaskSchedule.normalizeSeason(p.optString("season", ""));
        }

        String oldMode = scheduleMode;
        boolean explicitMode = p.has("schedule_mode");
        if (explicitMode && !p.isNull("schedule_mode")) {
            scheduleChanged = true;
            String m = p.optString("schedule_mode", "").trim().toLowerCase(Locale.US);
            if (!MODE_NONE.equals(m) && !MODE_ONCE.equals(m) && !MODE_INTERVAL.equals(m)
                    && !MODE_CALENDAR.equals(m) && !MODE_SEASON.equals(m)) {
                throw BridgeException.notSent("schedule_invalid", "Unknown schedule_mode: " + m);
            }
            scheduleMode = m;
            if (MODE_NONE.equals(scheduleMode)) {
                clearScheduleFields();
            } else if (!creating && !oldMode.equals(scheduleMode)) {
                clearIncompatibleScheduleFields(scheduleMode, p);
            }
        } else if (!creating && explicitMode && p.isNull("schedule_mode")) {
            scheduleChanged = true;
            scheduleMode = MODE_NONE;
            clearScheduleFields();
        } else if (creating) {
            scheduleMode = inferScheduleMode();
        } else if (scheduleChanged && MODE_NONE.equals(scheduleMode) && hasAnyScheduleField()) {
            scheduleMode = inferScheduleMode();
        }

        if (p.has("kind") && !p.isNull("kind")) {
            String k = p.optString("kind", "").trim().toLowerCase(Locale.US);
            if (!KIND_TIMED.equals(k) && !KIND_CHECKLIST.equals(k)) {
                throw BridgeException.notSent("invalid_args", "kind must be timed or checklist.");
            }
            kind = k;
        } else if (creating || explicitMode || (KIND_CHECKLIST.equals(kind) && !MODE_NONE.equals(scheduleMode))) {
            kind = MODE_NONE.equals(scheduleMode) ? KIND_CHECKLIST : KIND_TIMED;
        }

        if (KIND_CHECKLIST.equals(kind) && !explicitMode && !creating) {
            scheduleMode = MODE_NONE;
            clearScheduleFields();
        }
        if (KIND_CHECKLIST.equals(kind) && MODE_NONE.equals(scheduleMode)) {
            clearScheduleFields();
        }
        if (MODE_NONE.equals(scheduleMode) && KIND_TIMED.equals(kind) && explicitMode && !creating) {
            kind = KIND_CHECKLIST;
        }

        recomputeSchedule(nowMs, tz, scheduleChanged || creating);
    }

    private void clearIncompatibleScheduleFields(String newMode, JSONObject p) {
        if (MODE_ONCE.equals(newMode)) {
            if (!p.has("interval_value")) intervalValue = 0;
            if (!p.has("interval_unit")) intervalUnit = "";
            if (!p.has("season")) season = "";
            if (!p.has("day_of_week")) dayOfWeek = null;
        } else if (MODE_INTERVAL.equals(newMode)) {
            if (!p.has("year")) year = null;
            if (!p.has("month")) month = null;
            if (!p.has("day")) day = null;
            if (!p.has("hour")) hour = null;
            if (!p.has("minute")) minute = null;
            if (!p.has("second")) second = null;
            if (!p.has("day_of_week")) dayOfWeek = null;
            if (!p.has("season")) season = "";
            if (!p.has("trigger_at")) triggerAt = 0L;
        } else if (MODE_CALENDAR.equals(newMode)) {
            if (!p.has("interval_value")) intervalValue = 0;
            if (!p.has("interval_unit")) intervalUnit = "";
            if (!p.has("season")) season = "";
            if (!p.has("trigger_at")) triggerAt = 0L;
        } else if (MODE_SEASON.equals(newMode)) {
            if (!p.has("interval_value")) intervalValue = 0;
            if (!p.has("interval_unit")) intervalUnit = "";
            if (!p.has("day_of_week")) dayOfWeek = null;
            if (!p.has("month")) month = null;
            if (!p.has("day")) day = null;
            if (!p.has("trigger_at")) triggerAt = 0L;
        }
        nextTriggerAt = 0L;
    }

    private void clearScheduleFields() {
        triggerAt = 0L;
        year = month = day = hour = minute = second = dayOfWeek = null;
        intervalValue = 0;
        intervalUnit = "";
        season = "";
        nextTriggerAt = 0L;
    }

    private boolean hasAnyScheduleField() {
        return triggerAt > 0 || year != null || month != null || day != null
                || hour != null || minute != null || second != null || dayOfWeek != null
                || intervalValue > 0 || !intervalUnit.isEmpty() || !season.isEmpty();
    }

    private String inferScheduleMode() {
        if (!season.isEmpty()) return MODE_SEASON;
        if (intervalValue > 0 || !intervalUnit.isEmpty()) return MODE_INTERVAL;
        if (triggerAt > 0) return MODE_ONCE;
        if (year != null && month != null && day != null && dayOfWeek == null) return MODE_ONCE;
        if (hasAnyScheduleField()) return MODE_CALENDAR;
        return MODE_NONE;
    }

    void recomputeSchedule(long nowMs, ZoneId tz, boolean validateStrict) throws BridgeException {
        if (!KIND_TIMED.equals(kind) || MODE_NONE.equals(scheduleMode)) {
            nextTriggerAt = 0L;
            return;
        }
        if (validateStrict) validateSchedule(tz);
        if (!enabled || checked) {
            nextTriggerAt = 0L;
            return;
        }
        long next = TaskSchedule.computeNextTrigger(this, nowMs, tz, validateStrict);
        if (validateStrict && next <= 0L) {
            throw BridgeException.notSent("schedule_invalid", "Could not compute a future trigger time for this schedule.");
        }
        nextTriggerAt = next;
    }

    private void validateSchedule(ZoneId tz) throws BridgeException {
        switch (scheduleMode) {
            case MODE_ONCE:
                if (triggerAt <= 0L) {
                    if (year == null || month == null || day == null) {
                        throw BridgeException.notSent("schedule_invalid",
                                "once schedule needs trigger_at or year, month, and day.");
                    }
                    triggerAt = TaskSchedule.exactFieldsToEpochMs(year, month, day,
                            hour == null ? 0 : hour,
                            minute == null ? 0 : minute,
                            second == null ? 0 : second, tz);
                }
                break;
            case MODE_INTERVAL:
                if (intervalValue <= 0 || intervalUnit.isEmpty()) {
                    throw BridgeException.notSent("schedule_invalid",
                            "interval schedule needs interval_value >= 1 and interval_unit.");
                }
                break;
            case MODE_CALENDAR:
                if (year == null && month == null && day == null && dayOfWeek == null
                        && hour == null && minute == null && second == null) {
                    throw BridgeException.notSent("schedule_invalid",
                            "calendar schedule needs at least one of year, month, day, day_of_week, hour, minute, or second.");
                }
                break;
            case MODE_SEASON:
                if (season.isEmpty()) {
                    throw BridgeException.notSent("schedule_invalid",
                            "season schedule needs season (spring, summer, autumn, or winter).");
                }
                break;
            default:
                break;
        }
    }

    private static Integer optBoundedInt(JSONObject p, String key, int min, int max) throws BridgeException {
        if (p.isNull(key)) return null;
        Object raw = p.opt(key);
        if (!(raw instanceof Number)) {
            throw BridgeException.notSent("invalid_args", key + " must be an integer.");
        }
        double d = ((Number) raw).doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d) || Math.floor(d) != d) {
            throw BridgeException.notSent("invalid_args", key + " must be an integer.");
        }
        long val = Math.round(d);
        if (val < min || val > max) {
            throw BridgeException.notSent("schedule_invalid", key + " must be between " + min + " and " + max + ".");
        }
        return (int) val;
    }
}
