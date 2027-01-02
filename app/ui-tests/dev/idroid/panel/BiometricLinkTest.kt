// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class BiometricLinkTest {
    @Test fun touchIdRequiresPluginConsentAndHonorsExplicitOptOut() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("panel", 0)
        val profile = PhoneProfiles.current(app)
        val main = profile.key("guestTouchId")
        val plugin = profile.key("guestTouchIdMesa")
        val explicit = profile.key("guestTouchIdExplicit")
        assertTrue(BiometricLink.supported(app))
        assertFalse(BiometricLink.enabled(app))
        prefs.edit().putBoolean(main, true).putBoolean(explicit, true).apply()
        assertFalse(BiometricLink.enabled(app))
        prefs.edit().putBoolean(plugin, true).apply()
        assertTrue(BiometricLink.enabled(app))
        prefs.edit().putBoolean(main, false).apply()
        assertFalse(BiometricLink.enabled(app))
        prefs.edit().remove(explicit).apply()
        assertTrue(BiometricLink.enabled(app))

        BiometricLink.setOptIn(app, false)
        assertFalse(BiometricLink.enabled(app))
        assertFalse(prefs.getBoolean(plugin, true))
        BiometricLink.setOptIn(app, true)
        assertTrue(BiometricLink.enabled(app))
        assertTrue(prefs.getBoolean(main, false) && prefs.getBoolean(plugin, false))
    }
}
