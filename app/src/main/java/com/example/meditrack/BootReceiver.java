package com.example.meditrack;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import com.example.meditrack.cloud.SyncManager;

/**
 * Re-registers all active multi-slot medicine alarms, upcoming appointment reminders,
 * and daily midnight dose resets after device reboot.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            rescheduleAll(context);
        }
    }

    private void rescheduleAll(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE);
        int userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        if (userId == -1) return;

        DatabaseHelper db = DatabaseHelper.getInstance(context);
        for (DatabaseHelper.MedicineRecord med : db.getMedicineRecordsByUser(userId)) {
            if (med.daysLeft > 0) {
                AlarmHelper.scheduleAllAlarmsForMedicine(context, med);
            }
        }
        for (DatabaseHelper.AppointmentRecord appt : db.getAppointmentsByUser(userId)) {
            if ("Upcoming".equalsIgnoreCase(appt.status)) {
                AlarmHelper.scheduleAppointmentReminders(context, appt);
            }
        }
        AlarmHelper.scheduleDailyResetAlarm(context);
    }
}
