package me.hyunseob.droidpod;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Runs commands in Termux via its official RUN_COMMAND service intent.
 *
 * <p>Security boundaries:
 * <ul>
 *   <li>Disabled by default; only the phone owner may enable {@link Prefs#KEY_TERMUX_ENABLED}
 *       from DroidPod's Settings screen.</li>
 *   <li>Requires both Android's {@code com.termux.permission.RUN_COMMAND} permission and
 *       {@code allow-external-apps=true} in Termux's {@code ~/.termux/termux.properties}.</li>
 *   <li>Commands are passed as an explicit {@code String[]} argument to Termux's bash
 *       ({@code bash -lc <command>}); DroidPod never executes commands in its own sandbox.</li>
 *   <li>Command text, stdout, and stderr are never logged to logcat or the activity log.</li>
 *   <li>Each result callback uses a non-exported service and a one-shot random request id.</li>
 * </ul>
 */
final class TermuxRunner {
    private static final String TAG = "DroidPod";

    static final String TERMUX_PACKAGE = "com.termux";
    static final String RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND";
    private static final String RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService";
    private static final String ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND";

    private static final String EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH";
    private static final String EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS";
    private static final String EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR";
    private static final String EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND";
    private static final String EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION";
    private static final String EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT";

    static final String EXTRA_REQUEST_ID = "me.hyunseob.droidpod.TERMUX_REQUEST_ID";
    static final String EXTRA_RESULT_BUNDLE = "result";

    static final String SETUP_COMMAND =
            "mkdir -p ~/.termux && grep -qxF 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null "
                    + "|| echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings";

    private static final String DEFAULT_SHELL = "/data/data/com.termux/files/usr/bin/bash";
    private static final String DEFAULT_WORKDIR = "/data/data/com.termux/files/home";

    static final Set<String> KEYS = new HashSet<>(Arrays.asList(
            "command", "workdir", "background", "timeout_ms"));

    private static final int MAX_COMMAND_LEN = 16384;
    private static final int MAX_WORKDIR_LEN = 1024;
    private static final int MAX_OUTPUT_CHARS = 65536;
    private static final int DEFAULT_TIMEOUT_MS = 20000;
    private static final int MIN_TIMEOUT_MS = 1000;
    private static final int MAX_TIMEOUT_MS = 40000;
    private static final long POLL_SLICE_MS = 250L;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final AtomicInteger NEXT_REQUEST_CODE = new AtomicInteger(4000);
    private static final ConcurrentHashMap<String, PendingCall> PENDING = new ConcurrentHashMap<>();

    private static final class PendingCall {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile Bundle result;
    }

    private TermuxRunner() {
    }

    static boolean isInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(TERMUX_PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean hasPermission(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        return ctx.checkSelfPermission(RUN_COMMAND_PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    static JSONObject statusJson(Context ctx) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("enabled", Prefs.termuxEnabled(ctx));
        o.put("installed", isInstalled(ctx));
        o.put("permission_granted", hasPermission(ctx));
        return o;
    }

    static void deliverResult(String requestId, Bundle result) {
        if (requestId == null || requestId.isEmpty()) return;
        PendingCall call = PENDING.remove(requestId);
        if (call == null) return;
        call.result = result;
        call.latch.countDown();
    }

    static void cancelAll() {
        for (String id : PENDING.keySet()) {
            PendingCall call = PENDING.remove(id);
            if (call != null) call.latch.countDown();
        }
    }

    private static String randomId() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    private static boolean validWorkdir(String dir) {
        if (dir.isEmpty() || dir.length() > MAX_WORKDIR_LEN) return false;
        if (!dir.startsWith("/") || dir.indexOf('\0') >= 0) return false;
        return !dir.equals("..") && !dir.startsWith("../") && !dir.contains("/../") && !dir.endsWith("/..");
    }

    private static String clampOutput(String s, int[] truncatedOut) {
        if (s == null) return "";
        if (s.length() <= MAX_OUTPUT_CHARS) return s;
        truncatedOut[0] = 1;
        return s.substring(0, MAX_OUTPUT_CHARS);
    }

    static JSONObject run(Context ctx, JSONObject p, long deadline) throws Exception {
        PhoneAccessibilityService.validateOptions(p, KEYS, true, "termux", null);

        if (!Prefs.termuxEnabled(ctx)) {
            throw BridgeException.guarded("disabled_by_owner",
                    "Termux command execution is turned off in DroidPod Settings.");
        }
        if (!isInstalled(ctx)) {
            throw BridgeException.notSent("termux_not_installed",
                    "Termux (com.termux) is not installed on this phone.");
        }
        if (!hasPermission(ctx)) {
            throw BridgeException.notSent("termux_permission_missing",
                    "Grant the Termux RUN_COMMAND permission in DroidPod Settings first.");
        }

        Object rawCmd = p.opt("command");
        if (!(rawCmd instanceof String)) {
            throw BridgeException.notSent("invalid_args", "command must be a non-empty string.");
        }
        String command = (String) rawCmd;
        if (command.trim().isEmpty() || command.length() > MAX_COMMAND_LEN || command.indexOf('\0') >= 0) {
            throw BridgeException.notSent("invalid_args",
                    "command must be non-blank, contain no NUL bytes, and be at most " + MAX_COMMAND_LEN + " characters.");
        }

        String workdir = DEFAULT_WORKDIR;
        if (p.has("workdir") && !p.isNull("workdir")) {
            Object rawDir = p.opt("workdir");
            if (!(rawDir instanceof String) || !validWorkdir(((String) rawDir).trim())) {
                throw BridgeException.notSent("invalid_args", "workdir must be a valid absolute path.");
            }
            workdir = ((String) rawDir).trim();
        }

        boolean background = !p.has("background") || p.optBoolean("background", true);
        int requestedTimeout = p.has("timeout_ms")
                ? PhoneAccessibilityService.boundedInt(p, "timeout_ms", DEFAULT_TIMEOUT_MS,
                        MIN_TIMEOUT_MS, MAX_TIMEOUT_MS, true)
                : DEFAULT_TIMEOUT_MS;

        long now = SystemClock.uptimeMillis();
        long remaining = Math.max(0L, deadline - now - 1000L);
        long waitMs = Math.min(requestedTimeout, Math.max(MIN_TIMEOUT_MS, remaining));

        if (InputPauseGuard.blocked(ctx)) {
            throw BridgeException.guarded("paused", "DroidPod is paused on the phone.");
        }

        Intent intent = new Intent(ACTION_RUN_COMMAND);
        intent.setComponent(new ComponentName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE));
        intent.putExtra(EXTRA_COMMAND_PATH, DEFAULT_SHELL);
        intent.putExtra(EXTRA_ARGUMENTS, new String[] {"-lc", command});
        intent.putExtra(EXTRA_WORKDIR, workdir);
        intent.putExtra(EXTRA_BACKGROUND, background);
        if (!background) {
            intent.putExtra(EXTRA_SESSION_ACTION, "0");
        }

        String requestId = null;
        PendingCall pending = null;
        if (background) {
            requestId = randomId();
            pending = new PendingCall();
            PENDING.put(requestId, pending);

            Intent resultIntent = new Intent(ctx, TermuxResultService.class);
            resultIntent.putExtra(EXTRA_REQUEST_ID, requestId);
            int flags = PendingIntent.FLAG_ONE_SHOT;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getService(
                    ctx, NEXT_REQUEST_CODE.getAndIncrement(), resultIntent, flags);
            intent.putExtra(EXTRA_PENDING_INTENT, pi);
        }

        long started = SystemClock.uptimeMillis();
        try {
            InputPauseGuard.beforeInput(ctx);
            try {
                ctx.startService(intent);
            } catch (IllegalStateException bgRestricted) {
                if (Build.VERSION.SDK_INT >= 26) {
                    ctx.startForegroundService(intent);
                } else {
                    throw bgRestricted;
                }
            }
        } catch (Throwable t) {
            if (requestId != null) PENDING.remove(requestId);
            Log.w(TAG, "termux start failed: " + t.getClass().getSimpleName());
            throw BridgeException.notSent("termux_failed",
                    "Could not start Termux RUN_COMMAND service. Check that allow-external-apps=true is enabled in ~/.termux/termux.properties.");
        }

        if (!background) {
            Log.i(TAG, "termux started foreground");
            return new JSONObject()
                    .put("outcome", BridgeException.SENT)
                    .put("background", false)
                    .put("started", true)
                    .put("workdir", workdir);
        }

        try {
            long end = started + waitMs;
            while (pending.result == null) {
                if (InputPauseGuard.blocked(ctx) || !Prefs.termuxEnabled(ctx)) {
                    PENDING.remove(requestId);
                    throw BridgeException.guarded(
                            InputPauseGuard.blocked(ctx) ? "paused" : "disabled_by_owner",
                            "Stopped waiting because DroidPod was paused or Termux execution was turned off.");
                }
                long left = end - SystemClock.uptimeMillis();
                if (left <= 0L) {
                    PENDING.remove(requestId);
                    Log.i(TAG, "termux timeout after " + (SystemClock.uptimeMillis() - started) + "ms");
                    throw BridgeException.unknown("termux_timeout",
                            "Termux did not return output within " + waitMs + " ms. "
                                    + "The command may still be running, or allow-external-apps=true may not be enabled in ~/.termux/termux.properties.");
                }
                pending.latch.await(Math.min(POLL_SLICE_MS, left), TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ie) {
            PENDING.remove(requestId);
            Thread.currentThread().interrupt();
            throw BridgeException.unknown("termux_timeout", "Interrupted while waiting for Termux result.");
        }

        Bundle bundle = pending.result;
        long durationMs = Math.max(0L, SystemClock.uptimeMillis() - started);
        int err = bundle != null ? bundle.getInt("err", 0) : -1;
        String errmsg = bundle != null ? bundle.getString("errmsg", "") : "";
        int exitCode = bundle != null ? bundle.getInt("exitCode", -1) : -1;

        int[] stdoutTrunc = new int[1];
        int[] stderrTrunc = new int[1];
        String rawStdout = bundle != null ? bundle.getString("stdout", "") : "";
        String rawStderr = bundle != null ? bundle.getString("stderr", "") : "";
        String stdout = clampOutput(rawStdout, stdoutTrunc);
        String stderr = clampOutput(rawStderr, stderrTrunc);

        int origStdoutLen = bundle != null ? bundle.getInt("stdout_original_length", rawStdout.length()) : 0;
        int origStderrLen = bundle != null ? bundle.getInt("stderr_original_length", rawStderr.length()) : 0;
        boolean stdoutTruncated = stdoutTrunc[0] != 0 || origStdoutLen > stdout.length();
        boolean stderrTruncated = stderrTrunc[0] != 0 || origStderrLen > stderr.length();

        Log.i(TAG, "termux exit=" + exitCode + " err=" + err
                + " stdout_len=" + stdout.length() + " stderr_len=" + stderr.length()
                + " ms=" + durationMs);

        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("background", true);
        out.put("exit_code", exitCode);
        out.put("stdout", stdout);
        out.put("stderr", stderr);
        if (stdoutTruncated) out.put("stdout_truncated", true);
        if (stderrTruncated) out.put("stderr_truncated", true);
        out.put("duration_ms", durationMs);
        out.put("workdir", workdir);
        if (err != 0) {
            out.put("error_code", "termux_failed");
            out.put("error", errmsg != null && !errmsg.isEmpty() ? errmsg : "Termux reported error " + err + ".");
        }
        return out;
    }
}
