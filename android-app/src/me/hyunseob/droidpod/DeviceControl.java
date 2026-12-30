package me.hyunseob.droidpod;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.JSONObject;

/** Device telemetry and non-screen hardware/settings controls exposed to paired agents. */
final class DeviceControl {
    private static final Set<String> INFO_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("package")));
    private static final Set<String> CONTROL_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "action", "stream", "level", "percent", "mode", "panel")));

    private DeviceControl() {}

    static JSONObject deviceInfo(Context ctx, JSONObject p) throws Exception {
        PhoneAccessibilityService.validateOptions(p, INFO_KEYS, false, "phone.deviceInfo", null);
        JSONObject out = new JSONObject();
        out.put("battery", readBattery(ctx));
        out.put("audio", readAudio(ctx));
        out.put("display", readDisplay(ctx));
        out.put("storage", readStorage());
        out.put("memory", readMemory(ctx));
        out.put("network", readNetwork(ctx));
        out.put("power", readPower(ctx));
        out.put("time", readTime());
        out.put("system", readSystem());

        String pkg = p.optString("package", "").trim();
        if (!pkg.isEmpty()) {
            out.put("app_info", readAppInfo(ctx, pkg));
        }
        return out;
    }

    static JSONObject deviceControl(Context ctx, JSONObject p) throws Exception {
        PhoneAccessibilityService.validateOptions(p, CONTROL_KEYS, true, "phone.deviceControl", null);
        String action = p.optString("action", "").trim();
        if (action.isEmpty()) throw BridgeException.notSent("invalid_args", "action is required.");
        switch (action) {
            case "set_volume":
                return setVolume(ctx, p);
            case "set_ringer_mode":
                return setRingerMode(ctx, p);
            case "mute":
                return setMute(ctx, p, true);
            case "unmute":
                return setMute(ctx, p, false);
            case "open_settings":
                return openSettings(ctx, p);
            default:
                throw BridgeException.notSent("invalid_args", "Unknown device_control action: " + action);
        }
    }

    private static JSONObject readBattery(Context ctx) throws Exception {
        JSONObject b = new JSONObject();
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        Intent intent = ctx.registerReceiver(null, filter);
        if (intent == null) {
            b.put("level", -1);
            b.put("charging", false);
            b.put("status", "unknown");
            b.put("plugged", "none");
            return b;
        }
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int pct = level >= 0 && scale > 0 ? Math.round((level * 100f) / scale) : -1;
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
        int voltage = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
        int health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, -1);

        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL
                || plugged > 0;
        b.put("level", pct);
        b.put("charging", charging);
        b.put("status", batteryStatusName(status));
        b.put("plugged", batteryPluggedName(plugged));
        if (tempTenths >= 0) b.put("temperature_c", tempTenths / 10.0);
        if (voltage > 0) b.put("voltage_mv", voltage);
        b.put("health", batteryHealthName(health));
        return b;
    }

    private static String batteryStatusName(int s) {
        switch (s) {
            case BatteryManager.BATTERY_STATUS_CHARGING: return "charging";
            case BatteryManager.BATTERY_STATUS_DISCHARGING: return "discharging";
            case BatteryManager.BATTERY_STATUS_FULL: return "full";
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: return "not_charging";
            default: return "unknown";
        }
    }

    private static String batteryPluggedName(int p) {
        if ((p & BatteryManager.BATTERY_PLUGGED_AC) != 0) return "ac";
        if ((p & BatteryManager.BATTERY_PLUGGED_USB) != 0) return "usb";
        if ((p & BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0) return "wireless";
        return "none";
    }

    private static String batteryHealthName(int h) {
        switch (h) {
            case BatteryManager.BATTERY_HEALTH_GOOD: return "good";
            case BatteryManager.BATTERY_HEALTH_OVERHEAT: return "overheat";
            case BatteryManager.BATTERY_HEALTH_DEAD: return "dead";
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE: return "over_voltage";
            case BatteryManager.BATTERY_HEALTH_COLD: return "cold";
            default: return "unknown";
        }
    }

    private static JSONObject readAudio(Context ctx) throws Exception {
        JSONObject a = new JSONObject();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return a;
        int rm = am.getRingerMode();
        a.put("ringer_mode", rm == AudioManager.RINGER_MODE_SILENT ? "silent"
                : rm == AudioManager.RINGER_MODE_VIBRATE ? "vibrate" : "normal");
        for (String name : new String[] {"music", "ring", "notification", "alarm", "voice_call", "system"}) {
            int stream = streamId(name);
            JSONObject s = new JSONObject();
            s.put("volume", am.getStreamVolume(stream));
            s.put("max", am.getStreamMaxVolume(stream));
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    s.put("muted", am.isStreamMute(stream));
                } catch (Exception ignored) {
                }
            }
            a.put(name, s);
        }
        return a;
    }

    private static JSONObject readDisplay(Context ctx) throws Exception {
        JSONObject d = new JSONObject();
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        d.put("screen_on", pm != null && pm.isInteractive());
        try {
            int brightness = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS);
            d.put("brightness", brightness);
        } catch (Settings.SettingNotFoundException ignored) {
        }
        try {
            int mode = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE);
            d.put("brightness_mode", mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC ? "auto" : "manual");
        } catch (Settings.SettingNotFoundException ignored) {
        }
        return d;
    }

    private static JSONObject readStorage() throws Exception {
        JSONObject s = new JSONObject();
        try {
            StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
            s.put("internal_free_bytes", stat.getAvailableBytes());
            s.put("internal_total_bytes", stat.getTotalBytes());
        } catch (Exception ignored) {
        }
        return s;
    }

    private static JSONObject readMemory(Context ctx) throws Exception {
        JSONObject m = new JSONObject();
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            m.put("avail_bytes", mi.availMem);
            m.put("total_bytes", mi.totalMem);
            m.put("low_memory", mi.lowMemory);
        }
        return m;
    }

    private static JSONObject readNetwork(Context ctx) throws Exception {
        JSONObject n = new JSONObject();
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            n.put("connected", false);
            n.put("transport", "none");
            return n;
        }
        Network active = cm.getActiveNetwork();
        NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
        boolean connected = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        n.put("connected", connected);
        n.put("metered", cm.isActiveNetworkMetered());
        String transport = "none";
        if (caps != null) {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transport = "wifi";
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) transport = "cellular";
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) transport = "ethernet";
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) transport = "vpn";
            else if (connected) transport = "other";
        }
        n.put("transport", transport);
        return n;
    }

    private static JSONObject readPower(Context ctx) throws Exception {
        JSONObject p = new JSONObject();
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        p.put("power_save_mode", pm != null && pm.isPowerSaveMode());
        p.put("battery_optimization_ignored", pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName()));
        p.put("uptime_ms", SystemClock.uptimeMillis());
        p.put("elapsed_realtime_ms", SystemClock.elapsedRealtime());
        return p;
    }

    private static JSONObject readTime() throws Exception {
        JSONObject t = new JSONObject();
        long now = System.currentTimeMillis();
        ZoneId tz = ZoneId.systemDefault();
        t.put("now_ms", now);
        t.put("iso", OffsetDateTime.ofInstant(Instant.ofEpochMilli(now), tz).toString());
        t.put("timezone", tz.getId());
        t.put("season", TaskSchedule.currentSeason(now, tz));
        return t;
    }

    private static JSONObject readSystem() throws Exception {
        JSONObject s = new JSONObject();
        s.put("model", Build.MODEL);
        s.put("manufacturer", Build.MANUFACTURER);
        s.put("brand", Build.BRAND);
        s.put("device", Build.DEVICE);
        s.put("android", Build.VERSION.RELEASE);
        s.put("sdk", Build.VERSION.SDK_INT);
        s.put("locale", Locale.getDefault().toLanguageTag());
        return s;
    }

    private static JSONObject readAppInfo(Context ctx, String pkg) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        PackageInfo pi;
        try {
            pi = pm.getPackageInfo(pkg, 0);
        } catch (PackageManager.NameNotFoundException e) {
            throw BridgeException.notSent("app_not_found", "Package \"" + pkg + "\" is not installed.");
        }
        return appEntry(pm, pi, pm.getLaunchIntentForPackage(pkg) != null, true);
    }

    static JSONObject appEntry(PackageManager pm, PackageInfo pi, boolean launchable, boolean includeDetails)
            throws Exception {
        JSONObject item = new JSONObject();
        ApplicationInfo ai = pi.applicationInfo;
        CharSequence labelCs = ai != null ? ai.loadLabel(pm) : null;
        String label = labelCs != null ? labelCs.toString() : pi.packageName;
        item.put("name", label);
        item.put("package", pi.packageName);
        if (includeDetails) {
            boolean isSystem = ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            item.put("system", isSystem);
            item.put("enabled", ai == null || ai.enabled);
            item.put("launchable", launchable);
            if (pi.versionName != null) item.put("version_name", pi.versionName);
            long vc = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            item.put("version_code", vc);
            if (ai != null) item.put("target_sdk", ai.targetSdkVersion);
            item.put("first_install_time", pi.firstInstallTime);
            item.put("last_update_time", pi.lastUpdateTime);
        }
        return item;
    }

    private static int streamId(String stream) throws BridgeException {
        switch (stream) {
            case "music": return AudioManager.STREAM_MUSIC;
            case "ring": return AudioManager.STREAM_RING;
            case "notification": return AudioManager.STREAM_NOTIFICATION;
            case "alarm": return AudioManager.STREAM_ALARM;
            case "voice_call": return AudioManager.STREAM_VOICE_CALL;
            case "system": return AudioManager.STREAM_SYSTEM;
            default:
                throw BridgeException.notSent("invalid_args", "Unknown audio stream: " + stream);
        }
    }

    private static JSONObject setVolume(Context ctx, JSONObject p) throws Exception {
        String streamName = p.optString("stream", "").trim();
        if (streamName.isEmpty()) throw BridgeException.notSent("invalid_args", "stream is required.");
        int stream = streamId(streamName);
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) throw BridgeException.notSent("device_control_failed", "Audio service unavailable.");

        int max = am.getStreamMaxVolume(stream);
        int target;
        if (p.has("level") && !p.isNull("level")) {
            target = PhoneAccessibilityService.boundedInt(p, "level", 0, 0, Math.max(0, max), true);
        } else if (p.has("percent") && !p.isNull("percent")) {
            int pct = PhoneAccessibilityService.boundedInt(p, "percent", 0, 0, 100, true);
            target = Math.round((pct * max) / 100f);
        } else {
            throw BridgeException.notSent("invalid_args", "set_volume requires level or percent.");
        }
        try {
            am.setStreamVolume(stream, target, 0);
        } catch (SecurityException e) {
            throw BridgeException.notSent("device_control_failed",
                    "System policy prevented changing volume for " + streamName + ".");
        }
        return new JSONObject()
                .put("outcome", BridgeException.SENT)
                .put("stream", streamName)
                .put("volume", am.getStreamVolume(stream))
                .put("max", max);
    }

    private static JSONObject setRingerMode(Context ctx, JSONObject p) throws Exception {
        String mode = p.optString("mode", "").trim();
        int value;
        switch (mode) {
            case "normal": value = AudioManager.RINGER_MODE_NORMAL; break;
            case "vibrate": value = AudioManager.RINGER_MODE_VIBRATE; break;
            case "silent": value = AudioManager.RINGER_MODE_SILENT; break;
            default:
                throw BridgeException.notSent("invalid_args", "mode must be normal, vibrate, or silent.");
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) throw BridgeException.notSent("device_control_failed", "Audio service unavailable.");
        try {
            am.setRingerMode(value);
        } catch (SecurityException e) {
            throw BridgeException.notSent("device_control_failed",
                    "Android Do Not Disturb policy prevented changing ringer mode.");
        }
        return new JSONObject().put("outcome", BridgeException.SENT).put("ringer_mode", mode);
    }

    private static JSONObject setMute(Context ctx, JSONObject p, boolean mute) throws Exception {
        String streamName = p.optString("stream", "music").trim();
        if (streamName.isEmpty()) streamName = "music";
        int stream = streamId(streamName);
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) throw BridgeException.notSent("device_control_failed", "Audio service unavailable.");
        try {
            am.adjustStreamVolume(stream, mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
        } catch (SecurityException e) {
            throw BridgeException.notSent("device_control_failed",
                    "System policy prevented changing mute state for " + streamName + ".");
        }
        return new JSONObject()
                .put("outcome", BridgeException.SENT)
                .put("stream", streamName)
                .put("muted", mute)
                .put("volume", am.getStreamVolume(stream))
                .put("max", am.getStreamMaxVolume(stream));
    }

    private static JSONObject openSettings(Context ctx, JSONObject p) throws Exception {
        String panel = p.optString("panel", "settings").trim();
        String settingsAction;
        switch (panel) {
            case "wifi": settingsAction = Settings.ACTION_WIFI_SETTINGS; break;
            case "bluetooth": settingsAction = Settings.ACTION_BLUETOOTH_SETTINGS; break;
            case "display": settingsAction = Settings.ACTION_DISPLAY_SETTINGS; break;
            case "sound": settingsAction = Settings.ACTION_SOUND_SETTINGS; break;
            case "battery": settingsAction = Settings.ACTION_BATTERY_SAVER_SETTINGS; break;
            case "location": settingsAction = Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
            case "apps": settingsAction = Settings.ACTION_APPLICATION_SETTINGS; break;
            case "storage": settingsAction = Settings.ACTION_INTERNAL_STORAGE_SETTINGS; break;
            case "security": settingsAction = Settings.ACTION_SECURITY_SETTINGS; break;
            case "date": settingsAction = Settings.ACTION_DATE_SETTINGS; break;
            case "accessibility": settingsAction = Settings.ACTION_ACCESSIBILITY_SETTINGS; break;
            case "notifications":
                settingsAction = Build.VERSION.SDK_INT >= 33
                        ? Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS
                        : Settings.ACTION_SETTINGS;
                break;
            case "settings": settingsAction = Settings.ACTION_SETTINGS; break;
            default:
                throw BridgeException.notSent("invalid_args", "Unknown settings panel: " + panel);
        }
        Intent intent = new Intent(settingsAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(intent);
        } catch (RuntimeException e) {
            throw BridgeException.notSent("device_control_failed", "Could not open settings panel: " + panel);
        }
        return new JSONObject().put("outcome", BridgeException.SENT).put("panel", panel);
    }
}
