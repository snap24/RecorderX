package com.zygisk_enc.RecorderX;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.google.android.material.slider.Slider;
import com.google.android.material.textfield.TextInputEditText;

public class MainActivity extends AppCompatActivity {
    private static final int SCREEN_CAPTURE_REQUEST_CODE = 1000;
    private static final int PERMISSION_REQUEST_CODE = 1001;
    private static final int PERMISSION_REQUEST_CODE_START = 1002;
    private static final int SAVE_LOCATION_REQUEST_CODE = 1003;
    private static final String GITHUB_SOURCE_URL = "https://github.com/snap24/RecorderX";
    private static final String BUY_ME_COFFEE_URL = "https://buymeacoffee.com/snap24";
    
    private SettingsManager settingsManager;
    private Button btnRecord;
    private boolean isWarningDialogShowing = false;
    private boolean isSupportDialogShowing = false;
    private boolean suppressFloatingSwitchCallback = false;
    private int activeGlassDialogCount = 0;
    private final java.util.Set<android.app.Dialog> activeDialogs = new java.util.HashSet<>();
    private android.os.CountDownTimer autoOrientCountdownTimer;
    private android.os.Handler titleToggleHandler;
    private Runnable titleToggleRunnable;
    private boolean isShowingTitleText = true;
    private boolean isStarted = false;
    private boolean isDestroyedOrTearingDown = false;

    private final RecorderService.RecordingStateListener recordingStateListener = new RecorderService.RecordingStateListener() {
        @Override
        public void onStateChanged(boolean isRecording) {
            if (btnRecord != null) {
                btnRecord.setText(isRecording ? R.string.stop_recording : R.string.start_recording);
            }
        }
    };

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        super.attachBaseContext(LocaleManager.updateResources(newBase));
    }

    private static boolean isActivityVisible = false;
    private static MainActivity activeInstance = null;

    public static boolean isActivityVisible() {
        return isActivityVisible;
    }

    public static void finishIfOpen() {
        if (activeInstance != null && !activeInstance.isFinishing() && !activeInstance.isDestroyed()) {
            activeInstance.finishAndRemoveTask();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        isStarted = true;
        activeInstance = this;
        isActivityVisible = true;
        resumeOnboardingEffects();
    }

    @Override
    protected void onStop() {
        super.onStop();
        isStarted = false;
        isActivityVisible = false;
        pauseOnboardingEffects();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (RequestCaptureActivity.ACTION_REQUEST_CAMERA.equals(intent != null ? intent.getAction() : null)) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, PERMISSION_REQUEST_CODE_START);
            }
        }
    }

    @Override
    protected void onDestroy() {
        isDestroyedOrTearingDown = true;
        isStarted = false;
        isActivityVisible = false;
        if (activeInstance == this) {
            activeInstance = null;
        }
        pauseOnboardingEffects();
        stopTitleToggleLoop(true);
        cancelAutoOrientCountdownTimer();
        dismissAllActiveDialogs();
        RecorderService.unregisterStateListener(recordingStateListener);
        btnRecord = null;
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        int themeMode = GlassStyleHelper.getResolvedThemeMode(this);
        if (themeMode == GlassStyleHelper.THEME_MODE_LIGHT) {
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO);
        } else {
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES);
        }

        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        settingsManager = new SettingsManager(this);
        initUI();
        RecorderService.registerStateListener(recordingStateListener);
        checkAndShowWhatsNew();
        
        boolean audioMissing = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED;
        boolean notifMissing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
        boolean cameraMissing = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED;

        android.content.SharedPreferences permPrefs = getSharedPreferences("perm_prefs", MODE_PRIVATE);
        boolean cameraPrompted = permPrefs.getBoolean("camera_prompted_once", false);

        if (audioMissing || notifMissing || (!cameraPrompted && cameraMissing)) {
            java.util.ArrayList<String> permissions = new java.util.ArrayList<>();
            if (audioMissing) {
                permissions.add(Manifest.permission.RECORD_AUDIO);
            }
            if (cameraMissing && !cameraPrompted) {
                permissions.add(Manifest.permission.CAMERA);
                permPrefs.edit().putBoolean("camera_prompted_once", true).apply();
            }
            if (notifMissing) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (!permissions.isEmpty()) {
                ActivityCompat.requestPermissions(this, permissions.toArray(new String[0]), PERMISSION_REQUEST_CODE_START);
            }
        }

        // Initialize swipe customizer onboarding hint next to the title
        android.widget.ImageView swipeHintIcon = findViewById(R.id.swipeHintIcon);
        android.widget.TextView titleMain = findViewById(R.id.titleMain);
        android.widget.TextView titleX = findViewById(R.id.titleX);
        
        android.content.SharedPreferences uiPrefs = getSharedPreferences("ui_prefs", MODE_PRIVATE);
        boolean shown = uiPrefs.getBoolean("swipe_color_onboarding_shown", false);
        if (!shown) {
            int launchCount = uiPrefs.getInt("swipe_hint_launch_count", 0) + 1;
            uiPrefs.edit().putInt("swipe_hint_launch_count", launchCount).apply();

            if (launchCount >= 3) {
                uiPrefs.edit().putBoolean("swipe_color_onboarding_shown", true).apply();
                dismissSwipeHint();
            } else {
                if (titleX != null) titleX.setVisibility(android.view.View.GONE);
                
                if (swipeHintIcon != null) {
                    swipeHintIcon.setVisibility(android.view.View.VISIBLE);
                    swipeHintIcon.setImageTintList(android.content.res.ColorStateList.valueOf(getActiveAccentColor()));
                }
            }
        } else {
            if (swipeHintIcon != null) swipeHintIcon.setVisibility(android.view.View.GONE);
            if (titleMain != null) titleMain.setText(R.string.title_recorder);
            if (titleX != null) {
                titleX.setVisibility(android.view.View.VISIBLE);
            }
        }
    }

    private void initUI() {
        com.google.android.material.appbar.AppBarLayout appBarLayout = findViewById(R.id.appBarLayout);
        if (appBarLayout != null) {
            appBarLayout.setLiftOnScroll(false);
            appBarLayout.setLiftable(false);
            appBarLayout.setLifted(false);
            appBarLayout.setStatusBarForeground(null);
            appBarLayout.setOutlineProvider(null);
        }

        btnRecord = findViewById(R.id.btnRecord);
        btnRecord.setOnClickListener(v -> toggleRecording());

        android.view.View btnThemeToggle = findViewById(R.id.btnThemeToggle);
        android.content.SharedPreferences themePrefs = getSharedPreferences("theme_prefs", MODE_PRIVATE);

        int activeMode = GlassStyleHelper.getResolvedThemeMode(this);
        updateThemeToggleAppearance(activeMode);

        btnThemeToggle.setOnClickListener(v -> {
            int curMode = GlassStyleHelper.getResolvedThemeMode(this);
            int nextMode = (curMode + 1) % 3; // Light -> Dark -> AMOLED Mono -> Light

            themePrefs.edit()
                .putBoolean("is_manual_theme", true)
                .putInt("theme_mode", nextMode)
                .apply();

            if (nextMode == GlassStyleHelper.THEME_MODE_LIGHT) {
                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO);
            } else {
                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES);
            }
            RecorderService.refreshFloatingTheme();
            recreate();
        });

        findViewById(R.id.btnLanguage).setOnClickListener(v -> showLanguageSelectionDialog());

        findViewById(R.id.btnGuide).setOnClickListener(v -> {
            if (isUiUnavailable()) return;
            android.app.Dialog dialog = new android.app.Dialog(this);
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            android.view.View contentView = getLayoutInflater().inflate(R.layout.dialog_guide, null);
            configureGlassDialog(dialog, contentView, 24, null);
            contentView.findViewById(R.id.btnUnderstood).setOnClickListener(view -> dialog.dismiss());
            showGlassDialog(dialog);
        });

        findViewById(R.id.btnOpenRecordings).setOnClickListener(v -> {
            try {
                android.net.Uri fileUri = RecordingStorageHelper.findLatestVideoUri(this, settingsManager);
                if (fileUri == null) {
                    Toast.makeText(this, R.string.toast_no_recordings, Toast.LENGTH_SHORT).show();
                    return;
                }

                Intent viewIntent = new Intent(Intent.ACTION_VIEW);
                viewIntent.setDataAndType(fileUri, "video/*");
                viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

                startActivity(viewIntent);
            } catch (android.content.ActivityNotFoundException e) {
                Toast.makeText(this, R.string.toast_no_video_player, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, R.string.toast_no_recordings, Toast.LENGTH_SHORT).show();
            }
        });
            
        findViewById(R.id.btnViewSource).setOnClickListener(v -> openExternalUrl(GITHUB_SOURCE_URL));

        // Initialize invisible color slider over RECORDER X title area overlay
        android.view.View colorTouchArea = findViewById(R.id.colorTouchArea);
        if (colorTouchArea != null) {
            colorTouchArea.setOnTouchListener(new android.view.View.OnTouchListener() {
                private float startX;
                
                @android.annotation.SuppressLint("ClickableViewAccessibility")
                @Override
                public boolean onTouch(android.view.View v, android.view.MotionEvent event) {
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    switch (event.getAction()) {
                        case android.view.MotionEvent.ACTION_DOWN:
                            startX = event.getRawX();
                            return true;
                            
                        case android.view.MotionEvent.ACTION_UP:
                            float deltaX = event.getRawX() - startX;
                            float density = v.getResources().getDisplayMetrics().density;
                            float threshold = 8 * density; // Super sensitive 8dp threshold for quick little swipes!
                            
                            if (Math.abs(deltaX) > threshold) {
                                if (!GlassStyleHelper.isAmoledMonoTheme(MainActivity.this)) {
                                    int currentIdx = GlassStyleHelper.getActiveAccentIndex(MainActivity.this);
                                    int count = GlassStyleHelper.getAccentColorCount();
                                    int newIdx = (deltaX > 0)
                                            ? (currentIdx + 1) % count
                                            : (currentIdx - 1 + count) % count;
                                    themePrefs.edit().putInt("accent_color_index", newIdx).apply();
                                    applyAccentColor(GlassStyleHelper.getAccentColorAt(newIdx));
                                }
                                dismissSwipeHint();
                            } else {
                                v.performClick();
                            }
                            return true;
                    }
                    return false;
                }
            });
        }

        // Apply saved accent color on startup (default to Amber Yellow: index 0)
        applyAccentColor(getActiveAccentColor());

        // Localize option tick labels dynamically from string arrays
        String[] orientOpts = getResources().getStringArray(R.array.orientation_options);
        if (orientOpts.length >= 3) {
            ((android.widget.TextView) findViewById(R.id.o1)).setText(orientOpts[0]);
            ((android.widget.TextView) findViewById(R.id.o2)).setText(orientOpts[1]);
            ((android.widget.TextView) findViewById(R.id.o3)).setText(orientOpts[2]);
        }

        String[] resOpts = getResources().getStringArray(R.array.resolution_options);
        if (resOpts.length >= 6) {
            ((android.widget.TextView) findViewById(R.id.r1)).setText(resOpts[0]);
            ((android.widget.TextView) findViewById(R.id.r2)).setText(resOpts[1]);
            ((android.widget.TextView) findViewById(R.id.r3)).setText(resOpts[2]);
            ((android.widget.TextView) findViewById(R.id.r4)).setText(resOpts[3]);
            ((android.widget.TextView) findViewById(R.id.r5)).setText(resOpts[4]);
            ((android.widget.TextView) findViewById(R.id.r6)).setText(resOpts[5]);
        }

        String[] audioOpts = getResources().getStringArray(R.array.audio_options);
        if (audioOpts.length >= 4) {
            ((android.widget.TextView) findViewById(R.id.a1)).setText(audioOpts[0]);
            ((android.widget.TextView) findViewById(R.id.a2)).setText(audioOpts[1]);
            ((android.widget.TextView) findViewById(R.id.a3)).setText(audioOpts[2]);
            ((android.widget.TextView) findViewById(R.id.a4)).setText(audioOpts[3]);
        }

        String[] qualityOpts = getResources().getStringArray(R.array.audio_quality_options);
        if (qualityOpts.length >= 3) {
            ((android.widget.TextView) findViewById(R.id.q1)).setText(qualityOpts[0]);
            ((android.widget.TextView) findViewById(R.id.q2)).setText(qualityOpts[1]);
            ((android.widget.TextView) findViewById(R.id.q3)).setText(qualityOpts[2]);
        }

        String[] bitrateModeOpts = getResources().getStringArray(R.array.bitrate_mode_options);
        if (bitrateModeOpts.length >= 2) {
            ((android.widget.TextView) findViewById(R.id.m1)).setText(bitrateModeOpts[0]);
            ((android.widget.TextView) findViewById(R.id.m2)).setText(bitrateModeOpts[1]);
        }

        // Video Settings
        Slider codecSlider = findViewById(R.id.codecSlider);
        String[] codecOptions = getResources().getStringArray(R.array.codec_options);
        codecSlider.setValue(settingsManager.getCodec());
        codecSlider.setLabelFormatter(value -> {
            int idx = (int) value;
            return (idx >= 0 && idx < codecOptions.length) ? codecOptions[idx] : String.valueOf(value);
        });
        codecSlider.addOnChangeListener((sl, value, fromUser) -> {
            if (!fromUser) return;
            int selected = (int) value;
            settingsManager.setCodec(selected);
            if (selected == 2) { // AV1
                if (!isHardwareAv1EncoderAvailable()) {
                    android.content.SharedPreferences warnPrefs = getSharedPreferences("ui_prefs", MODE_PRIVATE);
                    boolean warned = warnPrefs.getBoolean("av1_sw_warned", false);
                    if (!warned && !isWarningDialogShowing) {
                        showAv1SoftwareWarningDialog(warnPrefs);
                    }
                }
            }
            updateLiveSpecSummary();
        });
        // Orientation slider — with first-time AUTO mode warning
        Slider orientationSlider = findViewById(R.id.orientationSlider);
        String[] orientOptions = getResources().getStringArray(R.array.orientation_options);
        orientationSlider.setValue(settingsManager.getOrientation());
        orientationSlider.setLabelFormatter(value -> {
            int idx = (int) value;
            return (idx >= 0 && idx < orientOptions.length) ? orientOptions[idx] : String.valueOf(value);
        });
        orientationSlider.addOnChangeListener((sl, value, fromUser) -> {
            if (!fromUser) return;
            int selected = (int) value;
            if (selected == 0) {
                android.content.SharedPreferences warnPrefs = getSharedPreferences("ui_prefs", MODE_PRIVATE);
                boolean warned = warnPrefs.getBoolean("auto_orient_warned", false);
                if (!warned && !isWarningDialogShowing && !isUiUnavailable()) {
                    isWarningDialogShowing = true;
                    android.app.Dialog warningDialog = new android.app.Dialog(this);
                    warningDialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
                    warningDialog.setCancelable(false);
                    warningDialog.setCanceledOnTouchOutside(false);

                    android.widget.Button[] actionBtn = new android.widget.Button[1];
                    android.widget.LinearLayout layout = createGlassWarningCard(
                            R.string.dialog_auto_orientation_title,
                            R.string.dialog_auto_orientation_message,
                            getString(R.string.dialog_auto_orientation_button_timer, 3),
                            actionBtn);
                    android.widget.Button btnOk = actionBtn[0];
                    btnOk.setEnabled(false);
                    btnOk.setOnClickListener(v -> {
                        isWarningDialogShowing = false;
                        cancelAutoOrientCountdownTimer();
                        warnPrefs.edit().putBoolean("auto_orient_warned", true).apply();
                        settingsManager.setOrientation(0);
                        orientationSlider.setValue(0);
                        updateLiveSpecSummary();
                        ControlCenterWidgetProvider.updateAllWidgets(MainActivity.this);
                        warningDialog.dismiss();
                    });

                    configureGlassDialog(warningDialog, layout, 24, () -> {
                        isWarningDialogShowing = false;
                        cancelAutoOrientCountdownTimer();
                    });
                    showGlassDialog(warningDialog);

                    cancelAutoOrientCountdownTimer();
                    if (warningDialog.isShowing()) {
                        // Timer only updates text and re-enables — never touches click listener
                        autoOrientCountdownTimer = new android.os.CountDownTimer(3000, 1000) {
                            @Override public void onTick(long ms) {
                                if (isUiUnavailable() || !warningDialog.isShowing()) {
                                    cancel();
                                    return;
                                }
                                btnOk.setText(getString(R.string.dialog_auto_orientation_button_timer, (int)(ms / 1000 + 1)));
                            }
                            @Override public void onFinish() {
                                if (autoOrientCountdownTimer == this) {
                                    autoOrientCountdownTimer = null;
                                }
                                if (isUiUnavailable() || !warningDialog.isShowing()) {
                                    return;
                                }
                                btnOk.setText(R.string.dialog_auto_orientation_button);
                                btnOk.setEnabled(true);
                            }
                        };
                        autoOrientCountdownTimer.start();
                    }

                    // Revert slider visually until user explicitly confirms
                    sl.setValue(settingsManager.getOrientation());
                    return;
                }
            }
            settingsManager.setOrientation(selected);
            updateLiveSpecSummary();
            ControlCenterWidgetProvider.updateAllWidgets(MainActivity.this);
        });
        setupSlider(R.id.bitrateModeSlider, R.array.bitrate_mode_options, settingsManager.getBitrateMode(), 
            index -> {
                settingsManager.setBitrateMode(index);
                updateLiveSpecSummary();
            });

        setupSlider(R.id.resolutionSlider, R.array.resolution_options, settingsManager.getResolution(), 
            index -> {
                settingsManager.setResolution(index);
                updateLiveSpecSummary();
            });
        setupSlider(R.id.fpsSlider, R.array.fps_options, settingsManager.getFps(),
            index -> {
                settingsManager.setFps(index);
                updateLiveSpecSummary();
            });
        Slider fpsSlider = findViewById(R.id.fpsSlider);
        String[] fpsOptions = getResources().getStringArray(R.array.fps_options);
        if (fpsSlider != null) {
            fpsSlider.setLabelFormatter(value -> {
                int index = (int) value;
                if (index == SettingsManager.FPS_DYNAMIC_INDEX) {
                    return "DYN (" + settingsManager.getDynamicMaxFps() + ")";
                }
                if (index >= 0 && index < fpsOptions.length) {
                    return fpsOptions[index];
                }
                return String.valueOf(value);
            });
        }
        setupSlider(R.id.bitrateSlider, R.array.bitrate_options, settingsManager.getBitrate(), 
            index -> {
                settingsManager.setBitrate(index);
                updateLiveSpecSummary();
            });

        // Audio Settings
        setupSlider(R.id.audioSlider, R.array.audio_options, settingsManager.getAudioSource(), 
            index -> {
                settingsManager.setAudioSource(index);
                ControlCenterWidgetProvider.updateAllWidgets(MainActivity.this);
            });
        setupSlider(R.id.audioQualitySlider, R.array.audio_quality_options, settingsManager.getAudioQuality(), 
            index -> settingsManager.setAudioQuality(index));
        updateLiveSpecSummary();

        // Floating Controls Toggle
        com.google.android.material.switchmaterial.SwitchMaterial switchFloating = findViewById(R.id.switchFloatingControl);
        switchFloating.setSaveEnabled(false);
        suppressFloatingSwitchCallback = true;
        switchFloating.setChecked(settingsManager.isFloatingControlEnabled());
        suppressFloatingSwitchCallback = false;
        switchFloating.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressFloatingSwitchCallback) return;
            if (isChecked) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !android.provider.Settings.canDrawOverlays(MainActivity.this)) {
                    suppressFloatingSwitchCallback = true;
                    switchFloating.setChecked(false);
                    suppressFloatingSwitchCallback = false;
                    showOverlayPermissionGlassDialog();
                } else {
                    settingsManager.setFloatingControlEnabled(true);
                    RecorderService.syncFloatingBubble(MainActivity.this);
                }
            } else {
                settingsManager.setFloatingControlEnabled(false);
                RecorderService.syncFloatingBubble(MainActivity.this);
            }
            ControlCenterWidgetProvider.updateAllWidgets(MainActivity.this);
        });

        // Output Settings
        TextInputEditText namingInput = findViewById(R.id.namingTemplateEditText);
        namingInput.setText(settingsManager.getRawNamingTemplate());
        namingInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (s != null) settingsManager.setNamingTemplate(s.toString());
            }
        });

        // Clickable copy helper for {timestamp}
        setupNamingTemplateHelper();

        // Recording Location Picker (defaults to /Movies/RecorderX)
        android.view.View saveLocationRow = findViewById(R.id.saveLocationRow);
        if (saveLocationRow != null) {
            saveLocationRow.setOnClickListener(v -> launchSaveLocationPicker());
        }
        android.view.View btnChangeLocation = findViewById(R.id.btnChangeSaveLocation);
        if (btnChangeLocation != null) {
            btnChangeLocation.setOnClickListener(v -> launchSaveLocationPicker());
        }
        android.view.View btnResetLocation = findViewById(R.id.btnResetSaveLocation);
        if (btnResetLocation != null) {
            btnResetLocation.setOnClickListener(v -> {
                android.net.Uri oldUri = settingsManager.getCustomSaveTreeUri();
                settingsManager.clearCustomSaveLocation();
                if (oldUri != null) {
                    try {
                        getContentResolver().releasePersistableUriPermission(
                                oldUri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    } catch (Exception ignored) {}
                }
                updateSaveLocationUi();
                Toast.makeText(this, R.string.toast_save_location_reset, Toast.LENGTH_SHORT).show();
            });
        }
        updateSaveLocationUi();

        // Bottom Support / Buy Me a Coffee Card
        android.view.View btnBuyMeCoffeeCard = findViewById(R.id.btnBuyMeCoffeeCard);
        if (btnBuyMeCoffeeCard != null) {
            btnBuyMeCoffeeCard.setOnClickListener(v -> openExternalUrl(BUY_ME_COFFEE_URL));
        }
    }

    private void openExternalUrl(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_no_browser, Toast.LENGTH_SHORT).show();
        }
    }

    private void setupSlider(int viewId, int arrayId, int initialSelection, OnSelectionChanged listener) {
        Slider slider = findViewById(viewId);
        String[] options = getResources().getStringArray(arrayId);
        
        int clampedSelection = Math.max(0, Math.min(options.length - 1, initialSelection));
        slider.setValue(clampedSelection);
        slider.setLabelFormatter(value -> {
            int index = (int) value;
            if (index >= 0 && index < options.length) {
                return options[index];
            }
            return String.valueOf(value);
        });
        
        slider.addOnChangeListener((slider1, value, fromUser) -> {
            if (fromUser) {
                listener.onChanged((int) value);
            }
        });
    }

    private void toggleRecording() {
        if (RecorderService.isRecording()) {
            stopRecording();
        } else {
            if (checkPermissions()) {
                startProjectionRequest();
            } else {
                requestPermissions();
            }
        }
    }

    private boolean checkPermissions() {
        boolean granted = true;
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            granted = false;
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                granted = false;
            }
        }
        
        return granted;
    }

    private void requestPermissions() {
        java.util.ArrayList<String> permissions = new java.util.ArrayList<>();
        
        permissions.add(Manifest.permission.RECORD_AUDIO);
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.CAMERA);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        
        ActivityCompat.requestPermissions(this, permissions.toArray(new String[0]), PERMISSION_REQUEST_CODE);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_CODE) {
            boolean audioGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            if (audioGranted) {
                startProjectionRequest();
            } else {
                Toast.makeText(this, R.string.toast_audio_permission_required, Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == PERMISSION_REQUEST_CODE_START) {
            ControlCenterWidgetProvider.updateAllWidgets(this);
        }
    }

    private void startProjectionRequest() {
        MediaProjectionManager projectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (projectionManager != null) {
            startActivityForResult(projectionManager.createScreenCaptureIntent(), SCREEN_CAPTURE_REQUEST_CODE);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == SCREEN_CAPTURE_REQUEST_CODE) {
            if (resultCode == RESULT_OK && data != null) {
                startRecording(resultCode, data);
            } else {
                Toast.makeText(this, R.string.toast_screen_capture_denied, Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == SAVE_LOCATION_REQUEST_CODE && resultCode == RESULT_OK && data != null) {
            android.net.Uri treeUri = data.getData();
            if (treeUri != null) {
                try {
                    int takeFlags = data.getFlags()
                            & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    if ((takeFlags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0) {
                        takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                    }
                    getContentResolver().takePersistableUriPermission(treeUri, takeFlags);
                    if (!RecordingStorageHelper.hasPersistedTreePermission(this, treeUri)) {
                        Toast.makeText(this, R.string.toast_save_location_invalid, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    android.net.Uri oldUri = settingsManager.getCustomSaveTreeUri();
                    String displayPath = RecordingStorageHelper.formatTreeDisplayPath(treeUri);
                    settingsManager.setCustomSaveLocation(treeUri, displayPath);
                    if (oldUri != null && !oldUri.equals(treeUri)) {
                        try {
                            getContentResolver().releasePersistableUriPermission(
                                    oldUri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                        } catch (Exception ignored) {}
                    }
                    updateSaveLocationUi();
                    Toast.makeText(this, getString(R.string.toast_save_location_updated, displayPath), Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, R.string.toast_save_location_invalid, Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    private void launchSaveLocationPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.net.Uri currentTree = settingsManager.getCustomSaveTreeUri();
            if (currentTree != null) {
                intent.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, currentTree);
            }
        }
        try {
            startActivityForResult(intent, SAVE_LOCATION_REQUEST_CODE);
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_save_location_invalid, Toast.LENGTH_SHORT).show();
        }
    }

    private void updateSaveLocationUi() {
        if (settingsManager == null) return;
        String displayPath = settingsManager.getSaveDirectoryDisplayPath();
        android.widget.TextView subtitleMain = findViewById(R.id.subtitleMain);
        if (subtitleMain != null) {
            subtitleMain.setText(RecordingStorageHelper.formatSavedInLabel(this, displayPath));
        }
        android.widget.TextView tvSaveLocationPath = findViewById(R.id.tvSaveLocationPath);
        if (tvSaveLocationPath != null) {
            tvSaveLocationPath.setText(displayPath);
        }
        android.view.View btnReset = findViewById(R.id.btnResetSaveLocation);
        if (btnReset != null) {
            btnReset.setVisibility(settingsManager.hasCustomSaveLocation()
                    ? android.view.View.VISIBLE
                    : android.view.View.GONE);
        }
    }

    private void startRecording(int resultCode, Intent data) {
        android.util.Log.d("RecorderX_Main", "startRecording: ResultCode=" + resultCode + ", Data=" + data);
        
        RecorderService.setProjectionData(resultCode, data);

        Intent intent = new Intent(this, RecorderService.class);
        intent.setAction(RecorderService.ACTION_START);
        intent.putExtra(RecorderService.EXTRA_RESULT_CODE, resultCode);
        intent.putExtra(RecorderService.EXTRA_DATA, data);
        
        try {
            ContextCompat.startForegroundService(this, intent);
            btnRecord.setText(R.string.stop_recording);
        } catch (Exception e) {
            android.util.Log.e("RecorderX_Main", "Failed to start service", e);
            Toast.makeText(this, R.string.toast_start_recorder_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void stopRecording() {
        Intent intent = new Intent(this, RecorderService.class);
        intent.setAction(RecorderService.ACTION_STOP);
        startService(intent);
        btnRecord.setText(R.string.start_recording);
    }

    @Override
    protected void onResume() {
        super.onResume();
        btnRecord.setText(RecorderService.isRecording() ? R.string.stop_recording : R.string.start_recording);

        boolean hasOverlayPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(this);
        if (!hasOverlayPermission) {
            settingsManager.setFloatingControlEnabled(false);
        }
        boolean bubbleEnabled = settingsManager.isFloatingControlEnabled();
        com.google.android.material.switchmaterial.SwitchMaterial switchFloating = findViewById(R.id.switchFloatingControl);
        if (switchFloating != null) {
            suppressFloatingSwitchCallback = true;
            switchFloating.setChecked(bubbleEnabled);
            suppressFloatingSwitchCallback = false;
        }
        RecorderService.syncFloatingBubble(this);
        
        if (getIntent() != null && getIntent().getBooleanExtra("AUTO_START", false)) {
            getIntent().removeExtra("AUTO_START");
            if (!RecorderService.isRecording()) {
                toggleRecording();
            }
        }

        QuickRecordWidgetProvider.updateAllWidgets(this);
        ControlCenterWidgetProvider.updateAllWidgets(this);
        syncSlidersFromSettings();
        updateLiveSpecSummary();
        updateSaveLocationUi();
    }

    private void syncSlidersFromSettings() {
        if (settingsManager == null) return;
        setSliderValueSafely(R.id.codecSlider, settingsManager.getCodec());
        setSliderValueSafely(R.id.orientationSlider, settingsManager.getOrientation());
        setSliderValueSafely(R.id.resolutionSlider, settingsManager.getResolution());
        setSliderValueSafely(R.id.fpsSlider, settingsManager.getFps());
        setSliderValueSafely(R.id.bitrateSlider, settingsManager.getBitrate());
        setSliderValueSafely(R.id.bitrateModeSlider, settingsManager.getBitrateMode());
        setSliderValueSafely(R.id.audioSlider, settingsManager.getAudioSource());
        setSliderValueSafely(R.id.audioQualitySlider, settingsManager.getAudioQuality());
    }

    private void setSliderValueSafely(int viewId, int value) {
        Slider slider = findViewById(viewId);
        if (slider == null) return;
        float clamped = Math.max(slider.getValueFrom(), Math.min(slider.getValueTo(), (float) value));
        if (slider.getValue() != clamped) {
            slider.setValue(clamped);
        }
    }

    private void updateLiveSpecSummary() {
        android.widget.TextView tvSpec = findViewById(R.id.tvLiveSpecPill);
        if (tvSpec == null || settingsManager == null) return;

        String[] codecOpts = getResources().getStringArray(R.array.codec_options);
        int codecIdx = settingsManager.getCodec();
        String codecLabel = (codecIdx >= 0 && codecIdx < codecOpts.length) ? codecOpts[codecIdx] : "H.264";

        int[] dims = settingsManager.getResolutionDimensions(settingsManager.getResolution(), 2, 2);
        String resLabel = dims[0] + "×" + dims[1];

        String fpsLabel = settingsManager.isDynamicFps()
                ? ("DYN (" + settingsManager.getDynamicMaxFps() + " FPS)")
                : (settingsManager.getFpsValue() + " FPS");

        String bitrateLabel = settingsManager.isDynamicBitrate()
                ? "DYN"
                : ((settingsManager.getBitrateValue() / 1_000_000) + "M");

        String modeLabel = settingsManager.getBitrateMode() == 1 ? "CBR" : "VBR";

        tvSpec.setText(codecLabel + "  •  " + resLabel + "  •  " + fpsLabel + "  •  " + bitrateLabel + " " + modeLabel);
    }

    private void updateThemeToggleAppearance(int activeMode) {
        android.view.View btnThemeToggle = findViewById(R.id.btnThemeToggle);
        android.widget.ImageView ivThemeIcon = findViewById(R.id.ivThemeIcon);
        android.widget.TextView tvThemeBadge = findViewById(R.id.tvThemeBadge);
        if (btnThemeToggle == null || ivThemeIcon == null || tvThemeBadge == null) return;

        int iconTint = ContextCompat.getColor(this, R.color.text_primary);
        ivThemeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(iconTint));

        if (activeMode == GlassStyleHelper.THEME_MODE_LIGHT) {
            ivThemeIcon.setImageResource(R.drawable.ic_theme_sun);
            ivThemeIcon.setVisibility(android.view.View.VISIBLE);
            tvThemeBadge.setVisibility(android.view.View.GONE);
            btnThemeToggle.setContentDescription("Light");
        } else if (activeMode == GlassStyleHelper.THEME_MODE_DARK) {
            ivThemeIcon.setImageResource(R.drawable.ic_theme_moon);
            ivThemeIcon.setVisibility(android.view.View.VISIBLE);
            tvThemeBadge.setVisibility(android.view.View.GONE);
            btnThemeToggle.setContentDescription("Dark");
        } else {
            ivThemeIcon.setVisibility(android.view.View.GONE);
            tvThemeBadge.setText("A");
            tvThemeBadge.setVisibility(android.view.View.VISIBLE);
            btnThemeToggle.setContentDescription("AMOLED");
        }
    }

    private void styleOutlinedGlassButton(
            com.google.android.material.button.MaterialButton btn,
            int color,
            boolean isDark,
            boolean amoledMono) {
        btn.setStrokeColor(android.content.res.ColorStateList.valueOf(color));
        btn.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                amoledMono ? android.graphics.Color.TRANSPARENT : GlassStyleHelper.withAlpha(color, isDark ? 28 : 18)));
        if (amoledMono) {
            btn.setRippleColor(android.content.res.ColorStateList.valueOf(
                    GlassStyleHelper.withAlpha(android.graphics.Color.WHITE, 40)));
        }
    }

    private void applyAccentColor(int color) {
        boolean isDark = GlassStyleHelper.isDarkTheme(this);
        boolean amoledMono = GlassStyleHelper.isAmoledMonoTheme(this);
        if (amoledMono) {
            color = android.graphics.Color.WHITE;
        }
        android.view.View mainRootLayout = findViewById(R.id.mainRootLayout);
        if (mainRootLayout != null) {
            mainRootLayout.setBackground(GlassStyleHelper.createAmbientBackdropDrawable(this, color));
        }

        // Glass floating bars, live summary pill, theme chip, and subsystem cards
        android.view.View topGlassBar = findViewById(R.id.topGlassBar);
        if (topGlassBar != null) {
            topGlassBar.setBackground(GlassStyleHelper.createGlassDrawable(this, 22f, color, true));
        }
        android.view.View bottomGlassDock = findViewById(R.id.bottomGlassDock);
        if (bottomGlassDock != null) {
            bottomGlassDock.setBackground(GlassStyleHelper.createGlassDrawable(this, 26f, color, true));
        }
        android.view.View tvLiveSpecPill = findViewById(R.id.tvLiveSpecPill);
        if (tvLiveSpecPill != null) {
            tvLiveSpecPill.setBackground(GlassStyleHelper.createGlassPillDrawable(this, 100f, color));
        }
        android.view.View btnThemeToggle = findViewById(R.id.btnThemeToggle);
        if (btnThemeToggle != null) {
            btnThemeToggle.setBackground(GlassStyleHelper.createGlassPillDrawable(this, 10f, color));
        }
        int[] glassCardIds = {
            R.id.cardControls, R.id.cardVideoSubsystem,
            R.id.cardAudioSubsystem, R.id.cardOutputSettings,
            R.id.cardSupport
        };
        for (int cardId : glassCardIds) {
            android.view.View card = findViewById(cardId);
            if (card != null) {
                card.setBackground(GlassStyleHelper.createGlassDrawable(this, 20f, color, false));
            }
        }
        android.content.res.ColorStateList headerRipple = android.content.res.ColorStateList.valueOf(
                GlassStyleHelper.withAlpha(color, amoledMono ? 36 : (isDark ? 42 : 30)));
        int[] headerBtnIds = { R.id.btnOpenRecordings, R.id.btnGuide, R.id.btnViewSource };
        for (int btnId : headerBtnIds) {
            android.view.View btnView = findViewById(btnId);
            if (btnView instanceof com.google.android.material.button.MaterialButton) {
                ((com.google.android.material.button.MaterialButton) btnView).setRippleColor(headerRipple);
            }
        }

        // 0. Make colorTouchArea fully invisible (no border)
        android.view.View colorTouchArea = findViewById(R.id.colorTouchArea);
        if (colorTouchArea != null) {
            colorTouchArea.setBackground(null);
        }
        
        android.widget.ImageView swipeHintIcon = findViewById(R.id.swipeHintIcon);
        if (swipeHintIcon != null && swipeHintIcon.getVisibility() == android.view.View.VISIBLE) {
            swipeHintIcon.setImageTintList(android.content.res.ColorStateList.valueOf(color));
        }

        // 1. Title
        android.widget.TextView titleMain = findViewById(R.id.titleMain);
        if (titleMain != null) titleMain.setTextColor(color);
        android.widget.TextView titleX = findViewById(R.id.titleX);
        if (titleX != null) titleX.setTextColor(color);
        
        // 2. Headers
        android.widget.TextView headerVideo = findViewById(R.id.headerVideoSubsystem);
        if (headerVideo != null) headerVideo.setTextColor(color);
        android.widget.TextView headerAudio = findViewById(R.id.headerAudioSubsystem);
        if (headerAudio != null) headerAudio.setTextColor(color);
        android.widget.TextView headerSupport = findViewById(R.id.headerSupport);
        if (headerSupport != null) headerSupport.setTextColor(color);
        android.widget.ImageView ivSupportIcon = findViewById(R.id.ivSupportIcon);
        if (ivSupportIcon != null) {
            ivSupportIcon.setImageTintList(android.content.res.ColorStateList.valueOf(color));
        }
        
        // 3. Button
        if (btnRecord != null) {
            btnRecord.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        }
        
        // 4. Sliders (tracks and thumb halo; ticks and floating tooltips disabled via GlassStyleHelper/style)
        int[] sliderIds = {
            R.id.codecSlider, R.id.orientationSlider, R.id.resolutionSlider,
            R.id.fpsSlider, R.id.bitrateSlider, R.id.bitrateModeSlider,
            R.id.audioSlider, R.id.audioQualitySlider
        };
        for (int id : sliderIds) {
            com.google.android.material.slider.Slider slider = findViewById(id);
            if (slider != null) {
                GlassStyleHelper.applySliderGlassAccent(slider, color, isDark);
            }
        }
        
        // 5. Switch
        com.google.android.material.switchmaterial.SwitchMaterial switchFloating = findViewById(R.id.switchFloatingControl);
        if (switchFloating != null) {
            if (amoledMono) {
                int[][] switchStates = new int[][] {
                    new int[] { android.R.attr.state_checked },
                    new int[] {}
                };
                switchFloating.setTrackTintList(new android.content.res.ColorStateList(
                        switchStates,
                        new int[] { android.graphics.Color.argb(180, 255, 255, 255), android.graphics.Color.argb(56, 255, 255, 255) }));
                switchFloating.setThumbTintList(android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE));
            } else {
                switchFloating.setTrackTintList(android.content.res.ColorStateList.valueOf(color));
                switchFloating.setThumbTintList(android.content.res.ColorStateList.valueOf(
                        ContextCompat.getColor(this, R.color.text_primary)));
            }
        }

        // 5b. Language, Save Location & Support Outlined Glass Buttons
        int[] outlinedActionIds = { R.id.btnLanguage, R.id.btnChangeSaveLocation, R.id.btnBuyMeCoffeeCard };
        for (int btnId : outlinedActionIds) {
            com.google.android.material.button.MaterialButton btn = findViewById(btnId);
            if (btn != null) {
                styleOutlinedGlassButton(btn, color, isDark, amoledMono);
            }
        }
        android.view.View saveLocationRow = findViewById(R.id.saveLocationRow);
        if (saveLocationRow != null) {
            saveLocationRow.setBackground(GlassStyleHelper.createGlassPillDrawable(this, 14f, color));
        }
        android.view.View btnResetLocation = findViewById(R.id.btnResetSaveLocation);
        if (btnResetLocation instanceof com.google.android.material.button.MaterialButton) {
            ((com.google.android.material.button.MaterialButton) btnResetLocation).setRippleColor(headerRipple);
        }
        
        // 6. TextInputLayout
        com.google.android.material.textfield.TextInputLayout layoutTemplate = findViewById(R.id.namingTemplateLayout);
        if (layoutTemplate != null) {
            int[][] states = new int[][] {
                new int[] { android.R.attr.state_focused },
                new int[] { android.R.attr.state_enabled },
                new int[] {}
            };
            int[] colors = new int[] { color, color, color };
            android.content.res.ColorStateList stateList = new android.content.res.ColorStateList(states, colors);

            layoutTemplate.setHintTextColor(stateList);
            layoutTemplate.setDefaultHintTextColor(stateList);
            layoutTemplate.setBoxStrokeColor(color);
            layoutTemplate.setBoxStrokeColorStateList(stateList);
        }

        // 7. Dynamic text spans
        setupNamingTemplateHelper();
        RecorderService.refreshFloatingTheme();
    }

    private int getActiveAccentColor() {
        return GlassStyleHelper.getActiveAccentColor(this);
    }

    private void setupNamingTemplateHelper() {
        android.widget.TextView tvHelper = findViewById(R.id.tvNamingTemplateHelper);
        if (tvHelper != null) {
            String text = getString(R.string.naming_template_helper);
            android.text.SpannableString spannable = new android.text.SpannableString(text);
            String target = "{timestamp}";
            int startIdx = text.indexOf(target);
            if (startIdx != -1) {
                int endIdx = startIdx + target.length();
                spannable.setSpan(new android.text.style.ClickableSpan() {
                    @Override
                    public void onClick(android.view.View widget) {
                        android.content.ClipboardManager clipboard = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        android.content.ClipData clip = android.content.ClipData.newPlainText("timestamp_placeholder", "{timestamp}");
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(clip);
                            Toast.makeText(MainActivity.this, R.string.toast_copied_timestamp, Toast.LENGTH_SHORT).show();
                        }
                    }
                    
                    @Override
                    public void updateDrawState(android.text.TextPaint ds) {
                        super.updateDrawState(ds);
                        ds.setUnderlineText(false);
                        ds.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        ds.setColor(getActiveAccentColor());
                    }
                }, startIdx, endIdx, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            tvHelper.setText(spannable);
            tvHelper.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        }
    }

    private void applyDynamicColorsToView(android.view.View view, int color) {
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                applyDynamicColorsToView(group.getChildAt(i), color);
            }
        } else if (view instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) view;
            // If the text color matches the default accent_lavender, recolor it!
            if (tv.getCurrentTextColor() == getResources().getColor(R.color.accent_lavender, getTheme())) {
                tv.setTextColor(color);
            }
            if (view.getId() == R.id.dialogWhatsNewVersion) {
                tv.setBackground(GlassStyleHelper.createGlassPillDrawable(this, 100f, color));
            }
        } else if (view instanceof android.widget.ImageView) {
            android.widget.ImageView iv = (android.widget.ImageView) view;
            if ("dynamic_accent".equals(iv.getTag())) {
                iv.setImageTintList(android.content.res.ColorStateList.valueOf(color));
            }
        }
        // Tint primary & outlined dialog action buttons
        int id = view.getId();
        if ((id == R.id.btnUnderstood || id == R.id.btnSupportCoffee)
                && view instanceof com.google.android.material.button.MaterialButton) {
            ((com.google.android.material.button.MaterialButton) view)
                    .setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        } else if (id == R.id.btnSupportLater
                && view instanceof com.google.android.material.button.MaterialButton) {
            styleOutlinedGlassButton(
                    (com.google.android.material.button.MaterialButton) view,
                    color,
                    GlassStyleHelper.isDarkTheme(this),
                    GlassStyleHelper.isAmoledMonoTheme(this));
        }
    }

    private boolean isUiUnavailable() {
        return isDestroyedOrTearingDown || isFinishing() || isDestroyed();
    }

    private void resumeOnboardingEffects() {
        if (isUiUnavailable()) return;
        boolean onboardingDone = getSharedPreferences("ui_prefs", MODE_PRIVATE)
                .getBoolean("swipe_color_onboarding_shown", false);
        if (!onboardingDone) {
            android.widget.ImageView swipeHintIcon = findViewById(R.id.swipeHintIcon);
            if (swipeHintIcon != null && swipeHintIcon.getVisibility() == android.view.View.VISIBLE) {
                startSwipeHintAnimation(swipeHintIcon);
            }
            startTitleToggleLoop();
        } else {
            android.widget.TextView titleX = findViewById(R.id.titleX);
            if (titleX != null && titleX.getVisibility() == android.view.View.VISIBLE) {
                startXPulseAnimation();
            }
        }
    }

    private void pauseOnboardingEffects() {
        stopTitleToggleLoop(false);
        android.widget.ImageView swipeHintIcon = findViewById(R.id.swipeHintIcon);
        if (swipeHintIcon != null) {
            swipeHintIcon.clearAnimation();
            if (swipeHintIcon.getVisibility() == android.view.View.VISIBLE
                    && getSharedPreferences("ui_prefs", MODE_PRIVATE)
                            .getBoolean("swipe_color_onboarding_shown", false)) {
                swipeHintIcon.setVisibility(android.view.View.GONE);
            }
        }
        android.widget.TextView titleX = findViewById(R.id.titleX);
        if (titleX != null) {
            titleX.clearAnimation();
        }
    }

    private void startSwipeHintAnimation(android.widget.ImageView swipeHintIcon) {
        swipeHintIcon.clearAnimation();
        swipeHintIcon.setImageTintList(android.content.res.ColorStateList.valueOf(getActiveAccentColor()));
        android.view.animation.TranslateAnimation anim = new android.view.animation.TranslateAnimation(
            android.view.animation.Animation.RELATIVE_TO_SELF, -0.15f,
            android.view.animation.Animation.RELATIVE_TO_SELF, 0.15f,
            android.view.animation.Animation.RELATIVE_TO_SELF, 0.0f,
            android.view.animation.Animation.RELATIVE_TO_SELF, 0.0f
        );
        anim.setDuration(800);
        anim.setRepeatCount(android.view.animation.Animation.INFINITE);
        anim.setRepeatMode(android.view.animation.Animation.REVERSE);
        anim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        swipeHintIcon.startAnimation(anim);
    }

    private void startTitleToggleLoop() {
        if (isUiUnavailable()) return;
        if (titleToggleHandler == null) {
            titleToggleHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        }
        if (titleToggleRunnable == null) {
            titleToggleRunnable = new Runnable() {
                @Override
                public void run() {
                    if (isUiUnavailable() || !isStarted) {
                        return;
                    }
                    android.widget.TextView titleMain = findViewById(R.id.titleMain);
                    if (titleMain != null) {
                        titleMain.setText(isShowingTitleText ? R.string.title_swipe_here : R.string.app_name);
                        isShowingTitleText = !isShowingTitleText;
                    }
                    if (titleToggleHandler != null) {
                        titleToggleHandler.postDelayed(this, 1000);
                    }
                }
            };
        }
        titleToggleHandler.removeCallbacks(titleToggleRunnable);
        titleToggleHandler.postDelayed(titleToggleRunnable, 1000);
    }

    private void stopTitleToggleLoop(boolean releaseRefs) {
        if (titleToggleHandler != null) {
            if (titleToggleRunnable != null) {
                titleToggleHandler.removeCallbacks(titleToggleRunnable);
            }
            if (releaseRefs) {
                titleToggleHandler.removeCallbacksAndMessages(null);
            }
        }
        if (releaseRefs) {
            titleToggleHandler = null;
            titleToggleRunnable = null;
        }
    }

    private void dismissSwipeHint() {
        android.widget.ImageView swipeHintIcon = findViewById(R.id.swipeHintIcon);
        if (swipeHintIcon != null && swipeHintIcon.getVisibility() == android.view.View.VISIBLE) {
            swipeHintIcon.clearAnimation();
            android.view.animation.AlphaAnimation fadeOut = new android.view.animation.AlphaAnimation(1f, 0f);
            fadeOut.setDuration(400);
            fadeOut.setAnimationListener(new android.view.animation.Animation.AnimationListener() {
                @Override public void onAnimationStart(android.view.animation.Animation animation) {}
                @Override public void onAnimationRepeat(android.view.animation.Animation animation) {}
                @Override
                public void onAnimationEnd(android.view.animation.Animation animation) {
                    if (isUiUnavailable()) return;
                    swipeHintIcon.clearAnimation();
                    swipeHintIcon.setVisibility(android.view.View.GONE);
                }
            });
            swipeHintIcon.startAnimation(fadeOut);
            
            // Stop the title looping text handler
            stopTitleToggleLoop(true);
            
            // Show custom pulsing X letter
            android.widget.TextView titleMain = findViewById(R.id.titleMain);
            android.widget.TextView titleX = findViewById(R.id.titleX);
            if (titleMain != null) titleMain.setText(R.string.title_recorder);
            if (titleX != null) {
                titleX.setVisibility(android.view.View.VISIBLE);
                startXPulseAnimation();
            }
            
            getSharedPreferences("ui_prefs", MODE_PRIVATE)
                .edit().putBoolean("swipe_color_onboarding_shown", true).apply();
        }
    }

    private void startXPulseAnimation() {
        if (isUiUnavailable()) return;
        android.widget.TextView titleX = findViewById(R.id.titleX);
        if (titleX != null) {
            titleX.clearAnimation();
            android.view.animation.ScaleAnimation pulse = new android.view.animation.ScaleAnimation(
                1.0f, 1.8f, 1.0f, 1.8f,
                android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f,
                android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f
            );
            pulse.setDuration(600);
            pulse.setRepeatCount(android.view.animation.Animation.INFINITE);
            pulse.setRepeatMode(android.view.animation.Animation.REVERSE);
            pulse.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            titleX.startAnimation(pulse);
        }
    }

    private boolean isHardwareAv1EncoderAvailable() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return false;
        try {
            android.media.MediaCodecList list = new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS);
            for (android.media.MediaCodecInfo info : list.getCodecInfos()) {
                if (!info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    if (android.media.MediaFormat.MIMETYPE_VIDEO_AV1.equalsIgnoreCase(type)) {
                        if (info.isHardwareAccelerated()) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void configureGlassDialog(
            android.app.Dialog dialog,
            android.view.View cardView,
            int outerMarginDp,
            @Nullable Runnable onDismissExtra) {
        int accentColor = getActiveAccentColor();
        cardView.setBackground(GlassStyleHelper.createGlassDrawable(this, 24f, accentColor, true));

        android.widget.FrameLayout container = new android.widget.FrameLayout(this);
        int margin = GlassStyleHelper.dpToPx(this, outerMarginDp);
        container.setPadding(margin, margin, margin, margin);
        container.addView(cardView);
        dialog.setContentView(container);

        boolean amoledMono = GlassStyleHelper.isAmoledMonoTheme(this);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            dialog.getWindow().setDimAmount(amoledMono ? 0.76f : 0.45f);
            if (amoledMono) {
                dialog.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            } else {
                dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    android.view.WindowManager.LayoutParams attrs = dialog.getWindow().getAttributes();
                    attrs.setBlurBehindRadius(GlassStyleHelper.dpToPx(this, 18));
                    dialog.getWindow().setAttributes(attrs);
                }
            }
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams();
            lp.copyFrom(dialog.getWindow().getAttributes());
            lp.width = android.view.WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = android.view.WindowManager.LayoutParams.WRAP_CONTENT;
            dialog.getWindow().setAttributes(lp);
        }

        applyDynamicColorsToView(cardView, accentColor);

        android.view.View rootView = findViewById(android.R.id.content);
        activeDialogs.add(dialog);
        activeGlassDialogCount++;
        if (!amoledMono && rootView != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            rootView.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(15f, 15f, android.graphics.Shader.TileMode.CLAMP));
        }

        dialog.setOnDismissListener(d -> {
            activeDialogs.remove(dialog);
            activeGlassDialogCount = Math.max(0, activeGlassDialogCount - 1);
            if (activeGlassDialogCount == 0 && rootView != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                rootView.setRenderEffect(null);
            }
            if (onDismissExtra != null) {
                onDismissExtra.run();
            }
        });
    }

    private boolean showGlassDialog(android.app.Dialog dialog) {
        if (dialog == null) return false;
        if (isUiUnavailable()) {
            cleanupFailedGlassDialog(dialog);
            return false;
        }
        try {
            dialog.show();
            return dialog.isShowing();
        } catch (RuntimeException ignored) {
            cleanupFailedGlassDialog(dialog);
            return false;
        }
    }

    private void cleanupFailedGlassDialog(android.app.Dialog dialog) {
        dialog.setOnDismissListener(null);
        if (activeDialogs.remove(dialog)) {
            activeGlassDialogCount = Math.max(0, activeGlassDialogCount - 1);
        }
        if (activeGlassDialogCount == 0) {
            android.view.View rootView = findViewById(android.R.id.content);
            if (rootView != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                rootView.setRenderEffect(null);
            }
        }
    }

    private void cancelAutoOrientCountdownTimer() {
        if (autoOrientCountdownTimer != null) {
            autoOrientCountdownTimer.cancel();
            autoOrientCountdownTimer = null;
        }
    }

    private void dismissAllActiveDialogs() {
        for (android.app.Dialog dialog : new java.util.ArrayList<>(activeDialogs)) {
            if (dialog != null) {
                dialog.setOnDismissListener(null);
                try {
                    if (dialog.isShowing()) {
                        dialog.dismiss();
                    }
                } catch (Exception ignored) {}
            }
        }
        activeDialogs.clear();
        activeGlassDialogCount = 0;
        isWarningDialogShowing = false;
        isSupportDialogShowing = false;
        android.view.View rootView = findViewById(android.R.id.content);
        if (rootView != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            rootView.setRenderEffect(null);
        }
    }

    private android.widget.LinearLayout createGlassWarningCard(
            int titleRes,
            int msgRes,
            String buttonText,
            android.widget.Button[] outButton) {
        int accentColor = getActiveAccentColor();
        int pad = GlassStyleHelper.dpToPx(this, 24);
        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        layout.setPadding(pad, pad, pad, pad);

        android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(titleRes);
        tvTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        tvTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(accentColor);
        android.widget.LinearLayout.LayoutParams titleParams = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        titleParams.bottomMargin = GlassStyleHelper.dpToPx(this, 12);
        layout.addView(tvTitle, titleParams);

        android.widget.TextView tvMsg = new android.widget.TextView(this);
        tvMsg.setText(msgRes);
        tvMsg.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        tvMsg.setTextColor(getResources().getColor(R.color.text_primary, getTheme()));
        android.widget.LinearLayout.LayoutParams msgParams = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        msgParams.bottomMargin = GlassStyleHelper.dpToPx(this, 20);
        layout.addView(tvMsg, msgParams);

        android.widget.Button btnOk = new android.widget.Button(this);
        btnOk.setText(buttonText);
        android.graphics.drawable.GradientDrawable btnBg = new android.graphics.drawable.GradientDrawable();
        btnBg.setColor(accentColor);
        btnBg.setCornerRadius(GlassStyleHelper.dpToPx(this, 16));
        btnOk.setBackground(btnBg);
        btnOk.setTextColor(android.graphics.Color.BLACK);
        btnOk.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btnOk.setStateListAnimator(null);
        layout.addView(btnOk, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                GlassStyleHelper.dpToPx(this, 48)));
        outButton[0] = btnOk;
        return layout;
    }

    private void showOverlayPermissionGlassDialog() {
        if (isUiUnavailable()) return;
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        int accentColor = getActiveAccentColor();
        int pad = GlassStyleHelper.dpToPx(this, 24);
        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        layout.setPadding(pad, pad, pad, pad);

        android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(R.string.dialog_overlay_permission_title);
        tvTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        tvTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(accentColor);
        android.widget.LinearLayout.LayoutParams titleParams = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        titleParams.bottomMargin = GlassStyleHelper.dpToPx(this, 10);
        layout.addView(tvTitle, titleParams);

        android.widget.TextView tvMsg = new android.widget.TextView(this);
        tvMsg.setText(R.string.dialog_overlay_permission_message);
        tvMsg.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        tvMsg.setTextColor(getResources().getColor(R.color.text_primary, getTheme()));
        android.widget.LinearLayout.LayoutParams msgParams = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        msgParams.bottomMargin = GlassStyleHelper.dpToPx(this, 20);
        layout.addView(tvMsg, msgParams);

        android.widget.LinearLayout actionsRow = new android.widget.LinearLayout(this);
        actionsRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);

        android.widget.Button btnCancel = new android.widget.Button(this);
        btnCancel.setText(R.string.btn_cancel);
        btnCancel.setTextColor(getResources().getColor(R.color.text_primary, getTheme()));
        btnCancel.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btnCancel.setStateListAnimator(null);
        btnCancel.setBackground(GlassStyleHelper.createGlassPillDrawable(this, 14f, accentColor));
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        android.widget.LinearLayout.LayoutParams cancelParams = new android.widget.LinearLayout.LayoutParams(
                0, GlassStyleHelper.dpToPx(this, 44), 1f);
        cancelParams.setMarginEnd(GlassStyleHelper.dpToPx(this, 10));
        actionsRow.addView(btnCancel, cancelParams);

        android.widget.Button btnGrant = new android.widget.Button(this);
        btnGrant.setText(R.string.btn_grant);
        btnGrant.setTextColor(android.graphics.Color.BLACK);
        btnGrant.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btnGrant.setStateListAnimator(null);
        android.graphics.drawable.GradientDrawable grantBg = new android.graphics.drawable.GradientDrawable();
        grantBg.setColor(accentColor);
        grantBg.setCornerRadius(GlassStyleHelper.dpToPx(this, 14));
        btnGrant.setBackground(grantBg);
        btnGrant.setOnClickListener(v -> {
            settingsManager.setFloatingControlEnabled(true);
            dialog.dismiss();
            Intent intent = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        });
        actionsRow.addView(btnGrant, new android.widget.LinearLayout.LayoutParams(
                0, GlassStyleHelper.dpToPx(this, 44), 1f));

        layout.addView(actionsRow);
        configureGlassDialog(dialog, layout, 24, null);
        showGlassDialog(dialog);
    }

    private void showAv1SoftwareWarningDialog(android.content.SharedPreferences warnPrefs) {
        if (isUiUnavailable() || isWarningDialogShowing) return;
        isWarningDialogShowing = true;
        android.app.Dialog warningDialog = new android.app.Dialog(this);
        warningDialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        warningDialog.setCancelable(false);
        warningDialog.setCanceledOnTouchOutside(false);

        android.widget.Button[] actionBtn = new android.widget.Button[1];
        android.widget.LinearLayout layout = createGlassWarningCard(
                R.string.dialog_av1_software_title,
                R.string.dialog_av1_software_message,
                getString(R.string.dialog_av1_software_button),
                actionBtn);
        actionBtn[0].setOnClickListener(v -> {
            isWarningDialogShowing = false;
            warnPrefs.edit().putBoolean("av1_sw_warned", true).apply();
            warningDialog.dismiss();
        });

        configureGlassDialog(warningDialog, layout, 24, () -> isWarningDialogShowing = false);
        showGlassDialog(warningDialog);
    }

    private void showLanguageSelectionDialog() {
        if (isUiUnavailable()) return;
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        int accentColor = getActiveAccentColor();
        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = GlassStyleHelper.dpToPx(this, 20);
        layout.setPadding(pad, pad, pad, pad);

        // Header Title
        android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(R.string.dialog_language_title);
        tvTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        tvTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(accentColor);
        android.widget.LinearLayout.LayoutParams titleParams = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        titleParams.bottomMargin = GlassStyleHelper.dpToPx(this, 12);
        layout.addView(tvTitle, titleParams);

        // Frosted Search Input
        android.widget.EditText searchEdit = new android.widget.EditText(this);
        searchEdit.setHint(R.string.search_language_hint);
        searchEdit.setHintTextColor(getResources().getColor(R.color.text_secondary, getTheme()));
        searchEdit.setTextColor(getResources().getColor(R.color.text_primary, getTheme()));
        searchEdit.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        searchEdit.setPadding(
                GlassStyleHelper.dpToPx(this, 14),
                GlassStyleHelper.dpToPx(this, 11),
                GlassStyleHelper.dpToPx(this, 14),
                GlassStyleHelper.dpToPx(this, 11));
        searchEdit.setBackground(GlassStyleHelper.createGlassDrawable(this, 14f, accentColor, false));
        android.widget.LinearLayout.LayoutParams searchParams = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        searchParams.bottomMargin = GlassStyleHelper.dpToPx(this, 12);
        layout.addView(searchEdit, searchParams);

        // Scrollable Language Container
        android.widget.ScrollView scrollView = new android.widget.ScrollView(this);
        android.widget.LinearLayout listContainer = new android.widget.LinearLayout(this);
        listContainer.setOrientation(android.widget.LinearLayout.VERTICAL);

        java.util.List<LocaleManager.LanguageItem> languages = LocaleManager.getSupportedLanguages();
        String currentCode = getSharedPreferences("ui_prefs", MODE_PRIVATE).getString(LocaleManager.PREF_SELECTED_LANG, "sys");

        Runnable populateList = new Runnable() {
            @Override
            public void run() {
                listContainer.removeAllViews();
                String query = searchEdit.getText().toString().toLowerCase().trim();
                for (LocaleManager.LanguageItem lang : languages) {
                    if (!query.isEmpty() && !lang.getDisplayName().toLowerCase().contains(query)) {
                        continue;
                    }
                    android.widget.TextView tvLang = new android.widget.TextView(MainActivity.this);
                    if ("sys".equals(lang.code)) {
                        tvLang.setText(getString(R.string.lang_system_default));
                    } else {
                        tvLang.setText(lang.getDisplayName());
                    }
                    tvLang.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
                    tvLang.setPadding(
                            GlassStyleHelper.dpToPx(MainActivity.this, 12),
                            GlassStyleHelper.dpToPx(MainActivity.this, 11),
                            GlassStyleHelper.dpToPx(MainActivity.this, 12),
                            GlassStyleHelper.dpToPx(MainActivity.this, 11));

                    boolean isSelected = lang.code.equals(currentCode);
                    if (isSelected) {
                        tvLang.setTextColor(accentColor);
                        tvLang.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        tvLang.setBackground(GlassStyleHelper.createGlassPillDrawable(MainActivity.this, 12f, accentColor));
                    } else {
                        tvLang.setTextColor(getResources().getColor(R.color.text_primary, getTheme()));
                        tvLang.setBackground(null);
                    }

                    tvLang.setOnClickListener(v -> {
                        getSharedPreferences("ui_prefs", MODE_PRIVATE)
                                .edit()
                                .putString(LocaleManager.PREF_SELECTED_LANG, lang.code)
                                .apply();
                        ControlCenterWidgetProvider.updateAllWidgets(MainActivity.this);
                        QuickRecordWidgetProvider.updateAllWidgets(MainActivity.this);
                        dialog.dismiss();
                        recreate();
                    });
                    listContainer.addView(tvLang);
                }
            }
        };

        populateList.run();

        searchEdit.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { populateList.run(); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });

        scrollView.addView(listContainer);
        int maxScrollHeight = (int) (getResources().getDisplayMetrics().heightPixels * 0.65f);
        int minHeightPx = GlassStyleHelper.dpToPx(this, 460);
        int finalScrollHeight = Math.max(maxScrollHeight, minHeightPx);
        android.widget.LinearLayout.LayoutParams scrollParams = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                finalScrollHeight);
        layout.addView(scrollView, scrollParams);

        configureGlassDialog(dialog, layout, 16, null);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        showGlassDialog(dialog);
    }

    private String getAppVersionName() {
        try {
            String versionName = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (versionName != null && !versionName.trim().isEmpty()) {
                return versionName.trim();
            }
        } catch (Exception ignored) {}
        return "3.2.1";
    }

    private void checkAndShowWhatsNew() {
        String currentVersion = getAppVersionName();
        android.content.SharedPreferences prefs = getSharedPreferences("app_version_prefs", MODE_PRIVATE);
        String lastSeen = prefs.getString("last_seen_whats_new", "");
        if (!currentVersion.equals(lastSeen)) {
            android.view.View root = findViewById(android.R.id.content);
            if (root != null) {
                root.post(this::showWhatsNewDialog);
            } else {
                showWhatsNewDialog();
            }
        } else {
            android.view.View root = findViewById(android.R.id.content);
            if (root != null) {
                root.post(this::maybeShowOneTimeSupportDialog);
            } else {
                maybeShowOneTimeSupportDialog();
            }
        }
    }

    private void showWhatsNewDialog() {
        if (isUiUnavailable()) return;
        String currentVersion = getAppVersionName();
        android.content.SharedPreferences prefs = getSharedPreferences("app_version_prefs", MODE_PRIVATE);
        if (currentVersion.equals(prefs.getString("last_seen_whats_new", ""))) {
            return;
        }

        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        android.view.View contentView = getLayoutInflater().inflate(R.layout.dialog_whats_new, null);
        android.widget.TextView versionBadge = contentView.findViewById(R.id.dialogWhatsNewVersion);
        if (versionBadge != null) {
            versionBadge.setText("v" + currentVersion);
        }
        configureGlassDialog(dialog, contentView, 24, () -> {
            if (isUiUnavailable()) return;
            android.view.View root = findViewById(android.R.id.content);
            if (root != null) {
                root.post(this::maybeShowOneTimeSupportDialog);
            } else {
                maybeShowOneTimeSupportDialog();
            }
        });

        contentView.findViewById(R.id.btnUnderstood).setOnClickListener(view -> dialog.dismiss());
        if (showGlassDialog(dialog)) {
            prefs.edit().putString("last_seen_whats_new", currentVersion).apply();
        }
    }

    private void maybeShowOneTimeSupportDialog() {
        if (isUiUnavailable() || isSupportDialogShowing) return;
        android.content.SharedPreferences prefs = getSharedPreferences("app_version_prefs", MODE_PRIVATE);
        if (prefs.getBoolean("buy_me_coffee_prompt_shown", false)) {
            return;
        }
        showSupportDialog();
    }

    private void showSupportDialog() {
        if (isUiUnavailable() || isSupportDialogShowing) return;
        isSupportDialogShowing = true;

        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        android.view.View contentView = getLayoutInflater().inflate(R.layout.dialog_support, null);
        configureGlassDialog(dialog, contentView, 24, () -> isSupportDialogShowing = false);

        contentView.findViewById(R.id.btnSupportLater).setOnClickListener(view -> dialog.dismiss());
        contentView.findViewById(R.id.btnSupportCoffee).setOnClickListener(view -> {
            dialog.dismiss();
            openExternalUrl(BUY_ME_COFFEE_URL);
        });
        if (showGlassDialog(dialog)) {
            getSharedPreferences("app_version_prefs", MODE_PRIVATE)
                    .edit()
                    .putBoolean("buy_me_coffee_prompt_shown", true)
                    .apply();
        } else {
            isSupportDialogShowing = false;
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
    }

    interface OnSelectionChanged {
        void onChanged(int index);
    }
}