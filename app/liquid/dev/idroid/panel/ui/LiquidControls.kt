// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.GlasmioActivityIndicator
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioButtonSize
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioSearchBar
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import io.github.neoruaa.glasmio.ui.GlasmioSwitch

@Composable
fun GlassButton(sign: Signs, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    GlasmioIconButton(onClick, modifier.semantics { contentDescription = label }, size = 46.dp) {
        if (sign == Signs.Back) SfIcon(SfSymbol.ChevronBack, null, size = 21.dp)
        else Sign(sign, 21.dp, LocalPalette.current.ink)
    }
}

@Composable
fun CapsuleButton(
    label: String,
    modifier: Modifier = Modifier,
    fill: Color = Palette.Action,
    ink: Color = Color.White,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val primary = fill == Palette.Action || fill == Palette.DangerAction
    GlasmioButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        size = GlasmioButtonSize.Large,
        emphasis = if (primary) GlassEmphasis.Prominent else GlassEmphasis.Regular,
        destructive = fill == Palette.DangerAction,
    ) {
        Text(label, style = Type.button, color = if (enabled) ink else LocalPalette.current.secondary,
            align = TextAlign.Center, maxLines = 2, shrink = true)
    }
}

@Composable
internal fun QuietButton(label: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) =
    CapsuleButton(label, modifier, LocalPalette.current.fill, LocalPalette.current.ink, enabled, onClick)

@Composable
fun Spinner(size: Dp, color: Color, modifier: Modifier = Modifier) =
    GlasmioActivityIndicator(modifier = modifier, color = color, size = size)

@Composable
fun ActionBar(title: String, detail: String, action: String, onAction: () -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val stacked = maxWidth < 340.dp || LocalDensity.current.fontScale >= 1.3f
    GlassSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(32.dp), frostRadius = 18.dp) {
        if (stacked) Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, top = 10.dp, end = 16.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(title, style = Type.section)
                Text(detail, style = Type.footnote)
            }
            CapsuleButton(action, Modifier.fillMaxWidth(), onClick = onAction)
        } else Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = Type.section)
                Text(detail, style = Type.footnote)
            }
            CapsuleButton(action, onClick = onAction)
        }
    }
}

@Composable
fun SearchField(query: String, hint: String, clear: String, onQuery: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(query, TextRange(query.length)))
    }
    var active by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    // The page can also clear the query via Back or by opening a result.
    val field = if (query == value.text) value else TextFieldValue(query, TextRange(query.length))
    GlasmioSearchBar(
        query = field,
        onQueryChange = {
            value = it
            if (it.text != query) onQuery(it.text)
        },
        active = active, onActiveChange = { active = it },
        onClose = {
            active = false
            focus.clearFocus()
            value = TextFieldValue()
            onQuery("")
        },
        onSearch = { focus.clearFocus() },
        placeholder = hint, closeContentDescription = clear, clearLabel = clear,
        modifier = Modifier.fillMaxWidth(), controlHeight = 48.dp,
    )
}

/** Setup shows an illustration of a switch. Interactive settings supply a real callback. */
@Composable
fun Toggle(on: Boolean, enabled: Boolean = true) {
    GlasmioSwitch(on, {}, Modifier.clearAndSetSemantics {}, enabled, LocalGlassBackdrop.current)
}

@Composable
fun Slider(label: String, value: Float, enabled: Boolean, modifier: Modifier = Modifier, onChange: (Float) -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    GlasmioSlider(
        value = value.coerceIn(0f, 1f), onValueChange = onChange, enabled = enabled,
        backdrop = LocalGlassBackdrop.current, isContinuous = true,
        modifier = modifier.fillMaxWidth().heightIn(min = 44.dp)
            .semantics { contentDescription = label }
            .onKeyEvent { key ->
                val step = when (key.key) {
                    Key.DirectionLeft -> if (rtl) .05f else -.05f
                    Key.DirectionRight -> if (rtl) -.05f else .05f
                    else -> return@onKeyEvent false
                }
                if (enabled && key.type == KeyEventType.KeyDown) onChange((value + step).coerceIn(0f, 1f))
                enabled
            }.focusable(enabled),
    )
}

@Composable
internal fun DeviceCardSurface(
    modifier: Modifier, selected: Boolean, click: (() -> Unit)?, content: @Composable () -> Unit,
) {
    val shape = GlasmioTheme.shapes.medium
    val stroke = if (selected) LocalPalette.current.tint else LocalPalette.current.separator
    GlassSurface(
        modifier.border(if (selected) 1.5.dp else .5.dp, stroke, shape),
        shape = shape,
        contentAlignment = Alignment.TopStart,
        material = NavigationGlassMaterial.RegularSmall,
        onClick = click,
        opticalHighlightBoost = if (selected) .22f else .08f,
        frostRadius = (16 - LocalGlassStrength.current / 10).dp,
    ) { content() }
}

@Composable
internal fun QuickIcon(selected: Boolean, click: () -> Unit, hold: (() -> Unit)?, content: @Composable () -> Unit) {
    GlasmioIconButton(onClick = click, onLongClick = hold, size = 48.dp,
        emphasis = if (selected) GlassEmphasis.Prominent else GlassEmphasis.Regular) { content() }
}
