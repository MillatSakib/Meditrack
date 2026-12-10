package com.example.meditrack;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.AdherenceStatsCalculator;
import com.example.meditrack.util.NavigationHelper;
import com.example.meditrack.util.PdfReportGenerator;
import com.google.android.material.button.MaterialButton;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Displays 7-day adherence chart, consecutive daily streak, 30-day summary,
 * recent dose log events, and 1-tap Doctor PDF Report export.
 */
public class AdherenceHistoryActivity extends AppCompatActivity implements SyncManager.SyncListener {

    private TextView tvStreak, tv30dPercent, tv30dCounts, tvNoLogs;
    private WeeklyAdherenceChartView weeklyChart;
    private LinearLayout llLogsContainer;
    private MaterialButton btnExportPdf;

    private DatabaseHelper dbHelper;
    private int userId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_adherence_history);
        NavigationHelper.setupBackAndMenu(this);

        dbHelper = DatabaseHelper.getInstance(this);
        SharedPreferences prefs = getSharedPreferences(SyncManager.PREFS_NAME, MODE_PRIVATE);
        userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        if (userId == -1) {
            finish();
            return;
        }

        tvStreak = findViewById(R.id.tv_streak_count);
        tv30dPercent = findViewById(R.id.tv_30d_percent);
        tv30dCounts = findViewById(R.id.tv_30d_counts);
        tvNoLogs = findViewById(R.id.tv_no_logs);
        weeklyChart = findViewById(R.id.weekly_adherence_chart);
        llLogsContainer = findViewById(R.id.ll_dose_logs_container);
        btnExportPdf = findViewById(R.id.btn_export_pdf);

        btnExportPdf.setOnClickListener(v -> exportAndSharePdf());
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
        loadStatsAndLogs();
        SyncManager.getInstance(this).syncCurrentUserAsync();
    }

    @Override
    public void onSyncStateChanged(SyncManager.SyncState state, int pendingCount) {
        if (!isFinishing() && !isDestroyed() && state == SyncManager.SyncState.SYNCED) {
            loadStatsAndLogs();
        }
    }

    private void loadStatsAndLogs() {
        List<DatabaseHelper.DoseLogRecord> logs = dbHelper.getDoseLogsLastNDays(userId, 30);
        int activeMedCount = dbHelper.getTotalMedicineCount(userId);

        AdherenceStatsCalculator.AdherenceStats stats =
                AdherenceStatsCalculator.compute(logs, activeMedCount);

        tvStreak.setText(stats.streakDays + (stats.streakDays == 1 ? " Day" : " Days"));
        tv30dPercent.setText(stats.adherencePercent30d + "%");
        tv30dCounts.setText(stats.totalTaken30d + " taken • " + stats.totalMissed30d + " missed");
        weeklyChart.setWeeklyData(stats.last7DayLabels, stats.last7DayPercents);

        llLogsContainer.removeAllViews();
        if (logs.isEmpty()) {
            tvNoLogs.setVisibility(View.VISIBLE);
            return;
        }
        tvNoLogs.setVisibility(View.GONE);

        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault());
        int limit = Math.min(30, logs.size());
        for (int i = 0; i < limit; i++) {
            DatabaseHelper.DoseLogRecord log = logs.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.bg_card);
            int pad = dp(14);
            card.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            card.setLayoutParams(lp);

            boolean taken = "Taken".equalsIgnoreCase(log.status);
            TextView tvTitle = new TextView(this);
            tvTitle.setText((taken ? "Taken: " : "Missed: ") + log.medName
                    + (log.dosage != null && !log.dosage.isEmpty() ? " (" + log.dosage + ")" : ""));
            tvTitle.setTextSize(15f);
            tvTitle.setTextColor(ContextCompat.getColor(this, R.color.textPrimary));
            tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);

            TextView tvMeta = new TextView(this);
            tvMeta.setText(log.status + " • " + log.slot + " • " + fmt.format(new Date(log.loggedAt)));
            tvMeta.setTextSize(12f);
            tvMeta.setTextColor(ContextCompat.getColor(this,
                    taken ? R.color.colorPrimary : R.color.colorDanger));

            card.addView(tvTitle);
            card.addView(tvMeta);
            llLogsContainer.addView(card);
        }
    }

    private void exportAndSharePdf() {
        try {
            File pdfFile = PdfReportGenerator.generatePatientReport(this, userId);
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", pdfFile);

            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("application/pdf");
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.putExtra(Intent.EXTRA_SUBJECT, "MediTrack Patient Health Report");
            share.putExtra(Intent.EXTRA_TEXT, "Attached is my MediTrack medication adherence and health vitals report.");
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

            startActivity(Intent.createChooser(share, "Share Health Report PDF"));
        } catch (Exception e) {
            Toast.makeText(this, "Failed to generate PDF: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
