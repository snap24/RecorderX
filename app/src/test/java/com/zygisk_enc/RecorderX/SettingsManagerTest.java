package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.media.MediaFormat;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SettingsManagerTest {

    private Context context;
    private SettingsManager settingsManager;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
        settingsManager = new SettingsManager(context);
    }

    @Test
    public void defaultsMatchExpectedValues() {
        assertEquals(1, settingsManager.getOrientation());
        assertEquals(0, settingsManager.getResolution());
        assertEquals(2, settingsManager.getBitrate());
        assertEquals(2, settingsManager.getFps());
        assertEquals(2, settingsManager.getAudioSource());
        assertEquals(0, settingsManager.getCodec());
        assertEquals(0, settingsManager.getBitrateMode());
        assertEquals(1, settingsManager.getAudioQuality());
        assertFalse(settingsManager.isFloatingControlEnabled());
        assertFalse(settingsManager.isCameraOverlayEnabled());
        assertEquals("RecorderX_{timestamp}", settingsManager.getNamingTemplate());
        assertNull(settingsManager.getCustomSaveTreeUri());
        assertEquals(RecordingStorageHelper.DEFAULT_DISPLAY_PATH, settingsManager.getSaveDirectoryDisplayPath());
    }

    @Test
    public void dynamicFpsAndBitrateFlagsTrackMaxIndices() {
        settingsManager.setFps(SettingsManager.FPS_DYNAMIC_INDEX);
        assertTrue(settingsManager.isDynamicFps());

        settingsManager.setFps(2);
        assertFalse(settingsManager.isDynamicFps());
        assertEquals(60, settingsManager.getFpsValue());

        settingsManager.setBitrate(SettingsManager.BITRATE_DYNAMIC_INDEX);
        assertTrue(settingsManager.isDynamicBitrate());

        settingsManager.setBitrate(5);
        assertFalse(settingsManager.isDynamicBitrate());
        assertEquals(32_000_000, settingsManager.getBitrateValue());
    }

    @Test
    public void outOfRangeFpsAndBitrateFallBackSafely() {
        context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE)
                .edit()
                .putInt("fps", 99)
                .putInt("bitrate", -3)
                .commit();

        assertEquals(2, settingsManager.getFps());
        assertEquals(2, settingsManager.getBitrate());
        assertEquals(12_000_000, settingsManager.getBitrateValue());
    }

    @Test
    public void videoMimeTypeMapsAllCodecOptions() {
        settingsManager.setCodec(0);
        assertEquals(MediaFormat.MIMETYPE_VIDEO_AVC, settingsManager.getVideoMimeType());

        settingsManager.setCodec(1);
        assertEquals(MediaFormat.MIMETYPE_VIDEO_HEVC, settingsManager.getVideoMimeType());

        settingsManager.setCodec(2);
        assertEquals(MediaFormat.MIMETYPE_VIDEO_AV1, settingsManager.getVideoMimeType());
    }

    @Test
    public void resolutionDimensionsRespectOrientationAndAlignment() {
        settingsManager.setOrientation(1); // Portrait
        int[] portrait = settingsManager.getResolutionDimensions(3, 16, 16); // 1080p
        assertEquals(1088, portrait[0]); // 1080 rounded to nearest multiple of 16 = 1088
        assertTrue(portrait[1] > portrait[0]);
        assertEquals(0, portrait[0] % 16);
        assertEquals(0, portrait[1] % 16);

        settingsManager.setOrientation(2); // Landscape
        int[] landscape = settingsManager.getResolutionDimensions(4, 16, 16); // 720p
        assertEquals(720, landscape[1]);
        assertTrue(landscape[0] > landscape[1]);
        assertEquals(0, landscape[0] % 16);
        assertEquals(0, landscape[1] % 16);
    }

    @Test
    public void namingTemplateFallsBackWhenBlankAndPreservesCustom() {
        settingsManager.setNamingTemplate("   ");
        assertEquals("   ", settingsManager.getRawNamingTemplate());
        assertEquals("RecorderX_{timestamp}", settingsManager.getNamingTemplate());

        settingsManager.setNamingTemplate("Gameplay_{timestamp}");
        assertEquals("Gameplay_{timestamp}", settingsManager.getRawNamingTemplate());
        assertEquals("Gameplay_{timestamp}", settingsManager.getNamingTemplate());
    }
}
