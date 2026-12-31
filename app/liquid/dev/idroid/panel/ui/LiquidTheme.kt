// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import io.github.neoruaa.glasmio.ui.GlasmioToastHost
import io.github.neoruaa.glasmio.ui.GlasmioToastHostState

internal const val hasLiquidGlass = true

internal val LocalDialogWindow = staticCompositionLocalOf { false }

@Composable
internal fun PlatformTheme(dark: Boolean, content: @Composable () -> Unit) {
    val tier = LocalGlassTier.current
    GlasmioTheme(
        isDark = dark,
        appearance = GlassAppearance(
            liquidGlassEnabled = tier == GlassTier.LENS,
            reduceTransparency = tier == GlassTier.SOLID,
            glassDiffusion = 1f - LocalGlassStrength.current / 100f,
        ),
    ) {
        if (LocalEmbedded.current) GlasmioBackdropProvider(emptyBackdrop(), content)
        else GlasmioBackdropHost(
            modifier = Modifier.fillMaxSize(),
            sampledContent = { if (!LocalDialogWindow.current) ScreenBackground() else Box(Modifier.fillMaxSize()) },
            overlayContent = { content() },
        )
    }
}

internal class ScreenNotices {
    private val state = GlasmioToastHostState()

    fun show(context: Context, message: String) = state.show(message, durationMillis = 3500)
    @Composable fun Host() = GlasmioToastHost(state)
}
