// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun ModalSurface(
    title: String, sheet: Boolean, cancelable: Boolean, scroll: ScrollState,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(34.dp)
    val surface = if (LocalBackdrop.current != null) Modifier.popping(shape) {} else Modifier.glass(shape, true)
    Column(surface.fillMaxWidth().verticalScroll(scroll).padding(if (sheet) 10.dp else 14.dp)) {
        if (sheet && cancelable) Box(Modifier.align(Alignment.CenterHorizontally)
            .size(54.dp, 4.dp).background(LocalPalette.current.separator, CircleShape))
        if (title.isNotBlank()) Text(title,
            Modifier.semantics { heading() }.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 18.dp),
            Type.alertTitle)
        content()
    }
}

@Composable
internal fun ModalAction(label: String, main: Boolean, danger: Boolean, enabled: Boolean, click: () -> Unit) {
    val palette = LocalPalette.current
    if (main && !danger) CapsuleButton(label, Modifier.fillMaxWidth(), enabled = enabled, onClick = click)
    else CapsuleButton(label, Modifier.fillMaxWidth(), palette.fill,
        if (danger) palette.danger else palette.ink, enabled, click)
}

@Composable
internal fun SettingRow(item: RowItem, separator: Boolean) {
    if (separator) Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().size(1.dp)
        .background(LocalPalette.current.separator))
    InfoRow(item)
}

@Composable
internal fun LogEditor(initial: String, onChange: (String) -> Unit) {
    val draft = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial.take(40000)))
    }
    androidx.compose.foundation.text.BasicTextField(
        draft.value,
        onValueChange = {
            if (it.text.length <= 40000) {
                draft.value = it
                onChange(it.text)
            }
        },
        modifier = Modifier.fillMaxWidth().background(LocalPalette.current.fill, RoundedCornerShape(18.dp)).padding(14.dp),
        textStyle = Type.footnote.copy(color = LocalPalette.current.ink),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(LocalPalette.current.tint),
        maxLines = 10,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false),
    )
}
