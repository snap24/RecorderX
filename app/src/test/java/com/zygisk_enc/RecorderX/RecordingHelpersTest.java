package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.media.AudioRecord;
import android.media.MediaFormat;
import android.net.Uri;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.ByteBuffer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RecordingHelpersTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
    }

    @Test
    public void storageHelperRecognizesVideoExtensionsAndCandidates() {
        assertTrue(RecordingStorageHelper.isVideoExtension("clip.mp4"));
        assertTrue(RecordingStorageHelper.isVideoExtension("CLIP.MKV"));
        assertTrue(RecordingStorageHelper.isVideoExtension("capture.webm"));
        assertTrue(RecordingStorageHelper.isVideoExtension("stream.TS"));
        assertFalse(RecordingStorageHelper.isVideoExtension("thumb.png"));
        assertFalse(RecordingStorageHelper.isVideoExtension("temp.tmp"));

        assertFalse(RecordingStorageHelper.isVideoCandidate(".pending-1234-clip.mp4", "video/mp4"));
        assertTrue(RecordingStorageHelper.isVideoCandidate("custom_name", "video/mp4"));
        assertTrue(RecordingStorageHelper.isVideoCandidate("recording.mp4", "application/octet-stream"));
        assertFalse(RecordingStorageHelper.isVideoCandidate("notes.txt", "text/plain"));
    }

    @Test
    public void storageHelperFormatsPathsAndLabels() {
        Uri primaryUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FRecordings");
        assertEquals("/Documents/Recordings", RecordingStorageHelper.formatTreeDisplayPath(primaryUri));

        Uri sdUri = Uri.parse("content://com.android.externalstorage.documents/tree/1234-5678%3AVideos");
        assertEquals("/1234-5678/Videos", RecordingStorageHelper.formatTreeDisplayPath(sdUri));

        assertTrue(RecordingStorageHelper.formatSavedInLabel(context, "/Movies/RecorderX").contains("/Movies/RecorderX"));
        assertTrue(RecordingStorageHelper.formatNotificationSavedText(context, "/Custom/Dir").contains("/Custom/Dir"));
    }

    @Test
    public void storageHelperDeletesPlainFilesSafely() throws Exception {
        File temp = File.createTempFile("recx_test_", ".mp4", context.getCacheDir());
        assertTrue(temp.exists());
        assertTrue(RecordingStorageHelper.deleteOutput(context, null, temp.getAbsolutePath()));
        assertFalse(temp.exists());
        assertFalse(RecordingStorageHelper.deleteOutput(context, null, temp.getAbsolutePath()));
    }

    @Test
    public void alignDimensionDownAlignsProperlyAndHandlesSmallInputs() {
        assertEquals(1080, RecordingSession.alignDimensionDown(1080, 2));
        assertEquals(1072, RecordingSession.alignDimensionDown(1080, 16));
        assertEquals(1920, RecordingSession.alignDimensionDown(1920, 16));
        assertEquals(1081, RecordingSession.alignDimensionDown(1081, 1));
        assertEquals(8, RecordingSession.alignDimensionDown(8, 16)); // smaller than alignment returns original
    }

    @Test
    public void computeDynamicBitrateScalesAndClampsWithin4To48Mbps() {
        int avc1080_30 = RecordingSession.computeDynamicBitrate(1080, 1920, 30, MediaFormat.MIMETYPE_VIDEO_AVC);
        int hevc1080_30 = RecordingSession.computeDynamicBitrate(1080, 1920, 30, MediaFormat.MIMETYPE_VIDEO_HEVC);
        int av1_1080_30 = RecordingSession.computeDynamicBitrate(1080, 1920, 30, MediaFormat.MIMETYPE_VIDEO_AV1);
        int avc1080_120 = RecordingSession.computeDynamicBitrate(1080, 1920, 120, MediaFormat.MIMETYPE_VIDEO_AVC);
        int tiny = RecordingSession.computeDynamicBitrate(320, 240, 24, MediaFormat.MIMETYPE_VIDEO_AV1);
        int huge = RecordingSession.computeDynamicBitrate(4320, 7680, 144, MediaFormat.MIMETYPE_VIDEO_AVC);

        assertTrue(hevc1080_30 < avc1080_30);
        assertTrue(av1_1080_30 < hevc1080_30);
        assertTrue(avc1080_120 > avc1080_30);
        assertEquals(4_000_000, tiny);
        assertEquals(48_000_000, huge);
    }

    @Test
    public void adjustForPausesSubtractsCompletedAndActivePauses() {
        RecordingSession session = new RecordingSession(context, null, new SettingsManager(context));
        session.addPauseIntervalForTesting(1_000L, 2_500L); // 1500 us
        session.addPauseIntervalForTesting(4_000L, 5_000L); // 1000 us

        assertEquals(500L, session.adjustForPausesUs(500L));
        assertEquals(1_000L, session.adjustForPausesUs(1_800L)); // mid-pause 1 clamps to pause start
        assertEquals(1_500L, session.adjustForPausesUs(3_000L)); // 3000 - 1500
        assertEquals(4_500L, session.adjustForPausesUs(7_000L)); // 7000 - 2500

        session.setActivePauseStartUsForTesting(8_000L);
        assertEquals(5_500L, session.adjustForPausesUs(9_500L)); // 9500 - 2500 - 1500
    }

    @Test
    public void mixPcmBuffersAppliesSoftKneeLimitingWithoutOverflow() {
        ByteBuffer primary = ByteBuffer.allocate(8);
        ByteBuffer secondary = ByteBuffer.allocate(8);
        byte[] primaryBytes = new byte[8];
        byte[] secondaryBytes = new byte[8];

        // Frame 0: small linear values 1000 + 2000 = 3000
        // Frame 1: saturating values 30000 + 30000 -> soft-knee < 32767
        putShortLE(primary, 0, (short) 1000);
        putShortLE(primary, 2, (short) 30000);
        putShortLE(secondary, 0, (short) 2000);
        putShortLE(secondary, 2, (short) 30000);
        primary.position(0);
        secondary.position(0);

        int outLen = RecordingSession.mixPcmBuffers(primary, primaryBytes, 4, secondary, secondaryBytes, 4);
        assertEquals(4, outLen);

        short mixed0 = getShortLE(primary, 0);
        short mixed1 = getShortLE(primary, 2);
        assertEquals(3000, mixed0);
        assertTrue("Expected compressed peak > 24576 and <= 32767, got " + mixed1,
                mixed1 > 24576 && mixed1 <= Short.MAX_VALUE);
    }

    @Test
    public void fatalAudioReadErrorThresholdsMatchDeadObjectAndGenericErrors() {
        assertFalse(RecordingSession.isFatalAudioReadError(AudioRecord.ERROR_DEAD_OBJECT, 2));
        assertTrue(RecordingSession.isFatalAudioReadError(AudioRecord.ERROR_DEAD_OBJECT, 3));
        assertTrue(RecordingSession.isFatalAudioReadError(AudioRecord.ERROR_INVALID_OPERATION, 3));

        assertFalse(RecordingSession.isFatalAudioReadError(AudioRecord.ERROR, 9));
        assertTrue(RecordingSession.isFatalAudioReadError(AudioRecord.ERROR, 10));
    }

    private static void putShortLE(ByteBuffer buf, int offset, short val) {
        buf.put(offset, (byte) (val & 0xFF));
        buf.put(offset + 1, (byte) ((val >> 8) & 0xFF));
    }

    private static short getShortLE(ByteBuffer buf, int offset) {
        return (short) ((buf.get(offset) & 0xFF) | (buf.get(offset + 1) << 8));
    }
}
