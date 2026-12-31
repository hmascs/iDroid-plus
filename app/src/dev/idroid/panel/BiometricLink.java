// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.fingerprint.FingerprintManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;

/**
 * The phone's fingerprint, for iOS's Touch ID.
 *
 * The switch in Settings asks Android's system fingerprint prompt for a fingerprint before it
 * is turned on; without a sensor, an enrolment or the permission the switch is shown greyed
 * out and cannot be changed. While it is on, ikernel boots with --touch-id and publishes
 * /arm-io/mesa so MobileGestalt answers touch-id (HasMesa) yes (docs/touch-id.md).
 */
final class BiometricLink {
    private static final String KEY = "guestTouchId";
    static final int REQUEST = 397;

    static final int OK = 0, NO_HARDWARE = 1, NOT_ENROLLED = 2, NO_PERMISSION = 3, UNAVAILABLE = 4;

    interface Result {
        void done(boolean ok);
    }

    private BiometricLink() {}

    static String permission() {
        return Build.VERSION.SDK_INT >= 28
                ? Manifest.permission.USE_BIOMETRIC : Manifest.permission.USE_FINGERPRINT;
    }

    /** Whether Android can authenticate a fingerprint now, and why not when it cannot. */
    @SuppressWarnings("deprecation")
    static int status(Context c) {
        try {
            if (c.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED)
                return NO_PERMISSION;
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricManager manager = c.getSystemService(BiometricManager.class);
                if (manager == null) return NO_HARDWARE;
                switch (manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)) {
                    case BiometricManager.BIOMETRIC_SUCCESS:
                        return OK;
                    case BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED:
                        return NOT_ENROLLED;
                    case BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE:
                        return NO_HARDWARE;
                    default:
                        return UNAVAILABLE;
                }
            }
            if (!c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_FINGERPRINT))
                return NO_HARDWARE;
            FingerprintManager fingerprints = c.getSystemService(FingerprintManager.class);
            if (fingerprints == null || !fingerprints.isHardwareDetected()) return NO_HARDWARE;
            return fingerprints.hasEnrolledFingerprints() ? OK : NOT_ENROLLED;
        } catch (RuntimeException e) {
            return UNAVAILABLE;
        }
    }

    static boolean available(Context c) {
        return Device.current(c) == Device.PHONE && status(c) == OK;
    }

    static boolean optedIn(Context c) {
        return c.getSharedPreferences("panel", 0).getBoolean(PhoneProfiles.current(c).key(KEY), false);
    }

    /** On for a phone that can authenticate a fingerprint; what the boot arguments check. */
    static boolean enabled(Context c) {
        return optedIn(c) && available(c);
    }

    static void setOptIn(Context c, boolean on) {
        c.getSharedPreferences("panel", 0).edit()
                .putBoolean(PhoneProfiles.current(c).key(KEY), on).apply();
    }

    /**
     * Asks Android's system biometric prompt to confirm a fingerprint. When the permission
     * has not been granted it requests it and returns without calling [done]; the settings
     * page asks again after the system's answer (answered()).
     */
    @SuppressWarnings("deprecation")
    static void authenticate(Activity a, Result done) {
        if (Device.current(a) != Device.PHONE) {
            done.done(false);
            return;
        }
        int status = status(a);
        if (status == NO_PERMISSION) {
            // Ask Android first; the settings page asks again after the system's answer.
            a.requestPermissions(new String[]{permission()}, REQUEST);
            return;
        }
        if (status != OK) {
            done.done(false);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                BiometricPrompt prompt = new BiometricPrompt.Builder(a)
                        .setTitle(a.getString(R.string.settings_touch_id))
                        .setSubtitle(a.getString(R.string.settings_touch_id_prompt))
                        .setNegativeButtonText(a.getString(android.R.string.cancel))
                        .build();
                prompt.authenticate(new CancellationSignal(), a.getMainExecutor(),
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                                done.done(true);
                            }

                            @Override
                            public void onAuthenticationError(int code, CharSequence message) {
                                done.done(false);
                            }
                        });
                return;
            }
            FingerprintManager fingerprints = a.getSystemService(FingerprintManager.class);
            if (fingerprints == null) {
                done.done(false);
                return;
            }
            fingerprints.authenticate(null, new CancellationSignal(), 0,
                    new FingerprintManager.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(FingerprintManager.AuthenticationResult result) {
                            done.done(true);
                        }

                        @Override
                        public void onAuthenticationError(int code, CharSequence message) {
                            done.done(false);
                        }
                    }, new Handler(Looper.getMainLooper()));
        } catch (RuntimeException e) {
            done.done(false);
        }
    }
}
