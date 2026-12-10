package com.zygisk_enc.RecorderX;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

public class WidgetActionActivity extends Activity {

    public static final String ACTION_OPEN_LAST_REC = "com.zygisk_enc.RecorderX.ACTION_OPEN_LAST_REC";

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        super.attachBaseContext(LocaleManager.updateResources(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String action = getIntent() != null ? getIntent().getAction() : null;
        if (ACTION_OPEN_LAST_REC.equals(action)) {
            openLastRecording();
        }

        finish();
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        } else {
            overridePendingTransition(0, 0);
        }
    }

    private void openLastRecording() {
        try {
            android.content.Context appContext = getApplicationContext();
            Uri videoUri = RecordingStorageHelper.findLatestVideoUri(this, new SettingsManager(appContext));
            if (videoUri == null) {
                Toast.makeText(appContext, R.string.toast_no_recordings, Toast.LENGTH_SHORT).show();
                return;
            }

            Intent viewIntent = new Intent(Intent.ACTION_VIEW);
            viewIntent.setDataAndType(videoUri, "video/*");
            viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(viewIntent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(getApplicationContext(), R.string.toast_no_video_player, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(getApplicationContext(), R.string.toast_no_recordings, Toast.LENGTH_SHORT).show();
        }
    }
}
