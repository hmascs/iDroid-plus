// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.idroid.panel.Dialogs
import dev.idroid.panel.Pages
import dev.idroid.panel.R
import dev.idroid.panel.ScreenActivity
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.progressiveBlurBackdrop
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.scaffold.GlasmioOverscrollHost
import io.github.neoruaa.glasmio.scaffold.GlasmioScaffold
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioFlingBehavior
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBar
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBarStyle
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
    val activity = Dialogs.activity(LocalContext.current) as? ScreenActivity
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
                overlayContent = { page ->
                    DisposableEffect(activity, page) {
                        activity?.dialogBackdrop?.page = page
                        onDispose {
                            val source = activity?.dialogBackdrop
                            if (source?.page === page) source.page = null
                        }
                    }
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
internal fun PageScroll(scroll: ScrollState, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    GlasmioOverscrollHost(modifier) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll, flingBehavior = rememberGlasmioFlingBehavior()),
            content = content)
    }
}

@Composable
internal fun LargeTitle(title: String, back: Boolean, modifier: Modifier) {
    GlasmioTopBar(
        title, modifier.semantics { heading() }.padding(top = if (back) 0.dp else 12.dp),
        style = if (back || LocalDensity.current.fontScale > 1.2f)
            GlasmioTopBarStyle.LargeTitle else GlasmioTopBarStyle.CompactLargeTitle,
    )
}

@Composable
internal fun PageTopBar(
    title: String, back: String, pop: (() -> Unit)?, scrolled: Boolean,
    collapse: () -> Float, modifier: Modifier,
) {
    val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    if (LocalGlassTier.current != GlassTier.SOLID) {
        Box(Modifier.fillMaxWidth().height(top + 74.dp)
            .progressiveBlurBackdrop(LocalGlassBackdrop.current, active = scrolled, alpha = collapse))
    }
    TopFade(72.dp, collapse)
    GlasmioTopBar(
        title = if (scrolled) title else "", modifier = modifier,
        collapseProgressProvider = collapse,
        navigation = pop?.let { go -> { GlassButton(Signs.Back, back, onClick = go) } },
    )
}

@Composable
internal fun BarShade(modifier: Modifier) {
    val backdrop = LocalGlassBackdrop.current
    val ground = LocalPalette.current.background
    val blur = if (LocalGlassTier.current == GlassTier.SOLID) Modifier else
        Modifier.progressiveBlurBackdrop(backdrop, active = true, alpha = { 1f }, maxRadius = 12.dp, bottomEdge = true)
    Box(modifier.then(blur).background(Brush.verticalGradient(
        0f to ground.copy(alpha = 0f), .55f to ground.copy(alpha = .56f), 1f to ground,
    )))
}

@Composable
internal fun SettingsTabs(selected: Pages, select: (Pages) -> Unit, reselect: () -> Unit) {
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
    val horizontal = LocalConfiguration.current.screenWidthDp >= 600 && LocalDensity.current.fontScale < 1.6f
    GlasmioNavigationBar(
        style = if (horizontal) GlasmioNavigationBarStyle.Horizontal else GlasmioNavigationBarStyle.Portrait,
        equalHorizontalTabs = horizontal, onReselect = { reselect() },
        items = items, selectedKey = selected, onSelected = select, onExpand = {},
        compactProgress = remember { mutableFloatStateOf(0f) }, compactSize = 50.dp,
        modifier = Modifier.fillMaxWidth(),
    )
}
