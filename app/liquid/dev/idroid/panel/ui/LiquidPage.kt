// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.idroid.panel.Pages
import dev.idroid.panel.R
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.scaffold.GlasmioScaffold
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBar
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import io.github.neoruaa.glasmio.ui.GlasmioTopBar
import io.github.neoruaa.glasmio.ui.GlasmioTopBarStyle

/** Only floating controls sample the page. Controls in the page sample the outer background. */
@Composable
internal fun Screen(
    overlay: Overlay = remember { Overlay() },
    behind: @Composable BoxScope.() -> Unit,
    over: @Composable BoxScope.() -> Unit,
) {
    val background = LocalGlassBackdrop.current
    val modal = overlay.shown != null
    CompositionLocalProvider(LocalOverlay provides overlay) {
        GlasmioScaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0, 0, 0, 0)) {
            GlasmioBackdropHost(
                modifier = Modifier.fillMaxSize(),
                sampledContent = {
                    GlasmioBackdropProvider(background) {
                        Box(Modifier.fillMaxSize().then(if (modal) Modifier.clearAndSetSemantics {} else Modifier)) {
                            ScreenBackground()
                            behind()
                        }
                    }
                },
                overlayContent = {
                    Box(Modifier.fillMaxSize().then(if (modal) Modifier.clearAndSetSemantics {} else Modifier),
                        content = over)
                    OverlayHost(overlay)
                },
            )
        }
    }
    BackHandler(modal) { overlay.dismiss() }
}

@Composable
fun Page(
    title: String,
    back: String,
    onBack: (() -> Unit)?,
    bar: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val top = insets.calculateTopPadding()
    val bottom = insets.calculateBottomPadding()
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    var barHeight by remember { mutableIntStateOf(0) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(.86f, 420f)) }
    val threshold = with(density) { 54.dp.toPx() }
    val collapse = remember(scroll, threshold) { { (scroll.value / threshold).coerceIn(0f, 1f) } }
    Screen(behind = {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).sides()
                .padding(top = top, bottom = bottom + 32.dp + with(density) { barHeight.toDp() }),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.column().graphicsLayer {
                    alpha = enter.value.coerceIn(0f, 1f)
                    translationX = (1f - enter.value) * (if (rtl) -1f else 1f) * size.width * .1f
                },
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                GlasmioTopBar(
                    title, Modifier.semantics { heading() }.graphicsLayer { alpha = 1f - collapse() },
                    style = GlasmioTopBarStyle.LargeTitle,
                )
                content()
            }
        }
    }) {
        TopFade()
        GlasmioTopBar(
            title = title,
            modifier = Modifier.padding(top = top).sides().column().align(Alignment.TopCenter),
            collapseProgressProvider = collapse,
            navigation = onBack?.let { go -> { GlassButton(Signs.Back, back, onClick = go) } },
        )
        AnimatedVisibility(
            visible = bar != null,
            modifier = Modifier.align(Alignment.BottomCenter).sides().padding(bottom = bottom + 10.dp)
                .column().onSizeChanged { barHeight = it.height },
            enter = slideInVertically(spring(.82f, 460f)) { it } + fadeIn(),
            exit = slideOutVertically(spring(.92f, 520f)) { it } + fadeOut(),
        ) {
            val last = remember { arrayOfNulls<@Composable () -> Unit>(1) }
            if (bar != null) last[0] = bar
            last[0]?.invoke()
        }
    }
}

@Composable
internal fun SettingsTabs(selected: Pages, select: (Pages) -> Unit) {
    val home = stringResource(R.string.settings_title)
    val device = stringResource(R.string.settings_device)
    val support = stringResource(R.string.tab_support)
    val layout = LocalAppLayout.current
    val items = remember(layout, home, device, support) {
        val settings = GlasmioTabItem(Pages.MAIN, home, SfSymbol.Gearshape)
        val systems = GlasmioTabItem(Pages.DEVICE, device, SfSymbol.Layers)
        if (layout == AppLayout.CARDS) listOf(systems, settings)
        else listOf(settings, systems, GlasmioTabItem(Pages.SUPPORT, support, SfSymbol.InfoCircle))
    }
    GlasmioNavigationBar(
        items = items, selectedKey = selected, onSelected = select, onExpand = {},
        compactProgress = remember { mutableFloatStateOf(0f) }, compactSize = 50.dp,
        modifier = Modifier.fillMaxWidth(),
    )
}
