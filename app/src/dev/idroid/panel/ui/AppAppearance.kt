// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
    val palette = LocalPalette.current
    val cards = LocalAppLayout.current == AppLayout.CARDS
    Canvas(modifier) {
        drawRect(palette.background)
        if (cards) {
            val blue = if (palette.dark) Color(0xFF22458A) else Color(0xFFAECFFF)
            val warm = if (palette.dark) Color(0xFF432575) else Color(0xFFFFC8AC)
            val extent = size.minDimension.coerceAtLeast(1f)
            drawRect(Brush.radialGradient(listOf(blue, blue.copy(alpha = 0f)),
                Offset(size.width * .08f, size.height * .18f), extent * .93f))
            drawRect(Brush.radialGradient(listOf(warm, warm.copy(alpha = 0f)),
                Offset(size.width * .91f, size.height * .44f), extent * .78f))
        }
    }
}
