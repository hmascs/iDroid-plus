// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.staticCompositionLocalOf

/** How much of glass this phone draws. */
enum class GlassTier {
    /** What is behind, blurred, bent at the edge and lit: Android 13's shaders. */
    LENS,
    /** Blurred and lit: Android 12. */
    BLUR,
    /** Nothing shows through: before Android 12, or where the user wants no such effects. */
    SOLID;

    companion object {
        internal fun supported(): Boolean =
            hasLiquidGlass && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        fun of(c: Context, strength: Int = GlassPrefs.strength(c)): GlassTier = when {
            !GlassPrefs.enabled(c) || strength == 0 || blurOff(c) || reducedTransparency(c) -> SOLID
            supported() -> LENS
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> BLUR
            else -> SOLID
        }

        /** Android's own switch for blurs, and its power saver, which turns them off as well. */
        private fun blurOff(c: Context): Boolean {
            if (c.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true) return true
            if (c.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return true
            return try {
                Settings.Global.getInt(c.contentResolver, "disable_window_blurs", 0) == 1
            } catch (_: SecurityException) {
                false
            }
        }

        /**
         * Accessibility high-contrast text and vendor / accessibility "reduce transparency" switches.
         * The keys are read defensively because they differ by OEM; any positive signal makes glass
         * fully opaque rather than guessing from blur availability alone.
         */
        private fun reducedTransparency(c: Context): Boolean {
            val cr = c.contentResolver
            fun secure(key: String) = try {
                Settings.Secure.getInt(cr, key, 0) == 1
            } catch (_: Exception) {
                false
            }
            fun global(key: String) = try {
                Settings.Global.getInt(cr, key, 0) == 1
            } catch (_: Exception) {
                false
            }
            return secure("high_text_contrast_enabled") ||
                secure("accessibility_high_text_contrast_enabled") ||
                secure("reduce_transparency") ||
                global("high_text_contrast_enabled")
        }
    }
}

val LocalGlassTier = staticCompositionLocalOf { GlassTier.SOLID }
