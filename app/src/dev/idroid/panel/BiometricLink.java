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

/**
 * The phone's fingerprint, for iOS's Touch ID.
 *
 * Touch ID is on by default for phones: ikernel boots with --touch-id and publishes
 * /arm-io/mesa so MobileGestalt answers touch-id (HasMesa) yes, and the guest's
 * biometrickitd gets the Mesa/SE3-compatible plugin. The Android prompt is therefore
 * available from iOS's own "Touch ID & Passcode" entry without first flipping a switch in
 * iDroid. The Settings switch remains as an opt-out; without a sensor, an enrolment, the
 * permission or Android 11's biometric API it is shown greyed out and cannot be changed.
 */
final class BiometricLink {
    private static final String KEY = "guestTouchId";
    // 27.2.1: the K90 Mesa plugin is built against 23G90 (iOS 26.6.2) BiometricKit and can
    // leave biometrickitd unhealthy there (which takes fontservicesd/iconservicesagent down
    // with it: no home labels, Settings and apps blank). Keep the native module opt-in and
    // off by default, while --touch-id / HasMesa stays controlled by the main switch.
    private static final String KEY_MESA = "guestTouchIdMesa";
    // Set only when the user flips the switch. Earlier builds wrote KEY=false by themselves
    // on HardwarePage.shown() whenever Android had no enrolled fingerprint, so a stored false
    // without this flag must not override today's on-by-default behaviour.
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

    /** Touch ID resources are staged on every phone; the switch only lets the user opt out. */
    static boolean supported(Context c) {
        return Device.current(c) == Device.PHONE && Build.VERSION.SDK_INT >= 30;
    }

    static boolean optedIn(Context c) {
        String key = PhoneProfiles.current(c).key(KEY);
        String explicit = PhoneProfiles.current(c).key(KEY_EXPLICIT);
        android.content.SharedPreferences p = c.getSharedPreferences("panel", 0);
        if (!p.getBoolean(explicit, false)) return true;
        return p.getBoolean(key, true);
    }

    /**
     * On by default on every phone, whether or not Android currently has an enrollment or
     * the permission: the guest's system Touch ID entry must exist and its plugin must be
     * staged, and the actual fingerprint request is forwarded to Android's prompt when used.
     */
    static boolean enabled(Context c) {
        return supported(c) && optedIn(c);
    }

    static void setOptIn(Context c, boolean on) {
        c.getSharedPreferences("panel", 0).edit()
                .putBoolean(PhoneProfiles.current(c).key(KEY), on)
                .putBoolean(PhoneProfiles.current(c).key(KEY_EXPLICIT), true).apply();
    }

    /** Whether the guest-side Mesa plugin and its biometrickitd job may be staged. */
    static boolean mesaPluginEnabled(Context c) {
        return c.getSharedPreferences("panel", 0)
                .getBoolean(PhoneProfiles.current(c).key(KEY_MESA), false);
    }

    static void setMesaPluginEnabled(Context c, boolean on) {
        c.getSharedPreferences("panel", 0).edit()
                .putBoolean(PhoneProfiles.current(c).key(KEY_MESA), on).apply();
    }

    /** Whether the guest Touch ID plugin should be present in the staged root. */
    static boolean nativePluginEnabled(Context c) {
        return enabled(c) && mesaPluginEnabled(c);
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
        if (Device.current(a) != Device.PHONE || status(a) != OK) {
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
