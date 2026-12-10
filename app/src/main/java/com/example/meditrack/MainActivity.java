package com.example.meditrack;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.example.meditrack.cloud.NetworkUtils;
import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.AppPreferencesHelper;
import com.example.meditrack.util.BiometricLockHelper;
import com.example.meditrack.util.NavigationHelper;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.chip.ChipGroup;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Main Dashboard activity - shows today's adherence donut chart, daily water intake tracker,
 * 8 quick actions (Add Medicine, Prescriptions, Vitals, Appointments, History/PDF, Pharmacy,
 * Emergency SOS & Medical ID, AI Health Agent), searchable/filterable medication checklist,
 * biometric app lock guard, and live MongoDB Atlas cloud sync status.
 */
public class MainActivity extends AppCompatActivity
        implements MedicineAdapter.OnMedicineClickListener, SyncManager.SyncListener {

    private TextView tvGreeting, tvNoMeds, tvSyncStatus, tvOfflineBanner, tvWaterCount;
    private ProgressBar pbWaterProgress;
    private AdherenceChartView adherenceChart;
    private ListView lvMedicines;
    private EditText etMedSearch;
    private ChipGroup chipGroupFilter;
    private BottomNavigationView bottomNav;
    private MedicineAdapter medicineAdapter;

    private DatabaseHelper dbHelper;
    private int userId;
    private String userCloudId;
    private String userName;

    private String currentFilter = "ALL";
    private String currentSearch = "";
    private boolean biometricPromptInFlight = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        dbHelper = DatabaseHelper.getInstance(this);

        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        userCloudId = prefs.getString(SyncManager.KEY_USER_CLOUD_ID, null);
        userName = prefs.getString(SyncManager.KEY_USER_NAME, "User");

        if (userId == -1 || TextUtils.isEmpty(userCloudId)) {
            prefs.edit().clear().apply();
            startActivity(new Intent(this, LoginActivity.class));
            finish();
            return;
        }

        initViews();
        NavigationHelper.setupBackAndMenu(this);
        setupClickListeners();
        checkPermissions();
    }

    private void checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }
        AutoStartHelper.checkAndPromptAutoStart(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            android.os.PowerManager pm = (android.os.PowerManager)
                    getSystemService(android.content.Context.POWER_SERVICE);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                try {
                    Intent intent = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    intent.setData(android.net.Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                } catch (Exception ignored) {
                }
            }
        }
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

        // Enforce optional Biometric / Device Lock on cold start
        if (AppPreferencesHelper.isBiometricLockEnabled(this)
                && !BiometricLockHelper.isSessionUnlocked()
                && !biometricPromptInFlight) {
            biometricPromptInFlight = true;
            BiometricLockHelper.promptUnlock(this, new BiometricLockHelper.UnlockCallback() {
                @Override
                public void onUnlocked() {
                    biometricPromptInFlight = false;
                }

                @Override
                public void onFailedOrCancelled() {
                    biometricPromptInFlight = false;
                    finish();
                }
            });
        }

        // Automatically reset yesterday's "Taken" medicines to "Pending" on a new calendar day
        dbHelper.performDailyResetIfNeeded(userId);
        AlarmHelper.scheduleDailyResetAlarm(this);

        refreshGreeting();
        clearBottomNavSelection();
        loadWaterTracker();
        loadDashboardData();
        SyncManager.getInstance(this).syncCurrentUserAsync();
    }

    private void refreshGreeting() {
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userName = prefs.getString(SyncManager.KEY_USER_NAME, "User");
        if (tvGreeting != null) {
            tvGreeting.setText(String.format(getString(R.string.dashboard_greeting), userName));
        }
    }

    private void initViews() {
        tvGreeting = findViewById(R.id.tv_greeting);
        tvNoMeds = findViewById(R.id.tv_no_meds);
        tvSyncStatus = findViewById(R.id.tv_sync_status);
        tvOfflineBanner = findViewById(R.id.tv_offline_banner);
        tvWaterCount = findViewById(R.id.tv_water_count);
        pbWaterProgress = findViewById(R.id.pb_water_progress);
        adherenceChart = findViewById(R.id.adherence_chart);
        lvMedicines = findViewById(R.id.lv_medicines);
        etMedSearch = findViewById(R.id.et_med_search);
        chipGroupFilter = findViewById(R.id.chip_group_med_filter);
        bottomNav = findViewById(R.id.bottom_navigation);

        tvGreeting.setText(String.format(getString(R.string.dashboard_greeting), userName));
    }

    private void setupClickListeners() {
        findViewById(R.id.btn_add_medicine).setOnClickListener(v ->
                startActivity(new Intent(this, AddMedicineActivity.class)));

        findViewById(R.id.btn_prescriptions).setOnClickListener(v ->
                startActivity(new Intent(this, PrescriptionListActivity.class)));

        findViewById(R.id.btn_vitals).setOnClickListener(v ->
                startActivity(new Intent(this, VitalsActivity.class)));

        findViewById(R.id.btn_appointments).setOnClickListener(v ->
                startActivity(new Intent(this, AppointmentsActivity.class)));

        findViewById(R.id.btn_history).setOnClickListener(v ->
                startActivity(new Intent(this, AdherenceHistoryActivity.class)));

        findViewById(R.id.card_adherence).setOnClickListener(v ->
                startActivity(new Intent(this, AdherenceHistoryActivity.class)));

        findViewById(R.id.btn_pharmacy).setOnClickListener(v ->
                startActivity(new Intent(this, NearbyPharmacyActivity.class)));

        findViewById(R.id.btn_emergency).setOnClickListener(v ->
                startActivity(new Intent(this, EmergencyContactActivity.class)));

        findViewById(R.id.btn_ai_assistant).setOnClickListener(v ->
                startActivity(new Intent(this, AiHealthAgentActivity.class)));

        if (bottomNav != null) {
            bottomNav.setOnItemSelectedListener(item -> navigateFromBottomNav(item.getItemId()));
            bottomNav.setOnItemReselectedListener(item -> navigateFromBottomNav(item.getItemId()));
        }

        // Daily Water Tracker controls
        findViewById(R.id.btn_water_plus).setOnClickListener(v -> adjustWater(1));
        findViewById(R.id.btn_water_minus).setOnClickListener(v -> adjustWater(-1));

        // Tap sync badge to trigger immediate cloud sync
        if (tvSyncStatus != null) {
            tvSyncStatus.setOnClickListener(v -> {
                if (NetworkUtils.isOnline(this)) {
                    SyncManager.getInstance(this).syncCurrentUserAsync();
                } else {
                    Toast.makeText(this, "Offline mode: changes will sync automatically when online.",
                            Toast.LENGTH_SHORT).show();
                }
            });
        }

        // Medicine search & filter chips
        etMedSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                currentSearch = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                loadDashboardData();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        chipGroupFilter.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds == null || checkedIds.isEmpty()) {
                currentFilter = "ALL";
            } else {
                int id = checkedIds.get(0);
                if (id == R.id.chip_filter_pending) currentFilter = "PENDING";
                else if (id == R.id.chip_filter_taken) currentFilter = "TAKEN";
                else if (id == R.id.chip_filter_morning) currentFilter = "MORNING";
                else if (id == R.id.chip_filter_afternoon) currentFilter = "AFTERNOON";
                else if (id == R.id.chip_filter_night) currentFilter = "NIGHT";
                else currentFilter = "ALL";
            }
            loadDashboardData();
        });
    }

    private boolean navigateFromBottomNav(int id) {
        if (id == R.id.bnav_rx) {
            startActivity(new Intent(this, PrescriptionListActivity.class));
            return true;
        } else if (id == R.id.bnav_ai) {
            startActivity(new Intent(this, AiHealthAgentActivity.class));
            return true;
        } else if (id == R.id.bnav_vitals) {
            startActivity(new Intent(this, VitalsActivity.class));
            return true;
        } else if (id == R.id.bnav_visits) {
            startActivity(new Intent(this, AppointmentsActivity.class));
            return true;
        } else if (id == R.id.bnav_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return false;
    }

    /** Clears active check state so all bottom quick-launch tabs remain evenly clickable. */
    private void clearBottomNavSelection() {
        if (bottomNav == null) return;
        android.view.Menu menu = bottomNav.getMenu();
        menu.setGroupCheckable(0, true, false);
        for (int i = 0; i < menu.size(); i++) {
            menu.getItem(i).setChecked(false);
        }
        menu.setGroupCheckable(0, true, true);
    }

    private void loadWaterTracker() {
        DatabaseHelper.WaterLogRecord water = dbHelper.getTodayWaterLog(userId);
        pbWaterProgress.setMax(water.goal);
        pbWaterProgress.setProgress(Math.min(water.glasses, water.goal));
        tvWaterCount.setText(water.glasses + " / " + water.goal + " glasses");
    }

    private void adjustWater(int delta) {
        DatabaseHelper.WaterLogRecord current = dbHelper.getTodayWaterLog(userId);
        int next = Math.max(0, current.glasses + delta);
        DatabaseHelper.WaterLogRecord saved = dbHelper.saveTodayWaterLog(userId, next, current.goal);
        loadWaterTracker();
        if (delta > 0 && saved.glasses == saved.goal) {
            Toast.makeText(this, "Daily hydration goal reached", Toast.LENGTH_SHORT).show();
        }
        SyncManager.getInstance(this).syncCurrentUserAsync();
    }

    @Override
    public void onSyncStateChanged(SyncManager.SyncState state, int pendingCount) {
        if (isFinishing() || isDestroyed()) return;

        if (tvSyncStatus != null) {
            switch (state) {
                case SYNCING:
                    tvSyncStatus.setText(R.string.sync_status_syncing);
                    tvSyncStatus.setBackgroundTintList(null);
                    if (tvOfflineBanner != null) tvOfflineBanner.setVisibility(View.GONE);
                    break;
                case SYNCED:
                    tvSyncStatus.setText(R.string.sync_status_synced);
                    tvSyncStatus.setBackgroundTintList(null);
                    if (tvOfflineBanner != null) tvOfflineBanner.setVisibility(View.GONE);
                    break;
                case OFFLINE:
                    tvSyncStatus.setText(pendingCount > 0
                            ? getString(R.string.sync_status_offline_pending, pendingCount)
                            : getString(R.string.sync_status_offline));
                    tvSyncStatus.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                            ContextCompat.getColor(this, R.color.colorWarning)));
                    if (tvOfflineBanner != null) {
                        tvOfflineBanner.setVisibility(View.VISIBLE);
                        tvOfflineBanner.setText(pendingCount > 0
                                ? getString(R.string.offline_banner_pending_msg, pendingCount)
                                : getString(R.string.offline_banner_msg));
                    }
                    break;
                case ERROR:
                    tvSyncStatus.setText(pendingCount > 0
                            ? "Sync Pending (" + pendingCount + ") • Retry"
                            : getString(R.string.sync_status_error));
                    tvSyncStatus.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                            ContextCompat.getColor(this, R.color.colorDanger)));
                    if (tvOfflineBanner != null) {
                        tvOfflineBanner.setVisibility(View.VISIBLE);
                        tvOfflineBanner.setText(getString(R.string.sync_status_error));
                    }
                    break;
            }
        }

        if (state == SyncManager.SyncState.SYNCED) {
            refreshGreeting();
            loadWaterTracker();
            loadDashboardData();
        }
    }

    private void loadDashboardData() {
        List<String[]> allMeds = dbHelper.getMedicineListByUser(userId);
        List<String[]> filtered = applyMedicineFilters(allMeds);

        if (filtered.isEmpty()) {
            tvNoMeds.setVisibility(View.VISIBLE);
            lvMedicines.setVisibility(View.GONE);
        } else {
            tvNoMeds.setVisibility(View.GONE);
            lvMedicines.setVisibility(View.VISIBLE);

            if (medicineAdapter == null) {
                medicineAdapter = new MedicineAdapter(this, filtered);
                medicineAdapter.setOnMedicineClickListener(this);
                lvMedicines.setAdapter(medicineAdapter);
            } else {
                medicineAdapter.updateData(filtered);
            }
            setListViewHeightBasedOnChildren(lvMedicines);
        }

        int total = dbHelper.getTotalMedicineCount(userId);
        int taken = dbHelper.getTakenMedicineCount(userId);
        adherenceChart.setAdherenceData(taken, total);
    }

    private List<String[]> applyMedicineFilters(List<String[]> all) {
        List<String[]> out = new ArrayList<>();
        for (String[] med : all) {
            String name = med[1] != null ? med[1].toLowerCase(Locale.US) : "";
            String dosage = med[2] != null ? med[2].toLowerCase(Locale.US) : "";
            String freq = med[4] != null ? med[4].toLowerCase(Locale.US) : "";
            String status = med[6] != null ? med[6] : "";

            if (!currentSearch.isEmpty() && !name.contains(currentSearch) && !dosage.contains(currentSearch)) {
                continue;
            }
            if ("PENDING".equals(currentFilter) && !"Pending".equalsIgnoreCase(status)) continue;
            if ("TAKEN".equals(currentFilter) && !"Taken".equalsIgnoreCase(status)) continue;
            if ("MORNING".equals(currentFilter) && !freq.contains("morning")) continue;
            if ("AFTERNOON".equals(currentFilter) && !freq.contains("afternoon")) continue;
            if ("NIGHT".equals(currentFilter) && !freq.contains("night")) continue;

            out.add(med);
        }
        return out;
    }

    @Override
    public void onMedicineClick(int medId, String medName, String currentStatus) {
        if ("Taken".equalsIgnoreCase(currentStatus)) {
            dbHelper.updateMedicineStatus(medId, "Pending");
            Toast.makeText(this, medName + " marked as Pending", Toast.LENGTH_SHORT).show();
        } else {
            DatabaseHelper.MedicineRecord updated = dbHelper.markMedicineTaken(medId, "Daily");
            AlarmHelper.cancelMissedDoseCheck(this, medId);
            String msg = medName + " marked as Taken";
            if (updated != null && updated.daysLeft > 0 && updated.daysLeft <= 2) {
                msg += " (Refill soon: " + updated.daysLeft + "d left)";
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }

        loadDashboardData();
        SyncManager.getInstance(this).syncCurrentUserAsync();
    }

    @Override
    public void onMedicineEdit(int medId) {
        Intent intent = new Intent(this, AddMedicineActivity.class);
        intent.putExtra(AddMedicineActivity.EXTRA_EDIT_MED_ID, medId);
        startActivity(intent);
    }

    @Override
    public void onMedicineDelete(int medId, String medName) {
        int rows = dbHelper.deleteMedicine(medId);
        if (rows > 0) {
            AlarmHelper.cancelAllAlarmsForMedicine(this, medId);
            Toast.makeText(this, medName + " deleted", Toast.LENGTH_SHORT).show();
            loadDashboardData();
            SyncManager.getInstance(this).syncCurrentUserAsync();
        }
    }

    private void setListViewHeightBasedOnChildren(ListView listView) {
        if (listView.getAdapter() == null) return;

        int totalHeight = 0;
        int listWidth = listView.getWidth();
        if (listWidth == 0) {
            listWidth = getResources().getDisplayMetrics().widthPixels;
        }
        int desiredWidth = View.MeasureSpec.makeMeasureSpec(listWidth, View.MeasureSpec.AT_MOST);

        for (int i = 0; i < listView.getAdapter().getCount(); i++) {
            View listItem = listView.getAdapter().getView(i, null, listView);
            listItem.measure(desiredWidth, View.MeasureSpec.UNSPECIFIED);
            totalHeight += listItem.getMeasuredHeight();
        }

        android.view.ViewGroup.LayoutParams params = listView.getLayoutParams();
        params.height = totalHeight +
                (listView.getDividerHeight() * Math.max(0, listView.getAdapter().getCount() - 1));
        listView.setLayoutParams(params);
        listView.requestLayout();
    }
}
