// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A device gallery with enough room for names and large accessibility text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeviceCards(rows: List<RowItem>) {
    val palette = LocalPalette.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(2.dp)) {
        val columns = if (maxWidth >= 320.dp && LocalDensity.current.fontScale < 1.25f) 2 else 1
        val gap = 10.dp
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap),
            maxItemsInEachRow = columns) {
            rows.forEach { item ->
                DeviceCardSurface(
                    modifier = Modifier.weight(1f).fillMaxRowHeight().semantics(mergeDescendants = true) {
                        if (item.selected != null) selected = item.selected
                        if (!item.enabled) disabled()
                    },
                    click = item.onClick.takeIf { item.enabled },
                    selected = item.selected == true,
                ) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 130.dp)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            item.icon?.let { Sign(it.sign, 25.dp, palette.tint) }
                            if (item.selected == true) Sign(Signs.Check, 18.dp, palette.tint)
                        }
                        Text(item.title, style = Type.headline, maxLines = 2, shrink = true)
                        item.detail?.let { RichText(it, style = Type.footnote, color = palette.secondary) }
                    }
                }
            }
            // Weight resolves to whole pixels. Preserve the last cell's width on an odd grid.
            if (rows.size % columns != 0) Spacer(Modifier.weight(1f))
        }
    }
}
