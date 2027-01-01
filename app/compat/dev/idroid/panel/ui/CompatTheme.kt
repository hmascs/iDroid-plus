// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.idroid.panel.Pages
import dev.idroid.panel.R

@Composable
internal fun PlatformTheme(dark: Boolean, content: @Composable () -> Unit) = content()

internal class ScreenNotices {
    fun show(context: Context, message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    @Composable fun Host() = Unit
}

internal const val hasLiquidGlass = false

/**
 * Tab bar for the compat build. The selected tab is marked by a check as well as by its fill,
 * so selection never depends on colour alone.
 */
@Composable
internal fun SettingsTabs(selected: Pages, select: (Pages) -> Unit, reselect: () -> Unit) {
    val tabs = if (LocalAppLayout.current == AppLayout.CARDS) listOf(Pages.DEVICE, Pages.MAIN)
        else listOf(Pages.MAIN, Pages.DEVICE, Pages.SUPPORT)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tabs.forEach { page ->
            val label = if (page == Pages.SUPPORT) stringResource(R.string.tab_support)
            else stringResource(if (page == Pages.DEVICE) R.string.settings_device else R.string.settings_title)
            TabButton(
                label = label,
                selected = selected == page,
                modifier = Modifier.weight(1f),
            ) { if (selected == page) reselect() else select(page) }
        }
    }
}

@Composable
private fun TabButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val palette = LocalPalette.current
    val ink = if (selected) Color.White else palette.ink
    Box(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
            .background(if (selected) Palette.Action else palette.solidGlass)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) Sign(Signs.Check, 16.dp, Color.White)
            Text(label, style = Type.button, color = ink, align = TextAlign.Center, maxLines = 2, shrink = true)
        }
    }
}

/** This build never loads a Glasmio layer. */
internal class DialogBackdrop
