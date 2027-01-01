// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioFlingBehavior
import io.github.neoruaa.glasmio.ui.GlasmioActionSheet
import io.github.neoruaa.glasmio.ui.GlasmioActionSheetContent
import io.github.neoruaa.glasmio.ui.GlasmioAlertButton
import io.github.neoruaa.glasmio.ui.GlasmioAlertFieldGroup
import io.github.neoruaa.glasmio.ui.GlasmioEditableText
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertSurface
import io.github.neoruaa.glasmio.ui.GlasmioSheetSurface

/** Every sheet and alert uses the same continuous corner radius on all four corners. */
private val ModalShape = ContinuousRoundedRectangle(34.dp)

/** Keep the glass and its corners stationary as long lists scroll. In a short window
 * the title must scroll too, or the keyboard can leave no space for the last action. */
@Composable
internal fun ModalSurface(
    title: String, sheet: Boolean, cancelable: Boolean, scroll: ScrollState,
    content: @Composable ColumnScope.() -> Unit,
) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val font = LocalDensity.current.fontScale
    val short = maxHeight < 224.dp * font || title.length > 45 || title.contains('\n')
    val body = Modifier.fillMaxWidth().verticalScroll(scroll, flingBehavior = rememberGlasmioFlingBehavior())
    when {
        sheet && short -> GlasmioSheetSurface(shape = ModalShape) {
            GlasmioActionSheetContent(title, body, showHandle = cancelable, content = content)
        }
        sheet -> GlasmioActionSheet(title, shape = ModalShape, showHandle = cancelable) {
            Column(body, content = content)
        }
        short || title.isBlank() -> GlasmioAlertSurface(title = title, titleContent = {
            Column(body) {
                if (title.isNotBlank()) Text(title, Modifier.semantics { heading() }.padding(bottom = 16.dp), Type.alertTitle)
                content()
            }
        })
        else -> GlasmioAlertSurface(title = title, titleContent = {
            Text(title, Modifier.semantics { heading() }, Type.alertTitle)
        }) { Column(body, content = content) }
    }
}

@Composable
internal fun ModalAction(label: String, main: Boolean, danger: Boolean, enabled: Boolean, click: () -> Unit) {
    val palette = LocalPalette.current
    val role = when {
        danger -> GlasmioAlertButtonRole.Destructive
        main -> GlasmioAlertButtonRole.Default
        else -> GlasmioAlertButtonRole.Cancel
    }
    val ink = if (danger) palette.danger else if (main) Color.White else palette.ink
    var pressing by remember { mutableStateOf(false) }
    val reduce = LocalReduceMotion.current
    val scale by animateFloatAsState(if (pressing && enabled) .965f else 1f,
        if (reduce) snap() else spring(if (pressing) 1f else .68f, if (pressing) 1050f else 540f),
        label = "alert press")
    // Observe the press without consuming it. Glasmio owns activation and keyboard semantics.
    GlasmioAlertButton(
        text = label, role = role, enabled = enabled, onClick = click,
        modifier = Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val id = awaitFirstDown(false, PointerEventPass.Initial).id
                    pressing = true
                    try {
                        do {
                            val p = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == id }
                        } while (p != null && p.pressed && p.position.x in 0f..size.width.toFloat() &&
                            p.position.y in 0f..size.height.toFloat())
                    } finally {
                        pressing = false
                    }
                }
            },
    ) {
        Text(label, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), Type.button,
            if (enabled) ink else ink.copy(alpha = .6f), TextAlign.Center)
    }
}

@Composable
internal fun LogEditor(initial: String, onChange: (String) -> Unit) {
    var draft by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial.take(40000))) }
    GlasmioAlertFieldGroup {
        GlasmioEditableText(
            draft,
            onValueChange = {
                if (it.text.length <= 40000) {
                    draft = it
                    onChange(it.text)
                }
            },
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            textStyle = Type.footnote.copy(color = LocalPalette.current.ink),
            singleLine = false, maxLines = 10,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false),
        )
    }
}
