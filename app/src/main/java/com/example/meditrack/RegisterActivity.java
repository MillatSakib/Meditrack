package com.example.meditrack;

import android.os.Bundle;
import android.text.TextUtils;
import android.util.Patterns;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.meditrack.cloud.MediTrackCloudRepository;
import com.example.meditrack.cloud.NetworkUtils;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Registration screen - creates new user account directly in Cloud MongoDB Atlas
 * ("meditrack.users") with PBKDF2-HMAC-SHA256 hashed password and caches it locally in SQLite.
 */
public class RegisterActivity extends AppCompatActivity {

    private static final String[] GENDERS = new String[]{
            "Gender", "Male", "Female", "Other"
    };

    private TextInputEditText etName, etAge, etEmail, etPassword, etConfirmPassword, etEmergency;
    private Spinner spGender;
    private MaterialButton btnRegister;
    private TextView tvGoLogin;
    private DatabaseHelper dbHelper;
    private final ExecutorService registerExecutor = Executors.newSingleThreadExecutor();
    private boolean isRegistering = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_register);

        dbHelper = DatabaseHelper.getInstance(this);

        etName = findViewById(R.id.et_reg_name);
        etAge = findViewById(R.id.et_reg_age);
        spGender = findViewById(R.id.sp_reg_gender);
        etEmail = findViewById(R.id.et_reg_email);
        etPassword = findViewById(R.id.et_reg_password);
        etConfirmPassword = findViewById(R.id.et_reg_confirm_password);
        etEmergency = findViewById(R.id.et_reg_emergency);
        btnRegister = findViewById(R.id.btn_register);
        tvGoLogin = findViewById(R.id.tv_go_login);

        ArrayAdapter<String> genderAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, GENDERS);
        spGender.setAdapter(genderAdapter);

        btnRegister.setOnClickListener(v -> attemptRegister());

        tvGoLogin.setOnClickListener(v -> {
            if (!isRegistering) {
                finish();
            }
        });
    }

    private void attemptRegister() {
        if (isRegistering) return;

        String name = getText(etName);
        String ageStr = getText(etAge);
        String selectedGender = spGender.getSelectedItem() != null
                ? spGender.getSelectedItem().toString() : "";
        final String gender = "Gender".equals(selectedGender) ? "" : selectedGender;
        int parsedAge = 0;
        if (!TextUtils.isEmpty(ageStr)) {
            try {
                parsedAge = Integer.parseInt(ageStr);
                if (parsedAge < 1 || parsedAge > 120) {
                    etAge.setError("Enter age (1-120)");
                    etAge.requestFocus();
                    return;
                }
            } catch (NumberFormatException e) {
                etAge.setError("Enter valid age");
                etAge.requestFocus();
                return;
            }
        }
        final int age = parsedAge;

        String email = getText(etEmail);
        String password = getText(etPassword);
        String confirmPassword = getText(etConfirmPassword);
        String emergency = getText(etEmergency);

        // Validate name
        if (TextUtils.isEmpty(name)) {
            etName.setError("Name is required");
            etName.requestFocus();
            return;
        }

        // Validate email
        if (TextUtils.isEmpty(email)) {
            etEmail.setError("Email is required");
            etEmail.requestFocus();
            return;
        }
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            etEmail.setError("Enter a valid email");
            etEmail.requestFocus();
            return;
        }

        // Validate password
        if (TextUtils.isEmpty(password)) {
            etPassword.setError("Password is required");
            etPassword.requestFocus();
            return;
        }
        if (password.length() < 6) {
            etPassword.setError("Password must be at least 6 characters");
            etPassword.requestFocus();
            return;
        }

        // Validate confirm password
        if (!password.equals(confirmPassword)) {
            etConfirmPassword.setError("Passwords do not match");
            etConfirmPassword.requestFocus();
            return;
        }

        if (!NetworkUtils.isOnline(this)) {
            Toast.makeText(this,
                    "Internet connection is required to create an account.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        setLoadingState(true);

        registerExecutor.execute(() -> {
            MediTrackCloudRepository cloudRepo = MediTrackCloudRepository.getInstance();
            MediTrackCloudRepository.RegisterResult result =
                    cloudRepo.registerUser(name, email, password, emergency, age, gender);

            if (result.success && result.user != null) {
                // Cache user locally in SQLite with the salted password hash
                dbHelper.upsertUserFromCloud(
                        result.user.cloudId,
                        result.user.name,
                        result.user.email,
                        result.user.passwordHash,
                        result.user.emergencyContact,
                        result.user.bloodGroup,
                        result.user.allergies,
                        result.user.chronicConditions,
                        result.user.caregiverAlertsEnabled,
                        result.user.age,
                        result.user.gender,
                        result.user.updatedAt
                );
            }

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                setLoadingState(false);

                if (result.success) {
                    Toast.makeText(RegisterActivity.this,
                            "Account created successfully! Please sign in.",
                            Toast.LENGTH_SHORT).show();
                    finish();
                } else if (result.emailExists) {
                    etEmail.setError("This email is already registered");
                    etEmail.requestFocus();
                } else {
                    Toast.makeText(RegisterActivity.this,
                            result.errorMessage != null ? result.errorMessage : "Registration failed. Please try again.",
                            Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void setLoadingState(boolean loading) {
        isRegistering = loading;
        btnRegister.setEnabled(!loading);
        btnRegister.setText(loading ? "Creating Account..." : getString(R.string.btn_register));
        etName.setEnabled(!loading);
        etAge.setEnabled(!loading);
        spGender.setEnabled(!loading);
        etEmail.setEnabled(!loading);
        etPassword.setEnabled(!loading);
        etConfirmPassword.setEnabled(!loading);
        etEmergency.setEnabled(!loading);
        tvGoLogin.setEnabled(!loading);
    }

    private String getText(TextInputEditText editText) {
        return editText.getText() != null ? editText.getText().toString().trim() : "";
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        registerExecutor.shutdown();
    }
}
