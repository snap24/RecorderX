package com.zygisk_enc.RecorderX;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import com.google.android.material.switchmaterial.SwitchMaterial;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MainActivityRobolectricTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        clearAllPrefs();
        RecorderService.resetForTesting();
    }

    @After
    public void tearDown() {
        MainActivity.finishIfOpen();
        RecorderService.resetForTesting();
        clearAllPrefs();
    }

    private void clearAllPrefs() {
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("app_version_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("perm_prefs", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void firstLaunchDisplaysWhatsNewDialogAndPersistsVersionOnDismiss() {
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("swipe_color_onboarding_shown", true)
                .commit();

        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            Dialog latestDialog = ShadowDialog.getLatestDialog();
            assertNotNull(latestDialog);
            assertTrue(latestDialog.isShowing());

            View btnUnderstood = latestDialog.findViewById(R.id.btnUnderstood);
            assertNotNull(btnUnderstood);
            btnUnderstood.performClick();

            SharedPreferences prefs = context.getSharedPreferences("app_version_prefs", Context.MODE_PRIVATE);
            assertEquals("3.2.2", prefs.getString("last_seen_whats_new", ""));
        }
    }

    @Test
    public void floatingSwitchDoesNotSaveStaleViewStateAndThemeToggleCyclesModes() {
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("swipe_color_onboarding_shown", true)
                .commit();
        context.getSharedPreferences("app_version_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("last_seen_whats_new", "3.2.2")
                .putBoolean("support_dialog_shown", true)
                .commit();
        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("is_manual_theme", true)
                .putInt("theme_mode", GlassStyleHelper.THEME_MODE_LIGHT)
                .commit();

        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            SwitchMaterial switchFloating = activity.findViewById(R.id.switchFloatingControl);
            assertNotNull(switchFloating);
            assertFalse(switchFloating.isSaveEnabled());

            TextView pill = activity.findViewById(R.id.tvLiveSpecPill);
            assertNotNull(pill);
            assertTrue(pill.getText().length() > 0);

            View themeToggle = activity.findViewById(R.id.btnThemeToggle);
            assertNotNull(themeToggle);
            themeToggle.performClick();

            SharedPreferences themePrefs = context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE);
            assertTrue(themePrefs.getBoolean("is_manual_theme", false));
            assertEquals(GlassStyleHelper.THEME_MODE_DARK, themePrefs.getInt("theme_mode", -1));
        }
    }

    @Test
    public void onDestroyDismissesOpenDialogsAndResetsVisibilityFlag() {
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("swipe_color_onboarding_shown", true)
                .commit();

        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        assertTrue(MainActivity.isActivityVisible());
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());

        controller.pause().stop().destroy();
        assertFalse(MainActivity.isActivityVisible());
        assertFalse(dialog.isShowing());
    }
}
