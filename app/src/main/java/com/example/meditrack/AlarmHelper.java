package com.example.meditrack;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.Calendar;

/**
 * Utility class to schedule/cancel multi-slot medicine alarms, 10-minute snooze,
 * 30-minute caregiver missed-dose checks, appointment reminders (24h & 2h before),
 * and daily midnight dose resets.
 */
public class AlarmHelper {

    private static final int REQ_MED_BASE = 10_000;
    private static final int REQ_APPT_BASE = 500_000;
    private static final int REQ_DAILY_RESET = 900_001;

    public static final int SLOT_LEGACY = 0;
    public static final int SLOT_MORNING = 1;
    public static final int SLOT_AFTERNOON = 2;
    public static final int SLOT_NIGHT = 3;
    private static final int SLOT_SNOOZE = 8;
    private static final int SLOT_MISSED_CHECK = 9;

    /**
     * Schedules all configured reminder slots (Morning, Afternoon, Night, or legacy single timing)
     * for a MedicineRecord.
     */
    public static void scheduleAllAlarmsForMedicine(Context context, DatabaseHelper.MedicineRecord med) {
        if (med == null || med.localId <= 0) return;
        cancelAllAlarmsForMedicine(context, med.localId);
        if (med.daysLeft <= 0) return;

        boolean scheduledAny = false;
        if (med.morningTime != null && !med.morningTime.isEmpty()) {
            int[] hm = parseTimingHourMinute(med.morningTime);
            scheduleSlotAlarm(context, med.localId, SLOT_MORNING, "Morning",
                    med.medName, med.dosage, med.mealTiming, med.morningTime, hm[0], hm[1]);
            scheduledAny = true;
        }
        if (med.afternoonTime != null && !med.afternoonTime.isEmpty()) {
            int[] hm = parseTimingHourMinute(med.afternoonTime);
            scheduleSlotAlarm(context, med.localId, SLOT_AFTERNOON, "Afternoon",
                    med.medName, med.dosage, med.mealTiming, med.afternoonTime, hm[0], hm[1]);
            scheduledAny = true;
        }
        if (med.nightTime != null && !med.nightTime.isEmpty()) {
            int[] hm = parseTimingHourMinute(med.nightTime);
            scheduleSlotAlarm(context, med.localId, SLOT_NIGHT, "Night",
                    med.medName, med.dosage, med.mealTiming, med.nightTime, hm[0], hm[1]);
            scheduledAny = true;
        }
        if (!scheduledAny && med.timing != null && !med.timing.isEmpty()) {
            int[] hm = parseTimingHourMinute(med.timing);
            scheduleSlotAlarm(context, med.localId, SLOT_LEGACY, "Daily",
                    med.medName, med.dosage, med.mealTiming, med.timing, hm[0], hm[1]);
        }
    }

    public static void scheduleSlotAlarm(Context context, int medId, int slotCode, String slotName,
                                         String medName, String dosage, String mealTiming,
                                         String timingLabel, int hour, int minute) {
        Calendar calendar = Calendar.getInstance();
        calendar.set(Calendar.HOUR_OF_DAY, hour);
        calendar.set(Calendar.MINUTE, minute);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        if (calendar.getTimeInMillis() <= System.currentTimeMillis()) {
            calendar.add(Calendar.DAY_OF_YEAR, 1);
        }

        Intent intent = new Intent(context, AlarmReceiver.class);
        intent.setAction(AlarmReceiver.ACTION_MED_REMINDER);
        intent.putExtra(AlarmReceiver.EXTRA_MED_ID, medId);
        intent.putExtra(AlarmReceiver.EXTRA_MED_NAME, medName);
        intent.putExtra(AlarmReceiver.EXTRA_MED_DOSAGE, dosage);
        intent.putExtra(AlarmReceiver.EXTRA_SLOT_CODE, slotCode);
        intent.putExtra(AlarmReceiver.EXTRA_SLOT_NAME, slotName);
        intent.putExtra(AlarmReceiver.EXTRA_MEAL_TIMING, mealTiming);
        intent.putExtra(AlarmReceiver.EXTRA_TIMING_LABEL, timingLabel);

        int reqCode = REQ_MED_BASE + medId * 10 + slotCode;
        setExactAlarm(context, reqCode, intent, calendar.getTimeInMillis());
    }

    public static void scheduleAlarm(Context context, int medId, String medName,
                                     String dosage, int hour, int minute) {
        scheduleSlotAlarm(context, medId, SLOT_LEGACY, "Daily", medName, dosage,
                "Anytime", formatTime12Hour(hour, minute), hour, minute);
    }

    public static void scheduleSnoozeAlarm(Context context, int medId, String slotName,
                                           String medName, String dosage, String mealTiming,
                                           int delayMinutes) {
        long triggerAt = System.currentTimeMillis() + delayMinutes * 60_000L;
        Intent intent = new Intent(context, AlarmReceiver.class);
        intent.setAction(AlarmReceiver.ACTION_MED_REMINDER);
        intent.putExtra(AlarmReceiver.EXTRA_MED_ID, medId);
        intent.putExtra(AlarmReceiver.EXTRA_MED_NAME, medName);
        intent.putExtra(AlarmReceiver.EXTRA_MED_DOSAGE, dosage);
        intent.putExtra(AlarmReceiver.EXTRA_SLOT_CODE, SLOT_SNOOZE);
        intent.putExtra(AlarmReceiver.EXTRA_SLOT_NAME, slotName != null ? slotName : "Snooze");
        intent.putExtra(AlarmReceiver.EXTRA_MEAL_TIMING, mealTiming);
        intent.putExtra(AlarmReceiver.EXTRA_IS_SNOOZE, true);

        int reqCode = REQ_MED_BASE + medId * 10 + SLOT_SNOOZE;
        setExactAlarm(context, reqCode, intent, triggerAt);
    }

    public static void scheduleMissedDoseCheck(Context context, int medId, String slotName,
                                               String medName, String dosage, String timingLabel,
                                               int delayMinutes) {
        long triggerAt = System.currentTimeMillis() + delayMinutes * 60_000L;
        Intent intent = new Intent(context, AlarmReceiver.class);
        intent.setAction(AlarmReceiver.ACTION_CHECK_MISSED_DOSE);
        intent.putExtra(AlarmReceiver.EXTRA_MED_ID, medId);
        intent.putExtra(AlarmReceiver.EXTRA_MED_NAME, medName);
        intent.putExtra(AlarmReceiver.EXTRA_MED_DOSAGE, dosage);
        intent.putExtra(AlarmReceiver.EXTRA_SLOT_NAME, slotName);
        intent.putExtra(AlarmReceiver.EXTRA_TIMING_LABEL, timingLabel);

        int reqCode = REQ_MED_BASE + medId * 10 + SLOT_MISSED_CHECK;
        setExactAlarm(context, reqCode, intent, triggerAt);
    }

    public static void cancelMissedDoseCheck(Context context, int medId) {
        cancelRequestCode(context, REQ_MED_BASE + medId * 10 + SLOT_MISSED_CHECK,
                AlarmReceiver.ACTION_CHECK_MISSED_DOSE);
    }

    public static void cancelAllAlarmsForMedicine(Context context, int medId) {
        cancelAlarm(context, medId);
        int[] slots = new int[]{SLOT_LEGACY, SLOT_MORNING, SLOT_AFTERNOON, SLOT_NIGHT, SLOT_SNOOZE};
        for (int slot : slots) {
            cancelRequestCode(context, REQ_MED_BASE + medId * 10 + slot, AlarmReceiver.ACTION_MED_REMINDER);
        }
        cancelMissedDoseCheck(context, medId);
    }

    public static void cancelAlarm(Context context, int medId) {
        cancelRequestCode(context, medId, null);
    }

    // ==================== APPOINTMENT REMINDERS ====================

    public static void scheduleAppointmentReminders(Context context, DatabaseHelper.AppointmentRecord appt) {
        if (appt == null || appt.localId <= 0) return;
        cancelAppointmentReminders(context, appt.localId);
        if (!"Upcoming".equalsIgnoreCase(appt.status)) return;

        long now = System.currentTimeMillis();
        long oneDayBefore = appt.appointmentTime - 24L * 60L * 60L * 1000L;
        long twoHoursBefore = appt.appointmentTime - 2L * 60L * 60L * 1000L;

        if (oneDayBefore > now) {
            scheduleSingleAppointmentReminder(context, appt, REQ_APPT_BASE + appt.localId * 2,
                    oneDayBefore, "Tomorrow");
        }
        if (twoHoursBefore > now) {
            scheduleSingleAppointmentReminder(context, appt, REQ_APPT_BASE + appt.localId * 2 + 1,
                    twoHoursBefore, "In 2 hours");
        }
    }

    private static void scheduleSingleAppointmentReminder(Context context,
                                                          DatabaseHelper.AppointmentRecord appt,
                                                          int reqCode, long triggerAt, String leadLabel) {
        Intent intent = new Intent(context, AlarmReceiver.class);
        intent.setAction(AlarmReceiver.ACTION_APPOINTMENT_REMINDER);
        intent.putExtra(AlarmReceiver.EXTRA_APPT_ID, appt.localId);
        intent.putExtra(AlarmReceiver.EXTRA_APPT_DOCTOR, appt.doctorName);
        intent.putExtra(AlarmReceiver.EXTRA_APPT_HOSPITAL, appt.hospital);
        intent.putExtra(AlarmReceiver.EXTRA_APPT_LEAD, leadLabel);
        setExactAlarm(context, reqCode, intent, triggerAt);
    }

    public static void cancelAppointmentReminders(Context context, int apptId) {
        cancelRequestCode(context, REQ_APPT_BASE + apptId * 2, AlarmReceiver.ACTION_APPOINTMENT_REMINDER);
        cancelRequestCode(context, REQ_APPT_BASE + apptId * 2 + 1, AlarmReceiver.ACTION_APPOINTMENT_REMINDER);
    }

    // ==================== DAILY MIDNIGHT RESET ====================

    public static void scheduleDailyResetAlarm(Context context) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, 1);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 5);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);

        Intent intent = new Intent(context, AlarmReceiver.class);
        intent.setAction(AlarmReceiver.ACTION_DAILY_RESET);
        setExactAlarm(context, REQ_DAILY_RESET, intent, cal.getTimeInMillis());
    }

    // ==================== CORE SCHEDULING HELPERS ====================

    private static void setExactAlarm(Context context, int requestCode, Intent intent, long triggerAtMillis) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;

        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
        } else {
            alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
        }
    }

    private static void cancelRequestCode(Context context, int requestCode, String action) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;

        Intent intent = new Intent(context, AlarmReceiver.class);
        if (action != null) intent.setAction(action);

        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarmManager.cancel(pendingIntent);
        pendingIntent.cancel();
    }

    public static int[] parseTimingHourMinute(String timing) {
        int hour = 8;
        int minute = 0;
        if (timing != null) {
            try {
                String timePart = timing.trim();
                if (timePart.contains(" ")) {
                    timePart = timePart.split(" ")[0];
                }
                if (timePart.contains(":")) {
                    String[] parts = timePart.split(":");
                    hour = Integer.parseInt(parts[0].trim());
                    minute = Integer.parseInt(parts[1].trim());
                }
                if (timing.toUpperCase().contains("PM") && hour < 12) {
                    hour += 12;
                } else if (timing.toUpperCase().contains("AM") && hour == 12) {
                    hour = 0;
                }
            } catch (Exception ignored) {
            }
        }
        return new int[]{hour, minute};
    }

    public static String formatTime12Hour(int hour24, int minute) {
        String amPm = hour24 >= 12 ? "PM" : "AM";
        int displayHour = hour24 % 12;
        if (displayHour == 0) displayHour = 12;
        return String.format(java.util.Locale.US, "%02d:%02d %s", displayHour, minute, amPm);
    }
}
