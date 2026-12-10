package com.example.meditrack;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.NavigationHelper;
import com.google.android.material.button.MaterialButton;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Doctor Appointment & Follow-Up Manager with 24-hour and 2-hour advance notifications,
 * offline SQLite cache, and two-way MongoDB Atlas sync ("meditrack.appointments").
 */
public class AppointmentsActivity extends AppCompatActivity implements SyncManager.SyncListener {

    private LinearLayout llAppointments;
    private TextView tvNoAppointments;
    private MaterialButton btnAdd;

    private DatabaseHelper dbHelper;
    private int userId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_appointments);
        NavigationHelper.setupBackAndMenu(this);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        if (userId == -1) {
            finish();
            return;
        }

        llAppointments = findViewById(R.id.ll_appointments_list);
        tvNoAppointments = findViewById(R.id.tv_no_appointments);
        btnAdd = findViewById(R.id.btn_add_appointment);

        btnAdd.setOnClickListener(v -> showAddAppointmentDialog());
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
        loadAppointments();
        SyncManager.getInstance(this).syncCurrentUserAsync();
    }

    @Override
    public void onSyncStateChanged(SyncManager.SyncState state, int pendingCount) {
        if (!isFinishing() && !isDestroyed() && state == SyncManager.SyncState.SYNCED) {
            loadAppointments();
        }
    }

    private void showAddAppointmentDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        form.setPadding(pad, dp(12), pad, 0);

        EditText etDoctor = new EditText(this);
        etDoctor.setHint("Doctor's Name (e.g., Dr. Rahman)");
        form.addView(etDoctor);

        EditText etSpecialty = new EditText(this);
        etSpecialty.setHint("Specialty (e.g., Cardiologist)");
        form.addView(etSpecialty);

        EditText etHospital = new EditText(this);
        etHospital.setHint("Hospital / Chamber & Room");
        form.addView(etHospital);

        EditText etNotes = new EditText(this);
        etNotes.setHint("Notes / Questions for Doctor");
        form.addView(etNotes);

        final Calendar selectedCal = Calendar.getInstance();
        selectedCal.add(Calendar.DAY_OF_YEAR, 1);
        selectedCal.set(Calendar.HOUR_OF_DAY, 10);
        selectedCal.set(Calendar.MINUTE, 0);
        selectedCal.set(Calendar.SECOND, 0);

        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault());
        MaterialButton btnPickDateTime = new MaterialButton(this);
        btnPickDateTime.setText(fmt.format(selectedCal.getTime()));
        btnPickDateTime.setOnClickListener(v -> {
            new DatePickerDialog(this, (dpView, y, m, d) -> {
                selectedCal.set(Calendar.YEAR, y);
                selectedCal.set(Calendar.MONTH, m);
                selectedCal.set(Calendar.DAY_OF_MONTH, d);
                new TimePickerDialog(this, (tpView, h, min) -> {
                    selectedCal.set(Calendar.HOUR_OF_DAY, h);
                    selectedCal.set(Calendar.MINUTE, min);
                    btnPickDateTime.setText(fmt.format(selectedCal.getTime()));
                }, selectedCal.get(Calendar.HOUR_OF_DAY), selectedCal.get(Calendar.MINUTE), false).show();
            }, selectedCal.get(Calendar.YEAR), selectedCal.get(Calendar.MONTH), selectedCal.get(Calendar.DAY_OF_MONTH)).show();
        });
        form.addView(btnPickDateTime);

        new AlertDialog.Builder(this)
                .setTitle("Schedule Appointment")
                .setView(form)
                .setPositiveButton("Save", (dialog, which) -> {
                    String doc = etDoctor.getText().toString().trim();
                    String spec = etSpecialty.getText().toString().trim();
                    String hosp = etHospital.getText().toString().trim();
                    String notes = etNotes.getText().toString().trim();

                    if (TextUtils.isEmpty(doc)) {
                        Toast.makeText(this, "Doctor name is required", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    long id = dbHelper.insertAppointment(userId, doc, hosp, spec,
                            selectedCal.getTimeInMillis(), notes);
                    if (id != -1) {
                        for (DatabaseHelper.AppointmentRecord rec : dbHelper.getAppointmentsByUser(userId)) {
                            if (rec.localId == (int) id) {
                                AlarmHelper.scheduleAppointmentReminders(this, rec);
                                break;
                            }
                        }
                        Toast.makeText(this, "Appointment saved and reminders scheduled", Toast.LENGTH_SHORT).show();
                        loadAppointments();
                        SyncManager.getInstance(this).syncCurrentUserAsync();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void loadAppointments() {
        List<DatabaseHelper.AppointmentRecord> list = dbHelper.getAppointmentsByUser(userId);
        llAppointments.removeAllViews();

        if (list.isEmpty()) {
            tvNoAppointments.setVisibility(View.VISIBLE);
            return;
        }
        tvNoAppointments.setVisibility(View.GONE);

        SimpleDateFormat fmt = new SimpleDateFormat("EEE, dd MMM yyyy • hh:mm a", Locale.getDefault());
        for (DatabaseHelper.AppointmentRecord a : list) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.bg_card);
            int pad = dp(16);
            card.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(10);
            card.setLayoutParams(lp);

            boolean completed = "Completed".equalsIgnoreCase(a.status);
            TextView tvDoc = new TextView(this);
            tvDoc.setText(a.doctorName
                    + (!TextUtils.isEmpty(a.specialty) ? " (" + a.specialty + ")" : ""));
            tvDoc.setTextSize(16f);
            tvDoc.setTypeface(null, android.graphics.Typeface.BOLD);
            tvDoc.setTextColor(ContextCompat.getColor(this, R.color.textPrimary));

            TextView tvTime = new TextView(this);
            tvTime.setText(fmt.format(new Date(a.appointmentTime)) + "  •  " + a.status);
            tvTime.setTextSize(13f);
            tvTime.setTextColor(ContextCompat.getColor(this,
                    completed ? R.color.colorSuccess : R.color.colorPrimary));

            card.addView(tvDoc);
            card.addView(tvTime);

            if (!TextUtils.isEmpty(a.hospital)) {
                TextView tvHosp = new TextView(this);
                tvHosp.setText("Hospital: " + a.hospital);
                tvHosp.setTextSize(13f);
                tvHosp.setTextColor(ContextCompat.getColor(this, R.color.textSecondary));
                card.addView(tvHosp);
            }
            if (!TextUtils.isEmpty(a.notes)) {
                TextView tvNotes = new TextView(this);
                tvNotes.setText("Notes: " + a.notes);
                tvNotes.setTextSize(12f);
                tvNotes.setTextColor(ContextCompat.getColor(this, R.color.textSecondary));
                card.addView(tvNotes);
            }

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setPadding(0, dp(10), 0, 0);

            TextView btnToggle = new TextView(this);
            btnToggle.setText(completed ? "Mark Upcoming" : "Mark Completed");
            btnToggle.setTextSize(13f);
            btnToggle.setTextColor(ContextCompat.getColor(this, R.color.colorPrimary));
            btnToggle.setPadding(0, 0, dp(20), 0);
            btnToggle.setOnClickListener(v -> {
                String nextStatus = completed ? "Upcoming" : "Completed";
                dbHelper.updateAppointmentStatus(a.localId, nextStatus);
                if ("Completed".equals(nextStatus)) {
                    AlarmHelper.cancelAppointmentReminders(this, a.localId);
                }
                loadAppointments();
                SyncManager.getInstance(this).syncCurrentUserAsync();
            });

            TextView btnDel = new TextView(this);
            btnDel.setText("Delete");
            btnDel.setTextSize(13f);
            btnDel.setTextColor(ContextCompat.getColor(this, R.color.colorDanger));
            btnDel.setOnClickListener(v -> {
                dbHelper.deleteAppointment(a.localId);
                AlarmHelper.cancelAppointmentReminders(this, a.localId);
                loadAppointments();
                SyncManager.getInstance(this).syncCurrentUserAsync();
            });

            actions.addView(btnToggle);
            actions.addView(btnDel);
            card.addView(actions);
            llAppointments.addView(card);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
