package com.example.meditrack;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.telephony.SmsManager;
import android.text.TextUtils;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.example.meditrack.cloud.SyncManager;

/**
 * Handles medicine reminder alarms, Mark-as-Taken, 10m Snooze, Refill Reminders,
 * 30m Caregiver Missed-Dose Alerts, Appointment Reminders, and Daily Midnight Resets.
 */
public class AlarmReceiver extends BroadcastReceiver {

    private static final String CHANNEL_ID = "meditrack_reminders";
    private static final String CHANNEL_NAME = "Medicine Reminders";
    private static final String CHANNEL_ALERTS_ID = "meditrack_alerts";
    private static final String CHANNEL_ALERTS_NAME = "Refill & Appointment Alerts";

    public static final String EXTRA_MED_ID = "med_id";
    public static final String EXTRA_MED_NAME = "med_name";
    public static final String EXTRA_MED_DOSAGE = "med_dosage";
    public static final String EXTRA_SLOT_CODE = "slot_code";
    public static final String EXTRA_SLOT_NAME = "slot_name";
    public static final String EXTRA_MEAL_TIMING = "meal_timing";
    public static final String EXTRA_TIMING_LABEL = "timing_label";
    public static final String EXTRA_IS_SNOOZE = "is_snooze";

    public static final String EXTRA_APPT_ID = "appt_id";
    public static final String EXTRA_APPT_DOCTOR = "appt_doctor";
    public static final String EXTRA_APPT_HOSPITAL = "appt_hospital";
    public static final String EXTRA_APPT_LEAD = "appt_lead";

    public static final String ACTION_MED_REMINDER = "com.example.meditrack.ACTION_MED_REMINDER";
    public static final String ACTION_MARK_TAKEN = "com.example.meditrack.ACTION_MARK_TAKEN";
    public static final String ACTION_SNOOZE = "com.example.meditrack.ACTION_SNOOZE";
    public static final String ACTION_CHECK_MISSED_DOSE = "com.example.meditrack.ACTION_CHECK_MISSED_DOSE";
    public static final String ACTION_APPOINTMENT_REMINDER = "com.example.meditrack.ACTION_APPOINTMENT_REMINDER";
    public static final String ACTION_DAILY_RESET = "com.example.meditrack.ACTION_DAILY_RESET";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;

        if (ACTION_MARK_TAKEN.equals(action)) {
            handleMarkTaken(context, intent);
            return;
        }
        if (ACTION_SNOOZE.equals(action)) {
            handleSnooze(context, intent);
            return;
        }
        if (ACTION_CHECK_MISSED_DOSE.equals(action)) {
            handleMissedDoseCheck(context, intent);
            return;
        }
        if (ACTION_APPOINTMENT_REMINDER.equals(action)) {
            handleAppointmentReminder(context, intent);
            return;
        }
        if (ACTION_DAILY_RESET.equals(action)) {
            handleDailyReset(context);
            return;
        }

        // Standard medicine alarm trigger
        int medId = intent != null ? intent.getIntExtra(EXTRA_MED_ID, -1) : -1;
        String medName = intent != null ? intent.getStringExtra(EXTRA_MED_NAME) : "Medicine";
        String medDosage = intent != null ? intent.getStringExtra(EXTRA_MED_DOSAGE) : "";
        String slotName = intent != null ? intent.getStringExtra(EXTRA_SLOT_NAME) : "Daily";
        String mealTiming = intent != null ? intent.getStringExtra(EXTRA_MEAL_TIMING) : "";
        String timingLabel = intent != null ? intent.getStringExtra(EXTRA_TIMING_LABEL) : "";
        int slotCode = intent != null ? intent.getIntExtra(EXTRA_SLOT_CODE, AlarmHelper.SLOT_LEGACY) : AlarmHelper.SLOT_LEGACY;
        boolean isSnooze = intent != null && intent.getBooleanExtra(EXTRA_IS_SNOOZE, false);

        if (medName == null) medName = "Medicine";
        if (medDosage == null) medDosage = "";

        showMedicineNotification(context, medId, medName, medDosage, slotName, mealTiming);

        // Reschedule recurring daily alarm for this slot
        if (!isSnooze && medId != -1 && timingLabel != null && !timingLabel.isEmpty()) {
            int[] hm = AlarmHelper.parseTimingHourMinute(timingLabel);
            AlarmHelper.scheduleSlotAlarm(context, medId, slotCode, slotName,
                    medName, medDosage, mealTiming, timingLabel, hm[0], hm[1]);
        }

        // Schedule 30-minute missed-dose follow-up if caregiver alerts enabled
        if (medId != -1) {
            SharedPreferences prefs = context.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE);
            int userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
            if (userId != -1) {
                DatabaseHelper.UserRecord user = DatabaseHelper.getInstance(context).getUserRecord(userId);
                if (user != null && user.caregiverAlertsEnabled) {
                    AlarmHelper.scheduleMissedDoseCheck(context, medId, slotName,
                            medName, medDosage, timingLabel, 30);
                }
            }
        }
    }

    private void handleMarkTaken(Context context, Intent intent) {
        int medId = intent.getIntExtra(EXTRA_MED_ID, -1);
        String slotName = intent.getStringExtra(EXTRA_SLOT_NAME);
        if (medId == -1) return;

        DatabaseHelper db = DatabaseHelper.getInstance(context);
        DatabaseHelper.MedicineRecord updated = db.markMedicineTaken(medId, slotName);
        AlarmHelper.cancelMissedDoseCheck(context, medId);

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(medId);

        if (updated != null && updated.daysLeft > 0 && updated.daysLeft <= 2) {
            showSimpleAlertNotification(
                    context,
                    30000 + medId,
                    "Refill Reminder: " + updated.medName,
                    "Only " + updated.daysLeft + " day(s) of " + updated.medName + " remaining. Please refill soon!"
            );
        }

        final PendingResult pendingResult = goAsync();
        SyncManager.getInstance(context).syncCurrentUserAsync(pendingResult::finish);
    }

    private void handleSnooze(Context context, Intent intent) {
        int medId = intent.getIntExtra(EXTRA_MED_ID, -1);
        String medName = intent.getStringExtra(EXTRA_MED_NAME);
        String medDosage = intent.getStringExtra(EXTRA_MED_DOSAGE);
        String slotName = intent.getStringExtra(EXTRA_SLOT_NAME);
        String mealTiming = intent.getStringExtra(EXTRA_MEAL_TIMING);

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && medId != -1) nm.cancel(medId);

        if (medId != -1) {
            AlarmHelper.scheduleSnoozeAlarm(context, medId, slotName, medName, medDosage, mealTiming, 10);
        }
    }

    private void handleMissedDoseCheck(Context context, Intent intent) {
        int medId = intent.getIntExtra(EXTRA_MED_ID, -1);
        String medName = intent.getStringExtra(EXTRA_MED_NAME);
        String medDosage = intent.getStringExtra(EXTRA_MED_DOSAGE);
        String slotName = intent.getStringExtra(EXTRA_SLOT_NAME);
        String timingLabel = intent.getStringExtra(EXTRA_TIMING_LABEL);
        if (medId == -1) return;

        DatabaseHelper db = DatabaseHelper.getInstance(context);
        DatabaseHelper.MedicineRecord med = db.getMedicineRecordById(medId);
        if (med == null || "Taken".equalsIgnoreCase(med.status)) {
            return;
        }

        // Log Missed dose for adherence tracking
        db.logDoseEvent(med.localUserId, med.cloudId, med.medName, med.dosage,
                slotName != null ? slotName : "Daily", "Missed");

        showSimpleAlertNotification(
                context,
                40000 + medId,
                "Missed Dose: " + med.medName,
                "You haven't marked " + med.medName + " (" + med.dosage + ") as taken yet."
        );

        // Send caregiver SMS alert if enabled and permission granted
        DatabaseHelper.UserRecord user = db.getUserRecord(med.localUserId);
        if (user != null && user.caregiverAlertsEnabled && !TextUtils.isEmpty(user.emergencyContact)) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS)
                    == PackageManager.PERMISSION_GRANTED) {
                try {
                    String smsText = "MediTrack Caregiver Alert: " + user.name
                            + " has not taken " + (medName != null ? medName : med.medName)
                            + (TextUtils.isEmpty(medDosage) ? "" : " (" + medDosage + ")")
                            + (TextUtils.isEmpty(timingLabel) ? "" : " scheduled at " + timingLabel)
                            + ". Please check in.";
                    SmsManager smsManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                            ? context.getSystemService(SmsManager.class)
                            : SmsManager.getDefault();
                    if (smsManager != null) {
                        smsManager.sendTextMessage(user.emergencyContact, null, smsText, null, null);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        final PendingResult pendingResult = goAsync();
        SyncManager.getInstance(context).syncCurrentUserAsync(pendingResult::finish);
    }

    private void handleAppointmentReminder(Context context, Intent intent) {
        int apptId = intent.getIntExtra(EXTRA_APPT_ID, 0);
        String doctor = intent.getStringExtra(EXTRA_APPT_DOCTOR);
        String hospital = intent.getStringExtra(EXTRA_APPT_HOSPITAL);
        String lead = intent.getStringExtra(EXTRA_APPT_LEAD);

        String title = "Appointment " + (lead != null ? lead : "Reminder");
        String body = "Dr. " + (doctor != null ? doctor : "Doctor")
                + (!TextUtils.isEmpty(hospital) ? " at " + hospital : "");
        showSimpleAlertNotification(context, 60000 + apptId, title, body);
    }

    private void handleDailyReset(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE);
        int userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        AlarmHelper.scheduleDailyResetAlarm(context);
        if (userId != -1) {
            DatabaseHelper.getInstance(context).performDailyResetIfNeeded(userId);
            final PendingResult pendingResult = goAsync();
            SyncManager.getInstance(context).syncCurrentUserAsync(pendingResult::finish);
        }
    }

    private void showMedicineNotification(Context context, int medId, String medName,
                                          String medDosage, String slotName, String mealTiming) {
        NotificationManager notificationManager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);

        ensureChannels(notificationManager);

        Intent openIntent = new Intent(context, LoginActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        PendingIntent openPending = PendingIntent.getActivity(context, medId,
                openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Action 1: Mark as Taken
        Intent takenIntent = new Intent(context, AlarmReceiver.class);
        takenIntent.setAction(ACTION_MARK_TAKEN);
        takenIntent.putExtra(EXTRA_MED_ID, medId);
        takenIntent.putExtra(EXTRA_SLOT_NAME, slotName);
        PendingIntent takenPending = PendingIntent.getBroadcast(context, medId + 10000,
                takenIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Action 2: Snooze 10 minutes
        Intent snoozeIntent = new Intent(context, AlarmReceiver.class);
        snoozeIntent.setAction(ACTION_SNOOZE);
        snoozeIntent.putExtra(EXTRA_MED_ID, medId);
        snoozeIntent.putExtra(EXTRA_MED_NAME, medName);
        snoozeIntent.putExtra(EXTRA_MED_DOSAGE, medDosage);
        snoozeIntent.putExtra(EXTRA_SLOT_NAME, slotName);
        snoozeIntent.putExtra(EXTRA_MEAL_TIMING, mealTiming);
        PendingIntent snoozePending = PendingIntent.getBroadcast(context, medId + 20000,
                snoozeIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Uri soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);

        StringBuilder content = new StringBuilder("Take ").append(medName);
        if (!medDosage.isEmpty()) content.append(" (").append(medDosage).append(")");
        if (!TextUtils.isEmpty(slotName)) content.append(" • ").append(slotName);
        if (!TextUtils.isEmpty(mealTiming) && !"Anytime".equalsIgnoreCase(mealTiming)) {
            content.append(" • ").append(mealTiming);
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Time for your medicine")
                .setContentText(content.toString())
                .setStyle(new NotificationCompat.BigTextStyle().bigText(content.toString()))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setSound(soundUri)
                .setVibrate(new long[]{0, 500, 250, 500})
                .setContentIntent(openPending)
                .addAction(android.R.drawable.ic_menu_send, "Mark as Taken", takenPending)
                .addAction(android.R.drawable.ic_lock_idle_alarm, "Snooze 10m", snoozePending)
                .setDefaults(NotificationCompat.DEFAULT_LIGHTS);

        if (notificationManager != null) {
            notificationManager.notify(medId, builder.build());
        }
    }

    public static void showSimpleAlertNotification(Context context, int notifyId, String title, String message) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        ensureChannels(nm);

        Intent openIntent = new Intent(context, LoginActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        PendingIntent openPending = PendingIntent.getActivity(context, notifyId,
                openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openPending);

        if (nm != null) nm.notify(notifyId, builder.build());
    }

    private static void ensureChannels(NotificationManager nm) {
        if (nm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;

        NotificationChannel medChannel = new NotificationChannel(
                CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH);
        medChannel.setDescription("Reminders to take your medicines on time");
        medChannel.enableVibration(true);
        medChannel.setVibrationPattern(new long[]{0, 500, 250, 500});
        Uri alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_ALARM)
                .build();
        medChannel.setSound(alarmSound, attrs);
        nm.createNotificationChannel(medChannel);

        NotificationChannel alertChannel = new NotificationChannel(
                CHANNEL_ALERTS_ID, CHANNEL_ALERTS_NAME, NotificationManager.IMPORTANCE_HIGH);
        alertChannel.setDescription("Refill warnings, missed doses, and doctor appointment reminders");
        nm.createNotificationChannel(alertChannel);
    }
}
