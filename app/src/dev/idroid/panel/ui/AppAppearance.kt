// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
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

/** True when Android's Remove animations / animator scale is off; custom motion should snap. */
internal val LocalReduceMotion = staticCompositionLocalOf { false }

internal fun reduceMotionEnabled(context: Context): Boolean = try {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
} catch (_: Exception) {
    false
}

private val paleBlobs = listOf(
    Color(0xFFA9D4FF), Color(0xFFF6C7DD), Color(0xFFD3C8FF),
    Color(0xFFBDEBD6), Color(0xFFFFDDB0), Color(0xFFBEE6F5),
)
private val darkBlobs = listOf(
    Color(0xFF3B6EA8), Color(0xFF8A4A78), Color(0xFF5B4FA8),
    Color(0xFF2E7A68), Color(0xFF9A6A3A), Color(0xFF3F7F9E),
)

/** Pre-faded colour stops: only the blobs' centres change per frame, never their colours. */
private fun blobStops(dark: Boolean): List<List<Color>> {
    val colours = if (dark) darkBlobs else paleBlobs
    val strength = if (dark) .42f else .55f
    return colours.map { colour ->
        listOf(
            colour.copy(alpha = strength * .90f),
            colour.copy(alpha = strength * .48f),
            Color.Transparent,
        )
    }
}

/** Draws the ground, the six drifting blobs, and a thin veil of the ground colour to keep them pale. */
private fun DrawScope.paintBackdrop(palette: Palette, stops: List<List<Color>>, t: Float) {
    drawRect(palette.background)
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val unit = minOf(w, h)
    stops.forEachIndexed { i, colours ->
        val angle = (t + i * .173f) * 2f * PI.toFloat()
        val phase = i * 1.31f
        // Lissajous-like paths; integer frequencies keep each path seamless when the clock wraps.
        val cx = w * (.5f + .34f * cos(angle * (1 + i % 3) + phase) * sin(angle + i))
        val cy = h * (.5f + .33f * sin(angle * (1 + (i + 1) % 3) + phase * .7f))
        val radius = unit * (.50f + .10f * sin(angle * 2 + i))
        drawCircle(
            brush = Brush.radialGradient(colors = colours, center = Offset(cx, cy), radius = radius),
            radius = radius,
            center = Offset(cx, cy),
        )
    }
    // A veil of the ground colour softens the blobs further and keeps text contrast steady.
    drawRect(palette.background.copy(alpha = if (palette.dark) .12f else .18f))
}

private fun animationsEnabled(context: android.content.Context): Boolean {
    val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    return scale != 0f
}

/**
 * The app's background: slow, pale colour blobs drifting over the palette's ground.
 *
 * They are drawn as soft radial gradients, a few at a time on one Canvas, so they stay cheap
 * under the glass (the glass samples this layer) and remain legible behind rows and cards.
 * Animation time is read inside the draw phase only, so a frame redraws the Canvas without
 * recomposing the screen around it. With system animations off (or in a preview) it is a still
 * frame of the same picture. Light mode uses pale pastels on white; dark mode uses dim glows.
 */
@Composable
internal fun ScreenBackground(modifier: Modifier = Modifier.fillMaxSize()) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val stops = remember(palette.dark) { blobStops(palette.dark) }
    val motionOff = remember(context) { !animationsEnabled(context) }
    val still = LocalInspectionMode.current || motionOff
    if (still) {
        Canvas(modifier) { paintBackdrop(palette, stops, .18f) }
        return
    }
    val motion = rememberInfiniteTransition(label = "backdrop")
    // One slow, continuous cycle; a second, reversing drift keeps the paths from looking like clockwork.
    val clock = motion.animateFloat(
        0f, 1f, infiniteRepeatable(tween(48000, easing = LinearEasing)),
        label = "backdrop-time",
    )
    val drift = motion.animateFloat(
        0f, 1f, infiniteRepeatable(tween(19000, easing = LinearEasing), RepeatMode.Reverse),
        label = "backdrop-drift",
    )
    Canvas(modifier) { paintBackdrop(palette, stops, clock.value + drift.value * .04f) }
}
