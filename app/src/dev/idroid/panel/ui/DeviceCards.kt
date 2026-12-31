// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A device gallery with enough room for names and large accessibility text. */
@Composable
internal fun DeviceCards(rows: List<RowItem>) {
    val palette = LocalPalette.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(2.dp)) {
        val columns = if (maxWidth >= 320.dp && LocalDensity.current.fontScale < 1.25f) 2 else 1
        val gap = 10.dp
        val width = (maxWidth - gap * (columns - 1)) / columns
        FlowRow(horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap),
            maxItemsInEachRow = columns) {
            rows.forEach { item ->
                DeviceCardSurface(
                    modifier = Modifier.width(width),
                    selected = item.selected == true,
                ) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 130.dp)
                            .semantics { if (item.selected != null) selected = item.selected }
                            .clickable(enabled = item.enabled && item.onClick != null, role = Role.Button) {
                                item.onClick?.invoke()
                            }
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            item.icon?.let { Sign(it.sign, 25.dp, palette.tint) }
                            if (item.selected == true) Sign(Signs.Check, 18.dp, palette.tint)
                        }
                        Text(item.title, style = Type.headline)
                        item.detail?.let { RichText(it, style = Type.footnote, color = palette.secondary) }
                    }
                }
            }
        }
    }
}
