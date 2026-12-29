package me.hyunseob.droidpod;

import android.content.Context;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Computes second-accurate trigger times for once, interval, calendar, and season schedules. */
final class TaskSchedule {
    private static final DateTimeFormatter SHORT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US);

    private TaskSchedule() {}

    static long parseTriggerAt(Object raw, ZoneId tz) throws BridgeException {
        if (raw instanceof Number) {
            long v = Math.round(((Number) raw).doubleValue());
            if (v <= 0) throw BridgeException.notSent("schedule_invalid", "trigger_at must be a positive Unix epoch timestamp in ms.");
            return v;
        }
        if (raw instanceof String) {
            String s = ((String) raw).trim();
            if (s.isEmpty()) throw BridgeException.notSent("schedule_invalid", "trigger_at is blank.");
            try {
                if (s.matches("^\\d+$")) {
                    long v = Long.parseLong(s);
                    if (v <= 0) throw BridgeException.notSent("schedule_invalid", "trigger_at must be positive.");
                    return v;
                }
                if (s.endsWith("Z") || s.matches(".*[+-]\\d{2}:?\\d{2}$")) {
                    return OffsetDateTime.parse(s).toInstant().toEpochMilli();
                }
                if (s.length() == 10 && s.charAt(4) == '-' && s.charAt(7) == '-') {
                    return LocalDate.parse(s).atStartOfDay(tz).toInstant().toEpochMilli();
                }
                return LocalDateTime.parse(s).atZone(tz).toInstant().toEpochMilli();
            } catch (Exception e) {
                throw BridgeException.notSent("schedule_invalid", "Could not parse trigger_at timestamp.");
            }
        }
        throw BridgeException.notSent("schedule_invalid", "trigger_at must be epoch milliseconds or an ISO-8601 date/time.");
    }

    static Integer parseDayOfWeek(Object raw) throws BridgeException {
        if (raw instanceof Number) {
            double d = ((Number) raw).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d) || Math.floor(d) != d) {
                throw BridgeException.notSent("schedule_invalid", "day_of_week must be 1..7.");
            }
            int v = (int) Math.round(d);
            if (v < 1 || v > 7) throw BridgeException.notSent("schedule_invalid", "day_of_week must be between 1 (Monday) and 7 (Sunday).");
            return v;
        }
        if (raw instanceof String) {
            String s = ((String) raw).trim().toLowerCase(Locale.US);
            switch (s) {
                case "1": case "mon": case "monday": return 1;
                case "2": case "tue": case "tuesday": return 2;
                case "3": case "wed": case "wednesday": return 3;
                case "4": case "thu": case "thursday": return 4;
                case "5": case "fri": case "friday": return 5;
                case "6": case "sat": case "saturday": return 6;
                case "7": case "sun": case "sunday": return 7;
                default:
                    throw BridgeException.notSent("schedule_invalid", "Invalid day_of_week: " + s);
            }
        }
        throw BridgeException.notSent("schedule_invalid", "day_of_week must be 1..7 or a weekday name.");
    }

    static String normalizeIntervalUnit(String raw) throws BridgeException {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.US);
        switch (s) {
            case "s": case "sec": case "second": case "seconds": return TaskItem.UNIT_SECONDS;
            case "m": case "min": case "minute": case "minutes": return TaskItem.UNIT_MINUTES;
            case "h": case "hr": case "hour": case "hours": return TaskItem.UNIT_HOURS;
            case "d": case "day": case "days": return TaskItem.UNIT_DAYS;
            case "w": case "wk": case "week": case "weeks": return TaskItem.UNIT_WEEKS;
            case "mo": case "mon": case "month": case "months": return TaskItem.UNIT_MONTHS;
            case "y": case "yr": case "year": case "years": return TaskItem.UNIT_YEARS;
            default:
                throw BridgeException.notSent("schedule_invalid",
                        "interval_unit must be one of seconds, minutes, hours, days, weeks, months, years.");
        }
    }

    static String normalizeSeason(String raw) throws BridgeException {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.US);
        switch (s) {
            case "spring": return TaskItem.SEASON_SPRING;
            case "summer": return TaskItem.SEASON_SUMMER;
            case "autumn": case "fall": return TaskItem.SEASON_AUTUMN;
            case "winter": return TaskItem.SEASON_WINTER;
            default:
                throw BridgeException.notSent("schedule_invalid",
                        "season must be spring, summer, autumn, or winter.");
        }
    }

    static String currentSeason(long nowMs, ZoneId tz) {
        LocalDate d = Instant.ofEpochMilli(nowMs).atZone(tz).toLocalDate();
        int m = d.getMonthValue();
        int day = d.getDayOfMonth();
        int md = m * 100 + day;
        if (md >= 320 && md < 621) return TaskItem.SEASON_SPRING;
        if (md >= 621 && md < 922) return TaskItem.SEASON_SUMMER;
        if (md >= 922 && md < 1221) return TaskItem.SEASON_AUTUMN;
        return TaskItem.SEASON_WINTER;
    }

    static LocalDate seasonStartDate(int year, String season) {
        switch (season) {
            case TaskItem.SEASON_SPRING: return LocalDate.of(year, 3, 20);
            case TaskItem.SEASON_SUMMER: return LocalDate.of(year, 6, 21);
            case TaskItem.SEASON_AUTUMN: return LocalDate.of(year, 9, 22);
            case TaskItem.SEASON_WINTER: return LocalDate.of(year, 12, 21);
            default: return LocalDate.of(year, 3, 20);
        }
    }

    static long exactFieldsToEpochMs(int year, int month, int day, int hour, int minute, int second, ZoneId tz)
            throws BridgeException {
        try {
            return ZonedDateTime.of(year, month, day, hour, minute, second, 0, tz).toInstant().toEpochMilli();
        } catch (DateTimeException e) {
            throw BridgeException.notSent("schedule_invalid", "Invalid calendar date: " + e.getMessage());
        }
    }

    static long computeNextTrigger(TaskItem t, long nowMs, ZoneId tz, boolean creatingOrEditing)
            throws BridgeException {
        switch (t.scheduleMode) {
            case TaskItem.MODE_ONCE:
                if (t.triggerAt <= 0L) return 0L;
                if (creatingOrEditing && t.triggerAt <= nowMs - 5_000L) {
                    throw BridgeException.notSent("schedule_invalid", "Scheduled time is in the past.");
                }
                return t.triggerAt;
            case TaskItem.MODE_INTERVAL:
                return computeNextInterval(t, nowMs, tz);
            case TaskItem.MODE_CALENDAR:
                return nextCalendarMatchAfter(t, nowMs, tz);
            case TaskItem.MODE_SEASON:
                return nextSeasonMatchAfter(t, nowMs, tz);
            default:
                return 0L;
        }
    }

    /** Called after a due task has fired at {@code firedAtMs}. Updates trigger state in place. */
    static void advanceAfterTrigger(TaskItem t, long nowMs, ZoneId tz) {
        t.lastTriggeredAt = nowMs;
        t.triggerCount += 1;
        t.updatedAt = nowMs;
        if (TaskItem.MODE_ONCE.equals(t.scheduleMode) || TaskItem.MODE_NONE.equals(t.scheduleMode)) {
            t.nextTriggerAt = 0L;
            t.enabled = false;
            return;
        }
        try {
            if (TaskItem.MODE_INTERVAL.equals(t.scheduleMode)) {
                t.nextTriggerAt = nextIntervalStepAfter(t, Math.max(nowMs, t.nextTriggerAt), tz);
            } else {
                t.nextTriggerAt = computeNextTrigger(t, Math.max(nowMs, t.nextTriggerAt), tz, false);
            }
            if (t.nextTriggerAt <= 0L) t.enabled = false;
        } catch (BridgeException e) {
            t.nextTriggerAt = 0L;
            t.enabled = false;
        }
    }

    private static long computeNextInterval(TaskItem t, long nowMs, ZoneId tz) throws BridgeException {
        if (t.intervalValue <= 0 || t.intervalUnit.isEmpty()) return 0L;
        if (t.triggerAt > nowMs) return t.triggerAt;
        if (t.triggerAt > 0L) {
            return nextIntervalStepAfter(t, nowMs, tz);
        }
        return addInterval(Instant.ofEpochMilli(nowMs).atZone(tz), t.intervalValue, t.intervalUnit)
                .toInstant().toEpochMilli();
    }

    private static long nextIntervalStepAfter(TaskItem t, long afterMs, ZoneId tz) {
        long fixedMs = fixedUnitMillis(t.intervalUnit);
        if (fixedMs > 0L && t.triggerAt > 0L) {
            long step = fixedMs * (long) t.intervalValue;
            if (step <= 0L) return afterMs + 1000L;
            if (t.triggerAt > afterMs) return t.triggerAt;
            long k = ((afterMs - t.triggerAt) / step) + 1L;
            return t.triggerAt + k * step;
        }
        ZonedDateTime cursor = Instant.ofEpochMilli(t.triggerAt > 0L ? t.triggerAt : afterMs).atZone(tz);
        if (t.triggerAt <= 0L) {
            return addInterval(cursor, t.intervalValue, t.intervalUnit).toInstant().toEpochMilli();
        }
        int guard = 0;
        while (cursor.toInstant().toEpochMilli() <= afterMs && guard++ < 10_000) {
            cursor = addInterval(cursor, t.intervalValue, t.intervalUnit);
        }
        return cursor.toInstant().toEpochMilli();
    }

    private static long fixedUnitMillis(String unit) {
        switch (unit) {
            case TaskItem.UNIT_SECONDS: return 1_000L;
            case TaskItem.UNIT_MINUTES: return 60_000L;
            case TaskItem.UNIT_HOURS: return 3_600_000L;
            case TaskItem.UNIT_DAYS: return 86_400_000L;
            case TaskItem.UNIT_WEEKS: return 7L * 86_400_000L;
            default: return 0L;
        }
    }

    private static ZonedDateTime addInterval(ZonedDateTime z, int value, String unit) {
        switch (unit) {
            case TaskItem.UNIT_SECONDS: return z.plusSeconds(value);
            case TaskItem.UNIT_MINUTES: return z.plusMinutes(value);
            case TaskItem.UNIT_HOURS: return z.plusHours(value);
            case TaskItem.UNIT_DAYS: return z.plusDays(value);
            case TaskItem.UNIT_WEEKS: return z.plusWeeks(value);
            case TaskItem.UNIT_MONTHS: return z.plusMonths(value);
            case TaskItem.UNIT_YEARS: return z.plusYears(value);
            default: return z.plusSeconds(value);
        }
    }

    static long nextCalendarMatchAfter(TaskItem t, long afterMs, ZoneId tz) throws BridgeException {
        if (t.month != null && t.day != null && t.year != null) {
            try {
                LocalDate.of(t.year, t.month, t.day);
            } catch (DateTimeException e) {
                throw BridgeException.notSent("schedule_invalid", "Invalid calendar date: " + e.getMessage());
            }
        }
        ZonedDateTime z = Instant.ofEpochMilli(afterMs).atZone(tz).withNano(0).plusSeconds(1);
        int maxYear = z.getYear() + 8;
        if (t.year != null) {
            if (t.year < z.getYear()) return 0L;
            maxYear = t.year;
        }
        for (int iter = 0; iter < 5000; iter++) {
            if (z.getYear() > maxYear) return 0L;
            if (t.year != null && z.getYear() != t.year) {
                z = ZonedDateTime.of(t.year, 1, 1, 0, 0, 0, 0, tz);
                continue;
            }
            if (t.month != null && z.getMonthValue() != t.month) {
                int targetYear = z.getYear() + (z.getMonthValue() > t.month ? 1 : 0);
                z = ZonedDateTime.of(targetYear, t.month, 1, 0, 0, 0, 0, tz);
                continue;
            }
            boolean dayMismatch = (t.day != null && z.getDayOfMonth() != t.day)
                    || (t.dayOfWeek != null && z.getDayOfWeek().getValue() != t.dayOfWeek);
            if (dayMismatch) {
                z = z.plusDays(1).withHour(0).withMinute(0).withSecond(0);
                continue;
            }
            if (t.hour != null && z.getHour() != t.hour) {
                if (z.getHour() < t.hour) {
                    z = z.withHour(t.hour).withMinute(0).withSecond(0);
                } else {
                    z = z.plusDays(1).withHour(t.hour).withMinute(0).withSecond(0);
                }
                continue;
            }
            if (t.minute != null && z.getMinute() != t.minute) {
                if (z.getMinute() < t.minute) {
                    z = z.withMinute(t.minute).withSecond(0);
                } else {
                    z = z.plusHours(1).withMinute(t.minute).withSecond(0);
                }
                continue;
            }
            if (t.second != null && z.getSecond() != t.second) {
                if (z.getSecond() < t.second) {
                    z = z.withSecond(t.second);
                } else {
                    z = z.plusMinutes(1).withSecond(t.second);
                }
                continue;
            }
            long ms = z.toInstant().toEpochMilli();
            if (ms > afterMs) return ms;
            z = z.plusSeconds(1);
        }
        return 0L;
    }

    static long nextSeasonMatchAfter(TaskItem t, long afterMs, ZoneId tz) {
        if (t.season.isEmpty()) return 0L;
        ZonedDateTime now = Instant.ofEpochMilli(afterMs).atZone(tz);
        int h = t.hour == null ? 0 : t.hour;
        int m = t.minute == null ? 0 : t.minute;
        int s = t.second == null ? 0 : t.second;
        int y = t.year != null ? t.year : now.getYear();
        LocalDate d = seasonStartDate(y, t.season);
        ZonedDateTime cand = ZonedDateTime.of(d.getYear(), d.getMonthValue(), d.getDayOfMonth(), h, m, s, 0, tz);
        if (cand.toInstant().toEpochMilli() <= afterMs) {
            if (t.year != null) return 0L;
            d = seasonStartDate(y + 1, t.season);
            cand = ZonedDateTime.of(d.getYear(), d.getMonthValue(), d.getDayOfMonth(), h, m, s, 0, tz);
        }
        return cand.toInstant().toEpochMilli();
    }

    static String formatTimestamp(long epochMs) {
        if (epochMs <= 0L) return "";
        return Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(SHORT_FMT);
    }

    static String formatSummary(Context ctx, TaskItem t) {
        if (t.checked) return ctx.getString(R.string.tasks_status_done);
        if (!t.enabled) return ctx.getString(R.string.tasks_status_inactive);
        if (TaskItem.KIND_CHECKLIST.equals(t.kind) && TaskItem.MODE_NONE.equals(t.scheduleMode)) {
            return ctx.getString(R.string.tasks_type_checklist);
        }
        if (TaskItem.MODE_INTERVAL.equals(t.scheduleMode) && t.intervalValue > 0) {
            String next = t.nextTriggerAt > 0L ? " · " + formatTimestamp(t.nextTriggerAt) : "";
            return ctx.getString(R.string.tasks_mode_interval_fmt, t.intervalValue, t.intervalUnit) + next;
        }
        if (TaskItem.MODE_SEASON.equals(t.scheduleMode) && !t.season.isEmpty()) {
            String next = t.nextTriggerAt > 0L ? " · " + formatTimestamp(t.nextTriggerAt) : "";
            return ctx.getString(R.string.tasks_mode_season_fmt, t.season) + next;
        }
        if (t.nextTriggerAt > 0L) {
            return formatTimestamp(t.nextTriggerAt);
        }
        return ctx.getString(R.string.tasks_status_inactive);
    }
}
