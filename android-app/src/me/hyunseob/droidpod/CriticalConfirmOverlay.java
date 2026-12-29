package me.hyunseob.droidpod;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-place, non-blocking confirmation overlay shown right over a target UI
 * control or caller-specified region when an agent explicitly asks the owner
 * to confirm a click.
 *
 * <p>Uses two lightweight {@code TYPE_ACCESSIBILITY_OVERLAY} windows:
 * <ul>
 *   <li>A non-touchable highlight layer that traces the target's exact screen
 *       bounds (capsule for pill buttons, rounded rectangle for larger views),
 *       renders a glowing countdown border sweep, and anchors the cursor pointer
 *       directly onto the target.</li>
 *   <li>A compact floating Approve / Cancel card positioned above or below the
 *       target so it never covers the button itself and never leaves the app.</li>
 * </ul>
 *
 * <p>Plays a soft subtle dual-tone chime (when the ringer is in normal mode),
 * never logs raw button text, and cancels immediately on pause, revocation,
 * lock screen, or sensitive app activation.
 */
final class CriticalConfirmOverlay {
    private static final String TAG = "DroidPod";
    static final String WINDOW_TITLE = "DroidPodConfirmOverlay";

    private static final long POLL_SLICE_MS = 100L;
    private static final int SAMPLE_RATE = 24000;

    enum Outcome {
        APPROVED,
        AUTO_APPROVED,
        CANCELLED,
        AUTO_CANCELLED,
        INTERRUPTED
    }

    interface PreviewListener {
        void onDone(Outcome outcome);
    }

    private static final class ActiveRequest {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean done = new AtomicBoolean(false);
        final AtomicReference<Outcome> outcome = new AtomicReference<>(null);

        void resolve(Outcome result) {
            if (done.compareAndSet(false, true)) {
                outcome.set(result);
                latch.countDown();
            }
        }
    }

    private static volatile ActiveRequest currentRequest;
    private static volatile CriticalConfirmOverlay currentInstance;

    private final PhoneAccessibilityService service;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float density;

    // Accessed on the main thread only.
    private HighlightView highlightView;
    private View cardView;
    private boolean highlightAttached;
    private boolean cardAttached;

    CriticalConfirmOverlay(PhoneAccessibilityService service) {
        this.service = service;
        this.wm = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = service.getResources().getDisplayMetrics();
        this.density = dm.density > 0 ? dm.density : 2f;
        currentInstance = this;
    }

    /** Cancels any active confirmation from any thread (pause, revoke, destroy). */
    static void cancelActive() {
        ActiveRequest req = currentRequest;
        if (req != null) req.resolve(Outcome.INTERRUPTED);
        CriticalConfirmOverlay inst = currentInstance;
        if (inst != null) inst.dismiss();
    }

    /**
     * Shows the target shape highlight, cursor pointer, soft chime, and floating
     * Approve/Cancel card while blocking only the calling RPC thread until the
     * owner responds or the countdown finishes.
     */
    Outcome confirm(
            Rect targetBounds,
            int pointerX,
            int pointerY,
            int timeoutSeconds,
            boolean defaultApprove) {
        return runConfirm(targetBounds, pointerX, pointerY, timeoutSeconds, defaultApprove, false);
    }

    /** Runs a live non-destructive preview on a daemon thread using the real overlay and chime. */
    void previewAsync(
            Rect targetBounds,
            int pointerX,
            int pointerY,
            int timeoutSeconds,
            boolean defaultApprove,
            PreviewListener listener) {
        Rect boundsCopy = targetBounds != null ? new Rect(targetBounds) : null;
        Thread t = new Thread(() -> {
            Outcome outcome = runConfirm(boundsCopy, pointerX, pointerY, timeoutSeconds, defaultApprove, true);
            if (listener != null) listener.onDone(outcome);
        }, "droidpod-confirm-preview");
        t.setDaemon(true);
        t.start();
    }

    private Outcome runConfirm(
            Rect targetBounds,
            int pointerX,
            int pointerY,
            int timeoutSeconds,
            boolean defaultApprove,
            boolean previewMode) {
        cancelActive();

        int safeSeconds = Prefs.clampCriticalConfirmSeconds(timeoutSeconds);
        long timeoutMs = safeSeconds * 1000L;
        long startedAt = SystemClock.uptimeMillis();
        long deadlineAt = startedAt + timeoutMs;

        ActiveRequest req = new ActiveRequest();
        currentRequest = req;

        Rect boundsCopy = targetBounds != null ? new Rect(targetBounds) : null;
        int screenW = service.getResources().getDisplayMetrics().widthPixels;
        int screenH = service.getResources().getDisplayMetrics().heightPixels;

        main.post(() -> showOnMain(req, boundsCopy, pointerX, pointerY,
                screenW, screenH, safeSeconds, timeoutMs, defaultApprove));
        playSoftChimeAsync(service);

        try {
            while (!req.done.get()) {
                if (!previewMode && (Prefs.isPaused(service)
                        || InputPauseGuard.blocked(service)
                        || !service.isReadyForConfirmOverlay())) {
                    req.resolve(Outcome.INTERRUPTED);
                    break;
                }
                long remaining = deadlineAt - SystemClock.uptimeMillis();
                if (remaining <= 0L) {
                    req.resolve(defaultApprove ? Outcome.AUTO_APPROVED : Outcome.AUTO_CANCELLED);
                    break;
                }
                req.latch.await(Math.min(POLL_SLICE_MS, remaining), TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            req.resolve(Outcome.INTERRUPTED);
        } finally {
            if (currentRequest == req) {
                currentRequest = null;
                dismiss();
            }
        }

        Outcome result = req.outcome.get();
        if (result == null) result = Outcome.INTERRUPTED;
        Log.i(TAG, (previewMode ? "critical_confirm_preview" : "critical_confirm")
                + " default_approve=" + defaultApprove
                + " wait_s=" + safeSeconds
                + " result=" + result.name());
        return result;
    }

    void dismiss() {
        main.post(this::removeOnMain);
    }

    void destroy() {
        cancelActive();
        if (currentInstance == this) currentInstance = null;
        removeOnMain();
    }

    private void showOnMain(
            ActiveRequest req,
            Rect targetBounds,
            int pointerX,
            int pointerY,
            int screenW,
            int screenH,
            int timeoutSeconds,
            long timeoutMs,
            boolean defaultApprove) {
        removeOnMain();
        if (req.done.get() || wm == null) return;

        int accentColor = defaultApprove ? 0xFF3FB950 : 0xFFFF5A5F;
        int accentGlow = defaultApprove ? 0xFF56D364 : 0xFFFF7B72;

        // 1) Non-touchable highlight shape + cursor pointer window.
        HighlightView hv = new HighlightView(service, density, targetBounds, pointerX, pointerY,
                timeoutMs, accentColor, accentGlow, req);
        WindowManager.LayoutParams hlp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        hlp.gravity = Gravity.TOP | Gravity.START;
        hlp.setTitle(WINDOW_TITLE);

        // 2) Compact floating Approve / Cancel pill positioned away from target.
        CardBundle card = buildCard(req, timeoutSeconds, timeoutMs, defaultApprove, accentColor);
        int cardWidthPx = Math.min(dp(320), Math.max(dp(240), screenW - dp(32)));
        int estimatedCardH = dp(126);
        int anchorY = computeCardTopY(targetBounds, pointerY, screenH, estimatedCardH);

        WindowManager.LayoutParams clp = new WindowManager.LayoutParams(
                cardWidthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        clp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        clp.y = anchorY;
        clp.setTitle(WINDOW_TITLE);

        try {
            wm.addView(hv, hlp);
            highlightView = hv;
            highlightAttached = true;
        } catch (Throwable t) {
            Log.w(TAG, "critical_confirm highlight attach failed: " + t.getClass().getSimpleName());
        }

        try {
            wm.addView(card.root, clp);
            cardView = card.root;
            cardAttached = true;
            card.startCountdown();
        } catch (Throwable t) {
            Log.w(TAG, "critical_confirm card attach failed: " + t.getClass().getSimpleName());
            // Without an interactive prompt we cannot safely hold the owner's decision; fail closed.
            req.resolve(Outcome.INTERRUPTED);
            removeOnMain();
        }
    }

    private void removeOnMain() {
        if (highlightView != null) {
            highlightView.stop();
            if (highlightAttached && wm != null) {
                try {
                    wm.removeViewImmediate(highlightView);
                } catch (Throwable ignored) {
                }
            }
            highlightView = null;
            highlightAttached = false;
        }
        if (cardView != null) {
            Object tag = cardView.getTag();
            if (tag instanceof Runnable) {
                main.removeCallbacks((Runnable) tag);
            }
            if (cardAttached && wm != null) {
                try {
                    wm.removeViewImmediate(cardView);
                } catch (Throwable ignored) {
                }
            }
            cardView = null;
            cardAttached = false;
        }
    }

    private int computeCardTopY(Rect target, int pointerY, int screenH, int cardH) {
        int margin = dp(18);
        int topSafe = dp(56);
        int bottomSafe = screenH - cardH - dp(42);
        int refTop = target != null && !target.isEmpty() ? target.top : pointerY - dp(24);
        int refBottom = target != null && !target.isEmpty() ? target.bottom : pointerY + dp(24);

        // Prefer above the target if there's plenty of room; otherwise below.
        int above = refTop - cardH - margin;
        if (above >= topSafe) return above;
        int below = refBottom + margin;
        if (below <= bottomSafe) return below;
        return Math.max(topSafe, bottomSafe);
    }

    private CardBundle buildCard(
            ActiveRequest req,
            int timeoutSeconds,
            long timeoutMs,
            boolean defaultApprove,
            int accentColor) {
        LinearLayout root = new LinearLayout(service);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(0xEE181C22);
        bg.setStroke(dp(1), accentColor);
        root.setBackground(bg);
        root.setElevation(dp(10));

        // Header row: status dot + localized category title + live seconds badge
        LinearLayout header = new LinearLayout(service);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(service);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(accentColor);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dlp.setMarginEnd(dp(8));
        header.addView(dot, dlp);

        TextView title = new TextView(service);
        title.setText(R.string.critical_confirm_title);
        title.setTextColor(0xFFF1F3F5);
        title.setTextSize(14f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView timerBadge = new TextView(service);
        timerBadge.setTextColor(accentColor);
        timerBadge.setTextSize(13f);
        timerBadge.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(timerBadge);
        root.addView(header);

        // Countdown subtitle
        TextView subtitle = new TextView(service);
        subtitle.setTextColor(0xFFB3BCC6);
        subtitle.setTextSize(12f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(4);
        root.addView(subtitle, slp);

        // Progress bar track + fill
        LinearLayout track = new LinearLayout(service);
        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setCornerRadius(dp(3));
        trackBg.setColor(0xFF2A3038);
        track.setBackground(trackBg);
        View fill = new View(service);
        GradientDrawable fillBg = new GradientDrawable();
        fillBg.setCornerRadius(dp(3));
        fillBg.setColor(accentColor);
        fill.setBackground(fillBg);
        track.addView(fill, new LinearLayout.LayoutParams(0, dp(4), 1f));
        View spacer = new View(service);
        track.addView(spacer, new LinearLayout.LayoutParams(0, dp(4), 0f));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(4));
        tlp.topMargin = dp(10);
        root.addView(track, tlp);

        // Buttons row: Cancel | Approve
        LinearLayout actions = new LinearLayout(service);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(12);

        Button cancelBtn = pillButton(service.getString(R.string.action_cancel),
                0xFF262C34, 0xFF353D47, 0xFFF1F3F5);
        cancelBtn.setOnClickListener(v -> req.resolve(Outcome.CANCELLED));

        Button approveBtn = pillButton(service.getString(R.string.critical_confirm_approve),
                defaultApprove ? 0xFF1F7A31 : 0xFF262C34,
                defaultApprove ? 0xFF2EA043 : 0xFF353D47,
                0xFFFFFFFF);
        approveBtn.setOnClickListener(v -> req.resolve(Outcome.APPROVED));

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        b1.setMarginEnd(dp(8));
        actions.addView(cancelBtn, b1);
        actions.addView(approveBtn, new LinearLayout.LayoutParams(0, dp(40), 1f));
        root.addView(actions, alp);

        long startMs = SystemClock.uptimeMillis();
        Runnable[] tickHolder = new Runnable[1];
        Runnable tick = () -> {
            if (req.done.get()) return;
            long elapsed = SystemClock.uptimeMillis() - startMs;
            long leftMs = Math.max(0L, timeoutMs - elapsed);
            int leftSec = (int) Math.ceil(leftMs / 1000.0);
            float frac = timeoutMs > 0 ? Math.max(0f, Math.min(1f, (float) leftMs / timeoutMs)) : 0f;

            timerBadge.setText(leftSec + "s");
            subtitle.setText(service.getString(
                    defaultApprove ? R.string.critical_confirm_auto_approve_in
                            : R.string.critical_confirm_auto_cancel_in,
                    leftSec));

            LinearLayout.LayoutParams flp = (LinearLayout.LayoutParams) fill.getLayoutParams();
            LinearLayout.LayoutParams slpw = (LinearLayout.LayoutParams) spacer.getLayoutParams();
            flp.weight = frac;
            slpw.weight = 1f - frac;
            fill.setLayoutParams(flp);
            spacer.setLayoutParams(slpw);

            if (leftMs > 0L) {
                main.postDelayed(tickHolder[0], 100L);
            }
        };
        tickHolder[0] = tick;
        root.setTag(tick);

        // Initial text before first tick
        timerBadge.setText(timeoutSeconds + "s");
        subtitle.setText(service.getString(
                defaultApprove ? R.string.critical_confirm_auto_approve_in
                        : R.string.critical_confirm_auto_cancel_in,
                timeoutSeconds));

        return new CardBundle(root, () -> main.post(tick));
    }

    private Button pillButton(String label, int bgColor, int strokeColor, int textColor) {
        Button b = new Button(service);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13f);
        b.setTextColor(textColor);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(bgColor);
        bg.setStroke(dp(1), strokeColor);
        b.setBackground(bg);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }

    /** Synthesizes a subtle, gentle two-note chime (respects silent / vibrate modes). */
    private static void playSoftChimeAsync(Context ctx) {
        Thread t = new Thread(() -> {
            try {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am == null || am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return;

                int totalSamples = (int) (SAMPLE_RATE * 0.28);
                short[] pcm = new short[totalSamples];
                int split = (int) (SAMPLE_RATE * 0.11);
                for (int i = 0; i < totalSamples; i++) {
                    double sec = (double) i / SAMPLE_RATE;
                    double freq = i < split ? 587.33 : 880.0; // gentle D5 -> A5 interval
                    double localT = i < split ? sec : (double) (i - split) / SAMPLE_RATE;
                    double localLen = i < split ? 0.11 : 0.17;
                    double attack = Math.min(1.0, localT / 0.012);
                    double decay = Math.exp(-localT * 11.0 / localLen * 0.28);
                    double env = attack * decay * (1.0 - Math.max(0.0, (localT - localLen + 0.02) / 0.02));
                    double sample = Math.sin(2.0 * Math.PI * freq * localT) * env * 0.18;
                    pcm[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, sample * 32767.0));
                }

                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                AudioFormat format = new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build();
                AudioTrack track = new AudioTrack.Builder()
                        .setAudioAttributes(attrs)
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(pcm.length * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build();
                track.write(pcm, 0, pcm.length);
                track.play();
                Thread.sleep(320L);
                track.stop();
                track.release();
            } catch (Throwable ignored) {
                // Headless / audio unavailable — never block confirmation.
            }
        }, "droidpod-chime");
        t.setDaemon(true);
        t.start();
    }

    private static final class CardBundle {
        final View root;
        final Runnable start;

        CardBundle(View root, Runnable start) {
            this.root = root;
            this.start = start;
        }

        void startCountdown() {
            start.run();
        }
    }

    /**
     * Full-screen non-touchable view drawing a glowing contour matched to the
     * target element's bounds, a countdown progress stroke, and a crisp pointer
     * arrow resting directly on the target.
     */
    private static final class HighlightView extends View {
        private final float density;
        private final RectF box;
        private final float cornerRadius;
        private final float pointerX;
        private final float pointerY;
        private final long timeoutMs;
        private final int accent;
        private final int accentGlow;
        private final ActiveRequest req;
        private final long startedAt = SystemClock.uptimeMillis();

        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pointerFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pointerStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path outlinePath = new Path();
        private final Path progressPath = new Path();
        private final PathMeasure pathMeasure = new PathMeasure();
        private final Path arrowPath = new Path();
        private volatile boolean stopped;

        HighlightView(
                Context ctx,
                float density,
                Rect targetBounds,
                int pointerX,
                int pointerY,
                long timeoutMs,
                int accent,
                int accentGlow,
                ActiveRequest req) {
            super(ctx);
            this.density = density;
            this.timeoutMs = Math.max(1000L, timeoutMs);
            this.accent = accent;
            this.accentGlow = accentGlow;
            this.req = req;
            this.pointerX = pointerX;
            this.pointerY = pointerY;

            float pad = 5f * density;
            if (targetBounds != null && !targetBounds.isEmpty()) {
                this.box = new RectF(
                        targetBounds.left - pad,
                        targetBounds.top - pad,
                        targetBounds.right + pad,
                        targetBounds.bottom + pad);
                float minDim = Math.min(box.width(), box.height());
                // Match pill/capsule shapes closely; use softer corners on tall cards.
                if (minDim <= 64f * density && box.width() > box.height() * 1.3f) {
                    this.cornerRadius = minDim * 0.5f;
                } else {
                    this.cornerRadius = Math.min(minDim * 0.35f, 18f * density);
                }
            } else {
                float r = 28f * density;
                this.box = new RectF(pointerX - r, pointerY - r, pointerX + r, pointerY + r);
                this.cornerRadius = r;
            }

            outlinePath.addRoundRect(box, cornerRadius, cornerRadius, Path.Direction.CW);
            pathMeasure.setPath(outlinePath, true);

            haloPaint.setStyle(Paint.Style.STROKE);
            haloPaint.setColor(accentGlow);

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor((accent & 0x00FFFFFF) | 0x22000000);

            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(2.5f * density);
            trackPaint.setColor((accent & 0x00FFFFFF) | 0x55000000);

            progressPaint.setStyle(Paint.Style.STROKE);
            progressPaint.setStrokeWidth(3.5f * density);
            progressPaint.setStrokeCap(Paint.Cap.ROUND);
            progressPaint.setShader(new LinearGradient(
                    box.left, box.top, box.right, box.bottom, accent, accentGlow, Shader.TileMode.CLAMP));

            pointerFill.setStyle(Paint.Style.FILL);
            pointerFill.setColor(0xFFFFFFFF);
            pointerStroke.setStyle(Paint.Style.STROKE);
            pointerStroke.setStrokeWidth(2.0f * density);
            pointerStroke.setStrokeJoin(Paint.Join.ROUND);
            pointerStroke.setColor(accent);

            buildArrowPath();
        }

        private void buildArrowPath() {
            float s = density;
            arrowPath.reset();
            arrowPath.moveTo(0, 0);
            arrowPath.lineTo(0, 22f * s);
            arrowPath.lineTo(5.8f * s, 16.6f * s);
            arrowPath.lineTo(10.5f * s, 25f * s);
            arrowPath.lineTo(14f * s, 23.2f * s);
            arrowPath.lineTo(9.4f * s, 15f * s);
            arrowPath.lineTo(16.8f * s, 15f * s);
            arrowPath.close();
        }

        void stop() {
            stopped = true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (stopped || req.done.get()) return;
            long elapsed = SystemClock.uptimeMillis() - startedAt;
            float remainingFrac = Math.max(0f, Math.min(1f, 1f - (float) elapsed / timeoutMs));
            float pulse = 0.5f + 0.5f * (float) Math.sin(elapsed * 0.008);

            // Soft tinted inner highlight matching the button shape.
            canvas.drawPath(outlinePath, fillPaint);

            // Breathing outer glow halo matching the shape.
            haloPaint.setStrokeWidth((9f + 4f * pulse) * density);
            haloPaint.setAlpha(Math.round(52 + 38 * pulse));
            canvas.drawPath(outlinePath, haloPaint);

            // Base shape contour.
            canvas.drawPath(outlinePath, trackPaint);

            // Countdown sweep tracing the exact shape perimeter.
            float len = pathMeasure.getLength();
            if (len > 0f && remainingFrac > 0.002f) {
                progressPath.reset();
                pathMeasure.getSegment(0f, len * remainingFrac, progressPath, true);
                canvas.drawPath(progressPath, progressPaint);
            }

            // Sleek cursor pointer resting slightly offset onto the target with gentle breathing bob.
            float bob = (float) Math.sin(elapsed * 0.006) * 2.5f * density;
            canvas.save();
            canvas.translate(pointerX + bob, pointerY + bob);
            canvas.drawPath(arrowPath, pointerFill);
            canvas.drawPath(arrowPath, pointerStroke);
            canvas.restore();

            postInvalidateOnAnimation();
        }
    }
}
