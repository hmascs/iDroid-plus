// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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

@Composable
internal fun SettingsTabs(selected: Pages, select: (Pages) -> Unit, reselect: () -> Unit) {
    val palette = LocalPalette.current
    val tabs = if (LocalAppLayout.current == AppLayout.CARDS) listOf(Pages.DEVICE, Pages.MAIN)
        else listOf(Pages.MAIN, Pages.DEVICE, Pages.SUPPORT)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tabs.forEach { page ->
            CapsuleButton(
                if (page == Pages.SUPPORT) stringResource(R.string.tab_support) else stringResource(if (page == Pages.DEVICE) R.string.settings_device else R.string.settings_title),
                modifier = Modifier.weight(1f).semantics { this.selected = selected == page },
                fill = if (selected == page) Palette.Action else palette.solidGlass,
                ink = if (selected == page) androidx.compose.ui.graphics.Color.White else palette.ink,
            ) { if (selected == page) reselect() else select(page) }
        }
    }
}

/** This build never loads a Glasmio layer. */
internal class DialogBackdrop
