package com.example.meditrack.util;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import com.example.meditrack.cloud.CloudflareConfig;

/**
 * Persists app-wide preferences (Dark Mode, Biometric Lock, Language en/bn)
 * separately from user session prefs so they survive logout cleanly.
 */
public final class AppPreferencesHelper {

    private static final String SETTINGS_PREFS = "MediTrackSettingsPrefs";
    private static final String KEY_DARK_MODE = "dark_mode";
    private static final String KEY_BIOMETRIC_LOCK = "biometric_lock";
    private static final String KEY_LANGUAGE = "app_language";
    private static final String KEY_AI_VOICE_ENABLED = "ai_voice_enabled";
    private static final String KEY_CF_ACCOUNT_ID = "cf_account_id";
    private static final String KEY_CF_API_TOKEN = "cf_api_token";

    private AppPreferencesHelper() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isAiVoiceEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AI_VOICE_ENABLED, true);
    }

    public static void setAiVoiceEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_AI_VOICE_ENABLED, enabled).apply();
    }

    public static String getCloudflareAccountId(Context ctx) {
        String stored = prefs(ctx).getString(KEY_CF_ACCOUNT_ID, "").trim();
        return !stored.isEmpty() ? stored : CloudflareConfig.DEFAULT_ACCOUNT_ID.trim();
    }

    public static void setCloudflareAccountId(Context ctx, String accountId) {
        String safe = accountId != null ? accountId.trim() : "";
        prefs(ctx).edit().putString(KEY_CF_ACCOUNT_ID, safe).apply();
    }

    public static String getCloudflareApiToken(Context ctx) {
        String stored = prefs(ctx).getString(KEY_CF_API_TOKEN, "").trim();
        return !stored.isEmpty() ? stored : CloudflareConfig.DEFAULT_API_TOKEN.trim();
    }

    public static void setCloudflareApiToken(Context ctx, String apiToken) {
        String safe = apiToken != null ? apiToken.trim() : "";
        prefs(ctx).edit().putString(KEY_CF_API_TOKEN, safe).apply();
    }

    public static boolean hasCloudflareCredentials(Context ctx) {
        return !getCloudflareAccountId(ctx).isEmpty() && !getCloudflareApiToken(ctx).isEmpty();
    }

    public static boolean isDarkModeEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DARK_MODE, false);
    }

    public static void persistDarkModeOnly(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_DARK_MODE, enabled).apply();
    }

    public static void setDarkModeEnabled(Context ctx, boolean enabled) {
        persistDarkModeOnly(ctx, enabled);
        AppCompatDelegate.setDefaultNightMode(
                enabled ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO);
    }

    public static boolean isBiometricLockEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_BIOMETRIC_LOCK, false);
    }

    public static void setBiometricLockEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_BIOMETRIC_LOCK, enabled).apply();
    }

    public static String getLanguageCode(Context ctx) {
        return prefs(ctx).getString(KEY_LANGUAGE, "en");
    }

    public static void persistLanguageCodeOnly(Context ctx, String langCode) {
        String safe = "bn".equalsIgnoreCase(langCode) ? "bn" : "en";
        prefs(ctx).edit().putString(KEY_LANGUAGE, safe).apply();
    }

    public static void setLanguageCode(Context ctx, String langCode) {
        String safe = "bn".equalsIgnoreCase(langCode) ? "bn" : "en";
        persistLanguageCodeOnly(ctx, safe);
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(safe));
    }

    public static void applySavedPreferences(Context ctx) {
        boolean dark = isDarkModeEnabled(ctx);
        AppCompatDelegate.setDefaultNightMode(
                dark ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO);

        String lang = getLanguageCode(ctx);
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(lang));
    }
}
