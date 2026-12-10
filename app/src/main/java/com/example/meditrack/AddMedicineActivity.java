package com.example.meditrack;

import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.CheckBox;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.meditrack.cloud.NetworkUtils;
import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.MedicineSafetyChecker;
import com.example.meditrack.util.NavigationHelper;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import java.util.ArrayList;
import java.util.List;

/**
 * Form to Add or Edit a medicine with name, dosage, meal timing, multi-slot
 * reminder times (Morning/Afternoon/Night), duration, and allergy/duplicate safety check.
 * Saves locally in SQLite, schedules multi-slot alarms, and syncs with MongoDB Atlas.
 */
public class AddMedicineActivity extends AppCompatActivity {

    public static final String EXTRA_EDIT_MED_ID = "edit_med_id";

    private TextView tvHeader;
    private TextInputEditText etMedName, etDosage, etDuration;
    private RadioGroup rgMealTiming;
    private RadioButton rbMealBefore, rbMealAfter, rbMealWith, rbMealAnytime;
    private CheckBox cbMorning, cbAfternoon, cbNight;
    private MaterialButton btnTimeMorning, btnTimeAfternoon, btnTimeNight, btnSave;

    private DatabaseHelper dbHelper;
    private int userId;
    private int editMedId = -1;
    private String editingOriginalName = null;

    private String morningTime = "08:00 AM";
    private String afternoonTime = "02:00 PM";
    private String nightTime = "09:00 PM";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_medicine);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        editMedId = getIntent().getIntExtra(EXTRA_EDIT_MED_ID, -1);

        initViews();
        NavigationHelper.setupBackAndMenu(this);
        setupListeners();

        if (editMedId != -1) {
            loadMedicineForEditing(editMedId);
        } else {
            cbMorning.setChecked(true);
            updateSlotButtonsVisibility();
        }
    }

    private void initViews() {
        tvHeader = findViewById(R.id.tv_add_med_header);
        etMedName = findViewById(R.id.et_med_name);
        etDosage = findViewById(R.id.et_dosage);
        etDuration = findViewById(R.id.et_duration);
        rgMealTiming = findViewById(R.id.rg_meal_timing);
        rbMealBefore = findViewById(R.id.rb_meal_before);
        rbMealAfter = findViewById(R.id.rb_meal_after);
        rbMealWith = findViewById(R.id.rb_meal_with);
        rbMealAnytime = findViewById(R.id.rb_meal_anytime);
        cbMorning = findViewById(R.id.cb_morning);
        cbAfternoon = findViewById(R.id.cb_afternoon);
        cbNight = findViewById(R.id.cb_night);
        btnTimeMorning = findViewById(R.id.btn_time_morning);
        btnTimeAfternoon = findViewById(R.id.btn_time_afternoon);
        btnTimeNight = findViewById(R.id.btn_time_night);
        btnSave = findViewById(R.id.btn_save_medicine);
    }

    private void setupListeners() {
        cbMorning.setOnCheckedChangeListener((b, checked) -> updateSlotButtonsVisibility());
        cbAfternoon.setOnCheckedChangeListener((b, checked) -> updateSlotButtonsVisibility());
        cbNight.setOnCheckedChangeListener((b, checked) -> updateSlotButtonsVisibility());

        btnTimeMorning.setOnClickListener(v -> pickSlotTime("Morning", morningTime, t -> {
            morningTime = t;
            updateSlotButtonsVisibility();
        }));
        btnTimeAfternoon.setOnClickListener(v -> pickSlotTime("Afternoon", afternoonTime, t -> {
            afternoonTime = t;
            updateSlotButtonsVisibility();
        }));
        btnTimeNight.setOnClickListener(v -> pickSlotTime("Night", nightTime, t -> {
            nightTime = t;
            updateSlotButtonsVisibility();
        }));

        btnSave.setOnClickListener(v -> validateAndSave());
    }

    private void loadMedicineForEditing(int medId) {
        DatabaseHelper.MedicineRecord rec = dbHelper.getMedicineRecordById(medId);
        if (rec == null) {
            editMedId = -1;
            return;
        }
        editingOriginalName = rec.medName;
        tvHeader.setText(R.string.edit_medicine_title);
        btnSave.setText(R.string.btn_update_medicine);

        etMedName.setText(rec.medName);
        etDosage.setText(rec.dosage);
        etDuration.setText(String.valueOf(Math.max(1, rec.daysLeft)));

        if ("Before Meal".equalsIgnoreCase(rec.mealTiming)) {
            rbMealBefore.setChecked(true);
        } else if ("With Food".equalsIgnoreCase(rec.mealTiming)) {
            rbMealWith.setChecked(true);
        } else if ("Anytime".equalsIgnoreCase(rec.mealTiming)) {
            rbMealAnytime.setChecked(true);
        } else {
            rbMealAfter.setChecked(true);
        }

        String freq = rec.frequency != null ? rec.frequency.toLowerCase() : "";
        boolean hasMorning = !TextUtils.isEmpty(rec.morningTime) || freq.contains("morning");
        boolean hasAfternoon = !TextUtils.isEmpty(rec.afternoonTime) || freq.contains("afternoon");
        boolean hasNight = !TextUtils.isEmpty(rec.nightTime) || freq.contains("night");

        if (!TextUtils.isEmpty(rec.morningTime)) morningTime = rec.morningTime;
        else if (hasMorning && !TextUtils.isEmpty(rec.timing)) morningTime = rec.timing;

        if (!TextUtils.isEmpty(rec.afternoonTime)) afternoonTime = rec.afternoonTime;
        if (!TextUtils.isEmpty(rec.nightTime)) nightTime = rec.nightTime;

        cbMorning.setChecked(hasMorning);
        cbAfternoon.setChecked(hasAfternoon);
        cbNight.setChecked(hasNight);
        updateSlotButtonsVisibility();
    }

    private void updateSlotButtonsVisibility() {
        btnTimeMorning.setVisibility(cbMorning.isChecked() ? View.VISIBLE : View.GONE);
        btnTimeAfternoon.setVisibility(cbAfternoon.isChecked() ? View.VISIBLE : View.GONE);
        btnTimeNight.setVisibility(cbNight.isChecked() ? View.VISIBLE : View.GONE);

        btnTimeMorning.setText("Morning Alarm: " + morningTime);
        btnTimeAfternoon.setText("Afternoon Alarm: " + afternoonTime);
        btnTimeNight.setText("Night Alarm: " + nightTime);
    }

    private interface OnTimeSelected {
        void onSelected(String formatted12h);
    }

    private void pickSlotTime(String slotLabel, String currentStr, OnTimeSelected callback) {
        int[] hm = AlarmHelper.parseTimingHourMinute(currentStr);
        TimePickerDialog dialog = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> callback.onSelected(AlarmHelper.formatTime12Hour(hourOfDay, minute)),
                hm[0], hm[1], false
        );
        dialog.setTitle("Select " + slotLabel + " Reminder Time");
        dialog.show();
    }

    private void validateAndSave() {
        String medName = getText(etMedName);
        String dosage = getText(etDosage);
        String durationStr = getText(etDuration);

        if (TextUtils.isEmpty(medName)) {
            etMedName.setError("Medicine name is required");
            etMedName.requestFocus();
            return;
        }
        if (TextUtils.isEmpty(dosage)) {
            etDosage.setError("Dosage is required");
            etDosage.requestFocus();
            return;
        }

        List<String> frequencies = new ArrayList<>();
        List<String> timingParts = new ArrayList<>();
        String selMorning = "";
        String selAfternoon = "";
        String selNight = "";

        if (cbMorning.isChecked()) {
            frequencies.add("Morning");
            selMorning = morningTime;
            timingParts.add(morningTime);
        }
        if (cbAfternoon.isChecked()) {
            frequencies.add("Afternoon");
            selAfternoon = afternoonTime;
            timingParts.add(afternoonTime);
        }
        if (cbNight.isChecked()) {
            frequencies.add("Night");
            selNight = nightTime;
            timingParts.add(nightTime);
        }

        if (frequencies.isEmpty()) {
            Toast.makeText(this, "Please select at least one time slot", Toast.LENGTH_SHORT).show();
            return;
        }

        int duration = 7;
        if (!TextUtils.isEmpty(durationStr)) {
            try {
                duration = Integer.parseInt(durationStr);
                if (duration <= 0) {
                    etDuration.setError("Enter a positive number");
                    etDuration.requestFocus();
                    return;
                }
            } catch (NumberFormatException e) {
                etDuration.setError("Enter a valid number");
                etDuration.requestFocus();
                return;
            }
        }

        String mealTiming = getSelectedMealTiming();
        String frequency = TextUtils.join(", ", frequencies);
        String displayTiming = TextUtils.join(" • ", timingParts);

        // Allergy & Duplicate Safety Check
        DatabaseHelper.UserRecord user = dbHelper.getUserRecord(userId);
        String allergies = user != null ? user.allergies : "";
        List<String> activeNames = new ArrayList<>();
        for (DatabaseHelper.MedicineRecord m : dbHelper.getMedicineRecordsByUser(userId)) {
            activeNames.add(m.medName);
        }

        MedicineSafetyChecker.SafetyResult safety = MedicineSafetyChecker.checkSafety(
                medName, allergies, activeNames, editingOriginalName);

        final int finalDuration = duration;
        final String finalMorning = selMorning;
        final String finalAfternoon = selAfternoon;
        final String finalNight = selNight;

        if (safety.hasWarning()) {
            new AlertDialog.Builder(this)
                    .setTitle("Medication Safety Warning")
                    .setMessage(safety.buildWarningMessage(medName))
                    .setPositiveButton("Save Anyway", (d, w) ->
                            persistMedicine(medName, dosage, displayTiming, frequency, finalDuration,
                                    mealTiming, finalMorning, finalAfternoon, finalNight))
                    .setNegativeButton("Cancel", null)
                    .show();
        } else {
            persistMedicine(medName, dosage, displayTiming, frequency, finalDuration,
                    mealTiming, finalMorning, finalAfternoon, finalNight);
        }
    }

    private void persistMedicine(String medName, String dosage, String displayTiming,
                                 String frequency, int duration, String mealTiming,
                                 String morning, String afternoon, String night) {
        int savedId;
        if (editMedId != -1) {
            int rows = dbHelper.updateMedicine(editMedId, medName, dosage, displayTiming, frequency,
                    duration, mealTiming, morning, afternoon, night);
            savedId = rows > 0 ? editMedId : -1;
        } else {
            long id = dbHelper.insertMedicine(userId, medName, dosage, displayTiming, frequency,
                    duration, mealTiming, morning, afternoon, night);
            savedId = (int) id;
        }

        if (savedId != -1) {
            DatabaseHelper.MedicineRecord saved = dbHelper.getMedicineRecordById(savedId);
            if (saved != null) {
                AlarmHelper.scheduleAllAlarmsForMedicine(this, saved);
            }
            SyncManager.getInstance(this).syncCurrentUserAsync();

            String actionVerb = editMedId != -1 ? "updated" : "saved";
            String msg = NetworkUtils.isOnline(this)
                    ? medName + " " + actionVerb + " and syncing to cloud"
                    : medName + " " + actionVerb + " offline (will sync when online)";
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            finish();
        } else {
            Toast.makeText(this, "Failed to save medicine. Please try again.", Toast.LENGTH_SHORT).show();
        }
    }

    private String getSelectedMealTiming() {
        int checkedId = rgMealTiming.getCheckedRadioButtonId();
        if (checkedId == R.id.rb_meal_before) return "Before Meal";
        if (checkedId == R.id.rb_meal_after) return "After Meal";
        if (checkedId == R.id.rb_meal_with) return "With Food";
        return "Anytime";
    }

    private String getText(TextInputEditText editText) {
        return editText.getText() != null ? editText.getText().toString().trim() : "";
    }
}
