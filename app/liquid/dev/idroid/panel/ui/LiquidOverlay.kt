// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.ui.GlasmioActionSheet
import io.github.neoruaa.glasmio.ui.GlasmioAlertButton
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertSurface
import kotlinx.coroutines.delay

@Composable
internal fun OverlayHost(overlay: Overlay) {
    val shown = overlay.shown ?: return
    val progress = remember(shown) { Animatable(0f) }
    LaunchedEffect(shown, overlay.closing) {
        if (overlay.closing) {
            progress.animateTo(0f, spring(1f, 780f))
            if (overlay.shown === shown) {
                overlay.shown = null
                overlay.closing = false
            }
        } else {
            progress.animateTo(1f, spring(.82f, 510f))
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }
            .background(Color.Black.copy(alpha = .32f))
            .clickable(interactionSource = null, indication = null, onClick = overlay::dismiss))
        val sheet = shown is Overlay.Menu
        val position = if (sheet) Alignment.BottomCenter else Alignment.Center
        key(shown) {
            Box(Modifier.align(position).padding(WindowInsets.safeDrawing.asPaddingValues())
                .widthIn(max = if (sheet) 580.dp else 368.dp)
                .graphicsLayer {
                    val p = progress.value
                    alpha = p.coerceIn(0f, 1f)
                    if (sheet) translationY = (1f - p) * size.height
                    else {
                        scaleX = .92f + .08f * p
                        scaleY = scaleX
                    }
                }
                .verticalScroll(rememberScrollState()).padding(12.dp)) {
                when (shown) {
                    is Overlay.Menu -> Options(shown, overlay)
                    is Overlay.Alert -> Confirmation(shown, overlay)
                }
            }
        }
    }
}

@Composable
private fun Options(menu: Overlay.Menu, overlay: Overlay) {
    GlasmioActionSheet(
        title = menu.title, message = menu.note,
        modifier = Modifier.semantics { paneTitle = menu.title },
    ) {
        menu.options.forEachIndexed { i, item ->
            SettingRow(RowItem(item.label, item.detail, selected = i == menu.selected) {
                if (overlay.answer(menu)) menu.onPick(i)
            }, i > 0)
        }
        SettingRow(RowItem(stringResource(android.R.string.cancel), action = true,
            onClick = overlay::dismiss), true)
    }
}

@Composable
private fun Confirmation(alert: Overlay.Alert, overlay: Overlay) {
    GlasmioAlertSurface(title = alert.title, modifier = Modifier.semantics { paneTitle = alert.title }) {
        if (alert.message.isNotEmpty()) RichText(alert.message, Modifier.padding(horizontal = 8.dp), Type.subhead)
        alert.buttons.forEachIndexed { i, button ->
            var left by remember(button) { mutableIntStateOf(button.wait) }
            LaunchedEffect(button) {
                while (left > 0) {
                    delay(1000)
                    left--
                }
            }
            GlasmioAlertButton(
                text = if (left > 0) button.waiting(left) else button.label,
                onClick = { if (left == 0 && overlay.answer(alert)) button.onClick() },
                modifier = Modifier.fillMaxWidth(), enabled = left == 0 && !overlay.closing,
                role = when {
                    button.danger -> GlasmioAlertButtonRole.Destructive
                    i == alert.buttons.lastIndex -> GlasmioAlertButtonRole.Default
                    else -> GlasmioAlertButtonRole.Cancel
                },
            )
        }
    }
}
