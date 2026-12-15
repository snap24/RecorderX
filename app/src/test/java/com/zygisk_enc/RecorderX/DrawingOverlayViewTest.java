package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.MotionEvent;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DrawingOverlayViewTest {

    private DrawingOverlayView view;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        view = new DrawingOverlayView(context);
        view.layout(0, 0, 1080, 1920);
    }

    private static MotionEvent event(int action, float x, float y) {
        return MotionEvent.obtain(0L, 0L, action, x, y, 0);
    }

    @Test
    public void passthroughModeIgnoresTouchEvents() {
        view.setMode(DrawingOverlayView.Mode.PASSTHROUGH);
        assertFalse(view.onTouchEvent(event(MotionEvent.ACTION_DOWN, 100f, 100f)));
        assertEquals(0, view.getDrawnItems().size());
    }

    @Test
    public void tinyTapDoesNotCreateEmptyItemAndDragCommitsShape() {
        view.setMode(DrawingOverlayView.Mode.RECTANGLE);
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, 50f, 50f));
        view.onTouchEvent(event(MotionEvent.ACTION_UP, 51f, 51f));
        assertEquals(0, view.getDrawnItems().size());

        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, 50f, 50f));
        view.onTouchEvent(event(MotionEvent.ACTION_MOVE, 150f, 150f));
        view.onTouchEvent(event(MotionEvent.ACTION_UP, 150f, 150f));
        assertEquals(1, view.getDrawnItems().size());
    }

    @Test
    public void actionCancelAbortsActiveStrokeWithoutAddingItem() {
        view.setMode(DrawingOverlayView.Mode.FREEHAND);
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f));
        view.onTouchEvent(event(MotionEvent.ACTION_MOVE, 60f, 60f));
        view.onTouchEvent(event(MotionEvent.ACTION_CANCEL, 60f, 60f));
        assertEquals(0, view.getDrawnItems().size());
    }

    @Test
    public void undoAndClearManageDrawnItems() {
        view.setMode(DrawingOverlayView.Mode.LINE);
        for (int i = 0; i < 3; i++) {
            view.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f + i * 20));
            view.onTouchEvent(event(MotionEvent.ACTION_MOVE, 110f, 10f + i * 20));
            view.onTouchEvent(event(MotionEvent.ACTION_UP, 110f, 10f + i * 20));
        }
        assertEquals(3, view.getDrawnItems().size());

        view.undo();
        assertEquals(2, view.getDrawnItems().size());

        view.clear();
        assertEquals(0, view.getDrawnItems().size());
    }

    @Test
    public void drawnItemsAreCappedAt100() {
        view.setMode(DrawingOverlayView.Mode.CIRCLE);
        for (int i = 0; i < 110; i++) {
            view.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f));
            view.onTouchEvent(event(MotionEvent.ACTION_MOVE, 80f, 80f));
            view.onTouchEvent(event(MotionEvent.ACTION_UP, 80f, 80f));
        }
        assertEquals(100, view.getDrawnItems().size());
    }

    @Test
    public void moveModeTranslatesItemAndRenderDoesNotCrash() {
        view.setMode(DrawingOverlayView.Mode.RECTANGLE);
        view.setBrushColor(Color.RED);
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, 100f, 100f));
        view.onTouchEvent(event(MotionEvent.ACTION_MOVE, 200f, 200f));
        view.onTouchEvent(event(MotionEvent.ACTION_UP, 200f, 200f));

        DrawingOverlayView.DrawnItem item = view.getDrawnItems().get(0);
        assertTrue(item.contains(150f, 150f));

        view.setMode(DrawingOverlayView.Mode.MOVE);
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, 150f, 150f));
        view.onTouchEvent(event(MotionEvent.ACTION_MOVE, 350f, 350f));
        view.onTouchEvent(event(MotionEvent.ACTION_UP, 350f, 350f));

        assertFalse(item.contains(150f, 150f));
        assertTrue(item.contains(350f, 350f));

        Bitmap bmp = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bmp));
        bmp.recycle();
    }
}
