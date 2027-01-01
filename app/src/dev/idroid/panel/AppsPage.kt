// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section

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
        add(Section(
            listOf(
                RowItem(
                    text(R.string.store_apns_import),
                    value = text(
                        if (StoreCredentials.hasApnsIdentity(a)) R.string.store_apns_status_ok
                        else R.string.store_apns_status_missing),
                    action = true,
                    keywords = "apple id push notification apns p12 sapd 苹果 推送",
                ) { StoreCredentials.pickApns(a) },
                RowItem(
                    text(R.string.store_cred_import),
                    value = when (val count = StoreCredentials.countCredentials(a)) {
                        0 -> text(R.string.store_cred_status_missing)
                        1 -> text(R.string.store_cred_status_one)
                        else -> text(R.string.store_cred_status_ok, count)
                    },
                    action = true,
                    keywords = "appstore fairplay app store 商店 凭证",
                ) { StoreCredentials.pickCredential(a) },
            ),
            header = text(R.string.store_section),
            footer = text(R.string.store_footer),
        ))
    }
}
