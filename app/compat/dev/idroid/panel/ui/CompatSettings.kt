// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val CARD = RoundedCornerShape(26.dp)

/** A card of rows with its name above and what is to know of them below. [focus]: the title of a row to point out. */
@Composable
fun SectionCard(section: Section, focus: String? = null) = Column(Modifier.fillMaxWidth()) {
    val palette = LocalPalette.current
    section.header?.let {
        Text(
            it, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics { heading() },
            Type.section, palette.secondary,
        )
    }
    Column(Modifier.fillMaxWidth().clip(CARD).background(palette.card)) {
        section.items.forEachIndexed { i, item ->
            if (i > 0) Box(
                Modifier.padding(start = if (item.icon == null) 16.dp else 58.dp, end = 16.dp)
                    .fillMaxWidth().height(1.dp).background(palette.separator),
            )
            Pointed(item.title == focus) {
                when (item) {
                    is SwitchItem -> SwitchRow(item)
                    is ChoiceItem -> ChoiceRow(item)
                    is RowItem -> InfoRow(item)
                    is NoteItem -> NoteRow(item)
                    is CustomItem -> item.content()
                }
            }
        }
    }
    section.footer?.let {
        Text(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), Type.footnote, palette.secondary)
    }
}

@Composable
private fun SwitchRow(item: SwitchItem) = Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp)
        .toggleable(item.on, enabled = item.enabled, role = Role.Switch, onValueChange = item.onChange)
        .alpha(if (item.enabled) 1f else .5f)
        .padding(horizontal = 16.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(item.title, Modifier.weight(1f))
    Toggle(item.on, item.enabled)
}

@Composable
private fun ChoiceRow(item: ChoiceItem) {
    val overlay = LocalOverlay.current
    val palette = LocalPalette.current
    var place by remember { mutableStateOf(Rect.Zero) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .onGloballyPositioned { place = it.boundsInWindow() }
            .clickable(item.enabled, role = Role.DropdownList) {
                overlay.menu(item.title, place, item.options(), item.selected, item.note) {
                    if (item.again || it != item.selected) item.onPick(it)
                }
            }
            .alpha(if (item.enabled) 1f else .5f)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item.icon?.let { IconTile(it) }
        Named(item.title, palette.ink, item.value, Modifier.weight(1f)) {
            if (item.enabled) Sign(Signs.UpDown, 17.dp, palette.secondary)
        }
    }
}

@Composable
internal fun InfoRow(item: RowItem) {
    val palette = LocalPalette.current
    val click = item.onClick
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .then(
                when {
                    click == null -> Modifier.semantics(mergeDescendants = true) { }
                    item.selected != null -> Modifier.selectable(
                        item.selected, item.enabled, Role.RadioButton, onClick = click,
                    )
                    else -> Modifier.clickable(item.enabled, role = Role.Button, onClick = click)
                },
            )
            .alpha(if (item.enabled || item.selected == true) 1f else .5f)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item.icon?.let { IconTile(it) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            val ink = if (item.danger) palette.danger else if (item.action) palette.tint else palette.ink
            if (item.value == null) Text(item.title, color = ink) else Named(item.title, ink, item.value, Modifier.fillMaxWidth()) { }
            item.detail?.let {
                RichText(
                    it, style = Type.footnote, color = when (item.mark) {
                        Mark.WARNING -> palette.warn
                        Mark.FAILED -> palette.danger
                        else -> palette.secondary
                    },
                )
            }
        }
        // The tick's place is kept without it: a choice must not break another row's lines.
        item.selected?.let { Box(Modifier.size(21.dp)) { if (it) Sign(Signs.Check, 21.dp, palette.tint) } }
        item.mark?.let { MarkSign(it) }
    }
}

@Composable
private fun NoteRow(item: NoteItem) = Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 11.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    item.icon?.let { IconTile(it) }
    RichText(item.text, Modifier.weight(1f), Type.subhead)
    item.mark?.let { MarkSign(it) }
}
