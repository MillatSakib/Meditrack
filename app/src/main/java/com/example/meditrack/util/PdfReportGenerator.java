package com.example.meditrack.util;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;

import com.example.meditrack.DatabaseHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Generates a formatted multi-section PDF Health & Adherence Report for doctors
 * using Android's built-in PdfDocument API (zero external dependencies).
 */
public final class PdfReportGenerator {

    private static final int PAGE_WIDTH = 595;
    private static final int PAGE_HEIGHT = 842;
    private static final int MARGIN = 40;

    private PdfReportGenerator() {
    }

    public static File generatePatientReport(Context context, int userId) throws IOException {
        DatabaseHelper db = DatabaseHelper.getInstance(context);
        DatabaseHelper.UserRecord user = db.getUserRecord(userId);
        List<DatabaseHelper.MedicineRecord> medicines = db.getMedicineRecordsByUser(userId);
        List<DatabaseHelper.DoseLogRecord> logs = db.getDoseLogsLastNDays(userId, 30);
        List<DatabaseHelper.VitalRecord> vitals = db.getVitalsByUser(userId, null);
        List<String[]> prescriptions = db.getPrescriptionListByUser(userId);
        AdherenceStatsCalculator.AdherenceStats stats =
                AdherenceStatsCalculator.compute(logs, medicines.size());

        PdfDocument pdf = new PdfDocument();
        Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(Color.WHITE);
        titlePaint.setTextSize(20f);
        titlePaint.setFakeBoldText(true);

        Paint subtitlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        subtitlePaint.setColor(Color.rgb(224, 242, 254));
        subtitlePaint.setTextSize(11f);

        Paint sectionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        sectionPaint.setColor(Color.rgb(2, 132, 199));
        sectionPaint.setTextSize(14f);
        sectionPaint.setFakeBoldText(true);

        Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bodyPaint.setColor(Color.rgb(51, 65, 85));
        bodyPaint.setTextSize(11f);

        Paint boldBodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boldBodyPaint.setColor(Color.rgb(15, 23, 42));
        boldBodyPaint.setTextSize(11f);
        boldBodyPaint.setFakeBoldText(true);

        Paint bannerPaint = new Paint();
        bannerPaint.setColor(Color.rgb(2, 132, 199));

        Paint dividerPaint = new Paint();
        dividerPaint.setColor(Color.rgb(226, 232, 240));
        dividerPaint.setStrokeWidth(1f);

        int pageNumber = 1;
        PdfDocument.Page page = pdf.startPage(new PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create());
        Canvas canvas = page.getCanvas();

        // Top Header Banner
        canvas.drawRect(0, 0, PAGE_WIDTH, 82, bannerPaint);
        canvas.drawText("MediTrack — Patient Health & Adherence Report", MARGIN, 38, titlePaint);
        String generatedDate = new SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(new Date());
        canvas.drawText("Generated on: " + generatedDate + "  •  Cloud Synced (MongoDB Atlas)", MARGIN, 60, subtitlePaint);

        int y = 108;

        // Section 1: Patient & Emergency Medical ID
        canvas.drawText("1. Patient & Medical ID", MARGIN, y, sectionPaint);
        y += 18;
        if (user != null) {
            canvas.drawText("Patient Name: " + safe(user.name) + "    |    Email: " + safe(user.email), MARGIN, y, boldBodyPaint);
            y += 16;
            canvas.drawText("Blood Group: " + orNotSet(user.bloodGroup)
                    + "    |    Emergency Contact: " + orNotSet(user.emergencyContact), MARGIN, y, bodyPaint);
            y += 16;
            canvas.drawText("Drug Allergies: " + orNotSet(user.allergies), MARGIN, y, bodyPaint);
            y += 16;
            canvas.drawText("Chronic Conditions: " + orNotSet(user.chronicConditions), MARGIN, y, bodyPaint);
            y += 18;
        }
        canvas.drawLine(MARGIN, y, PAGE_WIDTH - MARGIN, y, dividerPaint);
        y += 22;

        // Section 2: 30-Day Adherence Overview
        canvas.drawText("2. Medication Adherence Summary (Last 30 Days)", MARGIN, y, sectionPaint);
        y += 18;
        canvas.drawText("Overall Adherence: " + stats.adherencePercent30d + "%    |    "
                + "Current Streak: " + stats.streakDays + " day(s)    |    "
                + "Taken: " + stats.totalTaken30d + "    |    Missed: " + stats.totalMissed30d, MARGIN, y, boldBodyPaint);
        y += 20;
        canvas.drawLine(MARGIN, y, PAGE_WIDTH - MARGIN, y, dividerPaint);
        y += 22;

        // Section 3: Active Medications
        canvas.drawText("3. Active Medication Schedule (" + medicines.size() + ")", MARGIN, y, sectionPaint);
        y += 18;
        if (medicines.isEmpty()) {
            canvas.drawText("No active medications recorded.", MARGIN, y, bodyPaint);
            y += 16;
        } else {
            for (DatabaseHelper.MedicineRecord med : medicines) {
                if (y > PAGE_HEIGHT - 70) {
                    pdf.finishPage(page);
                    pageNumber++;
                    page = pdf.startPage(new PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create());
                    canvas = page.getCanvas();
                    y = 50;
                }
                String line1 = "• " + safe(med.medName) + " (" + safe(med.dosage) + ") — "
                        + safe(med.frequency) + " [" + safe(med.mealTiming) + "]";
                String line2 = "   Times: " + safe(med.timing) + "  |  Days Left: " + med.daysLeft
                        + "  |  Today: " + safe(med.status);
                canvas.drawText(truncate(line1, 88), MARGIN, y, boldBodyPaint);
                y += 14;
                canvas.drawText(truncate(line2, 92), MARGIN, y, bodyPaint);
                y += 18;
            }
        }
        canvas.drawLine(MARGIN, y, PAGE_WIDTH - MARGIN, y, dividerPaint);
        y += 22;

        // Section 4: Recent Health Vitals
        if (y > PAGE_HEIGHT - 120) {
            pdf.finishPage(page);
            pageNumber++;
            page = pdf.startPage(new PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create());
            canvas = page.getCanvas();
            y = 50;
        }
        canvas.drawText("4. Recent Health Vitals", MARGIN, y, sectionPaint);
        y += 18;
        SimpleDateFormat vitalFmt = new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault());
        if (vitals.isEmpty()) {
            canvas.drawText("No health vitals logged.", MARGIN, y, bodyPaint);
            y += 16;
        } else {
            int maxVitals = Math.min(8, vitals.size());
            for (int i = 0; i < maxVitals; i++) {
                if (y > PAGE_HEIGHT - 60) {
                    pdf.finishPage(page);
                    pageNumber++;
                    page = pdf.startPage(new PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create());
                    canvas = page.getCanvas();
                    y = 50;
                }
                DatabaseHelper.VitalRecord v = vitals.get(i);
                String valStr = "BP".equalsIgnoreCase(v.vitalType)
                        ? String.format(Locale.US, "%.0f/%.0f %s", v.valuePrimary, v.valueSecondary, safe(v.unit))
                        : String.format(Locale.US, "%.1f %s", v.valuePrimary, safe(v.unit));
                String line = "• " + v.vitalType + ": " + valStr + " (" + safe(v.statusLabel) + ")  —  "
                        + vitalFmt.format(new Date(v.recordedAt));
                canvas.drawText(truncate(line, 90), MARGIN, y, bodyPaint);
                y += 16;
            }
        }
        canvas.drawLine(MARGIN, y, PAGE_WIDTH - MARGIN, y, dividerPaint);
        y += 22;

        // Section 5: Recent Prescriptions
        if (y > PAGE_HEIGHT - 100) {
            pdf.finishPage(page);
            pageNumber++;
            page = pdf.startPage(new PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create());
            canvas = page.getCanvas();
            y = 50;
        }
        canvas.drawText("5. Recent Prescriptions (" + prescriptions.size() + ")", MARGIN, y, sectionPaint);
        y += 18;
        if (prescriptions.isEmpty()) {
            canvas.drawText("No prescriptions saved.", MARGIN, y, bodyPaint);
        } else {
            int maxRx = Math.min(6, prescriptions.size());
            for (int i = 0; i < maxRx; i++) {
                if (y > PAGE_HEIGHT - 60) {
                    pdf.finishPage(page);
                    pageNumber++;
                    page = pdf.startPage(new PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create());
                    canvas = page.getCanvas();
                    y = 50;
                }
                String[] rx = prescriptions.get(i);
                String line = "• Dr. " + safe(rx[1]) + " (" + safe(rx[3]) + ") — Diagnosis: " + safe(rx[2]);
                canvas.drawText(truncate(line, 90), MARGIN, y, boldBodyPaint);
                y += 14;
                canvas.drawText(truncate("   " + safe(rx[4]).replace("\n", " "), 92), MARGIN, y, bodyPaint);
                y += 18;
            }
        }

        pdf.finishPage(page);

        File dir = new File(context.getCacheDir(), "reports");
        if (!dir.exists()) dir.mkdirs();
        String fileStamp = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date());
        File outFile = new File(dir, "MediTrack_Report_" + fileStamp + ".pdf");
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            pdf.writeTo(fos);
        } finally {
            pdf.close();
        }
        return outFile;
    }

    private static String safe(String s) {
        return s != null ? s : "";
    }

    private static String orNotSet(String s) {
        return (s == null || s.trim().isEmpty()) ? "Not set" : s.trim();
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen - 3) + "...";
    }
}
