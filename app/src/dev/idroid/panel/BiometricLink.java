// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;

/** One choice per phone controls the Android prompt, guest driver and Mesa service. */
final class BiometricLink {
    private static final String KEY = "guestTouchId";
    // Preserve consent to the experimental plugin. Previous versions advertised Touch ID
    // by default even when the service needed for all fingerprint requests was disabled.
    private static final String KEY_MESA = "guestTouchIdMesa";
    private static final String KEY_EXPLICIT = "guestTouchIdExplicit";
    static final int REQUEST = 397;

    static final int OK = 0, NO_HARDWARE = 1, NOT_ENROLLED = 2, NO_PERMISSION = 3, UNAVAILABLE = 4;

    interface Result {
        void done(boolean ok);
    }

    private BiometricLink() {}

    /** The permission Android 11 and up uses for the system biometric prompt. */
    static String permission() {
        return Manifest.permission.USE_BIOMETRIC;
    }

    /** Whether Android can authenticate a fingerprint now, and why not when it cannot. */
    static int status(Context c) {
        if (Build.VERSION.SDK_INT < 30) return UNAVAILABLE;
        try {
            if (c.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED)
                return NO_PERMISSION;
            return status30(c);
        } catch (RuntimeException e) {
            return UNAVAILABLE;
        }
    }

    @TargetApi(30)
    private static int status30(Context c) {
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

    static boolean available(Context c) {
        return Device.current(c) == Device.PHONE && status(c) == OK;
    }

    static boolean supported(Context c) {
        return Device.current(c) == Device.PHONE && Build.VERSION.SDK_INT >= 30;
    }

    static boolean enabled(Context c) {
        if (!supported(c)) return false;
        PhoneProfile profile = PhoneProfiles.current(c);
        android.content.SharedPreferences prefs = c.getSharedPreferences("panel", 0);
        // A legacy automatic false was written when Android had no enrollment.
        boolean optedOut = prefs.getBoolean(profile.key(KEY_EXPLICIT), false)
                && !prefs.getBoolean(profile.key(KEY), true);
        return !optedOut && prefs.getBoolean(profile.key(KEY_MESA), false);
    }

    static void setOptIn(Context c, boolean on) {
        PhoneProfile profile = PhoneProfiles.current(c);
        c.getSharedPreferences("panel", 0).edit()
                .putBoolean(profile.key(KEY), on)
                .putBoolean(profile.key(KEY_EXPLICIT), true)
                .putBoolean(profile.key(KEY_MESA), on).apply();
    }

    /**
     * Asks Android's system biometric prompt to confirm a fingerprint. When the permission
     * has not been granted it requests it and returns without calling [done]; the settings
     * page asks again after the system's answer (answered()).
     */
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
            authenticate30(a, done);
        } catch (RuntimeException e) {
            done.done(false);
        }
    }

    /**
     * Like [authenticate], for the guest's biometrickitd (BiometricHost): asks for a
     * fingerprint and returns the signal that cancels the prompt. It never requests the
     * permission (the settings switch does); without it the answer is false. Must be called
     * on the UI thread. [done] is called at most once, on the UI thread.
     */
    static CancellationSignal authenticateCancellable(Activity a, Result done) {
        if (!enabled(a) || status(a) != OK) {
            done.done(false);
            return null;
        }
        try {
            return authenticate30(a, done);
        } catch (RuntimeException e) {
            done.done(false);
            return null;
        }
    }

    @TargetApi(30)
    private static CancellationSignal authenticate30(Activity a, Result done) {
        CancellationSignal cancel = new CancellationSignal();
        final boolean[] finished = new boolean[1];
        final java.util.function.Consumer<Boolean> finish = ok -> {
            synchronized (finished) {
                if (finished[0]) return;
                finished[0] = true;
            }
            done.done(ok);
        };
        BiometricPrompt prompt = new BiometricPrompt.Builder(a)
                .setTitle(a.getString(R.string.settings_touch_id))
                .setSubtitle(a.getString(R.string.settings_touch_id_prompt))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .setNegativeButton(a.getString(android.R.string.cancel), a.getMainExecutor(),
                        (dialog, which) -> finish.accept(false))
                .build();
        prompt.authenticate(cancel, a.getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        finish.accept(true);
                    }

                    @Override
                    public void onAuthenticationError(int code, CharSequence message) {
                        finish.accept(false);
                    }
                });
        return cancel;
    }
}
