// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import dev.idroid.panel.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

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

/**
 * The app's background: slow, pale colour blobs drifting over the palette's ground.
 *
 * They are drawn as soft radial gradients, a few at a time on one Canvas, so they stay cheap
 * under the glass (the glass samples this layer) and remain legible behind rows and cards.
 * Light mode uses pale pastels on white; dark mode uses dim, desaturated glows on black.
 */
@Composable
internal fun ScreenBackground(modifier: Modifier = Modifier.fillMaxSize()) {
    val palette = LocalPalette.current
    val motion = rememberInfiniteTransition(label = "backdrop")
    // One slow, continuous cycle: every blob is a periodic function of it, so wrapping at 1 is seamless.
    val time by motion.animateFloat(
        0f, 1f, infiniteRepeatable(tween(48000, easing = LinearEasing)),
        label = "backdrop-time",
    )
    // A second, reversing drift keeps the paths from looking like clockwork.
    val drift by motion.animateFloat(
        0f, 1f, infiniteRepeatable(tween(19000, easing = LinearEasing), RepeatMode.Reverse),
        label = "backdrop-drift",
    )
    val blobs: List<Color> = if (palette.dark) listOf(
        Color(0xFF3B6EA8), Color(0xFF8A4A78), Color(0xFF5B4FA8),
        Color(0xFF2E7A68), Color(0xFF9A6A3A), Color(0xFF3F7F9E),
    ) else listOf(
        Color(0xFFA9D4FF), Color(0xFFF6C7DD), Color(0xFFD3C8FF),
        Color(0xFFBDEBD6), Color(0xFFFFDDB0), Color(0xFFBEE6F5),
    )
    val strength = if (palette.dark) .42f else .55f
    Canvas(modifier) {
        drawRect(palette.background)
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val unit = minOf(w, h)
        val t = time + drift * .04f
        blobs.forEachIndexed { i, colour ->
            val angle = (t + i * .173f) * 2f * PI.toFloat()
            val phase = i * 1.31f
            // Lissajous-like paths with different frequencies keep blobs apart most of the time.
            // Integer frequencies make every path seamless when the 48 s clock wraps.
            val cx = w * (.5f + .34f * cos(angle * (1 + i % 3) + phase) * sin(angle + i))
            val cy = h * (.5f + .33f * sin(angle * (1 + (i + 1) % 3) + phase * .7f))
            val radius = unit * (.50f + .10f * sin(angle * 2 + i))
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colour.copy(alpha = strength * .90f),
                        colour.copy(alpha = strength * .48f),
                        colour.copy(alpha = 0f),
                    ),
                    center = Offset(cx, cy),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(cx, cy),
            )
        }
    }
}
