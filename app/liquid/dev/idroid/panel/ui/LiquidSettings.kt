// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSwitch

@Composable
fun SectionCard(section: Section, focus: String? = null) {
    if (section.items.isEmpty()) return
    val palette = LocalPalette.current
    Column(Modifier.fillMaxWidth()) {
        section.header?.let {
            Text(it, Modifier.padding(start = 18.dp, end = 18.dp, bottom = 8.dp).semantics { heading() },
                Type.section, palette.secondary)
        }
        GlasmioGroupedList {
            section.items.forEachIndexed { index, item ->
                Pointed(item.title == focus) {
                    if (item is CustomItem) item.content() else SettingRow(item, index > 0)
                }
            }
        }
        section.footer?.let {
            Text(it, Modifier.padding(start = 18.dp, end = 18.dp, top = 8.dp), Type.footnote, palette.secondary)
        }
    }
}

@Composable
internal fun SettingRow(item: Item, separator: Boolean) {
    val palette = LocalPalette.current
    val overlay = if (item is ChoiceItem) LocalOverlay.current else null
    val row = item as? RowItem
    val choice = item as? ChoiceItem
    val check = item as? SwitchItem
    val note = item as? NoteItem
    val mark = row?.mark ?: note?.mark
    val enabled = row?.enabled ?: choice?.enabled ?: check?.enabled ?: true
    val selected = row?.selected
    val tap = row?.onClick
    val value = row?.value ?: choice?.value
    val ink = when {
        row?.danger == true -> palette.danger
        row?.action == true -> palette.tint
        else -> palette.ink
    }
    val modifier = when {
        check != null -> Modifier.toggleable(check.on, enabled = check.enabled, role = Role.Switch, onValueChange = check.onChange)
        selected != null && tap != null -> Modifier.selectable(selected, enabled, Role.RadioButton, onClick = tap)
        else -> Modifier
    }
    // Glasmio uses a fixed 52 dp cell with no subtitle. Allow multi-line and large-type cells to grow.
    val flexible = note != null || value != null || item.title.length > 22 || LocalDensity.current.fontScale > 1.1f
    GlasmioListRow(
        modifier = modifier, enabled = enabled, showTopSeparator = separator,
        leading = item.icon?.let { icon -> { IconTile(icon) } },
        titleContent = {
            when {
                note != null -> RichText(note.text, style = Type.subhead)
                value != null -> Named(item.title, ink, value, Modifier.fillMaxWidth()) {}
                else -> Text(item.title, color = ink)
            }
        },
        subtitleContent = if (row?.detail == null && !flexible) null else {
            {
                row?.detail?.let {
                    RichText(it, style = Type.footnote, color = when (mark) {
                        Mark.WARNING -> palette.warn
                        Mark.FAILED -> palette.danger
                        else -> palette.secondary
                    })
                }
            }
        },
        onClick = when {
            choice != null -> ({
                requireNotNull(overlay).menu(choice.title, Rect.Zero, choice.options(), choice.selected, choice.note) {
                    if (choice.again || it != choice.selected) choice.onPick(it)
                }
            })
            selected != null -> null
            else -> tap
        },
        showDisclosure = mark == Mark.NEXT,
        trailing = {
            when {
                check != null -> GlasmioSwitch(check.on, check.onChange, Modifier.clearAndSetSemantics {},
                    check.enabled, LocalGlassBackdrop.current)
                choice?.enabled == true -> Sign(Signs.UpDown, 17.dp, palette.secondary)
                selected != null -> Box(Modifier.size(21.dp)) { if (selected) Sign(Signs.Check, 21.dp, palette.tint) }
                mark != null && mark != Mark.NEXT -> MarkSign(mark)
            }
        },
    )
}
