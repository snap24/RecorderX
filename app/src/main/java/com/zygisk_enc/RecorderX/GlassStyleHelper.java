package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import com.google.android.material.slider.LabelFormatter;
import com.google.android.material.slider.Slider;

/**
 * Shared Liquid-Glass styling helpers: specular frosted surfaces, ambient accent backdrops,
 * and Android 12+ cross-window blur configuration with safe fallback on older/restricted devices.
 */
public final class GlassStyleHelper {

    public static final int DEFAULT_ACCENT_INDEX = 0;

    private static final int[] ACCENT_COLORS = {
            Color.parseColor("#FBBF24"), // 0: Amber Yellow (Default)
            Color.parseColor("#9575CD"), // 1: Lavender Purple
            Color.parseColor("#10B981"), // 2: Emerald Green
            Color.parseColor("#EF4444"), // 3: Sunset Red
            Color.parseColor("#3B82F6"), // 4: Ocean Blue
            Color.parseColor("#EC4899"), // 5: Sakura Pink
            Color.parseColor("#06B6D4"), // 6: Cyan/Teal
            Color.parseColor("#7C3AED"), // 7: Deep Violet
            Color.parseColor("#84CC16"), // 8: Lime Green
            Color.parseColor("#F97316"), // 9: Vibrant Orange
            Color.parseColor("#6366F1"), // 10: Indigo
            Color.parseColor("#F43F5E")  // 11: Rose Pink
    };

    private GlassStyleHelper() {}

    public static int getAccentColorCount() {
        return ACCENT_COLORS.length;
    }

    public static int getActiveAccentIndex(@NonNull Context context) {
        int index = context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .getInt("accent_color_index", DEFAULT_ACCENT_INDEX);
        if (index < 0 || index >= ACCENT_COLORS.length) {
            return DEFAULT_ACCENT_INDEX;
        }
        return index;
    }

    public static int getAccentColorAt(int index) {
        if (index < 0 || index >= ACCENT_COLORS.length) {
            return ACCENT_COLORS[DEFAULT_ACCENT_INDEX];
        }
        return ACCENT_COLORS[index];
    }

    public static int getActiveAccentColor(@NonNull Context context) {
        return ACCENT_COLORS[getActiveAccentIndex(context)];
    }

    public static boolean isDarkTheme(@NonNull Context context) {
        int nightMask = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return nightMask == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int dpToPx(@NonNull Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    public static int withAlpha(int color, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return Color.argb(clamped, Color.red(color), Color.green(color), Color.blue(color));
    }

    public static int blendColors(int baseColor, int overlayColor, float ratio) {
        float t = Math.max(0f, Math.min(1f, ratio));
        float inv = 1f - t;
        int a = Math.round(Color.alpha(baseColor) * inv + Color.alpha(overlayColor) * t);
        int r = Math.round(Color.red(baseColor) * inv + Color.red(overlayColor) * t);
        int g = Math.round(Color.green(baseColor) * inv + Color.green(overlayColor) * t);
        int b = Math.round(Color.blue(baseColor) * inv + Color.blue(overlayColor) * t);
        return Color.argb(a, r, g, b);
    }

    /** Creates a frosted glass card/pill drawable with a single-pass translucent fill and top-lit specular border. */
    @NonNull
    public static Drawable createGlassDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor,
            boolean strongSurface) {
        int surfaceColor = ContextCompat.getColor(
                context, strongSurface ? R.color.glass_surface_strong : R.color.glass_surface);
        int sheenTopColor = ContextCompat.getColor(context, R.color.glass_sheen_top);
        int topBorderBase = ContextCompat.getColor(context, R.color.glass_border_top);
        int midBorder = ContextCompat.getColor(context, R.color.glass_border_mid);
        int bottomBorder = ContextCompat.getColor(context, R.color.glass_border_bottom);

        int topBorder = blendColors(topBorderBase, withAlpha(accentColor, Color.alpha(topBorderBase)), 0.14f);
        float radiusPx = cornerRadiusDp * context.getResources().getDisplayMetrics().density;
        float strokePx = Math.max(1f, 1.1f * context.getResources().getDisplayMetrics().density);
        return new SpecularGlassDrawable(
                radiusPx, strokePx, surfaceColor, sheenTopColor, topBorder, midBorder, bottomBorder);
    }

    /** Creates a compact glass pill drawable with a subtle accent-tinted specular highlight. */
    @NonNull
    public static Drawable createGlassPillDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor) {
        int fillColor = ContextCompat.getColor(context, R.color.glass_pill_fill);
        int sheenTopColor = ContextCompat.getColor(context, R.color.glass_sheen_top);
        int topBorder = blendColors(
                ContextCompat.getColor(context, R.color.glass_border_top),
                withAlpha(accentColor, 220),
                0.28f);
        int midBorder = ContextCompat.getColor(context, R.color.glass_pill_border);
        int bottomBorder = ContextCompat.getColor(context, R.color.glass_border_bottom);

        float radiusPx = cornerRadiusDp * context.getResources().getDisplayMetrics().density;
        float strokePx = Math.max(1f, context.getResources().getDisplayMetrics().density);
        return new SpecularGlassDrawable(
                radiusPx, strokePx, fillColor, sheenTopColor, topBorder, midBorder, bottomBorder);
    }

    /** Creates a dark translucent glass surface for floating overlay menus (bubble, facecam, brush). */
    @NonNull
    public static Drawable createOverlayGlassDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor,
            boolean compactGlow) {
        int surfaceColor = compactGlow
                ? Color.argb(198, 20, 23, 32)
                : Color.argb(212, 18, 21, 30);
        int sheenTopColor = Color.argb(40, 255, 255, 255);
        int topBorder = blendColors(Color.argb(138, 255, 255, 255), withAlpha(accentColor, 200), 0.24f);
        int midBorder = Color.argb(68, 255, 255, 255);
        int bottomBorder = Color.argb(34, 255, 255, 255);

        float radiusPx = cornerRadiusDp * context.getResources().getDisplayMetrics().density;
        float strokePx = Math.max(1f, 1.25f * context.getResources().getDisplayMetrics().density);
        return new SpecularGlassDrawable(
                radiusPx, strokePx, surfaceColor, sheenTopColor, topBorder, midBorder, bottomBorder);
    }

    /** Creates a sleek frosted glass pill button background for floating dark-glass overlays. */
    @NonNull
    public static Drawable createOverlayPillDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor,
            boolean active) {
        int baseFill = Color.argb(active ? 54 : 34, 255, 255, 255);
        int fillColor = active
                ? blendColors(baseFill, withAlpha(accentColor, 76), 0.55f)
                : baseFill;
        int sheenTopColor = Color.argb(active ? 44 : 26, 255, 255, 255);
        int topBorder = active
                ? withAlpha(accentColor, 210)
                : Color.argb(96, 255, 255, 255);
        int midBorder = active
                ? withAlpha(accentColor, 120)
                : Color.argb(44, 255, 255, 255);
        int bottomBorder = Color.argb(24, 255, 255, 255);

        float radiusPx = cornerRadiusDp * context.getResources().getDisplayMetrics().density;
        float strokePx = Math.max(1f, 1.0f * context.getResources().getDisplayMetrics().density);
        return new SpecularGlassDrawable(
                radiusPx, strokePx, fillColor, sheenTopColor, topBorder, midBorder, bottomBorder);
    }

    /** Creates a multi-orb ambient backdrop tinted by the active swipe accent color. */
    @NonNull
    public static Drawable createAmbientBackdropDrawable(@NonNull Context context, int accentColor) {
        int baseColor = ContextCompat.getColor(context, R.color.glass_backdrop_base);
        boolean darkMode = isDarkTheme(context);
        return new AmbientBackdropDrawable(baseColor, accentColor, darkMode);
    }

    /**
     * Themes a Material Slider's active/inactive tracks and thumb halo while disabling
     * step tick dots and floating tooltip popups (options are already labeled below each slider).
     */
    public static void applySliderGlassAccent(
            @NonNull Slider slider,
            int accentColor,
            boolean isDark) {
        int inactiveTrackColor = isDark
                ? Color.argb(46, 255, 255, 255)
                : Color.argb(38, 15, 23, 42);
        slider.setTrackActiveTintList(ColorStateList.valueOf(accentColor));
        slider.setTrackInactiveTintList(ColorStateList.valueOf(inactiveTrackColor));
        slider.setHaloTintList(ColorStateList.valueOf(withAlpha(accentColor, isDark ? 64 : 52)));
        slider.setTickVisible(false);
        slider.setLabelBehavior(LabelFormatter.LABEL_GONE);
    }

    private static final class SpecularGlassDrawable extends Drawable {
        private final float cornerRadius;
        private final float strokeWidth;
        private final int surfaceColor;
        private final int sheenTopColor;
        private final int topBorder;
        private final int midBorder;
        private final int bottomBorder;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF drawRect = new RectF();

        @Nullable
        private Shader sheenShader;
        @Nullable
        private Shader borderShader;

        SpecularGlassDrawable(
                float cornerRadius,
                float strokeWidth,
                int surfaceColor,
                int sheenTopColor,
                int topBorder,
                int midBorder,
                int bottomBorder) {
            this.cornerRadius = cornerRadius;
            this.strokeWidth = strokeWidth;
            this.surfaceColor = surfaceColor;
            this.sheenTopColor = sheenTopColor;
            this.topBorder = topBorder;
            this.midBorder = midBorder;
            this.bottomBorder = bottomBorder;

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(surfaceColor);

            sheenPaint.setStyle(Paint.Style.FILL);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(strokeWidth);
        }

        @Override
        protected void onBoundsChange(@NonNull Rect bounds) {
            super.onBoundsChange(bounds);
            float half = strokeWidth / 2f;
            drawRect.set(
                    bounds.left + half,
                    bounds.top + half,
                    bounds.right - half,
                    bounds.bottom - half);

            if (bounds.height() <= 0) {
                sheenShader = null;
                borderShader = null;
                return;
            }

            float sheenEndY = bounds.top + bounds.height() * 0.45f;
            sheenShader = new LinearGradient(
                    0f, bounds.top, 0f, sheenEndY,
                    sheenTopColor, Color.TRANSPARENT, Shader.TileMode.CLAMP);

            borderShader = new LinearGradient(
                    0f, bounds.top, 0f, bounds.bottom,
                    new int[]{topBorder, midBorder, bottomBorder},
                    new float[]{0f, 0.42f, 1f},
                    Shader.TileMode.CLAMP);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) return;

            fillPaint.setColor(surfaceColor);
            canvas.drawRoundRect(drawRect, cornerRadius, cornerRadius, fillPaint);

            if (sheenShader != null) {
                sheenPaint.setShader(sheenShader);
                canvas.drawRoundRect(drawRect, cornerRadius, cornerRadius, sheenPaint);
            }

            if (borderShader != null) {
                strokePaint.setShader(borderShader);
                canvas.drawRoundRect(drawRect, cornerRadius, cornerRadius, strokePaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            sheenPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            sheenPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public void getOutline(@NonNull Outline outline) {
            Rect bounds = getBounds();
            if (!bounds.isEmpty()) {
                outline.setRoundRect(bounds, cornerRadius);
            }
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class AmbientBackdropDrawable extends Drawable {
        private final int baseColor;
        private final int accentColor;
        private final boolean darkMode;

        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Nullable
        private Shader primaryGlowShader;
        @Nullable
        private Shader secondaryGlowShader;

        AmbientBackdropDrawable(int baseColor, int accentColor, boolean darkMode) {
            this.baseColor = baseColor;
            this.accentColor = accentColor;
            this.darkMode = darkMode;
        }

        @Override
        protected void onBoundsChange(@NonNull Rect bounds) {
            super.onBoundsChange(bounds);
            int w = bounds.width();
            int h = bounds.height();
            if (w <= 0 || h <= 0) {
                primaryGlowShader = null;
                secondaryGlowShader = null;
                return;
            }

            float maxDim = Math.max(w, h);
            float primaryRadius = Math.max(1f, maxDim * 0.62f);
            float secondaryRadius = Math.max(1f, maxDim * 0.54f);

            int primaryAlpha = darkMode ? 52 : 34;
            int primaryMidAlpha = darkMode ? 18 : 12;
            primaryGlowShader = new RadialGradient(
                    bounds.left + w * 0.84f,
                    bounds.top + h * 0.22f,
                    primaryRadius,
                    new int[]{
                            withAlpha(accentColor, primaryAlpha),
                            withAlpha(accentColor, primaryMidAlpha),
                            Color.TRANSPARENT
                    },
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP);

            int coolComplement = blendColors(accentColor, Color.parseColor("#6366F1"), 0.5f);
            int secondaryAlpha = darkMode ? 32 : 22;
            int secondaryMidAlpha = darkMode ? 10 : 8;
            secondaryGlowShader = new RadialGradient(
                    bounds.left + w * 0.14f,
                    bounds.top + h * 0.72f,
                    secondaryRadius,
                    new int[]{
                            withAlpha(coolComplement, secondaryAlpha),
                            withAlpha(coolComplement, secondaryMidAlpha),
                            Color.TRANSPARENT
                    },
                    new float[]{0f, 0.55f, 1f},
                    Shader.TileMode.CLAMP);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) return;

            canvas.drawColor(baseColor);

            if (primaryGlowShader != null) {
                glowPaint.setShader(primaryGlowShader);
                canvas.drawRect(bounds, glowPaint);
            }
            if (secondaryGlowShader != null) {
                glowPaint.setShader(secondaryGlowShader);
                canvas.drawRect(bounds, glowPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            glowPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            glowPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }
}
