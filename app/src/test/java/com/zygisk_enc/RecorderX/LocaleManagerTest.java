package com.zygisk_enc.RecorderX;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LocaleManagerTest {

    private Context context;
    private Locale originalDefaultLocale;

    @Before
    public void setUp() {
        originalDefaultLocale = Locale.getDefault();
        context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
    }

    @After
    public void tearDown() {
        Locale.setDefault(originalDefaultLocale);
        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
    }

    @Test
    public void supportedLanguagesContains80UniqueEntriesWithSystemFirst() {
        List<LocaleManager.LanguageItem> items = LocaleManager.getSupportedLanguages();
        assertEquals(80, items.size());
        assertEquals("sys", items.get(0).code);
        assertEquals("System Default", items.get(0).getDisplayName());

        Set<String> seenCodes = new HashSet<>();
        for (LocaleManager.LanguageItem item : items) {
            assertTrue("Duplicate code: " + item.code, seenCodes.add(item.code));
        }
    }

    @Test
    public void displayNameFormatsNonSystemLanguages() {
        LocaleManager.LanguageItem item = new LocaleManager.LanguageItem("ja", "Japanese", "日本語");
        assertEquals("Japanese (日本語)", item.getDisplayName());
    }

    @Test
    public void getLocaleFromCodeHandlesStandardAndRegionalCodes() {
        Locale plain = LocaleManager.getLocaleFromCode("sr");
        assertEquals("sr", plain.getLanguage());
        assertEquals("", plain.getCountry());

        Locale zhCn = LocaleManager.getLocaleFromCode("zh-rCN");
        assertEquals("zh", zhCn.getLanguage());
        assertEquals("CN", zhCn.getCountry());

        Locale ptBr = LocaleManager.getLocaleFromCode("pt-rBR");
        assertEquals("pt", ptBr.getLanguage());
        assertEquals("BR", ptBr.getCountry());
    }

    @Test
    public void updateResourcesReturnsSameContextForSysAndUpdatesForExplicitLocale() {
        Context sysCtx = LocaleManager.updateResources(context);
        assertSame(context, sysCtx);

        context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString(LocaleManager.PREF_SELECTED_LANG, "ar")
                .commit();

        Context arCtx = LocaleManager.updateResources(context);
        assertNotSame(context, arCtx);
        assertEquals("ar", arCtx.getResources().getConfiguration().getLocales().get(0).getLanguage());
    }
}
