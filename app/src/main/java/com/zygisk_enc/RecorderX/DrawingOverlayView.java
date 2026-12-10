package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

public class DrawingOverlayView extends View {
    private static final int MAX_DRAWN_ITEMS = 100;

    public enum Mode {
        FREEHAND, RECTANGLE, CIRCLE, ARROW, LINE, MOVE, PASSTHROUGH
    }

    private Mode currentMode = Mode.FREEHAND;
    private int brushColor = Color.RED;
    private float strokeWidth = 12f;

    private final Paint paint = new Paint();
    private final List<DrawnItem> drawnItems = new ArrayList<>();
    private final int[] drawLocation = new int[2];
    private final RectF previewOvalRect = new RectF();
    
    private Path currentPath;
    private float startX, startY;
    private float currentX, currentY;
    private float lastMoveX, lastMoveY;
    private boolean hasMovedDuringStroke = false;
    private boolean isDrawing = false;

    private DrawnItem selectedItem = null;
    private float lastTouchX, lastTouchY;
    private int hiddenFromIndex = Integer.MAX_VALUE;

    public interface OnDrawingTouchListener {
        void onDrawingStarted();
    }
    private OnDrawingTouchListener drawingTouchListener;

    public interface CameraTouchDelegate {
        boolean isCameraShowing();
        boolean isCameraHit(float rawX, float rawY);
        Path getCameraClipPath(float drawingViewScreenX, float drawingViewScreenY);
        boolean onCameraTouchEvent(MotionEvent event);
    }
    private CameraTouchDelegate cameraTouchDelegate;
    private boolean isInteractingWithCamera = false;

    public void setOnDrawingTouchListener(OnDrawingTouchListener listener) {
        this.drawingTouchListener = listener;
    }

    public void setCameraTouchDelegate(CameraTouchDelegate delegate) {
        this.cameraTouchDelegate = delegate;
        this.isInteractingWithCamera = false;
    }

    public DrawingOverlayView(Context context) {
        super(context);
        paint.setAntiAlias(true);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    public void setMode(Mode mode) {
        this.currentMode = mode;
        this.selectedItem = null;
        this.isInteractingWithCamera = false;
    }

    public void setHiddenFromIndex(int index) {
        this.hiddenFromIndex = index;
        invalidate();
    }

    public Mode getMode() {
        return currentMode;
    }

    public void setBrushColor(int color) {
        this.brushColor = color;
    }

    public void setStrokeWidth(float width) {
        this.strokeWidth = width;
    }

    public List<DrawnItem> getDrawnItems() {
        return drawnItems;
    }

    public void undo() {
        if (!drawnItems.isEmpty()) {
            drawnItems.remove(drawnItems.size() - 1);
            invalidate();
        }
    }

    public void clear() {
        drawnItems.clear();
        selectedItem = null;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        
        int saveCount = canvas.save();
        if (cameraTouchDelegate != null && cameraTouchDelegate.isCameraShowing()) {
            getLocationOnScreen(drawLocation);
            Path clipPath = cameraTouchDelegate.getCameraClipPath(drawLocation[0], drawLocation[1]);
            if (clipPath != null) {
                canvas.clipOutPath(clipPath);
            }
        }

        int limit = Math.min(drawnItems.size(), hiddenFromIndex);
        for (int i = 0; i < limit; i++) {
            drawnItems.get(i).draw(canvas, paint);
        }

        if (isDrawing && currentMode != Mode.MOVE && currentMode != Mode.PASSTHROUGH) {
            paint.setColor(brushColor);
            paint.setStrokeWidth(strokeWidth);
            paint.setStyle(Paint.Style.STROKE);

            switch (currentMode) {
                case FREEHAND:
                    if (currentPath != null) {
                        canvas.drawPath(currentPath, paint);
                    }
                    break;
                case RECTANGLE:
                    canvas.drawRect(
                        Math.min(startX, currentX), Math.min(startY, currentY),
                        Math.max(startX, currentX), Math.max(startY, currentY),
                        paint
                    );
                    break;
                case CIRCLE:
                    previewOvalRect.set(
                        Math.min(startX, currentX), Math.min(startY, currentY),
                        Math.max(startX, currentX), Math.max(startY, currentY)
                    );
                    canvas.drawOval(previewOvalRect, paint);
                    break;
                case LINE:
                    canvas.drawLine(startX, startY, currentX, currentY, paint);
                    break;
                case ARROW:
                    drawArrow(canvas, startX, startY, currentX, currentY, paint);
                    break;
            }
        }

        canvas.restoreToCount(saveCount);
    }

    private void drawArrow(Canvas canvas, float x1, float y1, float x2, float y2, Paint paint) {
        canvas.drawLine(x1, y1, x2, y2, paint);
        float angle = (float) Math.atan2(y2 - y1, x2 - x1);
        float arrowLength = strokeWidth * 3f + 16f;
        float arrowAngle = (float) Math.toRadians(30);
        float x3 = x2 - arrowLength * (float) Math.cos(angle + arrowAngle);
        float y3 = y2 - arrowLength * (float) Math.sin(angle + arrowAngle);
        float x4 = x2 - arrowLength * (float) Math.cos(angle - arrowAngle);
        float y4 = y2 - arrowLength * (float) Math.sin(angle - arrowAngle);
        canvas.drawLine(x2, y2, x3, y3, paint);
        canvas.drawLine(x2, y2, x4, y4, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();

        // 1. If currently interacting with/dragging camera, forward all events
        if (isInteractingWithCamera) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                isInteractingWithCamera = false;
            }
            if (cameraTouchDelegate != null) {
                cameraTouchDelegate.onCameraTouchEvent(event);
            }
            invalidate();
            return true;
        }

        // 2. On ACTION_DOWN, check if touch lands on camera overlay
        if (action == MotionEvent.ACTION_DOWN) {
            if (cameraTouchDelegate != null && cameraTouchDelegate.isCameraShowing()) {
                if (cameraTouchDelegate.isCameraHit(event.getRawX(), event.getRawY())) {
                    isInteractingWithCamera = true;
                    cameraTouchDelegate.onCameraTouchEvent(event);
                    return true;
                }
            }
        }

        float x = event.getX();
        float y = event.getY();

        if (action == MotionEvent.ACTION_DOWN && drawingTouchListener != null) {
            drawingTouchListener.onDrawingStarted();
        }

        if (currentMode == Mode.PASSTHROUGH) {
            return false;
        }

        if (currentMode == Mode.MOVE) {
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    selectedItem = null;
                    for (int i = drawnItems.size() - 1; i >= 0; i--) {
                        DrawnItem item = drawnItems.get(i);
                        if (item.contains(x, y)) {
                            selectedItem = item;
                            lastTouchX = x;
                            lastTouchY = y;
                            break;
                        }
                    }
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (selectedItem != null) {
                        float dx = x - lastTouchX;
                        float dy = y - lastTouchY;
                        selectedItem.translate(dx, dy);
                        lastTouchX = x;
                        lastTouchY = y;
                        invalidate();
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    selectedItem = null;
                    invalidate();
                    return true;
            }
            return super.onTouchEvent(event);
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                isDrawing = true;
                startX = x;
                startY = y;
                currentX = x;
                currentY = y;
                lastMoveX = x;
                lastMoveY = y;
                hasMovedDuringStroke = false;
                if (currentMode == Mode.FREEHAND) {
                    currentPath = new Path();
                    currentPath.moveTo(x, y);
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                currentX = x;
                currentY = y;
                if (currentMode == Mode.FREEHAND) {
                    if (currentPath != null && Math.hypot(x - lastMoveX, y - lastMoveY) >= 2f) {
                        currentPath.lineTo(x, y);
                        lastMoveX = x;
                        lastMoveY = y;
                        hasMovedDuringStroke = true;
                        invalidate();
                    }
                } else {
                    if (Math.hypot(x - startX, y - startY) >= 4f) {
                        hasMovedDuringStroke = true;
                    }
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
                if (isDrawing) {
                    commitShape();
                    isDrawing = false;
                    currentPath = null;
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                if (isDrawing) {
                    isDrawing = false;
                    currentPath = null;
                    hasMovedDuringStroke = false;
                    invalidate();
                }
                return true;
        }
        return super.onTouchEvent(event);
    }

    private void addDrawnItem(DrawnItem item) {
        while (drawnItems.size() >= MAX_DRAWN_ITEMS) {
            drawnItems.remove(0);
        }
        drawnItems.add(item);
    }

    private void commitShape() {
        if (!hasMovedDuringStroke) {
            return;
        }
        switch (currentMode) {
            case FREEHAND:
                if (currentPath != null) {
                    FreehandItem item = new FreehandItem();
                    item.path = currentPath;
                    item.color = brushColor;
                    item.strokeWidth = strokeWidth;
                    addDrawnItem(item);
                }
                break;
            case RECTANGLE:
                RectangleItem rect = new RectangleItem();
                rect.left = Math.min(startX, currentX);
                rect.top = Math.min(startY, currentY);
                rect.right = Math.max(startX, currentX);
                rect.bottom = Math.max(startY, currentY);
                rect.color = brushColor;
                rect.strokeWidth = strokeWidth;
                addDrawnItem(rect);
                break;
            case CIRCLE:
                CircleItem circ = new CircleItem();
                circ.left = Math.min(startX, currentX);
                circ.top = Math.min(startY, currentY);
                circ.right = Math.max(startX, currentX);
                circ.bottom = Math.max(startY, currentY);
                circ.color = brushColor;
                circ.strokeWidth = strokeWidth;
                addDrawnItem(circ);
                break;
            case LINE:
                LineItem line = new LineItem();
                line.x1 = startX;
                line.y1 = startY;
                line.x2 = currentX;
                line.y2 = currentY;
                line.color = brushColor;
                line.strokeWidth = strokeWidth;
                addDrawnItem(line);
                break;
            case ARROW:
                ArrowItem arrow = new ArrowItem();
                arrow.x1 = startX;
                arrow.y1 = startY;
                arrow.x2 = currentX;
                arrow.y2 = currentY;
                arrow.color = brushColor;
                arrow.strokeWidth = strokeWidth;
                addDrawnItem(arrow);
                break;
        }
    }

    public interface DrawnItem {
        void draw(Canvas canvas, Paint paint);
        boolean contains(float x, float y);
        void getBounds(RectF outBounds);
        void translate(float dx, float dy);
    }

    public static class FreehandItem implements DrawnItem {
        public Path path;
        public int color;
        public float strokeWidth;
        private final RectF bounds = new RectF();

        @Override
        public void draw(Canvas canvas, Paint paint) {
            paint.setColor(color);
            paint.setStrokeWidth(strokeWidth);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawPath(path, paint);
        }

        @Override
        public void getBounds(RectF outBounds) {
            if (path == null) {
                outBounds.setEmpty();
                return;
            }
            path.computeBounds(outBounds, true);
            float pad = Math.max(30f, strokeWidth);
            outBounds.inset(-pad, -pad);
        }

        @Override
        public boolean contains(float x, float y) {
            if (path == null) return false;
            getBounds(bounds);
            return bounds.contains(x, y);
        }

        @Override
        public void translate(float dx, float dy) {
            if (path != null) {
                path.offset(dx, dy);
            }
        }
    }

    public static class RectangleItem implements DrawnItem {
        public float left, top, right, bottom;
        public int color;
        public float strokeWidth;
        private final RectF bounds = new RectF();

        @Override
        public void draw(Canvas canvas, Paint paint) {
            paint.setColor(color);
            paint.setStrokeWidth(strokeWidth);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawRect(left, top, right, bottom, paint);
        }

        @Override
        public void getBounds(RectF outBounds) {
            float pad = Math.max(30f, strokeWidth);
            outBounds.set(Math.min(left, right) - pad, Math.min(top, bottom) - pad,
                    Math.max(left, right) + pad, Math.max(top, bottom) + pad);
        }

        @Override
        public boolean contains(float x, float y) {
            getBounds(bounds);
            return bounds.contains(x, y);
        }

        @Override
        public void translate(float dx, float dy) {
            left += dx;
            right += dx;
            top += dy;
            bottom += dy;
        }
    }

    public static class CircleItem implements DrawnItem {
        public float left, top, right, bottom;
        public int color;
        public float strokeWidth;
        private final RectF bounds = new RectF();
        private final RectF drawRect = new RectF();

        @Override
        public void draw(Canvas canvas, Paint paint) {
            paint.setColor(color);
            paint.setStrokeWidth(strokeWidth);
            paint.setStyle(Paint.Style.STROKE);
            drawRect.set(left, top, right, bottom);
            canvas.drawOval(drawRect, paint);
        }

        @Override
        public void getBounds(RectF outBounds) {
            float pad = Math.max(30f, strokeWidth);
            outBounds.set(Math.min(left, right) - pad, Math.min(top, bottom) - pad,
                    Math.max(left, right) + pad, Math.max(top, bottom) + pad);
        }

        @Override
        public boolean contains(float x, float y) {
            getBounds(bounds);
            return bounds.contains(x, y);
        }

        @Override
        public void translate(float dx, float dy) {
            left += dx;
            right += dx;
            top += dy;
            bottom += dy;
        }
    }

    public static class LineItem implements DrawnItem {
        public float x1, y1, x2, y2;
        public int color;
        public float strokeWidth;
        private final RectF bounds = new RectF();

        @Override
        public void draw(Canvas canvas, Paint paint) {
            paint.setColor(color);
            paint.setStrokeWidth(strokeWidth);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawLine(x1, y1, x2, y2, paint);
        }

        @Override
        public void getBounds(RectF outBounds) {
            float pad = Math.max(30f, strokeWidth);
            outBounds.set(Math.min(x1, x2) - pad, Math.min(y1, y2) - pad,
                    Math.max(x1, x2) + pad, Math.max(y1, y2) + pad);
        }

        @Override
        public boolean contains(float x, float y) {
            getBounds(bounds);
            return bounds.contains(x, y);
        }

        @Override
        public void translate(float dx, float dy) {
            x1 += dx;
            x2 += dx;
            y1 += dy;
            y2 += dy;
        }
    }

    public static class ArrowItem implements DrawnItem {
        public float x1, y1, x2, y2;
        public int color;
        public float strokeWidth;
        private final RectF bounds = new RectF();

        @Override
        public void draw(Canvas canvas, Paint paint) {
            paint.setColor(color);
            paint.setStrokeWidth(strokeWidth);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawLine(x1, y1, x2, y2, paint);
            
            float angle = (float) Math.atan2(y2 - y1, x2 - x1);
            float arrowLength = strokeWidth * 3f + 16f;
            float arrowAngle = (float) Math.toRadians(30);
            float x3 = x2 - arrowLength * (float) Math.cos(angle + arrowAngle);
            float y3 = y2 - arrowLength * (float) Math.sin(angle + arrowAngle);
            float x4 = x2 - arrowLength * (float) Math.cos(angle - arrowAngle);
            float y4 = y2 - arrowLength * (float) Math.sin(angle - arrowAngle);
            canvas.drawLine(x2, y2, x3, y3, paint);
            canvas.drawLine(x2, y2, x4, y4, paint);
        }

        @Override
        public void getBounds(RectF outBounds) {
            float angle = (float) Math.atan2(y2 - y1, x2 - x1);
            float arrowLength = strokeWidth * 3f + 16f;
            float arrowAngle = (float) Math.toRadians(30);
            float x3 = x2 - arrowLength * (float) Math.cos(angle + arrowAngle);
            float y3 = y2 - arrowLength * (float) Math.sin(angle + arrowAngle);
            float x4 = x2 - arrowLength * (float) Math.cos(angle - arrowAngle);
            float y4 = y2 - arrowLength * (float) Math.sin(angle - arrowAngle);
            float minX = Math.min(Math.min(x1, x2), Math.min(x3, x4));
            float maxX = Math.max(Math.max(x1, x2), Math.max(x3, x4));
            float minY = Math.min(Math.min(y1, y2), Math.min(y3, y4));
            float maxY = Math.max(Math.max(y1, y2), Math.max(y3, y4));
            float pad = Math.max(30f, strokeWidth);
            outBounds.set(minX - pad, minY - pad, maxX + pad, maxY + pad);
        }

        @Override
        public boolean contains(float x, float y) {
            getBounds(bounds);
            return bounds.contains(x, y);
        }

        @Override
        public void translate(float dx, float dy) {
            x1 += dx;
            x2 += dx;
            y1 += dy;
            y2 += dy;
        }
    }
}
