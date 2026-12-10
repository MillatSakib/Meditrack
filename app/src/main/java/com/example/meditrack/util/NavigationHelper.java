package com.example.meditrack.util;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import com.example.meditrack.AddMedicineActivity;
import com.example.meditrack.AdherenceHistoryActivity;
import com.example.meditrack.AiHealthAgentActivity;
import com.example.meditrack.AlarmHelper;
import com.example.meditrack.AppointmentsActivity;
import com.example.meditrack.DatabaseHelper;
import com.example.meditrack.EmergencyContactActivity;
import com.example.meditrack.LoginActivity;
import com.example.meditrack.MainActivity;
import com.example.meditrack.NearbyPharmacyActivity;
import com.example.meditrack.PrescriptionListActivity;
import com.example.meditrack.ProfileActivity;
import com.example.meditrack.R;
import com.example.meditrack.SettingsActivity;
import com.example.meditrack.VitalsActivity;
import com.example.meditrack.cloud.SyncManager;
import com.google.android.material.navigation.NavigationView;

/**
 * Attaches a uniform Back button and a slide-out Side Navigation Drawer
 * (with Logout inside the drawer) to every MediTrack Activity.
 */
public final class NavigationHelper {

    private NavigationHelper() {
    }

    /**
     * Wires `btn_nav_back` (if present) and attaches a sliding side `DrawerLayout`
     * triggered by `btn_nav_menu` (if present) on any Activity.
     */
    public static void setupBackAndMenu(Activity activity) {
        if (activity == null) return;

        View backBtn = activity.findViewById(R.id.btn_nav_back);
        if (backBtn != null) {
            backBtn.setOnClickListener(v -> activity.finish());
        }

        View menuBtn = activity.findViewById(R.id.btn_nav_menu);
        if (menuBtn == null) return;

        DrawerLayout drawerLayout = attachSideDrawer(activity);
        if (drawerLayout == null) return;

        menuBtn.setOnClickListener(v -> {
            refreshDrawerHeader(activity, drawerLayout);
            if (drawerLayout.isDrawerOpen(GravityCompat.END)) {
                drawerLayout.closeDrawer(GravityCompat.END);
            } else {
                drawerLayout.openDrawer(GravityCompat.END);
            }
        });
    }

    private static DrawerLayout attachSideDrawer(Activity activity) {
        // Avoid wrapping twice if called more than once on the same Activity instance
        DrawerLayout existing = activity.findViewById(R.id.drawer_layout);
        if (existing != null) {
            return existing;
        }

        ViewGroup contentParent = activity.findViewById(android.R.id.content);
        if (contentParent == null || contentParent.getChildCount() == 0) {
            return null;
        }

        View activityRoot = contentParent.getChildAt(0);
        contentParent.removeViewAt(0);

        DrawerLayout drawerLayout = (DrawerLayout) LayoutInflater.from(activity)
                .inflate(R.layout.layout_side_drawer, contentParent, false);
        FrameLayout container = drawerLayout.findViewById(R.id.drawer_content_container);
        container.addView(activityRoot);
        contentParent.addView(drawerLayout);

        NavigationView navView = drawerLayout.findViewById(R.id.side_navigation_view);
        highlightCurrentDestination(activity, navView);
        refreshDrawerHeader(activity, drawerLayout);

        navView.setNavigationItemSelectedListener(item -> {
            drawerLayout.closeDrawer(GravityCompat.END);
            navigateToDestination(activity, item.getItemId());
            return true;
        });

        View logoutBtn = drawerLayout.findViewById(R.id.btn_drawer_logout);
        if (logoutBtn != null) {
            logoutBtn.setOnClickListener(v -> {
                drawerLayout.closeDrawer(GravityCompat.END);
                performLogout(activity);
            });
        }

        // Close side drawer first when pressing the system Back button
        if (activity instanceof AppCompatActivity) {
            AppCompatActivity appCompat = (AppCompatActivity) activity;
            OnBackPressedCallback backCallback = new OnBackPressedCallback(false) {
                @Override
                public void handleOnBackPressed() {
                    drawerLayout.closeDrawer(GravityCompat.END);
                }
            };
            appCompat.getOnBackPressedDispatcher().addCallback(appCompat, backCallback);
            drawerLayout.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
                @Override
                public void onDrawerOpened(View drawerView) {
                    refreshDrawerHeader(activity, drawerLayout);
                    backCallback.setEnabled(true);
                }

                @Override
                public void onDrawerClosed(View drawerView) {
                    backCallback.setEnabled(false);
                }
            });
        }

        return drawerLayout;
    }

    private static void refreshDrawerHeader(Activity activity, DrawerLayout drawerLayout) {
        NavigationView navView = drawerLayout.findViewById(R.id.side_navigation_view);
        if (navView == null || navView.getHeaderCount() == 0) return;

        View header = navView.getHeaderView(0);
        TextView tvName = header.findViewById(R.id.tv_drawer_user_name);
        TextView tvEmail = header.findViewById(R.id.tv_drawer_user_email);

        SharedPreferences prefs = activity.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE);
        String name = prefs.getString(SyncManager.KEY_USER_NAME, "MediTrack User");
        String email = prefs.getString(SyncManager.KEY_USER_EMAIL, "");

        if (tvName != null) tvName.setText(name);
        if (tvEmail != null) {
            tvEmail.setText(email);
            tvEmail.setVisibility(email.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private static void highlightCurrentDestination(Activity activity, NavigationView navView) {
        int activeId = -1;
        if (activity instanceof MainActivity) activeId = R.id.nav_dashboard;
        else if (activity instanceof AddMedicineActivity) activeId = R.id.nav_add_medicine;
        else if (activity instanceof PrescriptionListActivity) activeId = R.id.nav_prescriptions;
        else if (activity instanceof VitalsActivity) activeId = R.id.nav_vitals;
        else if (activity instanceof AppointmentsActivity) activeId = R.id.nav_appointments;
        else if (activity instanceof AdherenceHistoryActivity) activeId = R.id.nav_history;
        else if (activity instanceof NearbyPharmacyActivity) activeId = R.id.nav_pharmacy;
        else if (activity instanceof EmergencyContactActivity) activeId = R.id.nav_emergency;
        else if (activity instanceof AiHealthAgentActivity) activeId = R.id.nav_ai_assistant;
        else if (activity instanceof ProfileActivity) activeId = R.id.nav_profile;
        else if (activity instanceof SettingsActivity) activeId = R.id.nav_settings;

        if (activeId != -1) {
            navView.setCheckedItem(activeId);
        }
    }

    private static void navigateToDestination(Activity activity, int menuItemId) {
        Class<?> target = null;
        if (menuItemId == R.id.nav_dashboard) target = MainActivity.class;
        else if (menuItemId == R.id.nav_add_medicine) target = AddMedicineActivity.class;
        else if (menuItemId == R.id.nav_prescriptions) target = PrescriptionListActivity.class;
        else if (menuItemId == R.id.nav_vitals) target = VitalsActivity.class;
        else if (menuItemId == R.id.nav_appointments) target = AppointmentsActivity.class;
        else if (menuItemId == R.id.nav_history) target = AdherenceHistoryActivity.class;
        else if (menuItemId == R.id.nav_pharmacy) target = NearbyPharmacyActivity.class;
        else if (menuItemId == R.id.nav_emergency) target = EmergencyContactActivity.class;
        else if (menuItemId == R.id.nav_ai_assistant) target = AiHealthAgentActivity.class;
        else if (menuItemId == R.id.nav_profile) target = ProfileActivity.class;
        else if (menuItemId == R.id.nav_settings) target = SettingsActivity.class;

        if (target == null || activity.getClass().equals(target)) return;

        Intent intent = new Intent(activity, target);
        if (target == MainActivity.class) {
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        }
        activity.startActivity(intent);
        if (!(activity instanceof MainActivity)) {
            activity.finish();
        }
    }

    /**
     * Performs a full logout from any screen: cancels scheduled user alarms,
     * pushes any pending offline edits to MongoDB Atlas, resets biometric session lock,
     * clears session prefs, and returns to LoginActivity.
     */
    public static void performLogout(@NonNull Activity activity) {
        SharedPreferences prefs = activity.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE);
        int userId = prefs.getInt(SyncManager.KEY_USER_ID, -1);
        String userCloudId = prefs.getString(SyncManager.KEY_USER_CLOUD_ID, null);

        if (userId != -1) {
            DatabaseHelper dbHelper = DatabaseHelper.getInstance(activity);
            for (DatabaseHelper.MedicineRecord med : dbHelper.getMedicineRecordsByUser(userId)) {
                AlarmHelper.cancelAllAlarmsForMedicine(activity, med.localId);
            }
            for (DatabaseHelper.AppointmentRecord appt : dbHelper.getAppointmentsByUser(userId)) {
                AlarmHelper.cancelAppointmentReminders(activity, appt.localId);
            }
            SyncManager.getInstance(activity).pushPendingChangesForUserAsync(userId, userCloudId);
        }

        BiometricLockHelper.resetSessionLock();
        prefs.edit().clear().apply();

        Intent intent = new Intent(activity, LoginActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity.startActivity(intent);
        activity.finish();
    }
}
