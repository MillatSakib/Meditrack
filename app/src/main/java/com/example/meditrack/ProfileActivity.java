package com.example.meditrack;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.meditrack.cloud.NetworkUtils;
import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.NavigationHelper;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.android.material.textfield.TextInputEditText;

/**
 * Profile & Emergency Medical ID editor (Name, Emergency Contact, Blood Group,
 * Drug Allergies, Chronic Conditions, Caregiver Alert setting) synced with MongoDB Atlas.
 */
public class ProfileActivity extends AppCompatActivity {

    private static final String[] BLOOD_GROUPS = new String[]{
            "Not Set", "A+", "A-", "B+", "B-", "AB+", "AB-", "O+", "O-"
    };
    private static final String[] GENDERS = new String[]{
            "Not Set", "Male", "Female", "Other"
    };

    private TextInputEditText etName, etAge, etHeightFt, etHeightIn, etEmail, etEmergency, etAllergies, etConditions;
    private Spinner spBloodGroup, spGender;
    private SwitchMaterial swCaregiverAlert;
    private MaterialButton btnSave;
    private DatabaseHelper dbHelper;
    private int userId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profile);
        NavigationHelper.setupBackAndMenu(this);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);

        if (userId == -1) {
            finish();
            return;
        }

        etName = findViewById(R.id.et_profile_name);
        etAge = findViewById(R.id.et_profile_age);
        etHeightFt = findViewById(R.id.et_profile_height_ft);
        etHeightIn = findViewById(R.id.et_profile_height_in);
        etEmail = findViewById(R.id.et_profile_email);
        etEmergency = findViewById(R.id.et_profile_emergency);
        etAllergies = findViewById(R.id.et_profile_allergies);
        etConditions = findViewById(R.id.et_profile_conditions);
        spBloodGroup = findViewById(R.id.sp_blood_group);
        spGender = findViewById(R.id.sp_profile_gender);
        swCaregiverAlert = findViewById(R.id.sw_caregiver_alert);
        btnSave = findViewById(R.id.btn_save_profile);

        ArrayAdapter<String> bgAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, BLOOD_GROUPS);
        spBloodGroup.setAdapter(bgAdapter);

        ArrayAdapter<String> genderAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, GENDERS);
        spGender.setAdapter(genderAdapter);

        loadUserData();
        btnSave.setOnClickListener(v -> saveProfile());
    }

    private void loadUserData() {
        DatabaseHelper.UserRecord user = dbHelper.getUserRecord(userId);
        if (user == null) return;

        etName.setText(user.name);
        etAge.setText(user.age > 0 ? String.valueOf(user.age) : "");
        etHeightFt.setText(user.heightFt > 0 ? String.valueOf(user.heightFt) : "");
        etHeightIn.setText((user.heightFt > 0 || user.heightIn > 0) ? String.valueOf(user.heightIn) : "");
        etEmail.setText(user.email);
        etEmergency.setText(user.emergencyContact != null ? user.emergencyContact : "");
        etAllergies.setText(user.allergies != null ? user.allergies : "");
        etConditions.setText(user.chronicConditions != null ? user.chronicConditions : "");
        swCaregiverAlert.setChecked(user.caregiverAlertsEnabled);

        int genderIndex = 0;
        if (!TextUtils.isEmpty(user.gender)) {
            for (int i = 1; i < GENDERS.length; i++) {
                if (GENDERS[i].equalsIgnoreCase(user.gender)) {
                    genderIndex = i;
                    break;
                }
            }
        }
        spGender.setSelection(genderIndex);

        int bgIndex = 0;
        if (!TextUtils.isEmpty(user.bloodGroup)) {
            for (int i = 1; i < BLOOD_GROUPS.length; i++) {
                if (BLOOD_GROUPS[i].equalsIgnoreCase(user.bloodGroup)) {
                    bgIndex = i;
                    break;
                }
            }
        }
        spBloodGroup.setSelection(bgIndex);
    }

    private void saveProfile() {
        String name = getText(etName);
        String ageStr = getText(etAge);
        String heightFtStr = getText(etHeightFt);
        String heightInStr = getText(etHeightIn);
        String email = getText(etEmail);
        String emergency = getText(etEmergency);
        String allergies = getText(etAllergies);
        String conditions = getText(etConditions);
        boolean caregiverAlerts = swCaregiverAlert.isChecked();

        int age = 0;
        if (!TextUtils.isEmpty(ageStr)) {
            try {
                age = Integer.parseInt(ageStr);
                if (age < 1 || age > 120) {
                    etAge.setError("Enter age (1-120)");
                    etAge.requestFocus();
                    return;
                }
            } catch (NumberFormatException e) {
                etAge.setError("Enter a valid age");
                etAge.requestFocus();
                return;
            }
        }

        int heightFt = 0;
        if (!TextUtils.isEmpty(heightFtStr)) {
            try {
                heightFt = Integer.parseInt(heightFtStr);
                if (heightFt < 1 || heightFt > 8) {
                    etHeightFt.setError("Enter feet (1-8)");
                    etHeightFt.requestFocus();
                    return;
                }
            } catch (NumberFormatException e) {
                etHeightFt.setError("Invalid feet");
                etHeightFt.requestFocus();
                return;
            }
        }

        int heightIn = 0;
        if (!TextUtils.isEmpty(heightInStr)) {
            try {
                heightIn = Integer.parseInt(heightInStr);
                if (heightIn < 0 || heightIn > 11) {
                    etHeightIn.setError("Enter inches (0-11)");
                    etHeightIn.requestFocus();
                    return;
                }
            } catch (NumberFormatException e) {
                etHeightIn.setError("Invalid inches");
                etHeightIn.requestFocus();
                return;
            }
        }

        String selectedGender = (String) spGender.getSelectedItem();
        if ("Not Set".equals(selectedGender)) selectedGender = "";

        String selectedBg = (String) spBloodGroup.getSelectedItem();
        if ("Not Set".equals(selectedBg)) selectedBg = "";

        if (TextUtils.isEmpty(name)) {
            etName.setError("Name is required");
            etName.requestFocus();
            return;
        }
        if (TextUtils.isEmpty(email)) {
            etEmail.setError("Email is required");
            etEmail.requestFocus();
            return;
        }

        int rows = dbHelper.updateUserMedicalProfile(
                userId, name, email, emergency, selectedBg, allergies, conditions,
                caregiverAlerts, age, selectedGender, heightFt, heightIn);
        if (rows > 0) {
            SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
            prefs.edit()
                    .putString(SyncManager.KEY_USER_NAME, name)
                    .putString(SyncManager.KEY_USER_EMAIL, DatabaseHelper.normalizeEmail(email))
                    .apply();

            SyncManager.getInstance(this).syncCurrentUserAsync();

            String msg = NetworkUtils.isOnline(this)
                    ? "Profile and Medical ID synced to cloud"
                    : "Profile saved offline (will sync when online)";
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            finish();
        } else {
            Toast.makeText(this, "Failed to update profile", Toast.LENGTH_SHORT).show();
        }
    }

    private String getText(TextInputEditText et) {
        return et.getText() != null ? et.getText().toString().trim() : "";
    }
}
