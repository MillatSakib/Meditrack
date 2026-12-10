package com.example.meditrack;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.NavigationHelper;
import com.example.meditrack.util.VitalClassifier;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Health Vitals Tracker (Blood Pressure, Blood Sugar, Heart Rate, Temperature, Weight)
 * with trend chart, clinical status badges, offline SQLite cache, and MongoDB Atlas sync.
 */
public class VitalsActivity extends AppCompatActivity implements SyncManager.SyncListener {

    private Spinner spVitalType;
    private TextInputLayout tilPrimary, tilSecondary;
    private TextInputEditText etPrimary, etSecondary, etNotes;
    private MaterialButton btnLogVital;
    private TextView tvChartTitle, tvNoVitals;
    private VitalTrendChartView trendChart;
    private LinearLayout llVitalsList;

    private DatabaseHelper dbHelper;
    private int userId;
    private String selectedType = VitalClassifier.TYPE_BP;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_vitals);
        NavigationHelper.setupBackAndMenu(this);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        if (userId == -1) {
            finish();
            return;
        }

        spVitalType = findViewById(R.id.sp_vital_type);
        tilPrimary = findViewById(R.id.til_vital_primary);
        tilSecondary = findViewById(R.id.til_vital_secondary);
        etPrimary = findViewById(R.id.et_vital_primary);
        etSecondary = findViewById(R.id.et_vital_secondary);
        etNotes = findViewById(R.id.et_vital_notes);
        btnLogVital = findViewById(R.id.btn_log_vital);
        tvChartTitle = findViewById(R.id.tv_vital_chart_title);
        tvNoVitals = findViewById(R.id.tv_no_vitals);
        trendChart = findViewById(R.id.vital_trend_chart);
        llVitalsList = findViewById(R.id.ll_vitals_list);

        ArrayAdapter<String> spinnerAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, VitalClassifier.ALL_TYPES);
        spVitalType.setAdapter(spinnerAdapter);
        spVitalType.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                selectedType = VitalClassifier.ALL_TYPES[position];
                updateInputsForType();
                loadVitals();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        btnLogVital.setOnClickListener(v -> saveVital());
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
    protected void onResume() {
        super.onResume();
        loadVitals();
        SyncManager.getInstance(this).syncCurrentUserAsync();
    }

    @Override
    public void onSyncStateChanged(SyncManager.SyncState state, int pendingCount) {
        if (!isFinishing() && !isDestroyed() && state == SyncManager.SyncState.SYNCED) {
            loadVitals();
        }
    }

    private void updateInputsForType() {
        String unit = VitalClassifier.defaultUnit(selectedType);
        if (VitalClassifier.TYPE_BP.equals(selectedType)) {
            tilPrimary.setHint("Systolic (" + unit + ")");
            tilSecondary.setVisibility(View.VISIBLE);
        } else {
            tilPrimary.setHint(selectedType + " (" + unit + ")");
            tilSecondary.setVisibility(View.GONE);
            etSecondary.setText("");
        }
        tvChartTitle.setText(selectedType + " Trend (" + unit + ")");
    }

    private void saveVital() {
        String pStr = etPrimary.getText() != null ? etPrimary.getText().toString().trim() : "";
        String sStr = etSecondary.getText() != null ? etSecondary.getText().toString().trim() : "";
        String notes = etNotes.getText() != null ? etNotes.getText().toString().trim() : "";

        if (TextUtils.isEmpty(pStr)) {
            etPrimary.setError("Enter a value");
            etPrimary.requestFocus();
            return;
        }

        double primaryVal;
        double secondaryVal = 0.0;
        try {
            primaryVal = Double.parseDouble(pStr);
            if (VitalClassifier.TYPE_BP.equals(selectedType)) {
                if (TextUtils.isEmpty(sStr)) {
                    etSecondary.setError("Enter diastolic");
                    etSecondary.requestFocus();
                    return;
                }
                secondaryVal = Double.parseDouble(sStr);
            }
        } catch (NumberFormatException e) {
            etPrimary.setError("Invalid number");
            return;
        }

        String unit = VitalClassifier.defaultUnit(selectedType);
        String status = VitalClassifier.classify(selectedType, primaryVal, secondaryVal);

        long id = dbHelper.insertVital(userId, selectedType, primaryVal, secondaryVal, unit, status, notes);
        if (id != -1) {
            etPrimary.setText("");
            etSecondary.setText("");
            etNotes.setText("");
            Toast.makeText(this, selectedType + " logged (" + status + ")", Toast.LENGTH_SHORT).show();
            loadVitals();
            SyncManager.getInstance(this).syncCurrentUserAsync();
        }
    }

    private void loadVitals() {
        List<DatabaseHelper.VitalRecord> typedList = dbHelper.getVitalsByUser(userId, selectedType);
        trendChart.setVitalHistory(typedList, VitalClassifier.TYPE_BP.equals(selectedType));

        List<DatabaseHelper.VitalRecord> allVitals = dbHelper.getVitalsByUser(userId, null);
        llVitalsList.removeAllViews();

        if (allVitals.isEmpty()) {
            tvNoVitals.setVisibility(View.VISIBLE);
            return;
        }
        tvNoVitals.setVisibility(View.GONE);

        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault());
        for (DatabaseHelper.VitalRecord v : allVitals) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.bg_card);
            int pad = dp(14);
            card.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            card.setLayoutParams(lp);

            String valueText = VitalClassifier.TYPE_BP.equalsIgnoreCase(v.vitalType)
                    ? String.format(Locale.US, "%.0f/%.0f %s", v.valuePrimary, v.valueSecondary, v.unit)
                    : String.format(Locale.US, "%.1f %s", v.valuePrimary, v.unit);

            TextView tvTitle = new TextView(this);
            tvTitle.setText(v.vitalType + ": " + valueText + "  •  " + v.statusLabel);
            tvTitle.setTextSize(15f);
            tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
            int statusColor = VitalClassifier.isAlertStatus(v.statusLabel)
                    ? R.color.colorDanger
                    : ("Elevated".equalsIgnoreCase(v.statusLabel) ? R.color.colorWarning : R.color.colorPrimary);
            tvTitle.setTextColor(ContextCompat.getColor(this, statusColor));

            String meta = fmt.format(new Date(v.recordedAt));
            if (!TextUtils.isEmpty(v.notes)) meta += "  •  " + v.notes;
            TextView tvMeta = new TextView(this);
            tvMeta.setText(meta);
            tvMeta.setTextSize(12f);
            tvMeta.setTextColor(ContextCompat.getColor(this, R.color.textSecondary));

            TextView tvDelete = new TextView(this);
            tvDelete.setText("Delete");
            tvDelete.setTextSize(12f);
            tvDelete.setPadding(0, dp(6), 0, 0);
            tvDelete.setTextColor(ContextCompat.getColor(this, R.color.colorDanger));
            tvDelete.setOnClickListener(view -> {
                dbHelper.deleteVital(v.localId);
                loadVitals();
                SyncManager.getInstance(this).syncCurrentUserAsync();
            });

            card.addView(tvTitle);
            card.addView(tvMeta);
            card.addView(tvDelete);
            llVitalsList.addView(card);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
