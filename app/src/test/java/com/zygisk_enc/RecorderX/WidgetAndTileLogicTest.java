package com.zygisk_enc.RecorderX;

import android.Manifest;
import android.app.Application;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.service.quicksettings.Tile;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.RemoteViews;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class WidgetAndTileLogicTest {

    private Context context;
    private SettingsManager settingsManager;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        RecorderService.resetForTesting();
        settingsManager = new SettingsManager(context);
    }

    @After
    public void tearDown() {
        RecorderService.resetForTesting();
        context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void quickRecordWidgetRendersRecAndStopStates() {
        AppWidgetManager mockManager = mock(AppWidgetManager.class);
        ArgumentCaptor<RemoteViews> captor = ArgumentCaptor.forClass(RemoteViews.class);

        RecorderService.setRecordingForTesting(false);
        QuickRecordWidgetProvider.updateWidget(context, mockManager, 1);
        verify(mockManager).updateAppWidget(eq(1), captor.capture());

        View idleView = captor.getValue().apply(context, new FrameLayout(context));
        TextView idleLabel = idleView.findViewById(R.id.widgetQuickRecordText);
        assertEquals(context.getString(R.string.widget_btn_rec), idleLabel.getText().toString());

        RecorderService.setRecordingForTesting(true);
        QuickRecordWidgetProvider.updateWidget(context, mockManager, 2);
        verify(mockManager).updateAppWidget(eq(2), captor.capture());

        View recView = captor.getValue().apply(context, new FrameLayout(context));
        TextView recLabel = recView.findViewById(R.id.widgetQuickRecordText);
        assertEquals(context.getString(R.string.widget_btn_stop), recLabel.getText().toString());
    }

    @Test
    public void controlCenterWidgetCyclesAudioAndOrientationAndUpdatesViews() {
        Shadows.shadowOf((Application) context).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ControlCenterWidgetProvider provider = new ControlCenterWidgetProvider();

        settingsManager.setAudioSource(2); // SYS
        provider.onReceive(context, new Intent(ControlCenterWidgetProvider.ACTION_TOGGLE_AUDIO));
        assertEquals(3, settingsManager.getAudioSource()); // SYS+MIC

        provider.onReceive(context, new Intent(ControlCenterWidgetProvider.ACTION_TOGGLE_AUDIO));
        assertEquals(2, settingsManager.getAudioSource()); // SYS

        settingsManager.setOrientation(1); // Portrait
        provider.onReceive(context, new Intent(ControlCenterWidgetProvider.ACTION_TOGGLE_ORIENT));
        assertEquals(2, settingsManager.getOrientation()); // Landscape

        provider.onReceive(context, new Intent(ControlCenterWidgetProvider.ACTION_TOGGLE_ORIENT));
        assertEquals(1, settingsManager.getOrientation()); // Portrait

        AppWidgetManager mockManager = mock(AppWidgetManager.class);
        ArgumentCaptor<RemoteViews> captor = ArgumentCaptor.forClass(RemoteViews.class);
        settingsManager.setAudioSource(3);
        settingsManager.setOrientation(2);
        ControlCenterWidgetProvider.updateWidget(context, mockManager, 10);
        verify(mockManager).updateAppWidget(eq(10), captor.capture());

        View applied = captor.getValue().apply(context, new FrameLayout(context));
        assertEquals(context.getString(R.string.widget_btn_audio_mix),
                ((TextView) applied.findViewById(R.id.widgetAudioLabel)).getText().toString());
        assertEquals(context.getString(R.string.widget_btn_landscape),
                ((TextView) applied.findViewById(R.id.widgetOrientLabel)).getText().toString());
    }

    @Test
    public void recorderTileServiceReflectsIdleAndRecordingStates() {
        RecorderTileService tileService = spy(Robolectric.buildService(RecorderTileService.class).create().get());
        Tile mockTile = mock(Tile.class);
        doReturn(mockTile).when(tileService).getQsTile();

        RecorderService.setRecordingForTesting(false);
        tileService.onStartListening();
        verify(mockTile).setState(Tile.STATE_INACTIVE);
        verify(mockTile).setLabel(context.getString(R.string.qs_record_screen));

        RecorderService.setRecordingForTesting(true);
        tileService.onStartListening();
        verify(mockTile).setState(Tile.STATE_ACTIVE);
        verify(mockTile).setLabel(context.getString(R.string.stop_recording));
    }
}
