// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

/**
 * What every screen is made of: [behind], which the glass shows, what floats [over] it, and over
 * both what an [Overlay] shows.
 */
@Composable
internal fun Screen(
    overlay: Overlay = remember { Overlay() }, behind: @Composable BoxScope.() -> Unit,
    over: @Composable BoxScope.() -> Unit,
) {
    val modal = overlay.shown != null
    val palette = LocalPalette.current
    val backdrop = rememberLayerBackdrop()
    CompositionLocalProvider(LocalBackdrop provides backdrop, LocalOverlay provides overlay) {
        Box(Modifier.fillMaxSize().background(palette.background)) {
            Box(
                Modifier.fillMaxSize()
                    .then(if (modal) Modifier.clearAndSetSemantics { } else Modifier),
            ) {
                Box(
                    Modifier.fillMaxSize().layerBackdrop(backdrop),
                ) {
                    // A control recorded into this layer must never sample the same layer.
                    // Only the bar and overlays outside the recording can use the page.
                    CompositionLocalProvider(LocalBackdrop provides null) {
                        ScreenBackground()
                        behind()
                    }
                }
                over()
            }
            OverlayHost(overlay)
        }
    }
    BackHandler(modal) { overlay.dismiss() }
}

@Composable
internal fun PageScroll(scroll: ScrollState, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.verticalScroll(scroll), content = content)

@Composable
internal fun LargeTitle(title: String, back: Boolean, modifier: Modifier) {
    Text(title, modifier.padding(start = 16.dp, end = 16.dp, top = if (back) BAR else 18.dp)
        .semantics { heading() }, Type.largeTitle)
}

@Composable
internal fun PageTopBar(
    title: String, back: String, pop: (() -> Unit)?, scrolled: Boolean,
    collapse: () -> Float, modifier: Modifier,
) {
    TopFade(72.dp, collapse)
    Box(modifier.height(54.dp).padding(horizontal = 16.dp)) {
        pop?.let { GlassButton(Signs.Back, back, Modifier.align(Alignment.CenterStart), it) }
        if (scrolled) Text(
            title, Modifier.align(Alignment.Center).padding(horizontal = 50.dp)
                .graphicsLayer { alpha = collapse() }.clearAndSetSemantics { },
            Type.headline, align = TextAlign.Center, maxLines = 1, shrink = true,
        )
    }
}

@Composable
internal fun BarShade(modifier: Modifier) {
    val ground = LocalPalette.current.background
    Box(modifier.background(Brush.verticalGradient(listOf(ground.copy(alpha = 0f), ground))))
}
