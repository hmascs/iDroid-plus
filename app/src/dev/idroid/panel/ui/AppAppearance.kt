// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import dev.idroid.panel.R

internal enum class AppLayout(val title: Int, val detail: Int) {
    GROUPED(R.string.layout_grouped, R.string.layout_grouped_detail),
    CARDS(R.string.layout_cards, R.string.layout_cards_detail),
    ;

    companion object {
        fun of(c: Context): AppLayout {
            val key = prefs(c).getString("layout", null)
            return entries.firstOrNull { it.name == key } ?: GROUPED
        }
    }

    fun save(c: Context) = prefs(c).edit().putString("layout", name).apply()
}

internal object GlassPrefs {
    const val DEFAULT_STRENGTH = 50

    fun enabled(c: Context): Boolean = prefs(c).getBoolean("glass_enabled", true)
    fun strength(c: Context): Int = prefs(c).getInt("glass_strength", DEFAULT_STRENGTH).coerceIn(0, 100)

    fun enable(c: Context, enabled: Boolean) = prefs(c).edit().putBoolean("glass_enabled", enabled).apply()

    fun setStrength(c: Context, strength: Int) =
        prefs(c).edit().putInt("glass_strength", strength.coerceIn(0, 100)).apply()
}

private fun prefs(c: Context) = c.getSharedPreferences("app-appearance", Context.MODE_PRIVATE)

internal val LocalAppLayout = staticCompositionLocalOf { AppLayout.GROUPED }
internal val LocalGlassStrength = staticCompositionLocalOf { GlassPrefs.DEFAULT_STRENGTH }

@Composable
internal fun ScreenBackground(modifier: Modifier = Modifier.fillMaxSize()) {
    Box(modifier.background(LocalPalette.current.background))
}
