package com.example.meditrack;

import android.app.Application;

import com.example.meditrack.cloud.SyncManager;
import com.example.meditrack.util.AppPreferencesHelper;

/**
 * Application entry point that applies saved Dark Mode & Language preferences,
 * initializes global network monitoring for MongoDB Atlas sync, and ensures
 * daily midnight medicine resets are scheduled.
 */
public class MediTrackApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        AppPreferencesHelper.applySavedPreferences(this);
        SyncManager.getInstance(this).startNetworkMonitoring();
        AlarmHelper.scheduleDailyResetAlarm(this);
    }
}
