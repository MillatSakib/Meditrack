package com.example.meditrack;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.meditrack.cloud.MediTrackCloudRepository;
import com.example.meditrack.cloud.NetworkUtils;
import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.AppPreferencesHelper;
import com.example.meditrack.util.BiometricLockHelper;
import com.example.meditrack.util.NavigationHelper;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.android.material.textfield.TextInputEditText;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Settings screen: Dark Mode, Biometric/Device App Lock, Bangla/English Language Toggle,
 * Cloud Sync controls, and Cloud Hashed Password Change.
 */
public class SettingsActivity extends AppCompatActivity implements SyncManager.SyncListener {

    private SwitchMaterial swDarkMode, swBiometric;
    private MaterialButton btnLangEn, btnLangBn, btnSyncNow, btnChangePassword;
    private TextView tvSyncInfo;
    private TextInputEditText etCurrentPwd, etNewPwd, etConfirmPwd;

    private DatabaseHelper dbHelper;
    private int userId;
    private String userCloudId;
    private final ExecutorService passwordExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        NavigationHelper.setupBackAndMenu(this);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        userCloudId = prefs.getString(SyncManager.KEY_USER_CLOUD_ID, null);

        swDarkMode = findViewById(R.id.sw_dark_mode);
        swBiometric = findViewById(R.id.sw_biometric_lock);
        btnLangEn = findViewById(R.id.btn_lang_en);
        btnLangBn = findViewById(R.id.btn_lang_bn);
        btnSyncNow = findViewById(R.id.btn_sync_now);
        btnChangePassword = findViewById(R.id.btn_change_password);
        tvSyncInfo = findViewById(R.id.tv_settings_sync_info);
        etCurrentPwd = findViewById(R.id.et_current_password);
        etNewPwd = findViewById(R.id.et_new_password);
        etConfirmPwd = findViewById(R.id.et_confirm_new_password);

        // Initialize toggle states
        swDarkMode.setChecked(AppPreferencesHelper.isDarkModeEnabled(this));
        swBiometric.setChecked(AppPreferencesHelper.isBiometricLockEnabled(this));

        swDarkMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!buttonView.isPressed()) return;
            AppPreferencesHelper.setDarkModeEnabled(this, isChecked);
        });

        swBiometric.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!buttonView.isPressed()) return;
            if (isChecked && !BiometricLockHelper.canAuthenticate(this)) {
                swBiometric.setChecked(false);
                Toast.makeText(this,
                        "No fingerprint or device lock screen configured on this device.",
                        Toast.LENGTH_LONG).show();
                return;
            }
            AppPreferencesHelper.setBiometricLockEnabled(this, isChecked);
            if (isChecked) BiometricLockHelper.markUnlocked();
            Toast.makeText(this, isChecked
                    ? "App Lock enabled"
                    : "App Lock disabled", Toast.LENGTH_SHORT).show();
        });

        btnLangEn.setOnClickListener(v -> {
            AppPreferencesHelper.setLanguageCode(this, "en");
            Toast.makeText(this, "Language switched to English", Toast.LENGTH_SHORT).show();
        });

        btnLangBn.setOnClickListener(v -> {
            AppPreferencesHelper.setLanguageCode(this, "bn");
            Toast.makeText(this, "ভাষা বাংলায় পরিবর্তন করা হয়েছে", Toast.LENGTH_SHORT).show();
        });

        btnSyncNow.setOnClickListener(v -> {
            if (!NetworkUtils.isOnline(this)) {
                Toast.makeText(this, "Device is offline. Sync will run automatically when online.",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            SyncManager.getInstance(this).syncCurrentUserAsync();
        });

        btnChangePassword.setOnClickListener(v -> attemptChangePassword());
        updateSyncInfoText();
    }

    @Override
    protected void onStart() {
        super.onStart();
        SyncManager.getInstance(this).addListener(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        SyncManager.getInstance(this).removeListener(this);
    }

    @Override
    public void onSyncStateChanged(SyncManager.SyncState state, int pendingCount) {
        if (isFinishing() || isDestroyed()) return;
        updateSyncInfoText(state);
        if (state == SyncManager.SyncState.SYNCING) {
            btnSyncNow.setEnabled(false);
            btnSyncNow.setText(R.string.sync_status_syncing);
        } else {
            btnSyncNow.setEnabled(true);
            btnSyncNow.setText(R.string.setting_sync_now);
        }
    }

    private void updateSyncInfoText() {
        updateSyncInfoText(SyncManager.getInstance(this).getCurrentState());
    }

    private void updateSyncInfoText(SyncManager.SyncState state) {
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        long lastSync = prefs.getLong(SyncManager.KEY_LAST_SYNC_AT, 0L);
        int pending = userId != -1 ? dbHelper.getPendingSyncCount(userId) : 0;

        String statusText;
        switch (state) {
            case SYNCING:
                statusText = getString(R.string.sync_status_syncing);
                break;
            case OFFLINE:
                statusText = getString(R.string.sync_status_offline);
                break;
            case ERROR:
                statusText = getString(R.string.sync_status_error);
                break;
            case SYNCED:
            default:
                statusText = getString(R.string.sync_status_synced);
                break;
        }

        String timeStr = lastSync > 0
                ? new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(new Date(lastSync))
                : "Not synced yet";
        tvSyncInfo.setText("Status: " + statusText
                + "\nDatabase: meditrack (MongoDB Atlas)"
                + "\nLast synced: " + timeStr
                + "  •  Pending local changes: " + pending);
    }

    private void attemptChangePassword() {
        String current = getText(etCurrentPwd);
        String newPwd = getText(etNewPwd);
        String confirm = getText(etConfirmPwd);

        if (TextUtils.isEmpty(current)) {
            etCurrentPwd.setError("Enter current password");
            return;
        }
        if (newPwd.length() < 6) {
            etNewPwd.setError("New password must be at least 6 characters");
            return;
        }
        if (!newPwd.equals(confirm)) {
            etConfirmPwd.setError("Passwords do not match");
            return;
        }
        if (TextUtils.isEmpty(userCloudId)) {
            Toast.makeText(this, "Please sign in again to change password.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!NetworkUtils.isOnline(this)) {
            Toast.makeText(this, "Internet connection is required to change password in cloud.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        btnChangePassword.setEnabled(false);
        btnChangePassword.setText("Updating Password...");

        passwordExecutor.execute(() -> {
            MediTrackCloudRepository.ChangePasswordResult res =
                    MediTrackCloudRepository.getInstance()
                            .changePasswordInCloud(userCloudId, current, newPwd);

            if (res.success && userId != -1) {
                dbHelper.updateUserPasswordHashSynced(userId, res.newPasswordHash, res.updatedAt);
            }

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                btnChangePassword.setEnabled(true);
                btnChangePassword.setText(R.string.setting_change_password);

                if (res.success) {
                    etCurrentPwd.setText("");
                    etNewPwd.setText("");
                    etConfirmPwd.setText("");
                    Toast.makeText(this, "Password updated and secured in cloud",
                            Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, res.errorMessage, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private String getText(TextInputEditText et) {
        return et.getText() != null ? et.getText().toString().trim() : "";
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        passwordExecutor.shutdown();
    }
}
