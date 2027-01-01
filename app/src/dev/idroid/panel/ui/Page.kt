// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

val LocalOverlay = staticCompositionLocalOf<Overlay> { error("no Screen") }

private val COLUMN = 600.dp
internal val BAR = 62.dp

internal fun Modifier.column() = widthIn(max = COLUMN).fillMaxWidth()

/** Apply the cutout and gesture insets once, including in landscape and RTL. */
@Composable
internal fun Modifier.sides(margin: Dp = 16.dp): Modifier {
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    return padding(
        start = insets.calculateStartPadding(direction) + margin,
        end = insets.calculateEndPadding(direction) + margin,
    )
}

@Composable
internal fun TopFade(bar: Dp = BAR, progress: () -> Float = { 1f }) {
    val ground = LocalPalette.current.background
    val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    Box(
        Modifier.fillMaxWidth().height(top + bar).graphicsLayer { alpha = progress().coerceIn(0f, 1f) }
            .background(Brush.verticalGradient(0f to ground, .72f to ground.copy(alpha = .97f), 1f to ground.copy(alpha = 0f))),
    )
}

/** The outgoing page remains visible until its spring settles but cannot dispatch another action. */
internal fun Modifier.blockInput(block: Boolean): Modifier = if (!block) this else
    clearAndSetSemantics { }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

private class Pane(
    val id: Int,
    val order: Int,
    val title: String,
    val scroll: ScrollState,
    val content: @Composable ColumnScope.() -> Unit,
)

/** Keep the glass, toolbar and tab indicator mounted across page changes. Only the body moves. */
@Composable
fun Page(
    title: String,
    back: String,
    onBack: (() -> Unit)?,
    bar: (@Composable () -> Unit)? = null,
    scroll: ScrollState = rememberScrollState(),
    pane: Int = 0,
    paneOrder: Int = pane,
    animateBack: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val top = insets.calculateTopPadding()
    val bottom = insets.calculateBottomPadding()
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val overlay = remember { Overlay() }
    val reduce = LocalReduceMotion.current
    var barHeight by remember { mutableIntStateOf(0) }
    val header = with(density) { 54.dp.toPx() }
    var expanded by remember(pane, density) { mutableIntStateOf(0) }
    val collapse = remember(scroll, header, pane, onBack == null) {
        {
            val distance = (expanded - if (onBack == null) 0f else header).coerceAtLeast(header)
            (scroll.value / distance).coerceIn(0f, 1f)
        }
    }
    val scrolled by remember(scroll) { derivedStateOf { scroll.value > 0 } }
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    val present = remember { Animatable(if (animateBack) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (animateBack) present.animateTo(1f, if (reduce) snap() else spring(.86f, 440f))
    }
    val pop: (() -> Unit)? = onBack?.let { go ->
        {
            if (!animateBack) go()
            else if (!leaving && overlay.shown == null) {
                leaving = true
                scope.launch {
                    present.animateTo(0f, if (reduce) snap() else spring(1f, 780f))
                    go()
                }
            }
        }
    }
    PredictiveBackHandler(enabled = animateBack && pop != null && overlay.shown == null) { events ->
        try {
            events.collect { if (!leaving) present.snapTo(1f - it.progress.coerceIn(0f, 1f)) }
            pop?.invoke()
        } catch (_: CancellationException) {
            if (!leaving) scope.launch { present.animateTo(1f, if (reduce) snap() else spring(.8f, 460f)) }
        }
    }
    val motion = Modifier.fillMaxSize().blockInput(leaving).graphicsLayer {
        alpha = present.value.coerceIn(0f, 1f)
        translationX = (1f - present.value) * size.width * if (rtl) -.18f else .18f
    }
    Screen(overlay, behind = {
        AnimatedContent(
            targetState = remember(pane, paneOrder, title, scroll, content) {
                Pane(pane, paneOrder, title, scroll, content)
            },
            contentKey = { it.id }, modifier = motion,
            transitionSpec = {
                val direction = if ((targetState.order > initialState.order) != rtl) 1 else -1
                (slideInHorizontally(if (reduce) snap() else spring(.86f, 480f)) { direction * it / 7 } + fadeIn(if (reduce) snap() else spring(1f, 540f))) togetherWith
                    (slideOutHorizontally(if (reduce) snap() else spring(.95f, 540f)) { -direction * it / 7 } + fadeOut(if (reduce) snap() else spring(1f, 760f)))
            },
            label = "settings page",
        ) { shown ->
            PageScroll(shown.scroll, Modifier.fillMaxSize().blockInput(shown.id != pane)) {
                Column(
                    Modifier.fillMaxWidth().padding(
                        top = top, bottom = bottom + 28.dp + with(density) { barHeight.toDp() },
                    ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LargeTitle(
                        shown.title, onBack != null,
                        Modifier.sides(0.dp).widthIn(max = COLUMN + 32.dp).fillMaxWidth()
                            .onSizeChanged { if (pane == shown.id) expanded = it.height }
                            .graphicsLayer { alpha = 1f - collapse() },
                    )
                    Column(
                        Modifier.sides().column().padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        content = shown.content,
                    )
                }
            }
        }
    }) {
        Box(motion) {
            PageTopBar(
                title, back, pop, scrolled, collapse,
                Modifier.align(Alignment.TopCenter).padding(top = top).sides(0.dp)
                    .widthIn(max = COLUMN + 32.dp).fillMaxWidth(),
            )
            if (bar != null && barHeight > 0) BarShade(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .height(bottom + 44.dp + with(density) { barHeight.toDp() }),
            )
            AnimatedVisibility(
                visible = bar != null,
                modifier = Modifier.align(Alignment.BottomCenter).sides().padding(bottom = bottom + 12.dp)
                    .column().onSizeChanged { barHeight = it.height }.blockInput(bar == null),
                enter = slideInVertically(if (reduce) snap() else spring(.82f, 460f)) { it } + fadeIn(if (reduce) snap() else spring(1f, 500f)),
                exit = slideOutVertically(if (reduce) snap() else spring(.92f, 520f)) { it } + fadeOut(if (reduce) snap() else spring(1f, 620f)),
            ) {
                val initial = remember { bar }
                (bar ?: initial)?.invoke()
            }
        }
    }
}
