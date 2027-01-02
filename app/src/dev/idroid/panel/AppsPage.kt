// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import dev.idroid.panel.ui.Section
import dev.idroid.panel.ui.ChoiceItem
import dev.idroid.panel.ui.Option
import dev.idroid.panel.ui.SwitchItem

/** Bringing apps, texts and files into the system. */
internal class AppsPage(a: SettingsActivity) : SettingsPage(a) {
    override val title = R.string.settings_cat_apps
    override val available get() = device.supportsIpa() || device == Device.MAC

    override fun sections(): List<Section> = if (device == Device.MAC) listOf(
        Section(
            listOf(action(R.string.mac_dmg, "install disk image hfs apfs 安装 应用 解包 提取 磁盘映像") { MacApps.choose(a) }),
            header = text(R.string.settings_mac_apps_install),
            footer = text(R.string.mac_dmg_detail),
        ),
        Section(
            listOf(link(R.string.files_mac_downloads, keywords = "files finder 文件 访达 传输") { MacApps.downloads(a) }),
            header = text(R.string.settings_mac_apps_files),
            footer = text(R.string.mac_downloads_detail),
        ),
    ) else buildList {
        val device = device
        add(Section(
            listOf(
                action(R.string.ipa_pick, "tipa package 应用 包") { InstallActivity.pick(a) },
                link(R.string.ipa_history, keywords = "安装记录") { Installer.recover(a); InstallHistory.show(a) },
            ),
            header = text(R.string.settings_apps_install),
        ))
        if (!device.ios()) return@buildList
        add(Section(
            listOfNotNull(
                link(R.string.share_install, keywords = "helper share extension 助手 分享") { Installer.manageHelper(a, device) },
                link(R.string.clip_title, keywords = "copy paste 复制 粘贴 同步") { GuestClipboard.menu(a) }
                    .takeIf { device.iphone() },
            ),
            header = text(R.string.settings_apps_share),
            footer = text(if (device == Device.PAD) R.string.share_detail_pad else R.string.share_detail),
        ))
        add(Section(
            listOf(link(R.string.folder_title, keywords = "files directory 文件 目录") { AndroidFolder.choose(a, device) }),
            header = text(R.string.settings_apps_files),
            footer = words(R.string.folder_detail),
        ))
        if (device == Device.PHONE && !Device.olderIOS(a)) {
            val presets = DeviceModels.all()
            val chosen = DeviceModels.selected(a)
            add(Section(
                listOf(
                    SwitchItem(
                        text(R.string.siri_ai_switch),
                        DeviceModels.siriAIEnabled(a),
                        "siri ai apple intelligence 智能 强开 开关 资格",
                    ) { on ->
                        DeviceModels.setSiriAIEnabled(a, on)
                        a.changed()
                        a.promptSiriAIRestart()
                    },
                    ChoiceItem(
                        text(R.string.siri_ai_region),
                        DeviceModels.label(a, chosen),
                        { presets.map { Option(DeviceModels.label(a, it)) } },
                        presets.indexOf(chosen),
                        note = text(R.string.siri_ai_region_note),
                        keywords = "siri ai region 销售地区 销售型号 地区 预设 国行 海外",
                    ) { i ->
                        val changed = presets[i] != chosen
                        DeviceModels.choose(a, presets[i])
                        a.changed()
                        if (changed) a.promptSiriAIRestart()
                    },
                ),
                header = text(R.string.siri_ai_section),
                footer = text(R.string.siri_ai_footer),
            ))
        }
    }
}
