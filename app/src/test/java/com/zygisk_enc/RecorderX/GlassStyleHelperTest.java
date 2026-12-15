package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class GlassStyleHelperTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
    }

    @Test
    public void accentColorIndexingHandlesValidAndOutOfRangeValues() {
        assertEquals(12, GlassStyleHelper.getAccentColorCount());
        int first = GlassStyleHelper.getAccentColorAt(0);
        assertEquals(first, GlassStyleHelper.getAccentColorAt(-1));
        assertEquals(first, GlassStyleHelper.getAccentColorAt(99));

        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("accent_color_index", 99)
                .commit();
        assertEquals(GlassStyleHelper.DEFAULT_ACCENT_INDEX, GlassStyleHelper.getActiveAccentIndex(context));
    }

    @Test
    public void resolvedThemeModeRespectsManualModesAndAmoledMonoAccent() {
        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("is_manual_theme", true)
                .putInt("theme_mode", GlassStyleHelper.THEME_MODE_LIGHT)
                .commit();
        assertEquals(GlassStyleHelper.THEME_MODE_LIGHT, GlassStyleHelper.getResolvedThemeMode(context));
        assertFalse(GlassStyleHelper.isDarkTheme(context));
        assertFalse(GlassStyleHelper.isAmoledMonoTheme(context));

        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("theme_mode", GlassStyleHelper.THEME_MODE_DARK)
                .commit();
        assertEquals(GlassStyleHelper.THEME_MODE_DARK, GlassStyleHelper.getResolvedThemeMode(context));
        assertTrue(GlassStyleHelper.isDarkTheme(context));
        assertFalse(GlassStyleHelper.isAmoledMonoTheme(context));

        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("theme_mode", GlassStyleHelper.THEME_MODE_AMOLED_MONO)
                .putInt("accent_color_index", 3)
                .commit();
        assertTrue(GlassStyleHelper.isAmoledMonoTheme(context));
        assertTrue(GlassStyleHelper.isDarkTheme(context));
        assertEquals(Color.WHITE, GlassStyleHelper.getActiveAccentColor(context));
    }

    @Test
    public void systemNightModeControlsAutomaticThemeResolution() {
        Configuration nightConfig = new Configuration(context.getResources().getConfiguration());
        nightConfig.uiMode = (nightConfig.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | Configuration.UI_MODE_NIGHT_YES;
        Context nightCtx = context.createConfigurationContext(nightConfig);
        assertEquals(GlassStyleHelper.THEME_MODE_DARK, GlassStyleHelper.getResolvedThemeMode(nightCtx));

        Configuration dayConfig = new Configuration(context.getResources().getConfiguration());
        dayConfig.uiMode = (dayConfig.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | Configuration.UI_MODE_NIGHT_NO;
        Context dayCtx = context.createConfigurationContext(dayConfig);
        assertEquals(GlassStyleHelper.THEME_MODE_LIGHT, GlassStyleHelper.getResolvedThemeMode(dayCtx));
    }

    @Test
    public void colorMathAndGlassDrawableCreationWorkAcrossThemes() {
        assertEquals(Color.argb(0, 255, 10, 20), GlassStyleHelper.withAlpha(Color.rgb(255, 10, 20), -10));
        assertEquals(Color.argb(255, 255, 10, 20), GlassStyleHelper.withAlpha(Color.rgb(255, 10, 20), 400));

        int mid = GlassStyleHelper.blendColors(Color.BLACK, Color.WHITE, 0.5f);
        assertEquals(128, Color.red(mid));
        assertEquals(128, Color.green(mid));
        assertEquals(128, Color.blue(mid));

        for (int mode = GlassStyleHelper.THEME_MODE_LIGHT; mode <= GlassStyleHelper.THEME_MODE_AMOLED_MONO; mode++) {
            context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("is_manual_theme", true)
                    .putInt("theme_mode", mode)
                    .commit();
            Drawable card = GlassStyleHelper.createGlassDrawable(context, 20f, Color.CYAN, false);
            Drawable pill = GlassStyleHelper.createGlassPillDrawable(context, 16f, Color.CYAN);
            Drawable overlay = GlassStyleHelper.createOverlayGlassDrawable(context, 24f, Color.CYAN, true);
            assertNotNull(card);
            assertNotNull(pill);
            assertNotNull(overlay);
        }
    }
}
