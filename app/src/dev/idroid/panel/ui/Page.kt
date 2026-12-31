// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val LocalOverlay = staticCompositionLocalOf<Overlay> { error("no Screen") }

/** A list stretched over a tablet reads worse than one with margins. */
private val COLUMN = 600.dp
internal val BAR = 62.dp

internal fun Modifier.column() = widthIn(max = COLUMN).fillMaxWidth()

/** The margins a column keeps from the sides of the screen. */
@Composable
internal fun Modifier.sides(): Modifier {
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    return padding(
        start = insets.calculateStartPadding(direction) + 16.dp,
        end = insets.calculateEndPadding(direction) + 16.dp,
    )
}

/** What scrolls fades out under the status bar and the [bar] of buttons below it. */
@Composable
internal fun TopFade(bar: Dp = BAR) {
    val ground = LocalPalette.current.background
    val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    Box(
        Modifier.fillMaxWidth().height(top + bar).background(
            Brush.verticalGradient(0f to ground, .8f to ground.copy(alpha = .96f), 1f to ground.copy(alpha = 0f)),
        ),
    )
}
