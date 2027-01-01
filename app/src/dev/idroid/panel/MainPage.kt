// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import dev.idroid.panel.ui.Item
import dev.idroid.panel.ui.Mark
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section

/** The settings' first page: the device that runs, the other pages, and the end of it all. */
internal class MainPage(a: SettingsActivity) : SettingsPage(a) {
    override val title = R.string.settings_title

    override fun shown() = SystemDeletion.resume(a)

    override fun sections(): List<Section> = listOfNotNull(
        Section(listOf(RowItem(
            text(R.string.battery_warn_title), words(R.string.battery_settings_banner_detail), mark = Mark.WARNING,
        ) { Setup.requestBatteryUnrestricted(a) })).takeIf { BatteryPrompt.showSettingsBanner(Setup.batteryUnrestricted(a)) },
        Section(listOfNotNull(
            RowItem(device.name(a), listOfNotNull(device.system, device.installedVersion(a)).joinToString(" "), device.tile(), Mark.NEXT) { a.open(Pages.DEVICE) },
            page(Pages.MAC_DESKTOP),
        )),
        systems(),
        Section(listOfNotNull(
            page(Pages.DISPLAY),
            page(Pages.CONTROLS),
            page(Pages.APPS),
            page(Pages.HARDWARE),
            page(Pages.LANGUAGE, AppLanguage.summary(a)),
        )),
        Section(listOfNotNull(page(Pages.SUPPORT), page(Pages.ABOUT, UpdateCheck.currentVersion(a)))),
        Section(listOf(action(
            R.string.settings_shutdown_all, "kill stop power off 关机 停止 结束进程", danger = true, onClick = a::shutDownAll,
        ))),
    )

    /** Installed systems of this iPhone model, and the experimental iOS 18.6.2 install; empty for other devices. */
    private fun systems(): Section? {
        if (device != Device.PHONE) return null
        val profile = PhoneProfiles.current(a)
        val rows = PhoneSystems.installed(a).map { system ->
            RowItem(
                system.label(a),
                listOfNotNull(system.build, if (system.active) a.getString(R.string.settings_system_active) else null)
                    .joinToString(" · "),
                icon = Device.PHONE.tile(),
                selected = system.active,
                enabled = !system.active && !DownloadService.running() && !systemBusy,
                keywords = "system ios 系统 多系统 切换",
            ) { a.switchSystem(system) }
        }.toMutableList()
        val pending = PhoneSystems.pendingInstall(a)
        if (pending != null) {
            val version = profile.release(pending)?.version ?: pending
            val status = FirmwareInstall.status
            val detail = when (status.phase) {
                FirmwareInstall.Phase.RUNNING -> FirmwareInstall.stepText(a, status.step)
                FirmwareInstall.Phase.FAILED -> status.error ?: a.getString(R.string.install_failed, pending)
                else -> a.getString(R.string.settings_system_pending_waiting)
            }
            rows += RowItem(
                a.getString(R.string.settings_system_pending, version), detail,
                mark = if (status.phase == FirmwareInstall.Phase.FAILED) Mark.FAILED
                    else if (status.phase == FirmwareInstall.Phase.RUNNING) Mark.BUSY else Mark.NEXT,
                enabled = !DownloadService.running(),
                keywords = "system install pending 安装 取消",
            ) {
                if (!DownloadService.running()) {
                    PhoneSystems.cancelInstall(a, pending)
                    FirmwareInstall.status.phase = FirmwareInstall.Phase.IDLE
                    FirmwareInstall.status.error = null
                    a.changed()
                }
            }
        } else {
            val release = profile.release(FirmwareRelease.IOS_18.build)
            if (release != null && !PhoneSystems.installedAtKey(a, release.build)) rows += RowItem(
                a.getString(R.string.settings_system_install_18),
                a.getString(R.string.settings_system_install_18_detail),
                mark = Mark.NEXT,
                enabled = !DownloadService.running() && !DownloadService.cleaning() && !systemBusy,
                keywords = "ios 18 18.6.2 22G100 ipsw 安装 添加 多系统",
            ) { PhoneSystems.pickLocalIpsw(a, release.build, release.version) }
        }
        return Section(
            rows, header = a.getString(R.string.settings_systems),
            footer = a.getString(R.string.settings_systems_footer),
        )
    }

    private fun page(page: Pages, value: String? = null): Item? {
        val made = page.make(a)
        if (!made.available) return null
        return RowItem(text(made.title), icon = page.icon, mark = Mark.NEXT, value = value) { a.open(page) }
    }
}
