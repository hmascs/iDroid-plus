// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Context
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import dev.idroid.panel.ui.AppLayout
import dev.idroid.panel.ui.GlassPrefs
import dev.idroid.panel.ui.GlassTier
import dev.idroid.panel.ui.IdroidTheme
import dev.idroid.panel.ui.LocalAppLayout
import dev.idroid.panel.ui.LocalGlassStrength
import dev.idroid.panel.ui.LocalGlassTier
import dev.idroid.panel.ui.Palette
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

    internal val notices = ScreenNotices()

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
            val tier = remember(revision, glassStrength) { GlassTier.of(this, glassStrength) }
            CompositionLocalProvider(
                LocalGlassTier provides tier,
                LocalGlassStrength provides glassStrength,
                LocalAppLayout provides layout,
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
        glassStrength = GlassPrefs.strength(this)
        revision++
    }

    internal fun changeGlassStrength(value: Int) {
        if (glassStrength == value) return
        glassStrength = value
        GlassPrefs.setStrength(this, value)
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
