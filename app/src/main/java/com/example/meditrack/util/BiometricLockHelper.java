package com.example.meditrack.util;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;

/**
 * Helper around AndroidX BiometricPrompt supporting Fingerprint, Face, and Device PIN/Pattern.
 */
public final class BiometricLockHelper {

    private static boolean sessionUnlocked = false;

    public interface UnlockCallback {
        void onUnlocked();
        void onFailedOrCancelled();
    }

    private BiometricLockHelper() {
    }

    public static boolean isSessionUnlocked() {
        return sessionUnlocked;
    }

    public static void resetSessionLock() {
        sessionUnlocked = false;
    }

    public static void markUnlocked() {
        sessionUnlocked = true;
    }

    public static boolean canAuthenticate(Context context) {
        BiometricManager bm = BiometricManager.from(context);
        int authenticators = getAllowedAuthenticators();
        return bm.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS;
    }

    private static int getAllowedAuthenticators() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return BiometricManager.Authenticators.BIOMETRIC_WEAK
                    | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
        }
        return BiometricManager.Authenticators.BIOMETRIC_WEAK;
    }

    public static void promptUnlock(FragmentActivity activity, UnlockCallback callback) {
        if (!canAuthenticate(activity)) {
            sessionUnlocked = true;
            if (callback != null) callback.onUnlocked();
            return;
        }

        BiometricPrompt prompt = new BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                        sessionUnlocked = true;
                        if (callback != null) callback.onUnlocked();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        if (callback != null) callback.onFailedOrCancelled();
                    }
                }
        );

        BiometricPrompt.PromptInfo.Builder builder = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock MediTrack")
                .setSubtitle("Verify your identity to access your medical records");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(getAllowedAuthenticators());
        } else {
            builder.setNegativeButtonText("Cancel");
        }

        prompt.authenticate(builder.build());
    }
}
