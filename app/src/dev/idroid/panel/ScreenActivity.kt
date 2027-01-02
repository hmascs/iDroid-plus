// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import dev.idroid.panel.ui.AppLayout
import dev.idroid.panel.ui.DialogBackdrop
import dev.idroid.panel.ui.GlassPrefs
import dev.idroid.panel.ui.GlassTier
import dev.idroid.panel.ui.IdroidTheme
import dev.idroid.panel.ui.LocalAppLayout
import dev.idroid.panel.ui.LocalGlassStrength
import dev.idroid.panel.ui.LocalGlassTier
import dev.idroid.panel.ui.LocalReduceMotion
import dev.idroid.panel.ui.Palette
import dev.idroid.panel.ui.reduceMotionEnabled
import dev.idroid.panel.ui.ScreenNotices

/** An activity drawn with Compose: in the app's language and colours, and up to the screen's edges. */
abstract class ScreenActivity : ComponentActivity() {
    /** Counts what may have changed what is shown: it is made anew from what is stored. */
    internal var revision by mutableIntStateOf(0)
    internal var look by mutableIntStateOf(ThemePrefs.SYSTEM)
    internal var glassStrength by mutableIntStateOf(GlassPrefs.DEFAULT_STRENGTH)
        private set
    internal var layout by mutableStateOf(AppLayout.GROUPED)
        private set
    internal var reduceMotion by mutableStateOf(false)
        private set

    private var availableTier by mutableStateOf(GlassTier.SOLID)
    private val main = Handler(Looper.getMainLooper())
    private var pendingStrength = false
    private val persistStrength = Runnable {
        pendingStrength = false
        GlassPrefs.setStrength(this, glassStrength)
    }
    private val saver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshTier()
    }
    private val blurSetting = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = refreshTier()
    }
    private val motionSetting = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            reduceMotion = reduceMotionEnabled(this@ScreenActivity)
        }
    }

    private fun refreshTier() {
        // A zero slider value temporarily selects SOLID without another settings lookup.
        availableTier = GlassTier.of(this, 100)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, saver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        contentResolver.registerContentObserver(Settings.Global.getUriFor("disable_window_blurs"), false, blurSetting)
        contentResolver.registerContentObserver(Settings.Secure.getUriFor("high_text_contrast_enabled"), false, blurSetting)
        contentResolver.registerContentObserver(Settings.Secure.getUriFor("accessibility_high_text_contrast_enabled"), false, blurSetting)
        contentResolver.registerContentObserver(Settings.Secure.getUriFor("reduce_transparency"), false, blurSetting)
        contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionSetting)
        reduceMotion = reduceMotionEnabled(this)
        refreshTier()
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(blurSetting)
        contentResolver.unregisterContentObserver(motionSetting)
        unregisterReceiver(saver)
        super.onStop()
    }

    internal val notices = ScreenNotices()
    internal val dialogBackdrop = DialogBackdrop()

    @Composable
    protected abstract fun Content()

    override fun attachBaseContext(base: Context) =
        super.attachBaseContext(AppLanguage.wrap(ThemePrefs.wrap(base)))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        changed()
        setContent {
            val dark = dark(look)
            LaunchedEffect(dark) { bars(dark) }
            val tier = if (glassStrength == 0) GlassTier.SOLID else availableTier
            CompositionLocalProvider(
                LocalGlassTier provides tier,
                LocalGlassStrength provides glassStrength,
                LocalAppLayout provides layout,
                LocalReduceMotion provides reduceMotion,
            ) {
                IdroidTheme(dark) {
                    Content()
                    notices.Host()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        if (AppLanguage.needsRefresh(this)) recreate() else changed()
    }

    internal fun changed() {
        look = ThemePrefs.mode(this)
        layout = AppLayout.of(this)
        reduceMotion = reduceMotionEnabled(this)
        if (!pendingStrength) glassStrength = GlassPrefs.strength(this)
        refreshTier()
        revision++
    }

    internal fun changeGlassStrength(value: Int) {
        if (glassStrength == value) return
        glassStrength = value
        pendingStrength = true
        main.removeCallbacks(persistStrength)
        main.postDelayed(persistStrength, 150)
    }

    override fun onPause() {
        if (pendingStrength) {
            main.removeCallbacks(persistStrength)
            persistStrength.run()
        }
        super.onPause()
    }

    internal fun dark(mode: Int) = ThemePrefs.isDark(this, mode)

    private fun bars(dark: Boolean) {
        val clear = android.graphics.Color.TRANSPARENT
        val style = SystemBarStyle.auto(clear, clear) { dark }
        enableEdgeToEdge(style, style)
        window.setBackgroundDrawable(
            ColorDrawable((if (dark) Palette.Dark else Palette.Light).background.toArgb()),
        )
    }
}
