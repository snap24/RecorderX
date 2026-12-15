package com.zygisk_enc.RecorderX;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.MotionEvent;
import androidx.core.content.ContextCompat;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class OverlayMathAndWidgetsTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void settingsManager_allResolutionPresetsProduceValidAlignedBounds() {
        SettingsManager settings = new SettingsManager(context);
        assertTrue(settings.getDynamicMaxFps() >= 24);

        for (int orient = 1; orient <= 2; orient++) {
            settings.setOrientation(orient);
            for (int preset = 0; preset <= 5; preset++) {
                int[] dims = settings.getResolutionDimensions(preset, 16, 16);
                assertTrue("Width must be positive", dims[0] > 0);
                assertTrue("Height must be positive", dims[1] > 0);
                assertEquals(0, dims[0] % 16);
                assertEquals(0, dims[1] % 16);
                if (orient == 1) {
                    assertTrue(dims[1] >= dims[0]);
                } else {
                    assertTrue(dims[0] >= dims[1]);
                }
            }
        }
    }

    @Test
    public void controlCenterWidget_togglesAudioAndOrientationSettings() {
        SettingsManager settings = new SettingsManager(context);
        ControlCenterWidgetProvider provider = new ControlCenterWidgetProvider();

        settings.setAudioSource(3);
        provider.onReceive(context, new Intent(ControlCenterWidgetProvider.ACTION_TOGGLE_AUDIO));
        assertEquals(2, settings.getAudioSource());

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            provider.onReceive(context, new Intent(ControlCenterWidgetProvider.ACTION_TOGGLE_AUDIO));
            assertEquals(3, settings.getAudioSource());
        }

        settings.setOrientation(1);
        provider.onReceive(context, new Intent(ControlCenterWidgetProvider.ACTION_TOGGLE_ORIENT));
        assertEquals(2, settings.getOrientation());
    }

    @Test
    public void drawingOverlayView_handlesPortraitAndLandscapeBoundsAndGestures() {
        DrawingOverlayView overlay = new DrawingOverlayView(context);
        overlay.layout(0, 0, 360, 640);
        overlay.setMode(DrawingOverlayView.Mode.RECTANGLE);

        overlay.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 20f, 20f, 0));
        overlay.onTouchEvent(MotionEvent.obtain(0L, 10L, MotionEvent.ACTION_MOVE, 220f, 320f, 0));
        overlay.onTouchEvent(MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, 220f, 320f, 0));
        assertEquals(1, overlay.getDrawnItems().size());

        overlay.layout(0, 0, 640, 360);
        overlay.setMode(DrawingOverlayView.Mode.MOVE);
        overlay.onTouchEvent(MotionEvent.obtain(0L, 30L, MotionEvent.ACTION_DOWN, 100f, 100f, 0));
        overlay.onTouchEvent(MotionEvent.obtain(0L, 40L, MotionEvent.ACTION_MOVE, 180f, 140f, 0));
        overlay.onTouchEvent(MotionEvent.obtain(0L, 50L, MotionEvent.ACTION_UP, 180f, 140f, 0));
        assertTrue(overlay.getDrawnItems().get(0).contains(200f, 200f));

        Bitmap bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        overlay.draw(new Canvas(bitmap));
        bitmap.recycle();

        overlay.undo();
        assertEquals(0, overlay.getDrawnItems().size());
    }
}
