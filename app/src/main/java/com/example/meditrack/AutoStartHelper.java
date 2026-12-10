package com.example.meditrack;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/**
 * Helper class to guide users to enable AutoStart on custom ROMs (Xiaomi, Oppo, Vivo, etc.)
 * These ROMs forcefully kill apps when swiped from recents, cancelling all alarms.
 */
public class AutoStartHelper {

    public static void checkAndPromptAutoStart(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("MediTrackPrefs", Context.MODE_PRIVATE);
        boolean hasPrompted = prefs.getBoolean("has_prompted_autostart", false);

        if (hasPrompted) {
            return;
        }

        String manufacturer = Build.MANUFACTURER.toLowerCase();
        Intent intent = new Intent();

        if (manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco")) {
            intent.setComponent(new ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"));
        } else if (manufacturer.contains("oppo")) {
            intent.setComponent(new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"));
        } else if (manufacturer.contains("vivo")) {
            intent.setComponent(new ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"));
        } else if (manufacturer.contains("letv")) {
            intent.setComponent(new ComponentName("com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity"));
        } else if (manufacturer.contains("honor")) {
            intent.setComponent(new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"));
        } else if (manufacturer.contains("huawei")) {
            intent.setComponent(new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
        } else {
            // Not a known restrictive OEM, mark as prompted and return
            prefs.edit().putBoolean("has_prompted_autostart", true).apply();
            return;
        }

        // Try to resolve the intent to make sure the activity exists
        try {
            if (context.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null) {
                showAutoStartDialog(context, intent, prefs);
            } else {
                // Fallback to app settings
                intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + context.getPackageName()));
                showAutoStartDialog(context, intent, prefs);
            }
        } catch (Exception e) {
            prefs.edit().putBoolean("has_prompted_autostart", true).apply();
        }
    }

    private static void showAutoStartDialog(Context context, Intent intent, SharedPreferences prefs) {
        new AlertDialog.Builder(context)
                .setTitle("Allow Background Alarms")
                .setMessage("To ensure your medicine reminders ring even when you close the app, please enable 'AutoStart' or 'Background Activity' for MediTrack in your phone's settings.")
                .setPositiveButton("Go to Settings", (dialog, which) -> {
                    prefs.edit().putBoolean("has_prompted_autostart", true).apply();
                    try {
                        context.startActivity(intent);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                })
                .setNegativeButton("Cancel", (dialog, which) -> {
                    prefs.edit().putBoolean("has_prompted_autostart", true).apply();
                })
                .setCancelable(false)
                .show();
    }
}
