package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class SettingsManager {
    private static final String PREFS_NAME = "recorderx_settings";
    private static final String KEY_RESOLUTION = "resolution";
    private static final String KEY_BITRATE = "bitrate";
    private static final String KEY_FPS = "fps";
    private static final String KEY_AUDIO_SOURCE = "audio_source";
    private static final String KEY_CODEC = "video_codec";
    private static final String KEY_BITRATE_MODE = "bitrate_mode";
    private static final String KEY_AUDIO_QUALITY = "audio_quality";
    private static final String KEY_NAMING_TEMPLATE = "naming_template";
    private static final String KEY_ORIENTATION = "orientation";
    private static final String KEY_SAVE_TREE_URI = "save_tree_uri";
    private static final String KEY_SAVE_DISPLAY_PATH = "save_display_path";
    public static final int FPS_DYNAMIC_INDEX = 5;
    public static final int BITRATE_DYNAMIC_INDEX = 6;
    private static final int[] FPS_OPTIONS = {24, 30, 60, 90, 120};
    private static final int[] BITRATE_OPTIONS = {4000000, 8000000, 12000000, 18000000, 24000000, 32000000};

    private final SharedPreferences prefs;
    private final Context context;

    public SettingsManager(Context context) {
        Context appContext = context.getApplicationContext();
        this.context = appContext != null ? appContext : context;
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public void setOrientation(int index) { prefs.edit().putInt(KEY_ORIENTATION, index).apply(); }
    public int getOrientation() { return prefs.getInt(KEY_ORIENTATION, 1); } // 0=Auto, 1=Portrait, 2=Landscape

    public void setResolution(int index) { prefs.edit().putInt(KEY_RESOLUTION, index).apply(); }
    public int getResolution() { return prefs.getInt(KEY_RESOLUTION, 0); }

    public void setBitrate(int index) { prefs.edit().putInt(KEY_BITRATE, index).apply(); }
    public int getBitrate() {
        int val = prefs.getInt(KEY_BITRATE, 2);
        return (val >= 0 && val <= BITRATE_DYNAMIC_INDEX) ? val : 2;
    }

    public void setFps(int index) { prefs.edit().putInt(KEY_FPS, index).apply(); }
    public int getFps() {
        int val = prefs.getInt(KEY_FPS, 2);
        return (val >= 0 && val <= FPS_DYNAMIC_INDEX) ? val : 2;
    }

    public boolean isDynamicFps() {
        return getFps() == FPS_DYNAMIC_INDEX;
    }

    public boolean isDynamicBitrate() {
        return getBitrate() == BITRATE_DYNAMIC_INDEX;
    }

    public void setAudioSource(int index) { prefs.edit().putInt(KEY_AUDIO_SOURCE, index).apply(); }
    public int getAudioSource() { return prefs.getInt(KEY_AUDIO_SOURCE, 2); }

    public void setCodec(int index) { prefs.edit().putInt(KEY_CODEC, index).apply(); }
    public int getCodec() { return prefs.getInt(KEY_CODEC, 0); }

    public void setBitrateMode(int index) { prefs.edit().putInt(KEY_BITRATE_MODE, index).apply(); }
    public int getBitrateMode() { return prefs.getInt(KEY_BITRATE_MODE, 0); } // 0=VBR, 1=CBR

    public void setAudioQuality(int index) { prefs.edit().putInt(KEY_AUDIO_QUALITY, index).apply(); }
    public int getAudioQuality() { return prefs.getInt(KEY_AUDIO_QUALITY, 1); } // 0=Low, 1=High, 2=Extreme

    public void setFloatingControlEnabled(boolean enabled) { prefs.edit().putBoolean("floating_control", enabled).apply(); }
    public boolean isFloatingControlEnabled() { return prefs.getBoolean("floating_control", false); }

    public void setCameraOverlayEnabled(boolean enabled) { prefs.edit().putBoolean("camera_overlay_enabled", enabled).apply(); }
    public boolean isCameraOverlayEnabled() { return prefs.getBoolean("camera_overlay_enabled", false); }

    public void setNamingTemplate(String template) { prefs.edit().putString(KEY_NAMING_TEMPLATE, template).apply(); }

    public void setCustomSaveLocation(@NonNull Uri treeUri, @NonNull String displayPath) {
        prefs.edit()
                .putString(KEY_SAVE_TREE_URI, treeUri.toString())
                .putString(KEY_SAVE_DISPLAY_PATH, displayPath)
                .apply();
    }

    public void clearCustomSaveLocation() {
        prefs.edit()
                .remove(KEY_SAVE_TREE_URI)
                .remove(KEY_SAVE_DISPLAY_PATH)
                .apply();
    }

    @Nullable
    public Uri getCustomSaveTreeUri() {
        String raw = prefs.getString(KEY_SAVE_TREE_URI, null);
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            Uri uri = Uri.parse(raw);
            if (RecordingStorageHelper.hasPersistedTreePermission(context, uri)) {
                return uri;
            }
        } catch (Exception ignored) {}
        return null;
    }

    public boolean hasCustomSaveLocation() {
        return getCustomSaveTreeUri() != null;
    }

    @NonNull
    public String getSaveDirectoryDisplayPath() {
        if (getCustomSaveTreeUri() != null) {
            String saved = prefs.getString(KEY_SAVE_DISPLAY_PATH, null);
            if (saved != null && !saved.trim().isEmpty()) {
                return saved;
            }
        }
        return RecordingStorageHelper.DEFAULT_DISPLAY_PATH;
    }
    
    public String getRawNamingTemplate() {
        return prefs.getString(KEY_NAMING_TEMPLATE, "");
    }

    public String getNamingTemplate() { 
        String template = prefs.getString(KEY_NAMING_TEMPLATE, ""); 
        if (template == null || template.trim().isEmpty()) {
            return "RecorderX_{timestamp}";
        }
        return template;
    }

    public int getResolutionWidth() {
        return getResolutionDimensions(getResolution(), 2, 2)[0];
    }

    public int getResolutionHeight() {
        return getResolutionDimensions(getResolution(), 2, 2)[1];
    }

    public int[] getResolutionDimensions(int resolutionIndex, int widthAlignment, int heightAlignment) {
        int[] bounds = getScreenPixelBounds();
        int shortSide = Math.min(bounds[0], bounds[1]);
        int longSide = Math.max(bounds[0], bounds[1]);
        boolean isLandscape = isLandscapeSelected();

        int presetShort;
        switch (resolutionIndex) {
            case 1: presetShort = 2160; break; // 4K
            case 2: presetShort = 1440; break; // 2K
            case 3: presetShort = 1080; break; // 1080p
            case 4: presetShort = 720; break;  // 720p
            case 5: presetShort = 480; break;  // 480p
            default: presetShort = shortSide; break; // Native
        }

        // Preserve device aspect ratio for presets without capping below native screen size
        int targetShort = presetShort;
        int targetLong = (resolutionIndex >= 1 && resolutionIndex <= 5)
                ? (int) Math.round(((double) targetShort * longSide) / shortSide)
                : longSide;

        int rawWidth = isLandscape ? targetLong : targetShort;
        int rawHeight = isLandscape ? targetShort : targetLong;

        int alignedW = alignDimension(rawWidth, Math.max(2, widthAlignment));
        int alignedH = alignDimension(rawHeight, Math.max(2, heightAlignment));
        return new int[]{alignedW, alignedH};
    }

    private boolean isLandscapeSelected() {
        int orientPref = getOrientation();
        if (orientPref == 1) return false;
        if (orientPref == 2) return true;
        return context.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    private int alignDimension(int value, int alignment) {
        int aligned = ((value + (alignment / 2)) / alignment) * alignment;
        if (aligned <= 0) {
            aligned = alignment;
        }
        return aligned;
    }

    private Display getDefaultDisplay() {
        DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            Display display = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (display != null) return display;
        }
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        return wm != null ? wm.getDefaultDisplay() : null;
    }

    private int[] getScreenPixelBounds() {
        int w = 0;
        int h = 0;
        Display display = getDefaultDisplay();
        if (display != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Display.Mode mode = display.getMode();
                if (mode != null) {
                    w = mode.getPhysicalWidth();
                    h = mode.getPhysicalHeight();
                }
            }
            if (w <= 0 || h <= 0) {
                DisplayMetrics metrics = new DisplayMetrics();
                display.getRealMetrics(metrics);
                w = metrics.widthPixels;
                h = metrics.heightPixels;
            }
        }
        if (w <= 0 || h <= 0) {
            return new int[]{1080, 1920};
        }
        return new int[]{w, h};
    }

    public int getBitrateValue() {
        int idx = getBitrate();
        return (idx >= 0 && idx < BITRATE_OPTIONS.length) ? BITRATE_OPTIONS[idx] : 12000000;
    }

    public int getDynamicMaxFps() {
        int maxFps = 0;
        Display display = getDefaultDisplay();
        if (display != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Display.Mode[] modes = display.getSupportedModes();
                if (modes != null) {
                    for (Display.Mode mode : modes) {
                        if (mode != null) {
                            int hz = Math.round(mode.getRefreshRate());
                            if (hz > maxFps) {
                                maxFps = hz;
                            }
                        }
                    }
                }
                Display.Mode activeMode = display.getMode();
                if (activeMode != null) {
                    int activeHz = Math.round(activeMode.getRefreshRate());
                    if (activeHz > maxFps) {
                        maxFps = activeHz;
                    }
                }
            }
            int refreshHz = Math.round(display.getRefreshRate());
            if (refreshHz > maxFps) {
                maxFps = refreshHz;
            }
        }
        return (maxFps >= 24 && maxFps <= 240) ? maxFps : 60;
    }

    public int getFpsValue() {
        int idx = getFps();
        if (idx == FPS_DYNAMIC_INDEX) {
            return getDynamicMaxFps();
        }
        return (idx >= 0 && idx < FPS_OPTIONS.length) ? FPS_OPTIONS[idx] : 60;
    }

    public String getVideoMimeType() {
        switch (getCodec()) {
            case 1: return MediaFormat.MIMETYPE_VIDEO_HEVC;
            case 2: return MediaFormat.MIMETYPE_VIDEO_AV1;
            default: return MediaFormat.MIMETYPE_VIDEO_AVC;
        }
    }
}
