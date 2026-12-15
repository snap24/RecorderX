package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

@RunWith(AndroidJUnit4.class)
public class MainActivityLayoutInstrumentationTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        clearAllPrefs();
        // Skip first-run dialogs by default unless a specific test clears them
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("swipe_color_onboarding_shown", true)
                .commit();
        context.getSharedPreferences("app_version_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("last_seen_whats_new", "3.2.2")
                .putBoolean("support_dialog_shown", true)
                .commit();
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
    public void mainLayout_rendersHeaderScrollsBottomSupportCardAndHandlesLandscape() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            onView(withId(R.id.tvLiveSpecPill)).check(matches(isDisplayed()));
            onView(withId(R.id.btnThemeToggle)).check(matches(isDisplayed()));
            onView(withId(R.id.switchFloatingControl)).check(matches(isDisplayed()));
            onView(withId(R.id.btnRecord)).check(matches(isDisplayed()));

            onView(withId(R.id.btnBuyMeCoffeeCard)).perform(scrollTo()).check(matches(isDisplayed()));

            scenario.onActivity(activity ->
                    activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            onView(withId(R.id.tvLiveSpecPill)).check(matches(isDisplayed()));
            onView(withId(R.id.btnBuyMeCoffeeCard)).perform(scrollTo()).check(matches(isDisplayed()));
        }
    }

    @Test
    public void themeToggle_cyclesThroughModesAndSurvivesRecreate() {
        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("is_manual_theme", true)
                .putInt("theme_mode", GlassStyleHelper.THEME_MODE_LIGHT)
                .commit();

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            onView(withId(R.id.btnThemeToggle)).perform(click());
            SharedPreferences prefs = context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE);
            assertEquals(GlassStyleHelper.THEME_MODE_DARK, prefs.getInt("theme_mode", -1));

            onView(withId(R.id.btnThemeToggle)).perform(click());
            assertEquals(GlassStyleHelper.THEME_MODE_AMOLED_MONO, prefs.getInt("theme_mode", -1));

            scenario.recreate();
            onView(withId(R.id.tvLiveSpecPill)).check(matches(isDisplayed()));
            onView(withId(R.id.btnRecord)).check(matches(isDisplayed()));
        }
    }

    @Test
    public void whatsNewDialog_displaysAndRecreateDoesNotCrashOrLeakWindow() {
        context.getSharedPreferences("app_version_prefs", Context.MODE_PRIVATE)
                .edit()
                .remove("last_seen_whats_new")
                .commit();

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            onView(withId(R.id.btnUnderstood)).inRoot(isDialog()).check(matches(isDisplayed()));
            scenario.recreate();
            onView(withId(R.id.btnRecord)).check(matches(isDisplayed()));
        }
    }

    @Test
    public void rtlLocale_appliesRtlLayoutDirectionCleanly() {
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString(LocaleManager.PREF_SELECTED_LANG, "ar")
                .commit();

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View decor = activity.getWindow().getDecorView();
                assertNotNull(decor);
                assertEquals(View.LAYOUT_DIRECTION_RTL,
                        activity.getResources().getConfiguration().getLayoutDirection());
            });
            onView(withId(R.id.tvLiveSpecPill)).check(matches(isDisplayed()));
        }
    }
}
