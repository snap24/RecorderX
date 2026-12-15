package com.zygisk_enc.RecorderX;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.app.PendingIntent;
import android.app.NotificationManager;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.media.MediaScannerConnection;
import android.media.projection.MediaProjection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.Range;
import android.view.Surface;
import android.view.WindowManager;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class RecordingSession {
    private static final String TAG = "RecorderX_Session";
    private static final int PCM_BYTES_PER_FRAME = 4; // 16-bit stereo PCM
    private static final long MAX_PENDING_VIDEO_BYTES = 16L * 1024L * 1024L;
    private static final long MAX_PENDING_AUDIO_BYTES = 2L * 1024L * 1024L;
    private static final long MAX_MUXER_QUEUE_BYTES = 24L * 1024L * 1024L;
    private static final int MAX_MUXER_QUEUE_ITEMS = 600;
    private static final long MUXER_AUDIO_WAIT_TIMEOUT_MS = 2000L;
    private static final long EOS_DRAIN_TIMEOUT_MS = 2000L;
    private static final long MUXER_WRITER_JOIN_TIMEOUT_MS = 3000L;
    private static final long MAX_LEADING_SILENCE_US = 1_500_000L;
    private static final long MAX_MID_GAP_SILENCE_US = 1_000_000L;
    private static final long ENCODER_MONOTONIC_TOLERANCE_US = 5_000_000L;
    private static final long AUDIO_TIMESTAMP_SANITY_US = 500_000L;
    private static final long AUDIO_JITTER_WINDOW_US = 40_000L;
    private static final int MAX_CONSECUTIVE_AUDIO_READ_ERRORS = 10;

    private static final class PauseInterval {
        final long startUs;
        final long endUs;

        PauseInterval(long startUs, long endUs) {
            this.startUs = startUs;
            this.endUs = endUs;
        }

        long durationUs() {
            return Math.max(0L, endUs - startUs);
        }
    }

    private static final class EncodedSample {
        final boolean isVideo;
        final ByteBuffer data;
        final MediaCodec.BufferInfo info;

        EncodedSample(ByteBuffer src, MediaCodec.BufferInfo srcInfo, boolean isVideo) {
            this.isVideo = isVideo;
            ByteBuffer dup = src.duplicate();
            dup.position(srcInfo.offset);
            dup.limit(srcInfo.offset + srcInfo.size);
            this.data = ByteBuffer.allocate(srcInfo.size);
            this.data.put(dup);
            this.data.flip();

            this.info = new MediaCodec.BufferInfo();
            this.info.set(0, srcInfo.size, srcInfo.presentationTimeUs, srcInfo.flags);
        }
    }
    
    private final Context context;
    private final MediaProjection mediaProjection;
    private final SettingsManager settings;
    
    private MediaCodec videoEncoder;
    private MediaCodec audioEncoder;
    private volatile MediaMuxer muxer;
    private AudioRecord audioRecord;
    private AudioRecord audioRecordSecondary;
    private final Object audioRecordLock = new Object();
    private final Object micToggleOpLock = new Object();
    private boolean secondaryAudioInUse = false;
    private MediaFormat pendingAudioFormat = null;
    private VirtualDisplay virtualDisplay;
    private Surface inputSurface;
    private ParcelFileDescriptor pfd;

    private final Object muxerLock = new Object();
    private final Object muxerIoLock = new Object();
    private volatile int videoTrackIndex = -1;
    private volatile int audioTrackIndex = -1;
    private volatile boolean muxerStarted = false;
    private volatile boolean audioTrackAbandoned = false;
    private volatile boolean audioDrainCompleted = false;
    private volatile boolean writerStopRequested = false;
    private volatile boolean writerAbortRequested = false;
    private volatile boolean writerFailed = false;
    private final AtomicBoolean isRecording = new AtomicBoolean(false);
    private final AtomicBoolean isStopping = new AtomicBoolean(false);
    private final AtomicBoolean isPaused = new AtomicBoolean(false);
    private final AtomicBoolean released = new AtomicBoolean(false);
    private final AtomicBoolean audioFailureNotified = new AtomicBoolean(false);
    private volatile long eosDeadlineMs = 0L;
    private volatile boolean videoEosRequestedOrFailed = false;

    private final Object pauseLock = new Object();
    private final List<PauseInterval> pauseIntervals = new ArrayList<>();
    private long activePauseStartUs = -1L;

    private volatile long originUs = -1L;
    private volatile long firstVideoMonoUs = -1L;
    private long videoClockOffsetUs = 0L;
    private boolean videoClockOffsetResolved = false;
    private long lastWrittenVideoPtsUs = -1L;
    private long lastWrittenAudioPtsUs = -1L;
    private long muxerWaitStartMs = 0L;
    private final ArrayDeque<EncodedSample> pendingVideoSamples = new ArrayDeque<>();
    private final ArrayDeque<EncodedSample> pendingAudioSamples = new ArrayDeque<>();
    private final ArrayDeque<EncodedSample> muxerWriteQueue = new ArrayDeque<>();
    private long pendingVideoBytes = 0L;
    private long pendingAudioBytes = 0L;
    private long muxerWriteQueueBytes = 0L;
    
    private Thread audioThread;
    private Thread videoThread;
    private Thread muxerWriterThread;

    private long sessionStartTimeMs = -1;
    private long pauseStartTimeMs = -1;
    private long totalPauseDurationMs = 0;
    
    private final AtomicBoolean isMicMuted = new AtomicBoolean(true);

    private String outputFilePath;
    private Uri outputUri;
    private boolean usingSafOutput = false;
    private String effectiveSaveDisplayPath = RecordingStorageHelper.DEFAULT_DISPLAY_PATH;
    
    private volatile int activeWidth;
    private volatile int activeHeight;
    private volatile int activeFps;
    private volatile int activeBitrate;
    private volatile int activeBitrateMode;
    private volatile String activeMime;
    private volatile String activeCodecName;
    private volatile boolean activeIsSoftware;
    private volatile boolean activeBitrateClampedLow;
    private int requestedWidth;
    private int requestedHeight;
    private int requestedFps;
    private int requestedBitrate;
    private int requestedBitrateMode;
    private MediaProjection.Callback projectionCallback;
    
    private volatile int videoFrameCount = 0;
    private volatile long writtenVideoFrames = 0L;
    private volatile int sessionGeneration = 0;
    private volatile int sessionResolutionOverride = -1;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object sessionLifecycleLock = new Object();
    private final AtomicBoolean watchdogInProgress = new AtomicBoolean(false);
    private final Object screenshotLock = new Object();
    private android.media.ImageReader activeScreenshotReader;
    private VirtualDisplay activeScreenshotDisplay;
    private Runnable activeScreenshotTimeoutRunnable;
    private ByteBuffer cachedZeroAudioBuffer;
    private Runnable watchdogRunnable;
    private Runnable watchdogFollowupRunnable;

    public void setResolutionOverride(int resolutionIndex) {
        this.sessionResolutionOverride = resolutionIndex;
    }

    public interface SessionListener {
        void onSystemStop();
    }
    private SessionListener listener;

    public void setListener(SessionListener listener) {
        this.listener = listener;
    }

    public String getOutputFilePath() { return outputFilePath; }
    public Uri getOutputUri() { return outputUri; }
    public String getEffectiveSaveDisplayPath() { return effectiveSaveDisplayPath; }
    public int getActiveFps() { return activeFps; }

    public boolean isPaused() { return isPaused.get(); }

    public void pause() {
        if (isRecording.get() && isPaused.compareAndSet(false, true)) {
            long nowUs = System.nanoTime() / 1000L;
            synchronized (pauseLock) {
                activePauseStartUs = nowUs;
            }
            pauseStartTimeMs = System.currentTimeMillis();
            if (videoEncoder != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                try {
                    Bundle params = new Bundle();
                    params.putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 1);
                    videoEncoder.setParameters(params);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to suspend video encoder", e);
                }
            }
            Log.i(TAG, "Session paused");
        }
    }

    public void resume() {
        if (isRecording.get() && isPaused.compareAndSet(true, false)) {
            finalizeActivePauseInterval(System.nanoTime() / 1000L);
            if (pauseStartTimeMs != -1) {
                totalPauseDurationMs += (System.currentTimeMillis() - pauseStartTimeMs);
                pauseStartTimeMs = -1;
            }
            if (videoEncoder != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    try {
                        Bundle params = new Bundle();
                        params.putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 0);
                        videoEncoder.setParameters(params);
                    } catch (Exception e) {
                        Log.w(TAG, "Failed to resume video encoder", e);
                    }
                }
                requestVideoSyncFrame();
            }
            Log.i(TAG, "Session resumed");
        }
    }

    private void finalizeActivePauseInterval(long endUs) {
        synchronized (pauseLock) {
            if (activePauseStartUs != -1L) {
                if (endUs > activePauseStartUs) {
                    pauseIntervals.add(new PauseInterval(activePauseStartUs, endUs));
                }
                activePauseStartUs = -1L;
            }
        }
    }

    @VisibleForTesting
    void addPauseIntervalForTesting(long startUs, long endUs) {
        synchronized (pauseLock) {
            pauseIntervals.add(new PauseInterval(startUs, endUs));
        }
    }

    @VisibleForTesting
    void setActivePauseStartUsForTesting(long startUs) {
        synchronized (pauseLock) {
            activePauseStartUs = startUs;
        }
    }

    @VisibleForTesting
    long adjustForPausesUs(long sampleMonoUs) {
        long pauseOffsetUs = 0L;
        synchronized (pauseLock) {
            for (int i = 0; i < pauseIntervals.size(); i++) {
                PauseInterval interval = pauseIntervals.get(i);
                if (sampleMonoUs >= interval.endUs) {
                    pauseOffsetUs += interval.durationUs();
                } else if (sampleMonoUs > interval.startUs) {
                    pauseOffsetUs += (sampleMonoUs - interval.startUs);
                }
            }
            if (activePauseStartUs != -1L && sampleMonoUs > activePauseStartUs) {
                pauseOffsetUs += (sampleMonoUs - activePauseStartUs);
            }
        }
        return sampleMonoUs - pauseOffsetUs;
    }

    public RecordingSession(Context context, MediaProjection mediaProjection, SettingsManager settings) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.mediaProjection = mediaProjection;
        this.settings = settings;
    }

    public void start() throws IOException {
        synchronized (sessionLifecycleLock) {
            if (released.get()) {
                throw new IOException("Recording session already stopped");
            }
            Log.i(TAG, "start() called. Initializing session components...");
            resetMuxerAndTimingState();
            sessionStartTimeMs = System.currentTimeMillis();
            totalPauseDurationMs = 0;
            pauseStartTimeMs = -1;
            String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
            String template = settings.getNamingTemplate().replaceAll("[^a-zA-Z0-9_\\-{}, ]", "").trim();
            if (template.isEmpty()) {
                template = "RecorderX_{timestamp}";
            }
            String fileName = template.replace("{timestamp}", timestamp) + ".mp4";

            try {
                openOutputMuxer(fileName);

                setupVideoEncoder();
                reportNegotiatedVideoConfig(settings.getVideoMimeType());

                if (settings.getAudioSource() != 0) {
                    try {
                        setupAudioEncoder();
                        if (audioEncoder != null) {
                            audioEncoder.start();
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Audio setup failed, falling back to video-only", e);
                        releaseAudioResources();
                        audioTrackAbandoned = true;
                        notifyAudioFallbackToast();
                    }
                } else {
                    audioTrackAbandoned = true;
                }

                isRecording.set(true);
                Log.d(TAG, "Starting encoders...");

                DisplayMetrics metrics = new DisplayMetrics();
                WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) wm.getDefaultDisplay().getRealMetrics(metrics);
                int density = metrics.densityDpi > 0 ? metrics.densityDpi : 300;

                Log.d(TAG, "Registering MediaProjection callback (required for Android 14+)...");
                if (projectionCallback != null) {
                    mediaProjection.unregisterCallback(projectionCallback);
                }
                projectionCallback = new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        if (released.get()) {
                            Log.i(TAG, "Ignoring onStop() for an already-released session");
                            return;
                        }
                        Log.i(TAG, "MediaProjection onStop() triggered by system");
                        if (listener != null) {
                            listener.onSystemStop();
                        } else {
                            stop();
                        }
                    }
                };
                mediaProjection.registerCallback(projectionCallback, mainHandler);

                Log.d(TAG, "Creating VirtualDisplay (" + activeWidth + "x" + activeHeight + "@" + activeFps + "fps)...");
                virtualDisplay = mediaProjection.createVirtualDisplay("RecorderX",
                        activeWidth, activeHeight, density,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        inputSurface, null, null);

                if (virtualDisplay == null) {
                    throw new IOException("Failed to create virtual display");
                }

                startEncodingThreads();
                Log.i(TAG, "Recording session started successfully");
            } catch (Exception e) {
                Log.e(TAG, "CRITICAL: Failed to start recording session", e);
                stop();
                throw e;
            }
        }
    }

    private List<MediaCodecInfo> selectCandidateEncoders(String mime, boolean requireHardware) {
        List<MediaCodecInfo> hwCandidates = new ArrayList<>();
        List<MediaCodecInfo> swCandidates = new ArrayList<>();
        boolean isAv1 = MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime);
        MediaCodecInfo[] infos = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();

        for (MediaCodecInfo info : infos) {
            if (!info.isEncoder()) continue;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isAlias()) continue;
            boolean supportsMime = false;
            for (String type : info.getSupportedTypes()) {
                if (type.equalsIgnoreCase(mime)) {
                    supportsMime = true;
                    break;
                }
            }
            if (!supportsMime) continue;

            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
                if (caps == null || !supportsSurfaceInput(caps)) continue;
                if (info.isHardwareAccelerated()) {
                    hwCandidates.add(info);
                } else if (!requireHardware || isAv1) {
                    swCandidates.add(info);
                }
            } catch (Exception ignored) {}
        }

        List<MediaCodecInfo> ordered = new ArrayList<>(hwCandidates.size() + swCandidates.size());
        ordered.addAll(hwCandidates);
        ordered.addAll(swCandidates);
        return ordered;
    }

    private boolean supportsSurfaceInput(MediaCodecInfo.CodecCapabilities caps) {
        if (caps.colorFormats == null) return false;
        for (int colorFormat : caps.colorFormats) {
            if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) {
                return true;
            }
        }
        return false;
    }

    @VisibleForTesting
    static int alignDimensionDown(int value, int alignment) {
        if (alignment <= 1) return value;
        int aligned = (value / alignment) * alignment;
        return aligned > 0 ? aligned : value;
    }

    private int selectBestProfileLevel(
            MediaCodecInfo.CodecCapabilities caps,
            int targetProfile,
            int width,
            int height,
            int fps,
            String mime) {
        if (caps == null || caps.profileLevels == null) return -1;

        long macroblocksPerSec = (long) ((width + 15) / 16) * ((height + 15) / 16) * fps;
        int requiredLevel;
        if (MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime)) {
            if (macroblocksPerSec <= 108_000L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel31;
            else if (macroblocksPerSec <= 245_760L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel41;
            else if (macroblocksPerSec <= 522_240L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel42;
            else if (macroblocksPerSec <= 589_824L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel5;
            else if (macroblocksPerSec <= 983_040L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel51;
            else if (macroblocksPerSec <= 2_073_600L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel52;
            else requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel6;
        } else if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime)) {
            long lumaSamplesPerSec = (long) width * height * fps;
            if (lumaSamplesPerSec <= 33_423_360L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel31;
            else if (lumaSamplesPerSec <= 66_846_720L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel4;
            else if (lumaSamplesPerSec <= 133_693_440L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41;
            else if (lumaSamplesPerSec <= 267_386_880L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5;
            else if (lumaSamplesPerSec <= 534_773_760L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51;
            else if (lumaSamplesPerSec <= 1_069_547_520L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel52;
            else requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel6;
        } else {
            return -1;
        }

        int bestMeetingLevel = -1;
        int maxSupportedLevel = -1;
        for (MediaCodecInfo.CodecProfileLevel pl : caps.profileLevels) {
            if (pl.profile != targetProfile) continue;
            if (pl.level > maxSupportedLevel) {
                maxSupportedLevel = pl.level;
            }
            if (pl.level >= requiredLevel && (bestMeetingLevel == -1 || pl.level < bestMeetingLevel)) {
                bestMeetingLevel = pl.level;
            }
        }
        return bestMeetingLevel != -1 ? bestMeetingLevel : maxSupportedLevel;
    }

    private MediaFormat buildVideoFormat(
            String mime,
            int width,
            int height,
            int fps,
            int bitrate,
            int bitrateMode,
            int profile,
            int level,
            boolean includeRealTimePriority,
            boolean includeOperatingRate,
            boolean includeLatency) {
        MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, (float) fps);
        }
        int iFrameInterval = MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime) ? 3 : 2;
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameInterval);
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps);
        format.setInteger(MediaFormat.KEY_BITRATE_MODE, bitrateMode);

        if (includeRealTimePriority) {
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        }
        if (includeOperatingRate) {
            format.setFloat(MediaFormat.KEY_OPERATING_RATE, (float) fps);
        }
        if (includeLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format.setInteger(MediaFormat.KEY_LATENCY, 1);
        }
        if (profile != -1) {
            format.setInteger(MediaFormat.KEY_PROFILE, profile);
            if (level != -1) {
                format.setInteger(MediaFormat.KEY_LEVEL, level);
            }
        }
        return format;
    }

    private static final class StartedVideoCodec {
        final MediaCodec codec;
        final Surface surface;

        StartedVideoCodec(MediaCodec codec, Surface surface) {
            this.codec = codec;
            this.surface = surface;
        }
    }

    private void safeReleaseCodec(MediaCodec codec) {
        if (codec != null) {
            try { codec.stop(); } catch (Exception ignored) {}
            try { codec.release(); } catch (Exception ignored) {}
        }
    }

    private void safeStopAudioRecord(AudioRecord record) {
        if (record != null) {
            try { record.stop(); } catch (Exception ignored) {}
        }
    }

    private void safeReleaseAudioRecord(AudioRecord record) {
        if (record != null) {
            safeStopAudioRecord(record);
            try { record.release(); } catch (Exception ignored) {}
        }
    }

    private void stopAudioCaptureRecords() {
        AudioRecord primary;
        AudioRecord secondary;
        synchronized (audioRecordLock) {
            primary = audioRecord;
            secondary = audioRecordSecondary;
        }
        safeStopAudioRecord(primary);
        safeStopAudioRecord(secondary);
    }

    private void waitForSecondaryAudioIdleLocked(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (secondaryAudioInUse) {
            long rem = deadline - SystemClock.elapsedRealtime();
            if (rem <= 0L) break;
            try {
                audioRecordLock.wait(Math.min(rem, 50L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void releaseCaptureAudioRecords() {
        AudioRecord primary;
        AudioRecord secondary;
        synchronized (audioRecordLock) {
            primary = audioRecord;
            audioRecord = null;
            secondary = audioRecordSecondary;
            audioRecordSecondary = null;
        }
        safeStopAudioRecord(primary);
        safeStopAudioRecord(secondary);
        if (secondary != null) {
            synchronized (audioRecordLock) {
                waitForSecondaryAudioIdleLocked(200L);
            }
        }
        safeReleaseAudioRecord(primary);
        safeReleaseAudioRecord(secondary);
    }

    private void releaseEncoderAndSurface(MediaCodec codec, Surface surface) {
        safeReleaseCodec(codec);
        if (surface != null) {
            try { surface.release(); } catch (Exception ignored) {}
        }
    }

    private StartedVideoCodec configureAndStartCodecWithHints(
            String codecName,
            String mime,
            int width,
            int height,
            int fps,
            int bitrate,
            int bitrateMode,
            int profile,
            int level,
            boolean isSwEncoder) {
        boolean[][] hintConfigs = isSwEncoder
                ? new boolean[][]{{true, false, false}, {false, false, false}}
                : new boolean[][]{
                        {true, true, Build.VERSION.SDK_INT >= Build.VERSION_CODES.R},
                        {true, true, false},
                        {true, false, false},
                        {false, false, false}
                };

        for (boolean[] hints : hintConfigs) {
            MediaCodec candidate = null;
            Surface surface = null;
            try {
                candidate = MediaCodec.createByCodecName(codecName);
                MediaFormat format = buildVideoFormat(
                        mime, width, height, fps, bitrate, bitrateMode,
                        profile, level, hints[0], hints[1], hints[2]);
                candidate.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                surface = candidate.createInputSurface();
                candidate.start();
                return new StartedVideoCodec(candidate, surface);
            } catch (Exception e) {
                Log.w(TAG, "Codec " + codecName + " configure/start failed (priority=" + hints[0]
                        + ", opRate=" + hints[1] + ", latency=" + hints[2] + "): " + e.getMessage());
                releaseEncoderAndSurface(candidate, surface);
            }
        }
        return null;
    }

    private boolean isHighResRateSupported(
            MediaCodecInfo.VideoCapabilities videoCaps,
            int width,
            int height,
            int fps,
            boolean isSwEncoder) {
        // Above 60 FPS on >4MP resolutions, enforce hardware rate ceiling before start() to avoid async A14+ crashes;
        // <=60 FPS and <=4MP modes still test configure()/start() directly so missing PerformancePoints don't under-cap.
        if (fps <= 60 || (long) width * height <= 4_000_000L) {
            return true;
        }
        if (videoCaps.areSizeAndRateSupported(width, height, fps)) {
            return true;
        }
        return !isSwEncoder && videoCaps.areSizeAndRateSupported(height, width, fps);
    }

    /** Computes a balanced bitrate in bps for dynamic bitrate mode based on final dimensions, FPS, and codec. */
    @VisibleForTesting
    static int computeDynamicBitrate(int width, int height, int fps, String mime) {
        long pixels = Math.max(1L, (long) width * height);
        int safeFps = Math.max(1, fps);
        double resScale = Math.pow(pixels / 2_073_600.0d, 0.85d);
        double fpsScale = Math.pow(safeFps / 30.0d, 0.65d);
        double codecFactor = MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime)
                ? 0.70d
                : (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime) ? 0.78d : 1.0d);
        long rawBps = Math.round(9_000_000.0d * resScale * fpsScale * codecFactor);
        long roundedBps = ((rawBps + 500_000L) / 1_000_000L) * 1_000_000L;
        return (int) Math.max(4_000_000L, Math.min(48_000_000L, roundedBps));
    }

    private boolean tryConfigureVideoEncoder(
            String mime,
            int width,
            int height,
            int requestedTargetFps,
            int userBaseBitrate,
            int bitrateMode,
            boolean useHighProfile,
            boolean requireHardware) {
        List<MediaCodecInfo> candidates = selectCandidateEncoders(mime, requireHardware);
        for (MediaCodecInfo info : candidates) {
            StartedVideoCodec started = null;
            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
                if (caps == null) continue;
                MediaCodecInfo.VideoCapabilities videoCaps = caps.getVideoCapabilities();
                if (videoCaps == null) continue;

                MediaCodecInfo.EncoderCapabilities encCaps = caps.getEncoderCapabilities();
                if (encCaps != null && !encCaps.isBitrateModeSupported(bitrateMode)) {
                    Log.w(TAG, "Encoder " + info.getName() + " does not support bitrateMode=" + bitrateMode);
                    continue;
                }

                boolean isSwEncoder = !info.isHardwareAccelerated();
                int alignedWidth = alignDimensionDown(width, videoCaps.getWidthAlignment());
                int alignedHeight = alignDimensionDown(height, videoCaps.getHeightAlignment());
                boolean sizeSupported = videoCaps.isSizeSupported(alignedWidth, alignedHeight)
                        || (!isSwEncoder && videoCaps.isSizeSupported(alignedHeight, alignedWidth));
                if (!sizeSupported) {
                    Log.w(TAG, "Encoder " + info.getName() + " does not support size "
                            + alignedWidth + "x" + alignedHeight);
                    continue;
                }

                int effectiveFps = requestedTargetFps;
                if (!isHighResRateSupported(videoCaps, alignedWidth, alignedHeight, effectiveFps, isSwEncoder)) {
                    Log.w(TAG, "Encoder " + info.getName() + " rate ceiling exceeded for "
                            + alignedWidth + "x" + alignedHeight + "@" + effectiveFps + "fps");
                    continue;
                }

                int targetBitrate = (userBaseBitrate > 0)
                        ? userBaseBitrate
                        : computeDynamicBitrate(alignedWidth, alignedHeight, effectiveFps, mime);
                Range<Integer> bitrateRange = videoCaps.getBitrateRange();
                int effectiveBitrate = targetBitrate;
                boolean clampedLow = false;
                if (bitrateRange != null && !bitrateRange.contains(effectiveBitrate)) {
                    effectiveBitrate = Math.max(bitrateRange.getLower(), Math.min(effectiveBitrate, bitrateRange.getUpper()));
                    clampedLow = (userBaseBitrate > 0) && (effectiveBitrate < targetBitrate);
                    Log.w(TAG, "Bitrate " + targetBitrate + " clamped to hardware range ["
                            + bitrateRange.getLower() + ".." + bitrateRange.getUpper() + "] -> " + effectiveBitrate);
                }

                int profile = -1;
                int level = -1;
                if (useHighProfile) {
                    int desiredProfile = MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime)
                            ? MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
                            : (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime)
                                    ? MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
                                    : -1);
                    if (desiredProfile != -1) {
                        int matchedLevel = selectBestProfileLevel(caps, desiredProfile, alignedWidth, alignedHeight, effectiveFps, mime);
                        if (matchedLevel != -1) {
                            profile = desiredProfile;
                            level = matchedLevel;
                        }
                    }
                }

                started = configureAndStartCodecWithHints(
                        info.getName(), mime, alignedWidth, alignedHeight, effectiveFps,
                        effectiveBitrate, bitrateMode, profile, level, isSwEncoder);
                if (started == null) {
                    continue;
                }

                this.videoEncoder = started.codec;
                this.inputSurface = started.surface;
                this.activeWidth = alignedWidth;
                this.activeHeight = alignedHeight;
                this.activeFps = effectiveFps;
                this.activeBitrate = effectiveBitrate;
                this.activeBitrateMode = bitrateMode;
                this.activeMime = mime;
                this.activeCodecName = info.getName();
                this.activeIsSoftware = isSwEncoder;
                this.activeBitrateClampedLow = clampedLow;
                return true;
            } catch (Exception e) {
                Log.w(TAG, "Encoder fallback: Rejected " + width + "x" + height + "@" + requestedTargetFps
                        + "fps (" + info.getName() + "): " + e.getMessage());
                if (started != null) {
                    releaseEncoderAndSurface(started.codec, started.surface);
                }
            }
        }
        return false;
    }

    private String codecLabel(String mime) {
        if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime)) return "H.265";
        if (MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime)) return "AV1";
        return "H.264";
    }

    private String bitrateModeLabel(int mode) {
        return mode == MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR ? "CBR" : "VBR";
    }

    // Report actual negotiated encoder parameters so fallbacks are never silent
    private void reportNegotiatedVideoConfig(String requestedMime) {
        if (activeMime == null) return;
        Log.i(TAG, String.format(Locale.US,
                "Video config negotiated: codec=%s (%s, sw=%b) | actual=%dx%d@%dfps %.2fMbps %s | requested=%dx%d@%dfps %.2fMbps %s",
                activeMime, activeCodecName, activeIsSoftware,
                activeWidth, activeHeight, activeFps, activeBitrate / 1_000_000.0, bitrateModeLabel(activeBitrateMode),
                requestedWidth, requestedHeight, requestedFps, requestedBitrate / 1_000_000.0, bitrateModeLabel(requestedBitrateMode)));

        if (activeIsSoftware && MediaFormat.MIMETYPE_VIDEO_AV1.equals(activeMime)) {
            mainHandler.post(() -> android.widget.Toast.makeText(
                    context, R.string.toast_hardware_av1_not_found, android.widget.Toast.LENGTH_LONG).show());
        }

        if (!activeMime.equals(requestedMime)) {
            final String codecMsg = context.getString(R.string.toast_codec_fallback, codecLabel(requestedMime), codecLabel(activeMime));
            Log.w(TAG, codecMsg);
            mainHandler.post(() -> android.widget.Toast.makeText(
                    context, codecMsg, android.widget.Toast.LENGTH_LONG).show());
        }

        boolean adjusted = activeWidth != requestedWidth
                || activeHeight != requestedHeight
                || activeFps != requestedFps
                || activeBitrateMode != requestedBitrateMode
                || activeBitrateClampedLow;
        if (adjusted) {
            final String configMsg = context.getString(
                    R.string.toast_video_config_adjusted,
                    activeWidth, activeHeight, activeFps,
                    activeBitrate / 1_000_000.0, bitrateModeLabel(activeBitrateMode));
            Log.w(TAG, configMsg);
            mainHandler.post(() -> android.widget.Toast.makeText(
                    context, configMsg, android.widget.Toast.LENGTH_LONG).show());
        }
    }

    private boolean tryConfigureWithModeFallback(
            String mime,
            int width,
            int height,
            int fps,
            int userBitrate,
            int preferredMode,
            boolean allowHighProfile,
            boolean requireHardware) {
        if (allowHighProfile && tryConfigureVideoEncoder(mime, width, height, fps, userBitrate, preferredMode, true, requireHardware)) {
            return true;
        }
        if (tryConfigureVideoEncoder(mime, width, height, fps, userBitrate, preferredMode, false, requireHardware)) {
            return true;
        }
        if (preferredMode != MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) {
            return tryConfigureVideoEncoder(
                    mime, width, height, fps, userBitrate,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR, false, requireHardware);
        }
        return false;
    }

    private int[] getPrimaryEncoderAlignments(String mime) {
        String queryMime = mime;
        List<MediaCodecInfo> candidates = selectCandidateEncoders(queryMime, true);
        if (candidates.isEmpty()) {
            queryMime = MediaFormat.MIMETYPE_VIDEO_AVC;
            candidates = selectCandidateEncoders(queryMime, true);
        }
        for (MediaCodecInfo info : candidates) {
            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(queryMime);
                if (caps != null && caps.getVideoCapabilities() != null) {
                    MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
                    return new int[]{Math.max(2, vc.getWidthAlignment()), Math.max(2, vc.getHeightAlignment())};
                }
            } catch (Exception ignored) {}
        }
        return new int[]{2, 2};
    }

    private void setupVideoEncoder() throws IOException {
        String originalMime = settings.getVideoMimeType();
        int effectiveResIndex = sessionResolutionOverride != -1 ? sessionResolutionOverride : settings.getResolution();
        int[] alignments = getPrimaryEncoderAlignments(originalMime);
        int[] originalDims = settings.getResolutionDimensions(effectiveResIndex, alignments[0], alignments[1]);
        int originalWidth = originalDims[0];
        int originalHeight = originalDims[1];

        int requestedUserFps = settings.getFpsValue();
        int targetFps = requestedUserFps;

        boolean dynamicBitrate = settings.isDynamicBitrate();
        int userBitrate = dynamicBitrate ? -1 : settings.getBitrateValue();
        int originalBitrateMode = settings.getBitrateMode() == 0
                ? MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                : MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR;

        this.requestedWidth = originalWidth;
        this.requestedHeight = originalHeight;
        this.requestedFps = requestedUserFps;
        this.requestedBitrate = dynamicBitrate
                ? computeDynamicBitrate(originalWidth, originalHeight, targetFps, originalMime)
                : userBitrate;
        this.requestedBitrateMode = originalBitrateMode;

        String safeMime = MediaFormat.MIMETYPE_VIDEO_AVC;
        String[] mimesToTry = originalMime.equals(safeMime)
                ? new String[]{originalMime}
                : new String[]{originalMime, safeMime};

        int[] dims1440 = settings.getResolutionDimensions(2, alignments[0], alignments[1]);
        int[] dims1080 = settings.getResolutionDimensions(3, alignments[0], alignments[1]);
        int[] dims720 = settings.getResolutionDimensions(4, alignments[0], alignments[1]);
        long requestedPixels = (long) originalWidth * originalHeight;
        List<int[]> fallbackTiers = buildFallbackResolutionTiers(
                mimesToTry, originalWidth, originalHeight, requestedPixels, dims1440, dims1080, dims720);

        // Step 1: Try user's exact resolution and FPS across candidate codecs (HW)
        if (tryConfigureDimensionAcrossMimes(mimesToTry, originalMime, originalWidth, originalHeight,
                targetFps, userBitrate, originalBitrateMode, true, true)) {
            return;
        }

        // Step 2: If configure()/start()/rate rejected requested FPS at requested resolution, step FPS down first
        int[] fpsFallbacks = {165, 144, 120, 90, 60, 30, 24};
        for (int fallbackFps : fpsFallbacks) {
            if (fallbackFps < targetFps
                    && tryConfigureDimensionAcrossMimes(mimesToTry, originalMime, originalWidth, originalHeight,
                            fallbackFps, userBitrate, originalBitrateMode, false, true)) {
                return;
            }
        }

        // Step 3: Step down through aspect-fitted hardware max bounds and lower resolution tiers (HW)
        for (int[] tier : fallbackTiers) {
            if (tryConfigureDimensionAcrossMimes(mimesToTry, originalMime, tier[0], tier[1],
                    targetFps, userBitrate, originalBitrateMode, false, true)) {
                return;
            }
        }

        // Step 4: Explicit lower-FPS hardware fallback on lower resolution tiers if high-FPS tiers failed
        int[] lowerTierFps = {60, 30};
        for (int lowerFps : lowerTierFps) {
            if (targetFps > lowerFps) {
                for (int[] tier : fallbackTiers) {
                    if (tryConfigureDimensionAcrossMimes(mimesToTry, originalMime, tier[0], tier[1],
                            lowerFps, userBitrate, originalBitrateMode, false, true)) {
                        return;
                    }
                }
            }
        }

        // Step 5: Software fallback at requested resolution before rock-bottom 720p30
        if (tryConfigureWithModeFallback(safeMime, originalWidth, originalHeight, targetFps, userBitrate, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR, false, false)) {
            return;
        }

        // Rock Bottom (720p or requested size if smaller, 30fps safe software fallback)
        int rockW = requestedPixels < (long) dims720[0] * dims720[1] ? originalWidth : dims720[0];
        int rockH = requestedPixels < (long) dims720[0] * dims720[1] ? originalHeight : dims720[1];
        if (tryConfigureVideoEncoder(safeMime, rockW, rockH, Math.min(targetFps, 30), 4000000, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR, false, false)) {
            return;
        }

        throw new IOException("Failed to configure video encoder. Your device does not support screen recording.");
    }

    private void addAspectFittedTierIfSmaller(
            List<int[]> tiers,
            int baseW,
            int baseH,
            int maxW,
            int maxH,
            int alignW,
            int alignH,
            long maxPixels,
            long minPixels) {
        if (maxW <= 0 || maxH <= 0) return;
        double scale = Math.min((double) maxW / baseW, (double) maxH / baseH);
        if (scale >= 1.0d) return;
        int fitW = alignDimensionDown(Math.min(maxW, (int) Math.floor(baseW * scale + 1e-6d)), alignW);
        int fitH = alignDimensionDown(Math.min(maxH, (int) Math.floor(baseH * scale + 1e-6d)), alignH);
        if (fitW < 160 || fitH < 128) return;
        long pixels = (long) fitW * fitH;
        if (pixels >= maxPixels || pixels < minPixels) return;
        addUniqueResolutionTier(tiers, fitW, fitH);
    }

    private void addUniqueResolutionTier(List<int[]> tiers, int width, int height) {
        for (int[] existing : tiers) {
            if (existing[0] == width && existing[1] == height) {
                return;
            }
        }
        tiers.add(new int[]{width, height});
    }

    private List<int[]> buildFallbackResolutionTiers(
            String[] mimesToTry,
            int origW,
            int origH,
            long requestedPixels,
            int[] dims1440,
            int[] dims1080,
            int[] dims720) {
        List<int[]> tiers = new ArrayList<>();
        long minUsefulPixels = Math.min(requestedPixels, (long) dims720[0] * dims720[1]);

        for (String mime : mimesToTry) {
            for (MediaCodecInfo info : selectCandidateEncoders(mime, true)) {
                try {
                    MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
                    if (caps == null || caps.getVideoCapabilities() == null) continue;
                    MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
                    Range<Integer> wRange = vc.getSupportedWidths();
                    Range<Integer> hRange = vc.getSupportedHeights();
                    if (wRange == null || hRange == null) continue;
                    int maxW = wRange.getUpper();
                    int maxH = hRange.getUpper();
                    int alignW = Math.max(2, vc.getWidthAlignment());
                    int alignH = Math.max(2, vc.getHeightAlignment());

                    // Swapped-allowed fit (e.g. tall 4K fitting within 3840 long side) and strict unswapped fit (e.g. height <= 2176)
                    int swappedMaxW = (origW >= origH) ? Math.max(maxW, maxH) : Math.min(maxW, maxH);
                    int swappedMaxH = (origW >= origH) ? Math.min(maxW, maxH) : Math.max(maxW, maxH);
                    addAspectFittedTierIfSmaller(tiers, origW, origH, swappedMaxW, swappedMaxH, alignW, alignH, requestedPixels, minUsefulPixels);
                    addAspectFittedTierIfSmaller(tiers, origW, origH, maxW, maxH, alignW, alignH, requestedPixels, minUsefulPixels);
                } catch (Exception ignored) {}
            }
        }

        int[][] presetTiers = {dims1440, dims1080, dims720};
        for (int[] preset : presetTiers) {
            if ((long) preset[0] * preset[1] < requestedPixels) {
                addUniqueResolutionTier(tiers, preset[0], preset[1]);
            }
        }

        tiers.sort((a, b) -> Long.compare((long) b[0] * b[1], (long) a[0] * a[1]));
        return tiers;
    }

    private boolean tryConfigureDimensionAcrossMimes(
            String[] mimesToTry,
            String originalMime,
            int width,
            int height,
            int fps,
            int userBitrate,
            int preferredMode,
            boolean allowHighProfileForOriginal,
            boolean requireHardware) {
        for (String mime : mimesToTry) {
            boolean useHighProfile = allowHighProfileForOriginal && mime.equals(originalMime);
            if (tryConfigureWithModeFallback(mime, width, height, fps, userBitrate, preferredMode, useHighProfile, requireHardware)) {
                return true;
            }
        }
        return false;
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void setupAudioEncoder() throws IOException {
        int requestedSampleRate;
        int bitRate;

        switch (settings.getAudioQuality()) {
            case 0: // Low
                requestedSampleRate = 32000;
                bitRate = 64000;
                break;
            case 2: // Extreme
                requestedSampleRate = 48000;
                bitRate = 320000;
                break;
            case 1: // High
            default:
                requestedSampleRate = 44100;
                bitRate = 128000;
                break;
        }

        int channelConfig = AudioFormat.CHANNEL_IN_STEREO;
        int audioFormat = AudioFormat.ENCODING_PCM_16BIT;
        int[] candidateRates = requestedSampleRate == 32000
                ? new int[]{32000, 44100, 48000}
                : (requestedSampleRate == 48000 ? new int[]{48000, 44100} : new int[]{44100, 48000});

        int activeSampleRate = -1;
        for (int rate : candidateRates) {
            boolean strictSecondary = (rate == 32000);
            if (tryInitAudioRecords(rate, channelConfig, audioFormat, strictSecondary)) {
                activeSampleRate = rate;
                break;
            }
            Log.w(TAG, "AudioRecord unsupported/failed at " + rate + "Hz, trying fallback rate");
        }

        if (activeSampleRate == -1) {
            throw new IOException("Failed to initialize AudioRecord at any supported sample rate");
        }
        if (activeSampleRate != requestedSampleRate) {
            Log.i(TAG, "Audio sample rate adjusted from " + requestedSampleRate + "Hz to " + activeSampleRate + "Hz");
        }

        MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, activeSampleRate, 2);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);

        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        audioEncoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
    }

    @android.annotation.SuppressLint("MissingPermission")
    private boolean tryInitAudioRecords(int sampleRate, int channelConfig, int audioFormat, boolean strictSecondary) {
        int minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat);
        if (minBuf <= 0) {
            return false;
        }
        int bufferSize = Math.max(minBuf * 4, 8192);
        AudioRecord primary = null;
        AudioRecord secondary = null;
        try {
            int source = settings.getAudioSource();
            if (source == 2 || source == 3) {
                AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build();
                primary = new AudioRecord.Builder()
                        .setAudioPlaybackCaptureConfig(config)
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(audioFormat)
                                .setSampleRate(sampleRate)
                                .setChannelMask(channelConfig)
                                .build())
                        .setBufferSizeInBytes(bufferSize)
                        .build();
                if (primary.getState() != AudioRecord.STATE_INITIALIZED) {
                    primary.release();
                    return false;
                }

                boolean defaultMute = (source == 2);
                isMicMuted.set(defaultMute);
                if (!defaultMute) {
                    secondary = new AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channelConfig, audioFormat, bufferSize);
                    if (secondary.getState() != AudioRecord.STATE_INITIALIZED) {
                        secondary.release();
                        secondary = null;
                        if (strictSecondary) {
                            primary.release();
                            return false;
                        }
                        isMicMuted.set(true);
                        Log.w(TAG, "Secondary MIC AudioRecord failed at " + sampleRate + "Hz; continuing with system audio");
                    }
                }
            } else {
                primary = new AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channelConfig, audioFormat, bufferSize);
                if (primary.getState() != AudioRecord.STATE_INITIALIZED) {
                    primary.release();
                    return false;
                }
                isMicMuted.set(false);
            }

            synchronized (audioRecordLock) {
                audioRecord = primary;
                audioRecordSecondary = secondary;
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Exception initializing AudioRecord at " + sampleRate + "Hz", e);
            safeReleaseAudioRecord(primary);
            safeReleaseAudioRecord(secondary);
            return false;
        }
    }

    private void releaseAudioResources() {
        MediaCodec encoderToRelease;
        synchronized (muxerLock) {
            encoderToRelease = audioEncoder;
            audioEncoder = null;
        }
        safeReleaseCodec(encoderToRelease);
        releaseCaptureAudioRecords();
    }

    private void notifyAudioFallbackToast() {
        if (released.get() || settings.getAudioSource() == 0) return;
        if (!audioFailureNotified.compareAndSet(false, true)) return;
        mainHandler.post(() ->
                android.widget.Toast.makeText(context, R.string.toast_audio_failed_video_only, android.widget.Toast.LENGTH_LONG).show());
    }

    private void cancelWatchdogTimers() {
        if (watchdogRunnable != null) {
            mainHandler.removeCallbacks(watchdogRunnable);
            watchdogRunnable = null;
        }
        if (watchdogFollowupRunnable != null) {
            mainHandler.removeCallbacks(watchdogFollowupRunnable);
            watchdogFollowupRunnable = null;
        }
    }

    private void startEncodingThreads() {
        videoFrameCount = 0;
        writtenVideoFrames = 0L;
        synchronized (muxerLock) {
            muxerWaitStartMs = SystemClock.elapsedRealtime();
        }

        final int expectedGen = sessionGeneration;
        muxerWriterThread = new Thread(this::runMuxerWriterLoop, "MuxerWriterThread");
        muxerWriterThread.start();

        videoThread = new Thread(() -> drainVideoEncoder(expectedGen), "VideoEncoderThread");
        videoThread.start();

        // WATCHDOG TIMER (ignores paused/stopped sessions and nudges static screens before triggering fallback)
        cancelWatchdogTimers();
        watchdogRunnable = () -> {
            if (expectedGen != sessionGeneration || released.get() || isStopping.get()) {
                return;
            }
            if (isRecording.get() && !isPaused.get() && videoFrameCount == 0) {
                if (videoTrackIndex != -1) {
                    Log.w(TAG, "WATCHDOG: 0 frames produced in 2.5s (videoTrack ready). Requesting sync nudge for static screen...");
                    requestVideoSyncFrame();
                    watchdogFollowupRunnable = () -> {
                        if (expectedGen == sessionGeneration
                                && !released.get() && !isStopping.get()
                                && isRecording.get() && !isPaused.get()
                                && videoFrameCount == 0) {
                            Log.e(TAG, "WATCHDOG: Still 0 frames after sync nudge. Hardware choked!");
                            triggerWatchdogFallback();
                        }
                    };
                    mainHandler.postDelayed(watchdogFollowupRunnable, 1500L);
                } else {
                    Log.e(TAG, "WATCHDOG: 0 frames produced in 2.5s. Hardware choked!");
                    triggerWatchdogFallback();
                }
            }
        };
        mainHandler.postDelayed(watchdogRunnable, 2500L);

        if (audioEncoder != null) {
            audioThread = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
                } catch (Throwable ignored) {}
                try {
                    AudioRecord primaryRecord;
                    synchronized (audioRecordLock) {
                        primaryRecord = audioRecord;
                    }
                    if (audioEncoder != null && primaryRecord != null && expectedGen == sessionGeneration) {
                        if (primaryRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                            throw new IOException("AudioRecord failed to initialize");
                        }
                        synchronized (audioRecordLock) {
                            if (audioRecordSecondary != null && audioRecordSecondary.getState() != AudioRecord.STATE_INITIALIZED) {
                                Log.w(TAG, "Secondary AudioRecord failed. Falling back to single audio.");
                                safeReleaseAudioRecord(audioRecordSecondary);
                                audioRecordSecondary = null;
                            }
                        }

                        primaryRecord.startRecording();
                        synchronized (audioRecordLock) {
                            if (audioRecordSecondary != null) {
                                audioRecordSecondary.startRecording();
                            }
                        }

                        if (primaryRecord.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                            throw new IOException("AudioRecord failed to start");
                        }
                        drainAudio(expectedGen);
                    } else if (expectedGen == sessionGeneration) {
                        notifyAudioFallbackToast();
                        markAudioAbandonedAndTryStartMuxer(expectedGen);
                    }
                } catch (Exception e) {
                    if (expectedGen == sessionGeneration) {
                        Log.e(TAG, "Fatal audio thread error", e);
                        notifyAudioFallbackToast();
                        markAudioAbandonedAndTryStartMuxer(expectedGen);
                    }
                }
            }, "AudioEncoderThread");
            audioThread.start();
        }
    }

    private void clearPendingSamplesLocked() {
        pendingVideoSamples.clear();
        pendingAudioSamples.clear();
        muxerWriteQueue.clear();
        pendingVideoBytes = 0L;
        pendingAudioBytes = 0L;
        muxerWriteQueueBytes = 0L;
    }

    private void openOutputMuxer(String fileName) throws IOException {
        usingSafOutput = false;
        outputUri = null;
        outputFilePath = null;
        effectiveSaveDisplayPath = RecordingStorageHelper.DEFAULT_DISPLAY_PATH;

        Uri customTree = settings.getCustomSaveTreeUri();
        if (customTree != null) {
            try {
                ContentResolver cr = context.getContentResolver();
                String treeDocId = DocumentsContract.getTreeDocumentId(customTree);
                Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(customTree, treeDocId);
                Uri docUri = DocumentsContract.createDocument(cr, parentDocUri, "video/mp4", fileName);
                if (docUri == null) {
                    throw new IOException("DocumentsContract.createDocument returned null");
                }
                ParcelFileDescriptor safPfd = cr.openFileDescriptor(docUri, "rw");
                if (safPfd == null) {
                    RecordingStorageHelper.deleteOutput(context, docUri, null);
                    throw new IOException("Failed to open SAF FileDescriptor");
                }
                pfd = safPfd;
                outputUri = docUri;
                usingSafOutput = true;
                effectiveSaveDisplayPath = settings.getSaveDirectoryDisplayPath();
                muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                return;
            } catch (Exception e) {
                Log.w(TAG, "Custom SAF directory failed, falling back to /Movies/RecorderX", e);
                try { if (pfd != null) { pfd.close(); pfd = null; } } catch (Exception ignored) {}
                RecordingStorageHelper.deleteOutput(context, outputUri, null);
                outputUri = null;
                usingSafOutput = false;
                effectiveSaveDisplayPath = RecordingStorageHelper.DEFAULT_DISPLAY_PATH;
                mainHandler.post(() -> android.widget.Toast.makeText(
                        context, R.string.toast_save_location_fallback, android.widget.Toast.LENGTH_LONG).show());
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RecorderX");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);

            outputUri = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (outputUri == null) throw new IOException("Failed to create MediaStore entry");

            pfd = context.getContentResolver().openFileDescriptor(outputUri, "rw");
            if (pfd == null) throw new IOException("Failed to open FileDescriptor");
            muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        } else {
            File storageDir = new File(Environment.getExternalStorageDirectory(), "RecorderX");
            if (!storageDir.exists() && !storageDir.mkdirs()) {
                storageDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "RecorderX");
                storageDir.mkdirs();
            }
            File file = new File(storageDir, fileName);
            outputFilePath = file.getAbsolutePath();
            muxer = new MediaMuxer(outputFilePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        }
    }

    private void resetMuxerAndTimingState() {
        synchronized (muxerLock) {
            videoTrackIndex = -1;
            audioTrackIndex = -1;
            pendingAudioFormat = null;
            muxerStarted = false;
            audioTrackAbandoned = false;
            audioDrainCompleted = false;
            writerStopRequested = false;
            writerAbortRequested = false;
            writerFailed = false;
            originUs = -1L;
            firstVideoMonoUs = -1L;
            videoClockOffsetUs = 0L;
            videoClockOffsetResolved = false;
            lastWrittenVideoPtsUs = -1L;
            lastWrittenAudioPtsUs = -1L;
            muxerWaitStartMs = 0L;
            clearPendingSamplesLocked();
        }
        synchronized (pauseLock) {
            pauseIntervals.clear();
            activePauseStartUs = -1L;
        }
        synchronized (audioRecordLock) {
            secondaryAudioInUse = false;
            audioRecordLock.notifyAll();
        }
        isStopping.set(false);
        eosDeadlineMs = 0L;
        videoEosRequestedOrFailed = false;
        audioFailureNotified.set(false);
        activeFps = 0;
        activeBitrate = 0;
        activeBitrateMode = 0;
        activeMime = null;
        activeCodecName = null;
        activeIsSoftware = false;
        activeBitrateClampedLow = false;
        videoFrameCount = 0;
        writtenVideoFrames = 0L;
        isPaused.set(false);
        sessionGeneration++;
    }

    private void markAudioAbandonedAndTryStartMuxer(int expectedGen) {
        if (expectedGen != sessionGeneration) {
            return;
        }
        MediaCodec encoderToRelease = null;
        boolean needSync = false;
        synchronized (muxerLock) {
            if (expectedGen != sessionGeneration) {
                return;
            }
            encoderToRelease = audioEncoder;
            audioEncoder = null;
            pendingAudioFormat = null;
            audioTrackAbandoned = true;
            audioDrainCompleted = true;
            pendingAudioSamples.clear();
            pendingAudioBytes = 0L;
            needSync = maybeStartMuxerLocked();
        }
        safeReleaseCodec(encoderToRelease);
        releaseCaptureAudioRecords();
        if (needSync) {
            requestVideoSyncFrame();
        }
    }

    private long normalizeVideoToMonotonicUs(long rawVideoPtsUs) {
        if (!videoClockOffsetResolved) {
            long nowMonoUs = System.nanoTime() / 1000L;
            long deltaUs = nowMonoUs - rawVideoPtsUs;
            if (Math.abs(deltaUs) > ENCODER_MONOTONIC_TOLERANCE_US) {
                videoClockOffsetUs = deltaUs;
                Log.w(TAG, "Video PTS not on CLOCK_MONOTONIC (delta=" + (deltaUs / 1000L)
                        + "ms). Applying monotonic offset.");
            } else {
                videoClockOffsetUs = 0L;
            }
            videoClockOffsetResolved = true;
        }
        return rawVideoPtsUs + videoClockOffsetUs;
    }

    private void enqueuePendingVideoLocked(EncodedSample sample) {
        while (pendingVideoBytes + sample.info.size > MAX_MUXER_QUEUE_BYTES && !pendingVideoSamples.isEmpty()) {
            EncodedSample dropped = pendingVideoSamples.pollFirst();
            if (dropped != null) {
                pendingVideoBytes = Math.max(0L, pendingVideoBytes - dropped.info.size);
            }
        }
        pendingVideoSamples.addLast(sample);
        pendingVideoBytes += sample.info.size;
    }

    private void enqueuePendingAudioLocked(EncodedSample sample) {
        while (pendingAudioBytes + sample.info.size > MAX_PENDING_AUDIO_BYTES && !pendingAudioSamples.isEmpty()) {
            EncodedSample dropped = pendingAudioSamples.pollFirst();
            if (dropped != null) {
                pendingAudioBytes = Math.max(0L, pendingAudioBytes - dropped.info.size);
            }
        }
        pendingAudioSamples.addLast(sample);
        pendingAudioBytes += sample.info.size;
    }

    private boolean maybeStartMuxerLocked() {
        if (muxerStarted || muxer == null || videoTrackIndex == -1) {
            return false;
        }

        boolean expectAudio = (audioEncoder != null) && !audioTrackAbandoned;
        boolean videoHasSample = !pendingVideoSamples.isEmpty();
        boolean audioReady = !expectAudio
                || (audioTrackIndex != -1 && (!pendingAudioSamples.isEmpty() || audioDrainCompleted))
                || (audioTrackIndex == -1 && audioDrainCompleted);

        boolean timedOutWaitingForAudio = false;
        if (expectAudio && !audioReady && muxerWaitStartMs > 0L) {
            long waitedMs = SystemClock.elapsedRealtime() - muxerWaitStartMs;
            if (waitedMs >= MUXER_AUDIO_WAIT_TIMEOUT_MS || pendingVideoBytes >= MAX_PENDING_VIDEO_BYTES) {
                timedOutWaitingForAudio = true;
            }
        }

        if (!videoHasSample || (!audioReady && !timedOutWaitingForAudio)) {
            return false;
        }

        if (timedOutWaitingForAudio || (expectAudio && audioDrainCompleted && audioTrackIndex == -1)) {
            long waitedMs = SystemClock.elapsedRealtime() - muxerWaitStartMs;
            Log.w(TAG, "Audio not ready after " + waitedMs + "ms (audioTrack=" + audioTrackIndex
                    + ", pendingAudio=" + pendingAudioSamples.size()
                    + ", audioDrainCompleted=" + audioDrainCompleted
                    + "). Starting muxer without waiting further.");
            if (audioTrackIndex == -1) {
                audioTrackAbandoned = true;
                pendingAudioFormat = null;
                pendingAudioSamples.clear();
                pendingAudioBytes = 0L;
            }
        }

        trimLeadingNonKeyFramesLocked();
        if (pendingVideoSamples.isEmpty()) {
            return false;
        }

        long rawFirstVidUs = pendingVideoSamples.peekFirst().info.presentationTimeUs;
        long rawFirstAudUs = (audioTrackIndex != -1 && !pendingAudioSamples.isEmpty())
                ? pendingAudioSamples.peekFirst().info.presentationTimeUs
                : Long.MAX_VALUE;
        long adjFirstVidUs = adjustForPausesUs(rawFirstVidUs);
        long adjFirstAudUs = (rawFirstAudUs == Long.MAX_VALUE)
                ? Long.MAX_VALUE
                : adjustForPausesUs(rawFirstAudUs);
        originUs = Math.min(adjFirstVidUs, adjFirstAudUs);

        try {
            muxer.start();
            muxerStarted = true;
            Log.i(TAG, "Muxer started (videoTrack=" + videoTrackIndex + ", audioTrack=" + audioTrackIndex
                    + ", originUs=" + originUs + ", firstVidUs=" + adjFirstVidUs
                    + ", firstAudUs=" + (adjFirstAudUs == Long.MAX_VALUE ? -1L : adjFirstAudUs)
                    + ", preBufferedVideo=" + pendingVideoSamples.size()
                    + ", preBufferedAudio=" + pendingAudioSamples.size() + ")");
        } catch (Exception e) {
            Log.e(TAG, "Muxer start failed", e);
            writerFailed = true;
            pendingAudioFormat = null;
            clearPendingSamplesLocked();
            muxerLock.notifyAll();
            postStopOnFatalError();
            return false;
        }

        boolean firstVideoIsKeyFrame = flushPendingSamplesLocked();
        return !firstVideoIsKeyFrame;
    }

    private void trimLeadingNonKeyFramesLocked() {
        if (pendingVideoSamples.isEmpty()) return;
        if ((pendingVideoSamples.peekFirst().info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
            return;
        }
        boolean hasLaterKeyFrame = false;
        for (EncodedSample sample : pendingVideoSamples) {
            if ((sample.info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                hasLaterKeyFrame = true;
                break;
            }
        }
        if (!hasLaterKeyFrame) return;

        while (!pendingVideoSamples.isEmpty()
                && (pendingVideoSamples.peekFirst().info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0) {
            EncodedSample dropped = pendingVideoSamples.pollFirst();
            if (dropped != null) {
                pendingVideoBytes = Math.max(0L, pendingVideoBytes - dropped.info.size);
            }
        }
    }

    private boolean flushPendingSamplesLocked() {
        boolean firstVideoIsKeyFrame = !pendingVideoSamples.isEmpty()
                && (pendingVideoSamples.peekFirst().info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;

        if (audioTrackIndex == -1) {
            pendingAudioSamples.clear();
            pendingAudioBytes = 0L;
        }

        while (!pendingVideoSamples.isEmpty() || !pendingAudioSamples.isEmpty()) {
            boolean takeVideo;
            if (pendingAudioSamples.isEmpty()) {
                takeVideo = true;
            } else if (pendingVideoSamples.isEmpty()) {
                takeVideo = false;
            } else {
                takeVideo = pendingVideoSamples.peekFirst().info.presentationTimeUs
                        <= pendingAudioSamples.peekFirst().info.presentationTimeUs;
            }

            if (takeVideo) {
                EncodedSample sample = pendingVideoSamples.pollFirst();
                if (sample != null) {
                    pendingVideoBytes = Math.max(0L, pendingVideoBytes - sample.info.size);
                    enqueueNormalizedToWriterLocked(sample);
                }
            } else {
                EncodedSample sample = pendingAudioSamples.pollFirst();
                if (sample != null) {
                    pendingAudioBytes = Math.max(0L, pendingAudioBytes - sample.info.size);
                    enqueueNormalizedToWriterLocked(sample);
                }
            }
        }
        return firstVideoIsKeyFrame;
    }

    private void enqueueNormalizedToWriterLocked(EncodedSample sample) {
        int trackIndex = sample.isVideo ? videoTrackIndex : audioTrackIndex;
        if (!muxerStarted || muxer == null || trackIndex == -1 || sample.info.size <= 0) {
            return;
        }
        long adjustedPtsUs = adjustForPausesUs(sample.info.presentationTimeUs) - originUs;
        if (adjustedPtsUs < 0L) {
            adjustedPtsUs = 0L;
        }
        if (sample.isVideo) {
            if (lastWrittenVideoPtsUs >= 0L && adjustedPtsUs <= lastWrittenVideoPtsUs) {
                adjustedPtsUs = lastWrittenVideoPtsUs + 1L;
            }
            lastWrittenVideoPtsUs = adjustedPtsUs;
        } else {
            if (lastWrittenAudioPtsUs >= 0L && adjustedPtsUs <= lastWrittenAudioPtsUs) {
                adjustedPtsUs = lastWrittenAudioPtsUs + 1L;
            }
            lastWrittenAudioPtsUs = adjustedPtsUs;
        }
        sample.info.presentationTimeUs = adjustedPtsUs;
        muxerWriteQueue.addLast(sample);
        muxerWriteQueueBytes += sample.info.size;
        muxerLock.notifyAll();
    }

    private void postStopOnFatalError() {
        mainHandler.post(() -> {
            if (released.get() || isStopping.get()) {
                return;
            }
            if (listener != null) {
                listener.onSystemStop();
            } else {
                stop();
            }
        });
    }

    private void handleEncodedSample(int expectedGen, EncodedSample sample) {
        boolean needSync = false;
        synchronized (muxerLock) {
            if (expectedGen != sessionGeneration || writerAbortRequested || writerFailed || muxer == null) {
                return;
            }
            if (muxerStarted) {
                int trackIndex = sample.isVideo ? videoTrackIndex : audioTrackIndex;
                if (trackIndex == -1) {
                    return;
                }
                while ((muxerWriteQueueBytes + sample.info.size > MAX_MUXER_QUEUE_BYTES
                        || muxerWriteQueue.size() >= MAX_MUXER_QUEUE_ITEMS)
                        && !writerAbortRequested && !writerFailed
                        && expectedGen == sessionGeneration
                        && (isRecording.get() || isStopping.get())) {
                    try {
                        muxerLock.wait(20L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (expectedGen != sessionGeneration || writerAbortRequested || writerFailed || !muxerStarted) {
                    return;
                }
                enqueueNormalizedToWriterLocked(sample);
            } else if (sample.isVideo) {
                enqueuePendingVideoLocked(sample);
                needSync = maybeStartMuxerLocked();
            } else if (!audioTrackAbandoned) {
                if (audioTrackIndex == -1 && pendingAudioFormat != null) {
                    try {
                        audioTrackIndex = muxer.addTrack(pendingAudioFormat);
                        pendingAudioFormat = null;
                    } catch (Exception e) {
                        Log.e(TAG, "Failed to add audio track", e);
                        pendingAudioFormat = null;
                        audioTrackAbandoned = true;
                        needSync = maybeStartMuxerLocked();
                    }
                }
                if (!audioTrackAbandoned && audioTrackIndex != -1) {
                    enqueuePendingAudioLocked(sample);
                    needSync = maybeStartMuxerLocked();
                }
            }
        }
        if (needSync) {
            requestVideoSyncFrame();
        }
    }

    private void runMuxerWriterLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE);
        } catch (Throwable ignored) {}

        int consecutiveWriteErrors = 0;
        while (true) {
            EncodedSample sample;
            synchronized (muxerLock) {
                while (!writerAbortRequested && !writerFailed
                        && (muxerWriteQueue.isEmpty() || !muxerStarted)) {
                    if (writerStopRequested && (muxerWriteQueue.isEmpty() || !muxerStarted)) {
                        return;
                    }
                    try {
                        muxerLock.wait(50L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (writerAbortRequested || writerFailed) {
                    return;
                }
                sample = muxerWriteQueue.pollFirst();
                if (sample != null) {
                    muxerWriteQueueBytes = Math.max(0L, muxerWriteQueueBytes - sample.info.size);
                    muxerLock.notifyAll();
                }
            }

            if (sample == null) continue;
            int trackIndex = sample.isVideo ? videoTrackIndex : audioTrackIndex;
            if (trackIndex == -1) continue;

            synchronized (muxerIoLock) {
                MediaMuxer currentMuxer = muxer;
                if (currentMuxer == null || !muxerStarted || writerAbortRequested) {
                    return;
                }
                try {
                    currentMuxer.writeSampleData(trackIndex, sample.data, sample.info);
                    if (sample.isVideo) {
                        writtenVideoFrames++;
                    }
                    consecutiveWriteErrors = 0;
                } catch (Exception e) {
                    consecutiveWriteErrors++;
                    Log.e(TAG, "Muxer writeSampleData error (isVideo=" + sample.isVideo
                            + ", size=" + sample.info.size + ", pts=" + sample.info.presentationTimeUs + ")", e);
                    if (e instanceof IllegalStateException || consecutiveWriteErrors >= 3) {
                        synchronized (muxerLock) {
                            writerFailed = true;
                            muxerWriteQueue.clear();
                            muxerWriteQueueBytes = 0L;
                            muxerLock.notifyAll();
                        }
                        postStopOnFatalError();
                        return;
                    }
                }
            }
        }
    }

    private void requestVideoSyncFrame() {
        MediaCodec encoder = videoEncoder;
        if (encoder == null || !isRecording.get()) return;
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(params);
            Log.d(TAG, "Requested immediate video sync frame");
        } catch (Exception e) {
            Log.w(TAG, "Failed to request sync frame", e);
        }
    }

    private void drainVideoEncoder(int expectedGen) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
        } catch (Throwable ignored) {}
        MediaCodec encoder = videoEncoder;
        if (encoder == null) return;
        MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
        try {
            while (expectedGen == sessionGeneration && (isRecording.get()
                    || (isStopping.get() && !videoEosRequestedOrFailed && SystemClock.elapsedRealtime() < eosDeadlineMs))) {
                int outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 10000);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    boolean needSync = false;
                    synchronized (muxerLock) {
                        if (expectedGen == sessionGeneration && muxer != null && !muxerStarted && videoTrackIndex == -1) {
                            MediaFormat newFormat = encoder.getOutputFormat();
                            Log.d(TAG, "Video format changed: " + newFormat);
                            videoTrackIndex = muxer.addTrack(newFormat);
                            needSync = maybeStartMuxerLocked();
                        }
                    }
                    if (needSync) requestVideoSyncFrame();
                } else if (outputIndex >= 0) {
                    boolean isEos = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    ByteBuffer outputBuffer = encoder.getOutputBuffer(outputIndex);

                    if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        bufferInfo.size = 0;
                    }

                    if (expectedGen == sessionGeneration && outputBuffer != null && bufferInfo.size > 0) {
                        long monoPtsUs = normalizeVideoToMonotonicUs(bufferInfo.presentationTimeUs);
                        bufferInfo.presentationTimeUs = monoPtsUs;
                        EncodedSample sample = new EncodedSample(outputBuffer, bufferInfo, true);
                        if (firstVideoMonoUs == -1L) {
                            firstVideoMonoUs = monoPtsUs;
                        }
                        handleEncodedSample(expectedGen, sample);
                        videoFrameCount++;
                    }
                    encoder.releaseOutputBuffer(outputIndex, false);
                    if (isEos) {
                        Log.d(TAG, "Video encoder EOS reached");
                        break;
                    }
                } else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!muxerStarted) {
                        boolean needSync;
                        synchronized (muxerLock) {
                            needSync = (expectedGen == sessionGeneration) && maybeStartMuxerLocked();
                        }
                        if (needSync) requestVideoSyncFrame();
                    }
                }
            }
        } catch (Exception e) {
            if (expectedGen != sessionGeneration) {
                return;
            }
            Log.e(TAG, "Drain video error", e);
            videoEosRequestedOrFailed = true;
            if (!released.get() && isRecording.get() && !isStopping.get()) {
                handleFatalVideoEncoderFailure(expectedGen);
            }
        }
    }

    private void handleFatalVideoEncoderFailure(int expectedGen) {
        mainHandler.post(() -> {
            if (expectedGen != sessionGeneration || released.get() || isStopping.get()) {
                return;
            }
            if (videoFrameCount == 0) {
                Log.e(TAG, "Video encoder failed before producing frames; triggering fallback");
                triggerWatchdogFallback();
            } else if (listener != null) {
                Log.e(TAG, "Video encoder failed mid-recording; stopping session cleanly");
                listener.onSystemStop();
            } else {
                stop();
            }
        });
    }

    private long computeAudioChunkPtsUs(
            AudioRecord record,
            AudioTimestamp timestamp,
            long framesBeforeRead,
            int chunkFrames,
            int sampleRate,
            long expectedNextAudioPtsUs,
            long lastQueuedAudioInputPtsUs) {
        long nowMonoUs = System.nanoTime() / 1000L;
        long chunkDurationUs = (chunkFrames * 1_000_000L) / sampleRate;
        long fallbackStartUs = nowMonoUs - chunkDurationUs;
        long measuredStartUs = fallbackStartUs;

        if (record != null) {
            try {
                int status = record.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC);
                if (status == AudioRecord.SUCCESS && timestamp.nanoTime > 0L && timestamp.framePosition >= 0L) {
                    long tsStartUs = (timestamp.nanoTime / 1000L)
                            + ((framesBeforeRead - timestamp.framePosition) * 1_000_000L) / sampleRate;
                    if (Math.abs(tsStartUs - fallbackStartUs) <= AUDIO_TIMESTAMP_SANITY_US) {
                        measuredStartUs = tsStartUs;
                    }
                }
            } catch (Exception ignored) {}
        }

        long ptsUs;
        if (expectedNextAudioPtsUs < 0L) {
            ptsUs = measuredStartUs;
        } else {
            long diffUs = measuredStartUs - expectedNextAudioPtsUs;
            if (Math.abs(diffUs) <= AUDIO_JITTER_WINDOW_US) {
                // Smoothly track monotonic hardware clock without introducing frame-to-frame jitter
                ptsUs = expectedNextAudioPtsUs + (diffUs / 8L);
            } else if (diffUs > AUDIO_JITTER_WINDOW_US) {
                ptsUs = measuredStartUs;
            } else {
                ptsUs = expectedNextAudioPtsUs;
            }
        }

        if (lastQueuedAudioInputPtsUs >= 0L && ptsUs <= lastQueuedAudioInputPtsUs) {
            ptsUs = lastQueuedAudioInputPtsUs + 1L;
        }
        return ptsUs;
    }

    private int queuePcmToEncoder(
            MediaCodec encoder,
            ByteBuffer pcmBuffer,
            int totalBytes,
            long startPtsUs,
            int sampleRate,
            int expectedGen) {
        int offset = 0;
        long ptsUs = startPtsUs;
        int consecutiveBusy = 0;

        while (offset < totalBytes && expectedGen == sessionGeneration && !audioTrackAbandoned && !isPaused.get()) {
            if (!isRecording.get() && !isStopping.get()) {
                break;
            }
            int inputIndex = encoder.dequeueInputBuffer(10000);
            if (inputIndex < 0) {
                drainAudioOutput(false, expectedGen);
                if (++consecutiveBusy > 200) {
                    Log.w(TAG, "Audio encoder input stalled; dropping remaining " + (totalBytes - offset) + " PCM bytes");
                    break;
                }
                continue;
            }
            consecutiveBusy = 0;
            ByteBuffer inputBuffer = encoder.getInputBuffer(inputIndex);
            if (inputBuffer == null) {
                encoder.queueInputBuffer(inputIndex, 0, 0, ptsUs, 0);
                break;
            }
            inputBuffer.clear();
            int bytesToCopy = Math.min(totalBytes - offset, inputBuffer.remaining());
            bytesToCopy = (bytesToCopy / PCM_BYTES_PER_FRAME) * PCM_BYTES_PER_FRAME;
            if (bytesToCopy <= 0) {
                encoder.queueInputBuffer(inputIndex, 0, 0, ptsUs, 0);
                break;
            }
            pcmBuffer.position(offset);
            pcmBuffer.limit(offset + bytesToCopy);
            inputBuffer.put(pcmBuffer);

            long queuedFrames = bytesToCopy / PCM_BYTES_PER_FRAME;
            long queuedDurationUs = (queuedFrames * 1_000_000L) / sampleRate;
            encoder.queueInputBuffer(inputIndex, 0, bytesToCopy, ptsUs, 0);
            offset += bytesToCopy;
            ptsUs += queuedDurationUs;
            drainAudioOutput(false, expectedGen);
        }
        return offset;
    }

    private long queueSilenceDuration(
            MediaCodec encoder,
            long startPtsUs,
            long gapUs,
            int sampleRate,
            int maxChunkBytes,
            String reason,
            int expectedGen) {
        long remainingFrames = (gapUs * sampleRate) / 1_000_000L;
        if (remainingFrames <= 0L) return startPtsUs;

        if (cachedZeroAudioBuffer == null || cachedZeroAudioBuffer.capacity() < maxChunkBytes) {
            cachedZeroAudioBuffer = ByteBuffer.allocateDirect(maxChunkBytes);
        }
        ByteBuffer zeroBuffer = cachedZeroAudioBuffer;
        long silencePtsUs = startPtsUs;
        Log.d(TAG, "Injecting " + (gapUs / 1000L) + "ms audio silence (" + reason + ")");

        while (remainingFrames > 0L && expectedGen == sessionGeneration && !audioTrackAbandoned && !isPaused.get()) {
            if (!isRecording.get() && !isStopping.get()) {
                break;
            }
            int framesToWrite = (int) Math.min(remainingFrames, maxChunkBytes / PCM_BYTES_PER_FRAME);
            int bytesToWrite = framesToWrite * PCM_BYTES_PER_FRAME;
            if (bytesToWrite <= 0) break;

            zeroBuffer.clear();
            zeroBuffer.limit(bytesToWrite);
            int queuedBytes = queuePcmToEncoder(encoder, zeroBuffer, bytesToWrite, silencePtsUs, sampleRate, expectedGen);
            if (queuedBytes <= 0) {
                break;
            }
            int queuedFrames = queuedBytes / PCM_BYTES_PER_FRAME;
            remainingFrames -= queuedFrames;
            silencePtsUs += (queuedFrames * 1_000_000L) / sampleRate;
        }
        return silencePtsUs;
    }

    @VisibleForTesting
    static int mixPcmBuffers(
            ByteBuffer primaryOut,
            byte[] primaryBytes,
            int read,
            ByteBuffer secBuffer,
            byte[] secondaryBytes,
            int readSec) {
        primaryOut.get(primaryBytes, 0, read);
        secBuffer.get(secondaryBytes, 0, readSec);

        int mixLen = Math.min(read, readSec) & ~1;
        for (int i = 0; i < mixLen; i += 2) {
            short sample1 = (short) ((primaryBytes[i] & 0xFF) | (primaryBytes[i + 1] << 8));
            short sample2 = (short) ((secondaryBytes[i] & 0xFF) | (secondaryBytes[i + 1] << 8));

            int mixed = sample1 + sample2;
            int abs = Math.abs(mixed);
            if (abs > 24576) {
                // Soft-knee limiter above 75% scale prevents harsh digital clipping while keeping single-source volume
                int excess = abs - 24576;
                int compressed = 24576 + (int) ((excess * 8191L) / (excess + 8191L));
                mixed = mixed >= 0 ? compressed : -compressed;
            }

            primaryBytes[i] = (byte) (mixed & 0xFF);
            primaryBytes[i + 1] = (byte) ((mixed >> 8) & 0xFF);
        }

        if (readSec > read) {
            System.arraycopy(secondaryBytes, mixLen, primaryBytes, mixLen, readSec - mixLen);
        }
        int outLen = Math.max(read, readSec);
        primaryOut.clear();
        primaryOut.put(primaryBytes, 0, outLen);
        primaryOut.position(0);
        return outLen;
    }

    private void releaseSecondaryAudioInUse() {
        synchronized (audioRecordLock) {
            secondaryAudioInUse = false;
            audioRecordLock.notifyAll();
        }
    }

    private void drainPausedSecondaryAndOutput(ByteBuffer secBuffer, int bufferSize, int expectedGen) {
        AudioRecord secToRead;
        synchronized (audioRecordLock) {
            secToRead = audioRecordSecondary;
            if (secToRead != null) {
                secondaryAudioInUse = true;
            }
        }
        if (secToRead != null) {
            try {
                secBuffer.clear();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    secToRead.read(secBuffer, bufferSize, AudioRecord.READ_NON_BLOCKING);
                } else {
                    secToRead.read(secBuffer, bufferSize);
                }
            } catch (Exception ignored) {
            } finally {
                releaseSecondaryAudioInUse();
            }
        }
        drainAudioOutput(false, expectedGen);
    }

    @VisibleForTesting
    static boolean isFatalAudioReadError(int readResult, int consecutiveErrors) {
        if (readResult == AudioRecord.ERROR_DEAD_OBJECT || readResult == AudioRecord.ERROR_INVALID_OPERATION) {
            return consecutiveErrors >= 3;
        }
        return consecutiveErrors >= MAX_CONSECUTIVE_AUDIO_READ_ERRORS;
    }

    private void drainAudio(int expectedGen) {
        MediaCodec encoder = audioEncoder;
        AudioRecord primaryRecord;
        synchronized (audioRecordLock) {
            primaryRecord = audioRecord;
        }
        if (encoder == null || primaryRecord == null) return;
        int sampleRate = primaryRecord.getSampleRate();
        int bufferSize = 4096;
        ByteBuffer pcmBuffer = ByteBuffer.allocateDirect(bufferSize);
        ByteBuffer secBuffer = ByteBuffer.allocateDirect(bufferSize);
        byte[] primaryBytes = new byte[bufferSize];
        byte[] secondaryBytes = new byte[bufferSize];
        AudioTimestamp primaryTimestamp = new AudioTimestamp();
        AudioTimestamp secondaryTimestamp = new AudioTimestamp();

        AudioRecord lastSecRecord = null;
        long totalPrimaryFramesRead = 0L;
        long totalSecondaryFramesRead = 0L;
        long expectedNextAudioPtsUs = -1L;
        long lastQueuedAudioInputPtsUs = -1L;
        boolean firstAudioChunkHandled = false;
        boolean wasPaused = false;
        int consecutiveReadErrors = 0;

        try {
            while (expectedGen == sessionGeneration && isRecording.get() && !audioTrackAbandoned) {
                pcmBuffer.clear();
                long primaryFramesBefore = totalPrimaryFramesRead;
                int read = primaryRecord.read(pcmBuffer, bufferSize);
                if (read > 0) {
                    totalPrimaryFramesRead += (read / PCM_BYTES_PER_FRAME);
                }

                if (isPaused.get()) {
                    wasPaused = true;
                    drainPausedSecondaryAndOutput(secBuffer, bufferSize, expectedGen);
                    if (read <= 0) {
                        if (isFatalAudioReadError(read, ++consecutiveReadErrors)) {
                            throw new IOException("AudioRecord failed while paused (read=" + read + ")");
                        }
                        SystemClock.sleep(10);
                    } else {
                        consecutiveReadErrors = 0;
                    }
                    continue;
                }

                boolean secHeld = false;
                int readSec = 0;
                long secondaryFramesBefore = totalSecondaryFramesRead;
                AudioRecord activeSecRecord = null;
                long chunkMonoStartUs = -1L;
                int alignedBytes = 0;
                int chunkFrames = 0;
                long chunkDurationUs = 0L;

                try {
                    AudioRecord secToRead;
                    synchronized (audioRecordLock) {
                        secToRead = audioRecordSecondary;
                        if (secToRead != null) {
                            secondaryAudioInUse = true;
                            secHeld = true;
                        }
                    }
                    if (secToRead != null) {
                        if (secToRead != lastSecRecord) {
                            totalSecondaryFramesRead = 0L;
                            secondaryFramesBefore = 0L;
                            lastSecRecord = secToRead;
                        }
                        secBuffer.clear();
                        try {
                            int bytesRead = secToRead.read(secBuffer, bufferSize);
                            if (bytesRead > 0) {
                                totalSecondaryFramesRead += (bytesRead / PCM_BYTES_PER_FRAME);
                                if (!isMicMuted.get()) {
                                    readSec = bytesRead;
                                    activeSecRecord = secToRead;
                                }
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "Error reading from secondary audio record", e);
                        }
                    }

                    if (read <= 0 && readSec <= 0) {
                        if (secHeld) {
                            secHeld = false;
                            releaseSecondaryAudioInUse();
                        }
                        if (isFatalAudioReadError(read, ++consecutiveReadErrors)) {
                            throw new IOException("AudioRecord read failed (read=" + read + ")");
                        }
                        drainAudioOutput(false, expectedGen);
                        SystemClock.sleep(10);
                        continue;
                    }
                    consecutiveReadErrors = 0;

                    boolean usedPrimaryClock = (read > 0);
                    AudioRecord clockSourceRecord = usedPrimaryClock ? primaryRecord : activeSecRecord;
                    long framesBeforeClock = usedPrimaryClock ? primaryFramesBefore : secondaryFramesBefore;
                    AudioTimestamp tsScratch = usedPrimaryClock ? primaryTimestamp : secondaryTimestamp;

                    if (read > 0 && readSec > 0) {
                        read = mixPcmBuffers(pcmBuffer, primaryBytes, read, secBuffer, secondaryBytes, readSec);
                    } else if (read <= 0 && readSec > 0) {
                        secBuffer.get(secondaryBytes, 0, readSec);
                        pcmBuffer.clear();
                        pcmBuffer.put(secondaryBytes, 0, readSec);
                        pcmBuffer.position(0);
                        read = readSec;
                    }

                    alignedBytes = (read / PCM_BYTES_PER_FRAME) * PCM_BYTES_PER_FRAME;
                    if (alignedBytes > 0) {
                        chunkFrames = alignedBytes / PCM_BYTES_PER_FRAME;
                        chunkDurationUs = (chunkFrames * 1_000_000L) / sampleRate;
                        if (wasPaused) {
                            wasPaused = false;
                            // Reset continuous expectation so paused gaps are not filled with silence
                            expectedNextAudioPtsUs = -1L;
                        }

                        chunkMonoStartUs = computeAudioChunkPtsUs(
                                clockSourceRecord, tsScratch, framesBeforeClock,
                                chunkFrames, sampleRate, expectedNextAudioPtsUs, lastQueuedAudioInputPtsUs);
                    }
                } finally {
                    if (secHeld) {
                        releaseSecondaryAudioInUse();
                    }
                }

                if (alignedBytes > 0) {
                    if (!firstAudioChunkHandled) {
                        firstAudioChunkHandled = true;
                        long vFirst = firstVideoMonoUs;
                        if (!audioTrackAbandoned && vFirst != -1L && chunkMonoStartUs > vFirst + chunkDurationUs) {
                            long gapUs = Math.min(chunkMonoStartUs - vFirst, MAX_LEADING_SILENCE_US);
                            long silenceEndUs = queueSilenceDuration(
                                    encoder, chunkMonoStartUs - gapUs, gapUs, sampleRate, bufferSize, "leading startup alignment", expectedGen);
                            if (silenceEndUs > chunkMonoStartUs) {
                                chunkMonoStartUs = silenceEndUs;
                            }
                        }
                    } else if (expectedNextAudioPtsUs >= 0L
                            && chunkMonoStartUs - expectedNextAudioPtsUs > AUDIO_JITTER_WINDOW_US
                            && !audioTrackAbandoned) {
                        long gapUs = Math.min(chunkMonoStartUs - expectedNextAudioPtsUs, MAX_MID_GAP_SILENCE_US);
                        long silenceEndUs = queueSilenceDuration(
                                encoder, expectedNextAudioPtsUs, gapUs, sampleRate, bufferSize, "capture gap fill", expectedGen);
                        if (silenceEndUs > chunkMonoStartUs) {
                            chunkMonoStartUs = silenceEndUs;
                        }
                    }

                    if (!audioTrackAbandoned) {
                        int queuedBytes = queuePcmToEncoder(encoder, pcmBuffer, alignedBytes, chunkMonoStartUs, sampleRate, expectedGen);
                        if (queuedBytes > 0) {
                            long queuedFrames = queuedBytes / PCM_BYTES_PER_FRAME;
                            long queuedDurationUs = (queuedFrames * 1_000_000L) / sampleRate;
                            lastQueuedAudioInputPtsUs = chunkMonoStartUs
                                    + ((Math.max(0L, queuedFrames - 1L) * 1_000_000L) / sampleRate);
                            expectedNextAudioPtsUs = chunkMonoStartUs + queuedDurationUs;
                        }
                    }
                }
                drainAudioOutput(false, expectedGen);
            }

            if (expectedGen == sessionGeneration && isStopping.get() && !audioTrackAbandoned) {
                long eosPtsUs = expectedNextAudioPtsUs >= 0L
                        ? expectedNextAudioPtsUs
                        : Math.max(0L, lastQueuedAudioInputPtsUs + 1L);
                flushAudioEos(encoder, eosPtsUs, expectedGen);
            }
        } catch (Exception e) {
            if (expectedGen == sessionGeneration) {
                Log.e(TAG, "Audio capture error", e);
                notifyAudioFallbackToast();
                markAudioAbandonedAndTryStartMuxer(expectedGen);
            }
        } finally {
            if (expectedGen == sessionGeneration) {
                audioDrainCompleted = true;
                boolean needSync;
                synchronized (muxerLock) {
                    needSync = (expectedGen == sessionGeneration) && maybeStartMuxerLocked();
                }
                if (needSync) {
                    requestVideoSyncFrame();
                }
            }
        }
    }

    private void flushAudioEos(MediaCodec encoder, long eosPtsUs, int expectedGen) {
        if (encoder == null || audioTrackAbandoned || expectedGen != sessionGeneration) return;
        boolean eosQueued = false;
        long deadlineMs = eosDeadlineMs > 0L ? eosDeadlineMs : (SystemClock.elapsedRealtime() + EOS_DRAIN_TIMEOUT_MS);

        while (SystemClock.elapsedRealtime() < deadlineMs && expectedGen == sessionGeneration && !audioTrackAbandoned) {
            int inputIndex = encoder.dequeueInputBuffer(10000);
            if (inputIndex >= 0) {
                encoder.queueInputBuffer(inputIndex, 0, 0, eosPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                eosQueued = true;
                break;
            }
            drainAudioOutput(false, expectedGen);
        }

        if (eosQueued) {
            drainAudioOutput(true, expectedGen);
        } else {
            Log.w(TAG, "Timed out queuing audio EOS; draining available output");
            drainAudioOutput(false, expectedGen);
        }
    }

    private void drainAudioOutput(boolean waitForEos, int expectedGen) {
        MediaCodec encoder = audioEncoder;
        if (encoder == null || expectedGen != sessionGeneration) return;
        MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
        long timeoutUs = waitForEos ? 10000L : 0L;

        while (expectedGen == sessionGeneration) {
            if (waitForEos && SystemClock.elapsedRealtime() >= eosDeadlineMs) {
                Log.w(TAG, "Timed out waiting for audio encoder EOS");
                break;
            }
            int outputIndex = encoder.dequeueOutputBuffer(bufferInfo, timeoutUs);
            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    if (expectedGen == sessionGeneration && muxer != null && !muxerStarted && !audioTrackAbandoned && audioTrackIndex == -1) {
                        pendingAudioFormat = encoder.getOutputFormat();
                        Log.d(TAG, "Audio format changed (deferred track add until first frame): " + pendingAudioFormat);
                    }
                }
            } else if (outputIndex >= 0) {
                boolean isEos = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                ByteBuffer outputBuffer = encoder.getOutputBuffer(outputIndex);
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    bufferInfo.size = 0;
                }
                if (expectedGen == sessionGeneration && outputBuffer != null && bufferInfo.size > 0) {
                    EncodedSample sample = new EncodedSample(outputBuffer, bufferInfo, false);
                    handleEncodedSample(expectedGen, sample);
                }
                encoder.releaseOutputBuffer(outputIndex, false);
                if (isEos) {
                    if (waitForEos) {
                        Log.d(TAG, "Audio encoder EOS reached");
                    }
                    break;
                }
            } else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!waitForEos) {
                    break;
                }
            }
        }
    }

    public void stop() {
        synchronized (sessionLifecycleLock) {
            if (!released.compareAndSet(false, true)) return;
            cancelWatchdogTimers();
            cancelActiveScreenshot();
            eosDeadlineMs = SystemClock.elapsedRealtime() + EOS_DRAIN_TIMEOUT_MS;
            isStopping.set(true);
            isRecording.set(false);

            if (projectionCallback != null) {
                try { mediaProjection.unregisterCallback(projectionCallback); } catch (Exception ignored) {}
                projectionCallback = null;
            }

            if (isPaused.getAndSet(false)) {
                finalizeActivePauseInterval(System.nanoTime() / 1000L);
                if (pauseStartTimeMs != -1L) {
                    totalPauseDurationMs += (System.currentTimeMillis() - pauseStartTimeMs);
                    pauseStartTimeMs = -1L;
                }
                if (videoEncoder != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    try {
                        Bundle params = new Bundle();
                        params.putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 0);
                        videoEncoder.setParameters(params);
                    } catch (Exception ignored) {}
                }
            }

            if (virtualDisplay != null) {
                try { virtualDisplay.release(); } catch (Exception ignored) {}
                virtualDisplay = null;
            }

            boolean videoEosSignaled = false;
            if (videoEncoder != null && videoThread != null) {
                try {
                    videoEncoder.signalEndOfInputStream();
                    videoEosSignaled = true;
                } catch (Exception e) {
                    Log.w(TAG, "signalEndOfInputStream failed", e);
                }
            }
            if (!videoEosSignaled) {
                videoEosRequestedOrFailed = true;
            }

            stopAudioCaptureRecords();
            try {
                if (videoThread != null) videoThread.join(EOS_DRAIN_TIMEOUT_MS + 500L);
                if (audioThread != null) audioThread.join(EOS_DRAIN_TIMEOUT_MS + 500L);
            } catch (InterruptedException ignored) {}
            sessionGeneration++;
            videoThread = null;
            audioThread = null;
            synchronized (audioRecordLock) {
            secondaryAudioInUse = false;
            audioRecordLock.notifyAll();
        }
        isStopping.set(false);
            synchronized (muxerLock) {
                muxerLock.notifyAll();
            }

            releaseEncoderAndSurface(videoEncoder, inputSurface);
            videoEncoder = null;
            inputSurface = null;
            releaseAudioResources();

            boolean hadStartedMuxer = shutdownMuxerWriterAndMuxer(false, MUXER_WRITER_JOIN_TIMEOUT_MS);

            try { if (pfd != null) { pfd.close(); pfd = null; } } catch (Exception ignored) {}

            try { mediaProjection.stop(); } catch (Exception ignored) {}

            // Finalize MediaStore or notify Scanner (delete empty entry if muxer never started)
            if (!hadStartedMuxer) {
                RecordingStorageHelper.deleteOutput(context, outputUri, outputFilePath);
                outputFilePath = null;
                outputUri = null;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (outputUri != null && !usingSafOutput) {
                    try {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.Video.Media.IS_PENDING, 0);
                        context.getContentResolver().update(outputUri, values, null, null);
                    } catch (Exception e) {
                        Log.w(TAG, "Failed to clear IS_PENDING on MediaStore output", e);
                    }
                }
            } else if (outputFilePath != null) {
                MediaScannerConnection.scanFile(context, new String[]{outputFilePath}, null, null);
            }
            long activeMs = Math.max(0L, getActiveDurationMs());
            double avgFps = activeMs > 0L ? (writtenVideoFrames * 1000.0d) / activeMs : 0.0d;
            Log.i(TAG, String.format(Locale.US,
                    "Session summary: writtenVideoFrames=%d, activeDurationMs=%d, avgFps=%.2f, configuredFps=%d (VFR: static screens emit fewer frames)",
                    writtenVideoFrames, activeMs, avgFps, activeFps));
            Log.d(TAG, "Session stopped and saved.");
        }
    }

    private boolean shutdownMuxerWriterAndMuxer(boolean abortWriter, long joinTimeoutMs) {
        synchronized (muxerLock) {
            if (abortWriter) {
                writerAbortRequested = true;
            } else {
                writerStopRequested = true;
            }
            muxerLock.notifyAll();
        }

        Thread writer = muxerWriterThread;
        if (writer != null) {
            try {
                writer.join(joinTimeoutMs);
            } catch (InterruptedException ignored) {}
            if (writer.isAlive()) {
                Log.w(TAG, "MuxerWriterThread did not finish within " + joinTimeoutMs + "ms; aborting queue");
                synchronized (muxerLock) {
                    writerAbortRequested = true;
                    muxerLock.notifyAll();
                }
            }
            muxerWriterThread = null;
        }

        boolean muxerStoppedCleanly = false;
        boolean hadWrittenFrames;
        boolean wasStarted;
        synchronized (muxerIoLock) {
            synchronized (muxerLock) {
                wasStarted = muxerStarted;
                hadWrittenFrames = writtenVideoFrames > 0L && !writerFailed;
                if (muxer != null) {
                    if (wasStarted) {
                        try {
                            muxer.stop();
                            muxerStoppedCleanly = true;
                        } catch (Exception e) {
                            Log.e(TAG, "Muxer stop failed", e);
                        }
                    }
                    try { muxer.release(); } catch (Exception ignored) {}
                    muxer = null;
                }
                muxerStarted = false;
                pendingAudioFormat = null;
                clearPendingSamplesLocked();
            }
        }
        return wasStarted && muxerStoppedCleanly && hadWrittenFrames;
    }
    
    private int findLowerResolutionFallbackIndex(int currentRes) {
        if (currentRes >= 4) return -1;
        long currentPixels;
        if (activeWidth > 0 && activeHeight > 0) {
            currentPixels = (long) activeWidth * activeHeight;
        } else {
            int[] curDims = settings.getResolutionDimensions(currentRes, 2, 2);
            currentPixels = (long) curDims[0] * curDims[1];
        }
        int startIdx = (currentRes == 0) ? 1 : currentRes + 1;
        for (int candidate = startIdx; candidate <= 4; candidate++) {
            int[] dims = settings.getResolutionDimensions(candidate, 2, 2);
            long candidatePixels = (long) dims[0] * dims[1];
            if (candidatePixels < currentPixels) {
                return candidate;
            }
        }
        return -1;
    }

    private void triggerWatchdogFallback() {
        cancelWatchdogTimers();
        if (released.get() || isStopping.get()) {
            return;
        }
        if (!watchdogInProgress.compareAndSet(false, true)) {
            return;
        }
        int currentRes = sessionResolutionOverride != -1 ? sessionResolutionOverride : settings.getResolution();
        int nextRes = findLowerResolutionFallbackIndex(currentRes);
        if (nextRes == -1) { // Already at or below 720p pixel count
            watchdogInProgress.set(false);
            if (listener != null) {
                listener.onSystemStop();
            } else {
                stop();
            }
            return;
        }

        // Keep fallback scoped to this session/retry so saved user preferences are not overwritten
        sessionResolutionOverride = nextRes;
        mainHandler.post(() -> {
            android.widget.Toast.makeText(context, R.string.toast_hardware_overloaded, android.widget.Toast.LENGTH_LONG).show();
        });

        new Thread(() -> {
            try {
                Log.i(TAG, "Performing cleanup for fallback (transient resolution index=" + nextRes + ")...");

                boolean shouldContinue;
                synchronized (sessionLifecycleLock) {
                    if (released.get() || isStopping.get()) {
                        return;
                    }
                    // 1. Invalidate active worker generation and stop capture before joining threads
                    sessionGeneration++;
                    isStopping.set(false);
                    isRecording.set(false);
                    isPaused.set(false);
                    stopAudioCaptureRecords();
                    synchronized (muxerLock) {
                        muxerLock.notifyAll();
                    }
                    try {
                        if (videoThread != null) videoThread.join(500);
                        if (audioThread != null) audioThread.join(500);
                    } catch (InterruptedException ignored) {}
                    releaseSecondaryAudioInUse();
                    videoThread = null;
                    audioThread = null;
                    try { if (virtualDisplay != null) { virtualDisplay.release(); virtualDisplay = null; } } catch (Exception ignored) {}
                    releaseEncoderAndSurface(videoEncoder, inputSurface);
                    videoEncoder = null;
                    inputSurface = null;
                    releaseAudioResources();
                    shutdownMuxerWriterAndMuxer(true, 500L);
                    try { if (pfd != null) { pfd.close(); pfd = null; } } catch (Exception ignored) {}

                    // 2. Delete the 0-byte file
                    RecordingStorageHelper.deleteOutput(context, outputUri, outputFilePath);

                    outputFilePath = null;
                    outputUri = null;
                    shouldContinue = !released.get();
                }

                if (!shouldContinue) {
                    return;
                }

                if (Build.VERSION.SDK_INT >= 34) { // Android 14+ (UPSIDE_DOWN_CAKE)
                    Log.i(TAG, "Android 14+ detected. Re-prompting for MediaProjection...");

                    // Stop current service cleanly on the main thread
                    mainHandler.post(() -> {
                        if (listener != null) {
                            listener.onSystemStop();
                        } else {
                            stop();
                        }
                    });

                    // Fire standard clickable Notification to bypass background restrictions smoothly
                    Intent promptIntent = new Intent(context, RequestCaptureActivity.class);
                    promptIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    promptIntent.putExtra(RecorderService.EXTRA_OVERRIDE_RESOLUTION, nextRes);

                    PendingIntent pendingIntent = PendingIntent.getActivity(context, 0, promptIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

                    NotificationCompat.Builder builder = new NotificationCompat.Builder(context, "saved_channel")
                            .setSmallIcon(android.R.drawable.ic_dialog_alert)
                            .setContentTitle(context.getString(R.string.notification_overloaded_title))
                            .setContentText(context.getString(R.string.notification_overloaded_text))
                            .setPriority(NotificationCompat.PRIORITY_MAX)
                            .setContentIntent(pendingIntent) // Tap to open RequestCaptureActivity
                            .setAutoCancel(true);

                    NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
                    if (manager != null) {
                        manager.notify(9999, builder.build());
                    }
                } else {
                    Log.i(TAG, "Performing internal live-reboot for pre-A14...");
                    // 3. Wait a moment for hardware to reset without blocking stop()
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) {}

                    // 4. Re-run start logic natively only if stop() did not release during sleep
                    synchronized (sessionLifecycleLock) {
                        if (released.get() || isStopping.get()) {
                            return;
                        }
                        try {
                            start();
                        } catch (Exception e) {
                            Log.e(TAG, "Watchdog live-reboot failed", e);
                            mainHandler.post(() -> {
                                if (!released.get()) {
                                    if (listener != null) {
                                        listener.onSystemStop();
                                    } else {
                                        stop();
                                    }
                                }
                            });
                        }
                    }
                }
            } finally {
                watchdogInProgress.set(false);
            }
        }, "WatchdogFallbackThread").start();
    }

    private void cleanupScreenshotResources(
            VirtualDisplay display,
            android.media.ImageReader reader,
            Runnable timeoutRunnable,
            Runnable onCompleted) {
        if (timeoutRunnable != null) {
            mainHandler.removeCallbacks(timeoutRunnable);
        }
        synchronized (screenshotLock) {
            if (activeScreenshotDisplay == display) activeScreenshotDisplay = null;
            if (activeScreenshotReader == reader) activeScreenshotReader = null;
            if (activeScreenshotTimeoutRunnable == timeoutRunnable) activeScreenshotTimeoutRunnable = null;
        }
        if (display != null) {
            try { display.release(); } catch (Exception ignored) {}
        }
        if (reader != null) {
            try { reader.close(); } catch (Exception ignored) {}
        }
        if (onCompleted != null) {
            mainHandler.post(onCompleted);
        }
    }

    private void cancelActiveScreenshot() {
        VirtualDisplay display;
        android.media.ImageReader reader;
        Runnable timeout;
        synchronized (screenshotLock) {
            display = activeScreenshotDisplay;
            reader = activeScreenshotReader;
            timeout = activeScreenshotTimeoutRunnable;
            activeScreenshotDisplay = null;
            activeScreenshotReader = null;
            activeScreenshotTimeoutRunnable = null;
        }
        cleanupScreenshotResources(display, reader, timeout, null);
    }

    private void finishScreenshotAttempt(
            AtomicBoolean finished,
            VirtualDisplay display,
            android.media.ImageReader reader,
            Runnable timeoutRunnable,
            Runnable onCompleted) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        cleanupScreenshotResources(display, reader, timeoutRunnable, onCompleted);
    }

    public void takeScreenshot(final Runnable onCompleted) {
        cancelActiveScreenshot();
        if (released.get() || activeWidth <= 0 || activeHeight <= 0) {
            if (onCompleted != null) mainHandler.post(onCompleted);
            return;
        }

        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) wm.getDefaultDisplay().getRealMetrics(metrics);
        int density = metrics.densityDpi > 0 ? metrics.densityDpi : 300;

        final AtomicBoolean finished = new AtomicBoolean(false);
        android.media.ImageReader imageReader = null;
        VirtualDisplay screenDisplay = null;
        Runnable timeoutRunnable = null;

        try {
            @android.annotation.SuppressLint("WrongConstant")
            android.media.ImageReader createdReader = android.media.ImageReader.newInstance(
                    activeWidth, activeHeight, android.graphics.PixelFormat.RGBA_8888, 2);
            imageReader = createdReader;

            VirtualDisplay createdDisplay = mediaProjection.createVirtualDisplay(
                    "Screenshot",
                    activeWidth, activeHeight, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    createdReader.getSurface(), null, null);
            screenDisplay = createdDisplay;

            if (createdDisplay == null) {
                finishScreenshotAttempt(finished, null, createdReader, null, onCompleted);
                return;
            }

            final VirtualDisplay finalDisplay = createdDisplay;
            final android.media.ImageReader finalReader = createdReader;
            final Runnable finalTimeout = () -> {
                Log.w(TAG, "Screenshot timed out waiting for frame");
                finishScreenshotAttempt(finished, finalDisplay, finalReader, null, onCompleted);
            };
            timeoutRunnable = finalTimeout;

            synchronized (screenshotLock) {
                activeScreenshotDisplay = finalDisplay;
                activeScreenshotReader = finalReader;
                activeScreenshotTimeoutRunnable = finalTimeout;
            }
            mainHandler.postDelayed(finalTimeout, 3000L);

            createdReader.setOnImageAvailableListener(reader -> {
                if (finished.get()) return;
                android.media.Image image;
                try {
                    image = reader.acquireLatestImage();
                } catch (Exception ignored) {
                    return;
                }
                if (image == null) {
                    return;
                }
                if (!finished.compareAndSet(false, true)) {
                    try { image.close(); } catch (Exception ignored) {}
                    return;
                }

                android.graphics.Bitmap rawBitmap = null;
                android.graphics.Bitmap outputBitmap = null;
                try {
                    android.media.Image.Plane[] planes = image.getPlanes();
                    ByteBuffer buffer = planes[0].getBuffer();
                    int pixelStride = planes[0].getPixelStride();
                    int rowStride = planes[0].getRowStride();
                    int rowPadding = rowStride - pixelStride * activeWidth;

                    rawBitmap = android.graphics.Bitmap.createBitmap(
                            activeWidth + (rowPadding / pixelStride),
                            activeHeight,
                            android.graphics.Bitmap.Config.ARGB_8888);
                    rawBitmap.copyPixelsFromBuffer(buffer);

                    if (rowPadding == 0) {
                        outputBitmap = rawBitmap;
                    } else {
                        outputBitmap = android.graphics.Bitmap.createBitmap(rawBitmap, 0, 0, activeWidth, activeHeight);
                        if (outputBitmap != rawBitmap) {
                            rawBitmap.recycle();
                            rawBitmap = null;
                        }
                    }

                    // Close Image before closing ImageReader inside finally/cleanup
                    image.close();
                    image = null;

                    saveScreenshotToDisk(outputBitmap);
                } catch (Throwable t) {
                    Log.e(TAG, "Failed to capture screenshot", t);
                } finally {
                    if (image != null) {
                        try { image.close(); } catch (Exception ignored) {}
                    }
                    if (outputBitmap != null && !outputBitmap.isRecycled()) {
                        outputBitmap.recycle();
                    }
                    if (rawBitmap != null && rawBitmap != outputBitmap && !rawBitmap.isRecycled()) {
                        rawBitmap.recycle();
                    }
                    cleanupScreenshotResources(finalDisplay, finalReader, finalTimeout, onCompleted);
                }
            }, mainHandler);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to initialize screenshot capture", t);
            finishScreenshotAttempt(finished, screenDisplay, imageReader, timeoutRunnable, onCompleted);
        }
    }

    private void saveScreenshotToDisk(android.graphics.Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return;
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        String fileName = "Screenshot_" + timestamp + ".png";

        Uri insertedUri = null;
        File legacyFile = null;
        java.io.OutputStream fos = null;
        boolean saved = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/RecorderX");
                values.put(MediaStore.Images.Media.IS_PENDING, 1);

                insertedUri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (insertedUri == null) throw new IOException("Failed to create MediaStore entry");
                fos = context.getContentResolver().openOutputStream(insertedUri);
            } else {
                File storageDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "RecorderX");
                storageDir.mkdirs();
                legacyFile = new File(storageDir, fileName);
                fos = new java.io.FileOutputStream(legacyFile);
            }

            if (fos == null) {
                throw new IOException("Failed to open screenshot OutputStream");
            }
            if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos)) {
                throw new IOException("Bitmap.compress returned false");
            }
            fos.flush();
            fos.close();
            fos = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && insertedUri != null) {
                ContentValues doneValues = new ContentValues();
                doneValues.put(MediaStore.Images.Media.IS_PENDING, 0);
                context.getContentResolver().update(insertedUri, doneValues, null, null);
            }
            saved = true;

            mainHandler.post(() ->
                    android.widget.Toast.makeText(context, R.string.toast_screenshot_saved, android.widget.Toast.LENGTH_SHORT).show());
        } catch (Exception e) {
            Log.e(TAG, "Error saving screenshot", e);
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (Exception ignored) {}
            }
            if (!saved) {
                String deletePath = legacyFile != null ? legacyFile.getAbsolutePath() : null;
                if (insertedUri != null || deletePath != null) {
                    RecordingStorageHelper.deleteOutput(context, insertedUri, deletePath);
                }
            }
        }
    }

    public long getActiveDurationMs() {
        if (sessionStartTimeMs == -1) return 0;
        long currentMs = System.currentTimeMillis();
        if (isPaused.get()) {
            return (pauseStartTimeMs != -1 ? pauseStartTimeMs : currentMs) - sessionStartTimeMs - totalPauseDurationMs;
        }
        return currentMs - sessionStartTimeMs - totalPauseDurationMs;
    }

    public boolean isMicMuted() {
        return isMicMuted.get();
    }

    public void setMicMuted(boolean muted) {
        isMicMuted.set(muted);
        Log.i(TAG, "Microphone mute state changed to: " + muted);

        // Dynamically start/stop mic input to control system indicator
        if (settings.getAudioSource() == 2 || settings.getAudioSource() == 3) {
            new Thread(() -> {
                synchronized (micToggleOpLock) {
                    if (isMicMuted.get()) {
                        AudioRecord toRelease = null;
                        synchronized (audioRecordLock) {
                            if (audioRecordSecondary != null) {
                                Log.i(TAG, "Muting mic: releasing secondary AudioRecord");
                                toRelease = audioRecordSecondary;
                                audioRecordSecondary = null;
                            }
                        }
                        if (toRelease != null) {
                            safeStopAudioRecord(toRelease);
                            synchronized (audioRecordLock) {
                                waitForSecondaryAudioIdleLocked(500L);
                            }
                            safeReleaseAudioRecord(toRelease);
                        }
                        return;
                    }

                    int sampleRate;
                    synchronized (audioRecordLock) {
                        if (audioRecordSecondary != null
                                || isMicMuted.get()
                                || !isRecording.get()
                                || released.get()
                                || isStopping.get()
                                || audioTrackAbandoned
                                || audioRecord == null) {
                            return;
                        }
                        sampleRate = audioRecord.getSampleRate();
                    }

                    Log.i(TAG, "Unmuting mic: initializing secondary AudioRecord");
                    AudioRecord candidate = null;
                    boolean assigned = false;
                    try {
                        int channelConfig = android.media.AudioFormat.CHANNEL_IN_STEREO;
                        int audioFormat = android.media.AudioFormat.ENCODING_PCM_16BIT;
                        int minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat);
                        int bufferSize = Math.max(minBuf > 0 ? minBuf * 4 : 8192, 8192);

                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                                != PackageManager.PERMISSION_GRANTED) {
                            Log.w(TAG, "Unmuting mic aborted: RECORD_AUDIO permission not granted");
                            return;
                        }

                        candidate = new AudioRecord(android.media.MediaRecorder.AudioSource.MIC, sampleRate, channelConfig, audioFormat, bufferSize);
                        if (candidate.getState() == AudioRecord.STATE_INITIALIZED) {
                            candidate.startRecording();
                            if (candidate.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                                synchronized (audioRecordLock) {
                                    if (audioRecordSecondary == null
                                            && !isMicMuted.get()
                                            && isRecording.get()
                                            && !released.get()
                                            && !isStopping.get()
                                            && !audioTrackAbandoned
                                            && audioRecord != null) {
                                        audioRecordSecondary = candidate;
                                        assigned = true;
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error starting secondary AudioRecord", e);
                    } finally {
                        if (!assigned && candidate != null) {
                            Log.e(TAG, "Releasing unused secondary AudioRecord after unmute attempt");
                            safeReleaseAudioRecord(candidate);
                        }
                    }
                }
            }, "MicToggleThread").start();
        }
    }
}
