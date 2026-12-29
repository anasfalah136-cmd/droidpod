package me.hyunseob.droidpod;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/**
 * Receives one-shot command results back from Termux's RunCommandService.
 * Non-exported; only reachable through the explicit PendingIntent created by {@link TermuxRunner}.
 */
public final class TermuxResultService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String requestId = intent.getStringExtra(TermuxRunner.EXTRA_REQUEST_ID);
            Bundle result = intent.getBundleExtra(TermuxRunner.EXTRA_RESULT_BUNDLE);
            TermuxRunner.deliverResult(requestId, result);
        }
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
