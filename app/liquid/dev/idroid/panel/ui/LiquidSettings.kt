// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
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
            Text(it, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp).semantics { heading() },
                Type.section, palette.secondary)
        }
        // Each grid cell supplies its own glass. A second group clips the outer cells on press.
        val grid = (section.items.first() as? CustomItem)?.takeIf { it.standalone }
        grid?.let { Pointed(it.title == focus) { it.content() } }
        val items = if (grid == null) section.items else section.items.drop(1)
        if (items.isNotEmpty()) Column(
            Modifier.padding(top = if (grid == null) 0.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Bound the height of each sampled layer, including long search and language lists.
            items.chunked(6).forEach { group ->
                GlassSurface(
                    Modifier.fillMaxWidth().border(.5.dp, palette.separator, GlasmioTheme.shapes.medium),
                    shape = GlasmioTheme.shapes.medium, material = NavigationGlassMaterial.RegularSmall,
                    frostRadius = (16 - LocalGlassStrength.current / 10).dp,
                    opticalHighlightBoost = .12f,
                ) {
                    GlasmioGroupedList(framed = false) {
                        group.forEachIndexed { index, item ->
                            key(item.title, index) {
                                Pointed(item.title == focus) {
                                    if (item is CustomItem) item.content() else SettingRow(item, index > 0)
                                }
                            }
                        }
                    }
                }
            }
        }
        section.footer?.let {
            Text(it, Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp), Type.footnote, palette.secondary)
        }
    }
}

@Composable
internal fun SettingRow(item: Item, separator: Boolean) = BoxWithConstraints(Modifier.fillMaxWidth()) {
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
    val semantics = if (mark == Mark.BUSY || mark == Mark.FAILED || mark == Mark.OK)
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite } else Modifier
    val modifier = when {
        check != null -> Modifier.toggleable(check.on, enabled = check.enabled, role = Role.Switch, onValueChange = check.onChange)
        selected != null && tap != null -> Modifier.selectable(selected, enabled, Role.RadioButton, onClick = tap)
        else -> Modifier
    }
    // Glasmio's single-line variant fixes the height at 52 dp. Fit the actual
    // translated glyphs into the space left by the row's icon and accessory.
    val reserve = 40.dp + (if (item.icon != null) 38.dp else 0.dp) + when {
        check != null -> 75.dp
        mark != null || selected != null -> 33.dp
        else -> 0.dp
    }
    val density = LocalDensity.current
    val flexible = note != null || value != null || row?.detail != null || density.fontScale > 1.1f ||
        item.title.contains('\n') || rememberTextMeasurer().measure(
            AnnotatedString(item.title), Type.body.copy(fontFamily = LocalFonts.current.of(null)),
            softWrap = false, maxLines = 1,
        ).size.width > with(density) { (maxWidth - reserve).roundToPx() }
    GlasmioListRow(
        modifier = modifier.then(semantics), enabled = enabled || selected == true, showTopSeparator = separator,
        leading = item.icon?.let { icon -> { IconTile(icon) } },
        titleContent = {
            when {
                note != null -> RichText(note.text, style = Type.subhead, color = when (mark) {
                    Mark.WARNING -> palette.warn
                    Mark.FAILED -> palette.danger
                    else -> palette.ink
                })
                value != null -> Named(item.title, ink, value, Modifier.fillMaxWidth().padding(end = 8.dp)) {}
                else -> Text(item.title, Modifier.padding(end = if (check != null || selected != null) 8.dp else 0.dp), color = ink)
            }
        },
        subtitleContent = if (!flexible) null else {
            {
                row?.detail?.let {
                    RichText(it, Modifier.padding(end = if (mark != null || selected != null) 10.dp else 0.dp),
                        style = Type.footnote, color = when (mark) {
                        Mark.WARNING -> palette.warn
                        Mark.FAILED -> palette.danger
                        else -> palette.secondary
                    })
                }
            }
        },
        onClick = when {
            choice != null && enabled -> ({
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
                choice?.enabled == true -> Sign(Signs.UpDown, 17.dp, palette.secondary, Modifier.padding(start = 8.dp))
                selected != null -> Box(Modifier.size(21.dp)) { if (selected) Sign(Signs.Check, 21.dp, palette.tint) }
                mark != null && mark != Mark.NEXT -> MarkSign(mark)
            }
        },
    )
}
