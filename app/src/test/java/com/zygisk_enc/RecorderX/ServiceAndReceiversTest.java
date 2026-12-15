package com.zygisk_enc.RecorderX;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNotificationManager;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ServiceAndReceiversTest {

    private Application app;

    @Before
    public void setUp() {
        app = ApplicationProvider.getApplicationContext();
        app.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE).edit().clear().commit();
        app.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        RecorderService.resetForTesting();
        RequestCaptureActivity.resetForTesting();
        NotificationActionReceiver.resetForTesting();
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA);
    }

    @After
    public void tearDown() {
        RecorderService.resetForTesting();
        RequestCaptureActivity.resetForTesting();
        NotificationActionReceiver.resetForTesting();
    }

    @Test
    public void resolveForegroundServiceTypesIncludesMicrophoneForSysWhenGranted() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        int sysTypes = RecorderService.resolveRecordingForegroundServiceTypes(app, 2); // SYS
        assertTrue((sysTypes & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0);
        assertTrue((sysTypes & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0);
        assertEquals(0, sysTypes & ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);

        int offTypes = RecorderService.resolveRecordingForegroundServiceTypes(app, 0); // OFF
        assertTrue((offTypes & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0);
        assertEquals(0, offTypes & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
    }

    @Test
    public void resolveForegroundServiceTypesIncludesCameraWhenGrantedAndOmitsMicWhenDenied() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CAMERA);
        int types = RecorderService.resolveRecordingForegroundServiceTypes(app, 3); // SYS+MIC, no mic perm
        assertTrue((types & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0);
        assertEquals(0, types & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        assertTrue((types & ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0);
    }

    @Test
    public void stateListenerRegistrationReceivesInitialAndUnregisteredStopsUpdates() {
        List<Boolean> events = new ArrayList<>();
        RecorderService.setRecordingForTesting(true);
        RecorderService.RecordingStateListener listener = events::add;
        RecorderService.registerStateListener(listener);
        assertEquals(1, events.size());
        assertTrue(events.get(0));

        RecorderService.unregisterStateListener(listener);
        RecorderService.resetForTesting();
        assertEquals(1, events.size());
    }

    @Test
    public void notificationActionReceiverDeletesFileCancelsNotificationAndFinishesPendingResult() throws Exception {
        File temp = File.createTempFile("recx_delete_", ".mp4", app.getCacheDir());
        assertTrue(temp.exists());

        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        ShadowNotificationManager shadowNm = Shadows.shadowOf(nm);
        nm.notify(NotificationActionReceiver.SAVED_NOTIFICATION_ID, new android.app.Notification.Builder(app, "ch").build());
        assertEquals(1, shadowNm.size());

        NotificationActionReceiver.setExecutorsForTesting(Runnable::run, Runnable::run);
        NotificationActionReceiver receiver = spy(new NotificationActionReceiver());
        BroadcastReceiver.PendingResult pendingResult = mock(BroadcastReceiver.PendingResult.class);
        doReturn(pendingResult).when(receiver).goAsync();

        Intent deleteIntent = new Intent(NotificationActionReceiver.ACTION_DELETE_RECORDING);
        deleteIntent.putExtra(NotificationActionReceiver.EXTRA_DELETE_PATH, temp.getAbsolutePath());
        receiver.onReceive(app, deleteIntent);

        assertFalse(temp.exists());
        assertEquals(0, shadowNm.size());
        verify(pendingResult).finish();
        assertEquals(app.getString(R.string.toast_recording_deleted), ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void requestCaptureActivityCameraFlowRespectsInjectedPermissionChecker() {
        RequestCaptureActivity.setPermissionCheckerForTesting((ctx, perm) -> true);
        Intent intent = new Intent(app, RequestCaptureActivity.class);
        intent.setAction(RequestCaptureActivity.ACTION_REQUEST_CAMERA);

        try (ActivityController<RequestCaptureActivity> controller =
                     Robolectric.buildActivity(RequestCaptureActivity.class, intent).create()) {
            Activity activity = controller.get();
            assertTrue(activity.isFinishing());
            assertTrue(new SettingsManager(app).isCameraOverlayEnabled());
            assertEquals(app.getString(R.string.toast_camera_armed), ShadowToast.getTextOfLatestToast());
        }
    }

    @Test
    public void requestCaptureActivityRequestsPermissionWhenDeniedAndTracksProjectionFlag() {
        RequestCaptureActivity.setPermissionCheckerForTesting((ctx, perm) -> false);
        Intent camIntent = new Intent(app, RequestCaptureActivity.class);
        camIntent.setAction(RequestCaptureActivity.ACTION_REQUEST_CAMERA);
        try (ActivityController<RequestCaptureActivity> controller =
                     Robolectric.buildActivity(RequestCaptureActivity.class, camIntent).create()) {
            assertFalse(controller.get().isFinishing());
        }

        Intent captureIntent = new Intent(app, RequestCaptureActivity.class);
        captureIntent.putExtra(RecorderService.EXTRA_OVERRIDE_RESOLUTION, 3);
        ActivityController<RequestCaptureActivity> captureController =
                Robolectric.buildActivity(RequestCaptureActivity.class, captureIntent).create();
        assertTrue(RequestCaptureActivity.isRequestingForTesting());

        captureController.get().finish();
        captureController.destroy();
        assertFalse(RequestCaptureActivity.isRequestingForTesting());
    }
}
