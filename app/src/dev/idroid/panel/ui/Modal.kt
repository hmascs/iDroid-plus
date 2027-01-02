// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val LocalDialogWindow = staticCompositionLocalOf { false }

/** Pull only after the inner list has reached its beginning. An upward drag first returns
 * the sheet to its resting position, then passes any remaining distance to the list. */
private class SheetPull(
    val scope: CoroutineScope,
    val threshold: Float,
    val speed: Float,
    val reduce: Boolean,
    val cancel: () -> Unit,
) : NestedScrollConnection {
    var offset by mutableFloatStateOf(0f)
        private set
    var height = 0
    private var rebound: Job? = null

    fun move(delta: Float): Float {
        rebound?.cancel()
        val before = offset
        offset = (offset + delta).coerceIn(0f, height.toFloat())
        return offset - before
    }

    fun release(velocity: Float) {
        if (offset <= 0f) return
        if (offset > minOf(threshold, height * .30f) || (offset > threshold / 8f && velocity > speed)) {
            cancel()
            return
        }
        if (reduce) {
            offset = 0f
            return
        }
        rebound?.cancel()
        rebound = scope.launch {
            animate(offset, 0f, initialVelocity = velocity, animationSpec = spring(.83f, 460f)) { value, _ ->
                offset = value.coerceAtLeast(0f)
            }
        }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && offset > 0f && available.y < 0f)
            Offset(0f, move(available.y)) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0f)
            Offset(0f, move(available.y)) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (offset <= 0f) return Velocity.Zero
        release(available.y)
        return Velocity(0f, available.y)
    }
}

/** Same bounds, motion and dismissal for an in-page choice and for a Java dialog window. */
@Composable
internal fun ModalFrame(
    title: String,
    sheet: Boolean,
    closing: Boolean,
    cancel: (() -> Unit)?,
    closed: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val progress = remember { Animatable(0f) }
    val finish by rememberUpdatedState(closed)
    val dismiss by rememberUpdatedState(cancel)
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val reduce = LocalReduceMotion.current
    val pull = remember(density, reduce) {
        SheetPull(scope, with(density) { 106.dp.toPx() }, with(density) { 930.dp.toPx() }, reduce) { dismiss?.invoke() }
    }
    val draggable = sheet && cancel != null && !closing
    LaunchedEffect(closing) {
        if (closing) {
            progress.animateTo(0f, if (reduce) snap() else spring(1f, 760f))
            finish()
        } else progress.animateTo(1f, if (reduce) snap() else spring(.84f, 500f))
    }
    Box(Modifier.fillMaxSize(), contentAlignment = if (sheet) Alignment.BottomCenter else Alignment.Center) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val drag = pull.offset / pull.height.coerceAtLeast(1)
            alpha = progress.value.coerceIn(0f, 1f) * (1f - drag)
        }.background(Color.Black.copy(alpha = .28f)).pointerInput(closing) {
            detectTapGestures { if (!closing) dismiss?.invoke() }
        })
        val gesture = if (draggable) Modifier.nestedScroll(pull)
            .draggable(rememberDraggableState { pull.move(it) }, Orientation.Vertical,
                onDragStopped = { pull.release(it) }) else Modifier
        Box(
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)
                .widthIn(max = if (sheet) 540.dp else 300.dp).fillMaxWidth()
                .onSizeChanged { pull.height = it.height }
                .graphicsLayer {
                    val p = progress.value
                    alpha = p.coerceIn(0f, 1f)
                    if (sheet) translationY = (1f - p) * (size.height + 16.dp.toPx()) + p * pull.offset
                    else {
                        scaleX = .91f + .09f * p
                        scaleY = scaleX
                    }
                }
                .then(gesture)
                .semantics {
                    if (title.isNotBlank()) paneTitle = title
                    if (cancel != null && !closing) dismiss { cancel(); true }
                }
                .blockInput(closing)
                // Empty space inside a panel is never a tap on the scrim behind it.
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        ) {
            ModalSurface(title, sheet, cancel != null, scroll, content)
        }
    }
}

@Composable
internal fun OverlayHost(overlay: Overlay) {
    val shown = overlay.shown ?: return
    val view = LocalView.current
    key(shown) {
        ModalFrame(
            title = shown.title, sheet = shown is Overlay.Menu, closing = overlay.closing,
            cancel = overlay::dismiss,
            closed = { overlay.closed(shown) },
        ) {
            when (shown) {
                is Overlay.Menu -> {
                    shown.note?.let {
                        Text(it, Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            Type.subhead, LocalPalette.current.secondary)
                    }
                    Column(Modifier.selectableGroup()) {
                        shown.options.forEachIndexed { i, item ->
                            SettingRow(RowItem(item.label, item.detail, selected = i == shown.selected) {
                                if (overlay.answer(shown)) shown.onPick(i)
                            }, i > 0)
                        }
                    }
                    ModalActions(true) {
                        ModalAction(stringResource(android.R.string.cancel), false, false, overlay.open, overlay::dismiss)
                    }
                }
                is Overlay.Alert -> {
                    if (shown.message.isNotEmpty()) {
                        RichText(shown.message, Modifier.fillMaxWidth().padding(horizontal = 8.dp), Type.subhead)
                    }
                    ModalActions(false, shown.message.isNotEmpty()) {
                        shown.buttons.forEachIndexed { i, button ->
                            var left by remember(button) { mutableIntStateOf(button.wait) }
                            LaunchedEffect(button) {
                                while (left > 0) {
                                    delay(1000)
                                    left--
                                }
                            }
                            ModalAction(
                                if (left > 0) button.waiting(left) else button.label,
                                i == shown.buttons.lastIndex, button.danger, left == 0 && overlay.open,
                            ) {
                                if (left == 0 && overlay.answer(shown)) {
                                    if (button.danger) destructiveHaptic(view)
                                    button.onClick()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ModalActions(sheet: Boolean, separated: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (sheet) 10.dp else 0.dp)
            .padding(top = if (separated) 16.dp else 0.dp, bottom = if (sheet) 10.dp else 0.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}
