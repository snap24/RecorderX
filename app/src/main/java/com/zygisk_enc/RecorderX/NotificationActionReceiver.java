package com.zygisk_enc.RecorderX;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import java.util.concurrent.Executor;

/**
 * Handles saved-notification actions safely in the background via BroadcastReceiver + goAsync(),
 * avoiding Android 8+ background service start restrictions after RecorderService stops.
 */
public class NotificationActionReceiver extends BroadcastReceiver {
    private static final String TAG = "RecorderX_NotifRx";
    public static final String ACTION_DELETE_RECORDING = "com.zygisk_enc.RecorderX.ACTION_DELETE_RECORDING";
    public static final String EXTRA_DELETE_URI = "delete_uri";
    public static final String EXTRA_DELETE_PATH = "delete_path";
    public static final int SAVED_NOTIFICATION_ID = 2;

    private static final Executor DEFAULT_BACKGROUND_EXECUTOR =
            runnable -> new Thread(runnable, "NotifDeleteThread").start();
    private static final Executor DEFAULT_MAIN_EXECUTOR =
            runnable -> new Handler(Looper.getMainLooper()).post(runnable);

    private static volatile Executor backgroundExecutor = DEFAULT_BACKGROUND_EXECUTOR;
    private static volatile Executor mainExecutor = DEFAULT_MAIN_EXECUTOR;

    @VisibleForTesting
    static void setExecutorsForTesting(@Nullable Executor bgExecutor, @Nullable Executor uiExecutor) {
        backgroundExecutor = bgExecutor != null ? bgExecutor : DEFAULT_BACKGROUND_EXECUTOR;
        mainExecutor = uiExecutor != null ? uiExecutor : DEFAULT_MAIN_EXECUTOR;
    }

    @VisibleForTesting
    static void resetForTesting() {
        backgroundExecutor = DEFAULT_BACKGROUND_EXECUTOR;
        mainExecutor = DEFAULT_MAIN_EXECUTOR;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ACTION_DELETE_RECORDING.equals(intent.getAction())) return;

        final Context appContext = LocaleManager.updateResources(context.getApplicationContext());
        final String uriStr = intent.getStringExtra(EXTRA_DELETE_URI);
        final String path = intent.getStringExtra(EXTRA_DELETE_PATH);

        NotificationManager manager = (NotificationManager) appContext.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(SAVED_NOTIFICATION_ID);
        }

        final PendingResult pendingResult = goAsync();
        backgroundExecutor.execute(() -> {
            try {
                Uri uri = (uriStr != null && !uriStr.isEmpty()) ? Uri.parse(uriStr) : null;
                boolean deleted = RecordingStorageHelper.deleteOutput(appContext, uri, path);
                Log.i(TAG, "Delete recording result=" + deleted + ", uri=" + uriStr + ", path=" + path);
                if (deleted) {
                    mainExecutor.execute(() ->
                            Toast.makeText(appContext, R.string.toast_recording_deleted, Toast.LENGTH_SHORT).show());
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to delete recording file", e);
            } finally {
                if (pendingResult != null) {
                    pendingResult.finish();
                }
            }
        });
    }
}
