package com.zygisk_enc.RecorderX;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.MediaStore;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.FileProvider;
import java.io.File;

public class RecorderService extends Service {
    private static final String TAG = "RecorderX_Service";
    private static final int NOTIFICATION_ID = 1;
    private static final int SAVED_NOTIFICATION_ID = 2;
    private static final String CHANNEL_ID = "recorder_channel";
    private static final String SAVED_CHANNEL_ID = "saved_channel";

    public static final String ACTION_START = "ACTION_START";
    public static final String ACTION_STOP = "ACTION_STOP";
    public static final String ACTION_PAUSE = "ACTION_PAUSE";
    public static final String ACTION_RESUME = "ACTION_RESUME";
    public static final String ACTION_DELETE = "ACTION_DELETE";
    public static final String ACTION_TOGGLE_BUBBLE = "ACTION_TOGGLE_BUBBLE";
    public static final String ACTION_SYNC_BUBBLE = "ACTION_SYNC_BUBBLE";
    public static final String ACTION_DISABLE_BUBBLE = "ACTION_DISABLE_BUBBLE";
    public static final String EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE";
    public static final String EXTRA_DATA = "EXTRA_DATA";
    public static final String EXTRA_OVERRIDE_RESOLUTION = "EXTRA_OVERRIDE_RESOLUTION";

    private static boolean isRecording = false;
    private static int resultCode;
    private static Intent projectionData;
    private static RecorderService activeInstance;

    public static RecorderService getInstance() {
        return activeInstance;
    }

    public static void refreshFloatingTheme() {
        RecorderService instance = activeInstance;
        if (instance != null && instance.floatingController != null) {
            instance.floatingController.refreshTheme();
        }
    }

    private RecordingSession recordingSession;
    private FloatingController floatingController;
    private boolean isBubbleHidden = false;
    private android.os.PowerManager.WakeLock wakeLock;
    private boolean isTaskRemovedFromRecents = false;
    private volatile int activeSessionAudioSource = -1;
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    @SuppressWarnings("deprecation")
    private void acquireWakeLock() {
        if (wakeLock == null) {
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK | android.os.PowerManager.ON_AFTER_RELEASE, "RecorderX:ScreenWakeLock");
                    wakeLock.acquire(10 * 60 * 60 * 1000L);
                    Log.d(TAG, "Screen WakeLock acquired successfully.");
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to acquire Screen WakeLock", e);
            }
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) {
                    wakeLock.release();
                    Log.d(TAG, "WakeLock released.");
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to release WakeLock", e);
            }
            wakeLock = null;
        }
    }

    public interface RecordingStateListener {
        void onStateChanged(boolean isRecording);
    }

    private static final java.util.List<RecordingStateListener> stateListeners = new java.util.ArrayList<>();

    public static void registerStateListener(RecordingStateListener listener) {
        synchronized (stateListeners) {
            stateListeners.add(listener);
            listener.onStateChanged(isRecording);
        }
    }

    public static void unregisterStateListener(RecordingStateListener listener) {
        synchronized (stateListeners) {
            stateListeners.remove(listener);
        }
    }

    @androidx.annotation.VisibleForTesting
    static void setRecordingForTesting(boolean recording) {
        isRecording = recording;
    }

    @androidx.annotation.VisibleForTesting
    static void resetForTesting() {
        isRecording = false;
        resultCode = 0;
        projectionData = null;
        activeInstance = null;
        synchronized (stateListeners) {
            stateListeners.clear();
        }
    }

    private void notifyStateChanged() {
        mainHandler.post(() -> {
            synchronized (stateListeners) {
                for (RecordingStateListener listener : stateListeners) {
                    listener.onStateChanged(isRecording);
                }
            }
        });
        QuickRecordWidgetProvider.updateAllWidgets(this);
        ControlCenterWidgetProvider.updateAllWidgets(this);
    }

    public static boolean isRecording() { return isRecording; }

    public static void syncFloatingBubble(Context context) {
        SettingsManager settings = new SettingsManager(context);
        boolean wantsStandby = settings.isFloatingControlEnabled()
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(context));
        if (!isRecording && !wantsStandby && activeInstance == null) {
            return;
        }
        Intent intent = new Intent(context, RecorderService.class);
        intent.setAction(ACTION_SYNC_BUBBLE);
        try {
            if (activeInstance == null && wantsStandby) {
                androidx.core.content.ContextCompat.startForegroundService(context, intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to sync floating bubble service: " + e.getMessage());
        }
    }

    private boolean hasOverlayPermission() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(this);
    }

    private void showOrEnsureFloatingController(boolean recording, boolean resetHidden) {
        if (!hasOverlayPermission()) return;
        if (floatingController == null) {
            floatingController = new FloatingController(this);
        }
        floatingController.setRecordingState(recording);
        if (resetHidden) {
            isBubbleHidden = false;
        }
        if (isBubbleHidden) {
            floatingController.hide();
            return;
        }
        floatingController.show();
    }

    private void dismissFloatingController() {
        if (floatingController != null) {
            floatingController.dismiss();
            floatingController = null;
        }
        isBubbleHidden = false;
    }

    private void startStandbyForeground(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    @androidx.annotation.VisibleForTesting
    static int resolveRecordingForegroundServiceTypes(Context context, int audioSource) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return 0;
        }
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Include SYS (2) so live mid-recording mic unmute has microphone FGS capability on A14+
            if ((audioSource == 1 || audioSource == 2 || audioSource == 3)
                    && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        }
        return type;
    }

    private void startRecordingForeground(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            SettingsManager settings = new SettingsManager(this);
            int type = resolveRecordingForegroundServiceTypes(this, settings.getAudioSource());
            startForeground(NOTIFICATION_ID, notification, type);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void syncStandbyOrActiveBubble() {
        SettingsManager settings = new SettingsManager(this);
        boolean enabled = settings.isFloatingControlEnabled() && hasOverlayPermission();
        if (isRecording) {
            if (enabled) {
                showOrEnsureFloatingController(true, false);
            } else {
                dismissFloatingController();
            }
            if (recordingSession != null) {
                updateNotificationPaused(recordingSession.isPaused());
            }
            return;
        }

        if (enabled) {
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
            showOrEnsureFloatingController(false, false);
        } else {
            dismissFloatingController();
            stopForeground(true);
            stopSelf();
        }
    }

    private void finishSessionToStandbyOrStop() {
        SettingsManager settings = new SettingsManager(this);
        if (settings.isFloatingControlEnabled() && hasOverlayPermission()) {
            if (floatingController != null) {
                floatingController.dismissBrushQuietly();
                floatingController.collapse();
            }
            showOrEnsureFloatingController(false, true);
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
        } else {
            dismissFloatingController();
            stopForeground(true);
            stopSelf();
            if (isTaskRemovedFromRecents || !MainActivity.isActivityVisible()) {
                MainActivity.finishIfOpen();
            }
        }
    }

    public static void setProjectionData(int code, Intent data) {
        resultCode = code;
        projectionData = data;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleManager.updateResources(newBase));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        Log.d(TAG, "onStartCommand: Action = " + action);

        if (ACTION_START.equals(action)) {
            createNotificationChannels();
            Notification notification = createNotification();
            try {
                startRecordingForeground(notification);
                startRecording(intent);
            } catch (Exception e) {
                Log.e(TAG, "Failed to start foreground service", e);
                finishSessionToStandbyOrStop();
            }
        } else if (ACTION_SYNC_BUBBLE.equals(action)) {
            syncStandbyOrActiveBubble();
        } else if (ACTION_DISABLE_BUBBLE.equals(action)) {
            new SettingsManager(this).setFloatingControlEnabled(false);
            ControlCenterWidgetProvider.updateAllWidgets(this);
            syncStandbyOrActiveBubble();
        } else if (ACTION_STOP.equals(action)) {
            stopRecording();
        } else if (ACTION_PAUSE.equals(action)) {
            pauseRecording();
        } else if (ACTION_RESUME.equals(action)) {
            resumeRecording();
        } else if (ACTION_TOGGLE_BUBBLE.equals(action)) {
            toggleBubbleVisibility();
        } else if (ACTION_DELETE.equals(action)) {
            String deleteUriStr = intent.getStringExtra("delete_uri");
            String deletePath = intent.getStringExtra("delete_path");
            deleteRecordingFile(deleteUriStr, deletePath);
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.cancel(SAVED_NOTIFICATION_ID);
            }
            if (!isRecording && (!new SettingsManager(this).isFloatingControlEnabled() || !hasOverlayPermission() || floatingController == null)) {
                stopForeground(true);
                stopSelf();
            }
        } else {
            stopIdleServiceIfNoStandby();
        }

        return START_NOT_STICKY;
    }

    private void stopIdleServiceIfNoStandby() {
        if (isRecording || recordingSession != null) return;
        SettingsManager settings = new SettingsManager(this);
        if (settings.isFloatingControlEnabled() && hasOverlayPermission() && floatingController != null) {
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
        } else {
            dismissFloatingController();
            stopForeground(true);
            stopSelf();
        }
    }

    private void toggleBubbleVisibility() {
        if (!isRecording && recordingSession == null) {
            SettingsManager settings = new SettingsManager(this);
            if (!settings.isFloatingControlEnabled() || !hasOverlayPermission()) {
                stopIdleServiceIfNoStandby();
                return;
            }
        }
        if (floatingController == null) {
            if (!hasOverlayPermission()) {
                Log.w(TAG, "Cannot show floating control: overlay permission not granted");
                return;
            }
            showOrEnsureFloatingController(isRecording, true);
        } else {
            isBubbleHidden = !isBubbleHidden;
            if (isBubbleHidden) {
                floatingController.hide();
            } else {
                floatingController.setRecordingState(isRecording);
                floatingController.show();
            }
        }
        if (isRecording) {
            updateNotificationPaused(recordingSession != null && recordingSession.isPaused());
        } else {
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
        }
    }

    private void startRecording(Intent intent) {
        if (isRecording) return;

        if (recordingSession != null) {
            Log.w(TAG, "Releasing a leftover session before starting a new one");
            recordingSession.stop();
            recordingSession = null;
        }

        int currentResultCode = intent != null ? intent.getIntExtra(EXTRA_RESULT_CODE, resultCode) : resultCode;
        Intent currentData = intent != null ? intent.getParcelableExtra(EXTRA_DATA) : null;
        if (currentData == null) currentData = projectionData;
        // Consume single-use projection token immediately so Binder proxy is not retained statically
        projectionData = null;
        resultCode = 0;

        Log.d(TAG, "Acquiring MediaProjection with ResultCode=" + currentResultCode);
        android.media.projection.MediaProjectionManager projectionManager = (android.media.projection.MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        android.media.projection.MediaProjection mediaProjection = projectionManager != null ? projectionManager.getMediaProjection(currentResultCode, currentData) : null;

        if (mediaProjection != null) {
            Log.i(TAG, "Starting recording session...");
            SettingsManager settings = new SettingsManager(this);
            activeSessionAudioSource = settings.getAudioSource();
            int overrideResolution = intent != null ? intent.getIntExtra(EXTRA_OVERRIDE_RESOLUTION, -1) : -1;
            recordingSession = new RecordingSession(this, mediaProjection, settings);
            if (overrideResolution != -1) {
                recordingSession.setResolutionOverride(overrideResolution);
            }
            recordingSession.setListener(() -> {
                Log.i(TAG, "Listener: System stopped projection. Terminating service...");
                stopRecording();
            });
            try {
                recordingSession.start();
                acquireWakeLock();
                isRecording = true;
                isTaskRemovedFromRecents = false;
                isBubbleHidden = false;
                notifyStateChanged();

                if (settings.isFloatingControlEnabled() && hasOverlayPermission()) {
                    showOrEnsureFloatingController(true, true);
                } else {
                    dismissFloatingController();
                }

                if (settings.isCameraOverlayEnabled()) {
                    if (hasOverlayPermission()) {
                        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            CameraOverlayController.getInstance(this).show();
                        }
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error in startRecording", e);
                if (recordingSession != null) {
                    recordingSession.stop();
                    recordingSession = null;
                }
                if (isRecording) {
                    isRecording = false;
                    notifyStateChanged();
                }
                activeSessionAudioSource = -1;
                releaseWakeLock();
                finishSessionToStandbyOrStop();
            }
        } else {
            Log.e(TAG, "MediaProjection unavailable, aborting");
            finishSessionToStandbyOrStop();
        }
    }

    private void stopRecording() {
        if (!isRecording && recordingSession == null) {
            stopIdleServiceIfNoStandby();
            return;
        }
        Log.i(TAG, "Stopping recording service...");

        if (CameraOverlayController.isOverlayShowing()) {
            CameraOverlayController.getInstance(this).dismiss();
        }

        if (recordingSession != null) {
            String saveDisplayPath = recordingSession.getEffectiveSaveDisplayPath();
            recordingSession.stop();
            String lastPath = recordingSession.getOutputFilePath();
            Uri lastUri = recordingSession.getOutputUri();
            recordingSession = null;

            if (lastPath != null || lastUri != null) {
                showSavedNotification(lastPath, lastUri, saveDisplayPath);
            }
        }

        isRecording = false;
        activeSessionAudioSource = -1;
        notifyStateChanged();
        releaseWakeLock();
        finishSessionToStandbyOrStop();
    }

    public boolean isPaused() {
        return recordingSession != null && recordingSession.isPaused();
    }

    public long getActiveRecordingDurationMs() {
        return recordingSession != null ? recordingSession.getActiveDurationMs() : 0;
    }

    public void takeScreenshot(Runnable onCompleted) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            RecorderAccessibilityService serviceInstance = RecorderAccessibilityService.getInstance();
            if (serviceInstance != null) {
                boolean success = serviceInstance.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT);
                if (success) {
                    Log.i(TAG, "System screenshot triggered via accessibility service");
                } else {
                    Log.e(TAG, "Failed to trigger system screenshot via accessibility service");
                }
                if (onCompleted != null) onCompleted.run();
            } else {
                mainHandler.post(() -> {
                    android.widget.Toast.makeText(getApplicationContext(), R.string.toast_accessibility_permission_screenshot, android.widget.Toast.LENGTH_LONG).show();
                    try {
                        Intent intent = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(intent);
                    } catch (Exception e) {
                        Log.e(TAG, "Could not launch accessibility settings", e);
                    }
                });
                if (onCompleted != null) onCompleted.run();
            }
        } else {
            if (recordingSession != null) {
                recordingSession.takeScreenshot(onCompleted);
            } else {
                if (onCompleted != null) onCompleted.run();
            }
        }
    }

    public boolean isMicMuted() {
        return recordingSession != null ? recordingSession.isMicMuted() : true;
    }

    public void setMicMuted(boolean muted) {
        if (recordingSession != null) {
            recordingSession.setMicMuted(muted);
        }
        if (floatingController != null) {
            floatingController.updateMicState();
        }
    }

    public void updateCameraState() {
        if (floatingController != null) {
            floatingController.updateCameraState();
        }
    }

    public FloatingController getFloatingController() {
        return floatingController;
    }

    public static int getActiveSessionAudioSource() {
        RecorderService instance = activeInstance;
        return instance != null ? instance.activeSessionAudioSource : -1;
    }

    public boolean isAudioSourceSystem() {
        int source = activeSessionAudioSource != -1 ? activeSessionAudioSource : new SettingsManager(this).getAudioSource();
        return source == 2 || source == 3;
    }

    public void pauseRecording() {
        if (recordingSession != null) {
            recordingSession.pause();
            updateNotificationPaused(true);
            if (floatingController != null) {
                floatingController.updatePauseState(true);
            }
        } else {
            stopIdleServiceIfNoStandby();
        }
    }

    public void resumeRecording() {
        if (recordingSession != null) {
            recordingSession.resume();
            updateNotificationPaused(false);
            if (floatingController != null) {
                floatingController.updatePauseState(false);
            }
        } else {
            stopIdleServiceIfNoStandby();
        }
    }

    public void stopRecordingExternally() {
        stopRecording();
    }

    private void updateNotificationPaused(boolean paused) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            Notification notification = createActiveNotification(paused);
            manager.notify(NOTIFICATION_ID, notification);
        }
    }

    private void showSavedNotification(String path, Uri uri, String saveDisplayPath) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        
        Intent openIntent = new Intent(Intent.ACTION_VIEW);
        Bitmap thumbnail = null;

        try {
            if (uri != null) {
                openIntent.setDataAndType(uri, "video/mp4");
                openIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        thumbnail = getContentResolver().loadThumbnail(uri, new android.util.Size(512, 384), null);
                    } catch (Exception e) {
                        // MediaStore might not have indexed it yet. Fallback to Retriever with bounded size.
                        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
                        try {
                            retriever.setDataSource(this, uri);
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                                thumbnail = retriever.getScaledFrameAtTime(
                                        -1L,
                                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                        512,
                                        384);
                            } else {
                                Bitmap rawFrame = retriever.getFrameAtTime();
                                if (rawFrame != null) {
                                    thumbnail = ThumbnailUtils.extractThumbnail(
                                            rawFrame, 512, 384, ThumbnailUtils.OPTIONS_RECYCLE_INPUT);
                                }
                            }
                        } catch (Exception ignored) {
                            Log.w(TAG, "Thumbnail generation skipped (video likely too short or empty).");
                        } finally {
                            try { retriever.release(); } catch (Exception ignored) {}
                        }
                    }
                }
            } else if (path != null) {
                File file = new File(path);
                Uri fileUri = FileProvider.getUriForFile(this, getPackageName() + ".provider", file);
                openIntent.setDataAndType(fileUri, "video/mp4");
                openIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                thumbnail = ThumbnailUtils.createVideoThumbnail(path, MediaStore.Video.Thumbnails.MINI_KIND);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to attach thumbnail to notification: " + e.getMessage());
        }

        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        
        Intent deleteIntent = new Intent(this, NotificationActionReceiver.class);
        deleteIntent.setAction(NotificationActionReceiver.ACTION_DELETE_RECORDING);
        if (uri != null) {
            deleteIntent.putExtra(NotificationActionReceiver.EXTRA_DELETE_URI, uri.toString());
        }
        if (path != null) {
            deleteIntent.putExtra(NotificationActionReceiver.EXTRA_DELETE_PATH, path);
        }
        PendingIntent deletePendingIntent = PendingIntent.getBroadcast(
            this,
            6,
            deleteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        String resolvedDir = (saveDisplayPath != null && !saveDisplayPath.isEmpty())
                ? saveDisplayPath
                : new SettingsManager(this).getSaveDirectoryDisplayPath();

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, SAVED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_record)
            .setContentTitle(getString(R.string.notification_saved_title))
            .setContentText(RecordingStorageHelper.formatNotificationSavedText(this, resolvedDir))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .addAction(0, getString(R.string.notification_action_delete), deletePendingIntent);

        if (thumbnail != null) {
            builder.setLargeIcon(thumbnail);
            builder.setStyle(new NotificationCompat.BigPictureStyle()
                .bigPicture(thumbnail)
                .bigLargeIcon(null));
        }

        try {
            if (manager != null) {
                manager.notify(SAVED_NOTIFICATION_ID, builder.build());
            }
        } finally {
            if (thumbnail != null && !thumbnail.isRecycled()) {
                thumbnail.recycle();
            }
        }
    }

    private void deleteRecordingFile(String uriStr, String path) {
        try {
            Uri uri = (uriStr != null && !uriStr.isEmpty()) ? Uri.parse(uriStr) : null;
            boolean deleted = RecordingStorageHelper.deleteOutput(this, uri, path);
            Log.i(TAG, "Delete recording result=" + deleted + ", uri=" + uriStr + ", path=" + path);
            if (deleted) {
                mainHandler.post(() -> {
                    android.widget.Toast.makeText(getApplicationContext(), R.string.toast_recording_deleted, android.widget.Toast.LENGTH_SHORT).show();
                });
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to delete recording file", e);
        }
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            
            NotificationChannel serviceChannel = new NotificationChannel(CHANNEL_ID, getString(R.string.channel_recorder_service), NotificationManager.IMPORTANCE_DEFAULT);
            manager.createNotificationChannel(serviceChannel);
            
            NotificationChannel savedChannel = new NotificationChannel(SAVED_CHANNEL_ID, getString(R.string.channel_recording_saved), NotificationManager.IMPORTANCE_HIGH);
            manager.createNotificationChannel(savedChannel);
        }
    }

    private Notification createNotification() {
        return createActiveNotification(false);
    }

    private Notification createStandbyNotification() {
        Intent appIntent = new Intent(this, MainActivity.class);
        appIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent appPendingIntent = PendingIntent.getActivity(
            this,
            5,
            appIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        Intent recIntent = new Intent(this, RequestCaptureActivity.class);
        recIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        PendingIntent recPendingIntent = PendingIntent.getActivity(
            this,
            3,
            recIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        Intent offIntent = new Intent(this, RecorderService.class);
        offIntent.setAction(ACTION_DISABLE_BUBBLE);
        PendingIntent offPendingIntent = PendingIntent.getService(
            this,
            4,
            offIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_standby_title))
            .setContentText(getString(R.string.notification_standby_text))
            .setSmallIcon(R.drawable.ic_record)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(appPendingIntent)
            .addAction(0, getString(R.string.start_recording), recPendingIntent)
            .addAction(0, getString(R.string.notification_action_off), offPendingIntent)
            .build();
    }

    private Notification createActiveNotification(boolean paused) {
        Intent stopIntent = new Intent(this, RecorderService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        Intent pauseIntent = new Intent(this, RecorderService.class);
        pauseIntent.setAction(paused ? ACTION_RESUME : ACTION_PAUSE);
        PendingIntent pausePendingIntent = PendingIntent.getService(
            this,
            1,
            pauseIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        SettingsManager settings = new SettingsManager(this);
        boolean enabledInSettings = settings.isFloatingControlEnabled();

        Intent bubbleIntent = new Intent(this, RecorderService.class);
        bubbleIntent.setAction(ACTION_TOGGLE_BUBBLE);
        PendingIntent bubblePendingIntent = PendingIntent.getService(
            this,
            2,
            bubbleIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        String title = paused ? getString(R.string.notification_paused_title) : getString(R.string.notification_active_title);
        String actionLabel = paused ? getString(R.string.notification_action_resume) : getString(R.string.notification_action_pause);

        String bubbleLabel;
        if (enabledInSettings) {
            bubbleLabel = isBubbleHidden ? getString(R.string.notification_action_show) : getString(R.string.notification_action_hide);
        } else {
            boolean isCurrentlyActive = (floatingController != null && !isBubbleHidden);
            bubbleLabel = isCurrentlyActive ? getString(R.string.notification_action_off) : getString(R.string.notification_action_bubble);
        }

        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setSmallIcon(R.drawable.ic_record)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, actionLabel, pausePendingIntent)
            .addAction(0, getString(R.string.stop_recording), stopPendingIntent)
            .addAction(0, bubbleLabel, bubblePendingIntent)
            .build();
    }

    @Override
    public void onDestroy() {
        activeInstance = null;
        mainHandler.removeCallbacksAndMessages(null);
        projectionData = null;
        resultCode = 0;
        if (floatingController != null) {
            floatingController.dismiss();
            floatingController = null;
        }
        if (CameraOverlayController.isOverlayShowing()) {
            CameraOverlayController.getInstance(this).dismiss();
        }
        if (recordingSession != null) {
            recordingSession.stop();
            recordingSession = null;
        }
        if (isRecording) {
            isRecording = false;
            notifyStateChanged();
        }
        activeSessionAudioSource = -1;
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Log.d(TAG, "onTaskRemoved: Task removed from Recents.");
        if (isRecording) {
            isTaskRemovedFromRecents = true;
            Log.i(TAG, "onTaskRemoved: App swiped from Recents while recording.");
        } else if (new SettingsManager(this).isFloatingControlEnabled() && hasOverlayPermission() && floatingController != null) {
            Log.i(TAG, "onTaskRemoved: Keeping standby floating bubble active.");
        } else {
            Log.i(TAG, "onTaskRemoved: Not recording, stopping service.");
            stopForeground(true);
            stopSelf();
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return null; }
}
