package com.example.meditrack;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.meditrack.cloud.MediTrackCloudRepository;
import com.example.meditrack.cloud.NetworkUtils;
import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.BiometricLockHelper;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Login screen - always authenticates and loads user credentials & data directly
 * from Cloud MongoDB Atlas ("meditrack" database) using PBKDF2-HMAC-SHA256 hashed passwords,
 * then caches the synced data locally in SQLite for full offline access.
 */
public class LoginActivity extends AppCompatActivity {

    private TextInputEditText etEmail, etPassword;
    private MaterialButton btnLogin;
    private TextView tvGoRegister;
    private DatabaseHelper dbHelper;
    private final ExecutorService authExecutor = Executors.newSingleThreadExecutor();
    private boolean isAuthenticating = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Check if user already has a valid cloud-backed session (allows offline app reopening)
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        int savedUserId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        String savedCloudId = prefs.getString(SyncManager.KEY_USER_CLOUD_ID, null);
        if (savedUserId != -1 && !TextUtils.isEmpty(savedCloudId)) {
            navigateToDashboard();
            return;
        } else if (savedUserId != -1) {
            // Clear legacy pre-cloud local-only session so user signs in from Cloud MongoDB Atlas
            prefs.edit().clear().apply();
        }

        setContentView(R.layout.activity_login);

        dbHelper = DatabaseHelper.getInstance(this);

        etEmail = findViewById(R.id.et_login_email);
        etPassword = findViewById(R.id.et_login_password);
        btnLogin = findViewById(R.id.btn_login);
        tvGoRegister = findViewById(R.id.tv_go_register);

        btnLogin.setOnClickListener(v -> attemptLogin());

        tvGoRegister.setOnClickListener(v -> {
            if (!isAuthenticating) {
                startActivity(new Intent(LoginActivity.this, RegisterActivity.class));
            }
        });
    }

    private void attemptLogin() {
        if (isAuthenticating) return;

        String email = etEmail.getText() != null ? etEmail.getText().toString().trim() : "";
        String password = etPassword.getText() != null ? etPassword.getText().toString().trim() : "";

        // Validation
        if (TextUtils.isEmpty(email)) {
            etEmail.setError("Email is required");
            etEmail.requestFocus();
            return;
        }

        if (TextUtils.isEmpty(password)) {
            etPassword.setError("Password is required");
            etPassword.requestFocus();
            return;
        }

        // Cloud login requirement: must load credentials from Cloud MongoDB Atlas
        if (!NetworkUtils.isOnline(this)) {
            Toast.makeText(this,
                    "Internet connection is required to sign in from cloud database.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        setLoadingState(true);

        authExecutor.execute(() -> {
            MediTrackCloudRepository cloudRepo = MediTrackCloudRepository.getInstance();
            MediTrackCloudRepository.AuthResult auth = cloudRepo.authenticateUserFromCloud(email, password);

            if (!auth.success || auth.user == null) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setLoadingState(false);
                    Toast.makeText(LoginActivity.this, auth.errorMessage, Toast.LENGTH_LONG).show();
                });
                return;
            }

            MediTrackCloudRepository.CloudUser user = auth.user;

            // Cache authenticated user locally with hashed password & Medical ID (never plaintext)
            int localUserId = dbHelper.upsertUserFromCloud(
                    user.cloudId,
                    user.name,
                    user.email,
                    user.passwordHash,
                    user.emergencyContact,
                    user.bloodGroup,
                    user.allergies,
                    user.chronicConditions,
                    user.caregiverAlertsEnabled,
                    user.age,
                    user.gender,
                    user.heightFt,
                    user.heightIn,
                    user.updatedAt
            );

            // Load full user data (medicines & prescriptions) from Cloud MongoDB Atlas into SQLite
            boolean fullCloudLoaded = true;
            try {
                SyncManager.getInstance(LoginActivity.this).syncUserDataBlocking(localUserId, user.cloudId);
            } catch (IOException e) {
                fullCloudLoaded = false;
            }

            // Save active session
            SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
            prefs.edit()
                    .putInt(SyncManager.KEY_USER_ID, localUserId)
                    .putString(SyncManager.KEY_USER_CLOUD_ID, user.cloudId)
                    .putString(SyncManager.KEY_USER_NAME, user.name)
                    .putString(SyncManager.KEY_USER_EMAIL, user.email)
                    .apply();

            // User just authenticated via cloud password; mark biometric session unlocked
            BiometricLockHelper.markUnlocked();

            final boolean syncedOk = fullCloudLoaded;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                String msg = syncedOk
                        ? "Welcome back, " + user.name + "! Data synced from cloud."
                        : "Welcome back, " + user.name + "! Syncing remaining data in background.";
                Toast.makeText(LoginActivity.this, msg, Toast.LENGTH_SHORT).show();
                navigateToDashboard();
            });
        });
    }

    private void setLoadingState(boolean loading) {
        isAuthenticating = loading;
        btnLogin.setEnabled(!loading);
        btnLogin.setText(loading ? "Signing in..." : getString(R.string.btn_login));
        etEmail.setEnabled(!loading);
        etPassword.setEnabled(!loading);
        tvGoRegister.setEnabled(!loading);
    }

    private void navigateToDashboard() {
        Intent intent = new Intent(LoginActivity.this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        authExecutor.shutdown();
    }
}
