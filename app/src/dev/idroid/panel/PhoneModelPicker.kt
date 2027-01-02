// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Context
import dev.idroid.panel.ui.AppLayout
import dev.idroid.panel.ui.CustomItem
import dev.idroid.panel.ui.DeviceCards
import dev.idroid.panel.ui.Item
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section

/** The same model picker in the welcome guide and in device settings. */
internal fun phoneModels(
    context: Context,
    layout: AppLayout,
    selected: PhoneProfile,
    enabled: Boolean,
    pick: (PhoneProfile) -> Unit,
): Section {
    val rows = PhoneProfile.entries.filter { it.supported() }.map { model ->
        val installed = PhoneProfiles.installed(context, model)
        val detail = if (installed) {
            PhoneSystems.installedVersion(context, model)?.let { "iOS $it" }
                ?: context.getString(R.string.welcome_installed)
        } else context.getString(R.string.phone_ready_to_install)
        RowItem(
            model.name,
            "${model.chip} · $detail",
            icon = Device.PHONE.tile(),
            selected = model == selected,
            enabled = enabled && model != selected,
        ) { pick(model) }
    }
    val title = context.getString(R.string.phone_models)
    val others = PhoneProfile.entries.filterNot { it.supported() }
    val restrictions = RowItem(
        context.getString(R.string.phone_compatibility),
        context.getString(R.string.phone_compatibility_detail, others.joinToString(" · ") { it.name }),
    )
    val content: List<Item> = if (layout == AppLayout.CARDS) buildList {
        add(CustomItem(title, "hardware profile iPhone model 机型", rows.map { it.title }, standalone = true) { DeviceCards(rows) })
        if (others.isNotEmpty()) add(restrictions)
    } else if (others.isEmpty()) rows else rows + restrictions
    return Section(content, header = title, footer = context.getString(R.string.phone_models_detail))
}
