// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import dev.idroid.panel.Pages

@Composable
internal fun PlatformTheme(dark: Boolean, content: @Composable () -> Unit) = content()

internal class ScreenNotices {
    fun show(context: Context, message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    @Composable fun Host() = Unit
}

internal const val hasTabs = false

@Composable
internal fun SettingsTabs(selected: Pages, select: (Pages) -> Unit) = Unit
