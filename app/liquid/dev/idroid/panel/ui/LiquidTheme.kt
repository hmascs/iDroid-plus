// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import dev.idroid.panel.Dialogs
import dev.idroid.panel.ScreenActivity
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.core.glasmioColorScheme
import io.github.neoruaa.glasmio.core.glasmioTypography
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.rememberCrossWindowBackdrop
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import io.github.neoruaa.glasmio.ui.GlasmioToastHost
import io.github.neoruaa.glasmio.ui.GlasmioToastHostState

internal const val hasLiquidGlass = true


/** The current page recording belongs to this window only. Never retain a layer across recreation. */
internal class DialogBackdrop {
    var page by mutableStateOf<Backdrop?>(null)
}

@Composable
internal fun PlatformTheme(dark: Boolean, content: @Composable () -> Unit) {
    val tier = LocalGlassTier.current
    val palette = LocalPalette.current
    val fonts = LocalFonts.current
    val scheme = remember(palette) { glasmioColorScheme(dark, palette.tint).copy(background = palette.background) }
    val colors = remember(palette) {
        defaultGlassColors(dark, palette.tint).copy(
            groupedBackground = palette.background, elevatedBackground = palette.card,
            content = palette.ink, secondaryContent = palette.secondary,
            destructive = palette.danger, separator = palette.separator,
            prominentContainer = Palette.Action.copy(alpha = .94f),
        )
    }
    GlasmioTheme(
        isDark = dark,
        colorScheme = scheme,
        colors = colors,
        typography = remember(fonts) {
            val type = glasmioTypography(fonts.of(null))
            type.copy(
                headlineLarge = type.headlineLarge.copy(fontFamily = fonts.of(FontWeight.Bold)),
                titleMedium = type.titleMedium.copy(fontFamily = fonts.of(FontWeight.SemiBold)),
            )
        },
        appearance = GlassAppearance(
            liquidGlassEnabled = tier == GlassTier.LENS,
            reduceTransparency = tier == GlassTier.SOLID,
            glassDiffusion = 1f - LocalGlassStrength.current / 100f,
        ),
    ) {
        when {
            LocalEmbedded.current -> GlasmioBackdropProvider(emptyBackdrop(), content)
            LocalDialogWindow.current -> {
                val owner = Dialogs.activity(LocalContext.current) as? ScreenActivity
                val page = owner?.dialogBackdrop?.page ?: emptyBackdrop()
                // A ComponentDialog has a different Compose root. Window coordinates keep
                // the sampled pixels aligned during IME resize, rotation and sheet motion.
                GlasmioBackdropProvider(rememberCrossWindowBackdrop(page), content)
            }
            else -> GlasmioBackdropHost(
                modifier = Modifier.fillMaxSize(),
                // The uniform-fill overload lets Glasmio reuse stationary material as rows scroll.
                sampledColor = palette.background,
                overlayContent = { content() },
            )
        }
    }
}

internal class ScreenNotices {
    private val state = GlasmioToastHostState()

    fun show(context: Context, message: String) = state.show(message, durationMillis = 3500)
    @Composable fun Host() = GlasmioToastHost(state)
}
