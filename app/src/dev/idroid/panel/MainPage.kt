// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import dev.idroid.panel.ui.ChoiceItem
import dev.idroid.panel.ui.Item
import dev.idroid.panel.ui.Mark
import dev.idroid.panel.ui.Option
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section

/** The settings' first page: the device that runs, the other pages, and the end of it all. */
internal class MainPage(a: SettingsActivity) : SettingsPage(a) {
    override val title = R.string.settings_title

    private val installing = object : Runnable {
        override fun run() {
            if (a.isFinishing || a.isDestroyed) return
            a.changed()
            if (DownloadService.running()) a.window.decorView.postDelayed(this, 1000)
        }
    }

    override fun shown() {
        SystemDeletion.resume(a)
        a.window.decorView.removeCallbacks(installing)
        if (DownloadService.running()) a.window.decorView.postDelayed(installing, 1000)
        else if (PhoneSystems.pendingInstall(a) != null) a.changed()
    }

    override fun left() {
        a.window.decorView.removeCallbacks(installing)
    }

    override fun sections(): List<Section> = listOfNotNull(
        Section(listOf(RowItem(
            text(R.string.battery_warn_title), words(R.string.battery_settings_banner_detail), mark = Mark.WARNING,
        ) { Setup.requestBatteryUnrestricted(a) })).takeIf { BatteryPrompt.showSettingsBanner(Setup.batteryUnrestricted(a)) },
        Section(
            listOfNotNull(
                RowItem(
                    device.name(a), listOfNotNull(device.system, device.installedVersion(a)).joinToString(" "),
                    device.tile(), Mark.NEXT,
                ) { a.open(Pages.DEVICE) },
                page(Pages.MAC_DESKTOP),
            ),
            header = a.getString(R.string.settings_current_device),
        ),
        systems(),
        Section(
            listOfNotNull(
                page(Pages.DISPLAY),
                page(Pages.CONTROLS),
                page(Pages.LANGUAGE, AppLanguage.summary(a)),
            ),
            header = a.getString(R.string.settings_cat_display_controls),
        ),
        Section(
            listOfNotNull(page(Pages.APPS), page(Pages.HARDWARE)),
            header = a.getString(R.string.settings_cat_apps_hardware),
        ),
        Section(
            listOfNotNull(page(Pages.SUPPORT), page(Pages.ABOUT, UpdateCheck.currentVersion(a))),
            header = a.getString(R.string.settings_cat_support_about),
        ),
        Section(listOf(action(
            R.string.settings_shutdown_all, "kill stop power off 关机 停止 结束进程", danger = true, onClick = a::shutDownAll,
        ))),
    )

    /** Installed systems of this iPhone model, and the experimental iOS 18.6.2 install; empty for other devices. */
    private fun systems(): Section? {
        if (device != Device.PHONE) return null
        val profile = PhoneProfiles.current(a)
        val installed = PhoneSystems.installed(a)
        val rows = installed.map { system ->
            RowItem(
                system.label(a),
                listOfNotNull(system.build, if (system.active) a.getString(R.string.settings_system_active) else null)
                    .joinToString(" · "),
                icon = Device.PHONE.tile(),
                selected = system.active,
                enabled = !system.active && !DownloadService.running() && !systemBusy,
                keywords = "system ios 系统 多系统 切换",
            ) { a.switchSystem(system) }
        }.toMutableList<Item>()
        val pending = PhoneSystems.pendingInstall(a)
        if (pending != null) {
            val release = profile.release(pending)
            val version = release?.version ?: pending
            val total = release?.downloadTotal() ?: 0L
            val status = FirmwareInstall.status
            val download = FirmwareDownload.status
            val running = DownloadService.running() || DownloadService.installing()
            val detail = when {
                status.phase == FirmwareInstall.Phase.RUNNING -> FirmwareInstall.stepText(a, status.step)
                status.phase == FirmwareInstall.Phase.FAILED -> status.error ?: a.getString(R.string.install_failed, pending)
                DownloadService.installing() -> FirmwareInstall.stepText(a, status.step)
                download.phase == FirmwareDownload.Phase.DOWNLOADING && total > 0 ->
                    a.getString(R.string.firmware_progress, Setup.bytes(download.done), Setup.bytes(total)) +
                        if (download.speed > 0) " · " + a.getString(R.string.firmware_speed,
                            Setup.bytes(download.speed.toLong()),
                            Setup.duration(a, ((total - download.done).coerceAtLeast(0) / download.speed).toLong()))
                        else ""
                download.phase == FirmwareDownload.Phase.WAITING && download.metered ->
                    a.getString(R.string.firmware_waiting_wifi, a.getString(R.string.firmware_resume))
                download.phase == FirmwareDownload.Phase.WAITING -> a.getString(R.string.firmware_waiting, download.retryIn)
                download.phase == FirmwareDownload.Phase.VERIFYING -> a.getString(R.string.firmware_verifying)
                download.phase == FirmwareDownload.Phase.PAUSED -> a.getString(R.string.firmware_paused)
                download.phase == FirmwareDownload.Phase.FAILED ->
                    a.getString(R.string.firmware_error,
                        if (download.noSpace) a.getString(R.string.firmware_no_space) else download.error ?: "")
                download.phase == FirmwareDownload.Phase.DONE -> a.getString(R.string.firmware_downloaded)
                running -> a.getString(R.string.firmware_connecting)
                else -> a.getString(R.string.settings_system_pending_waiting)
            }
            val failed = status.phase == FirmwareInstall.Phase.FAILED ||
                (download.phase == FirmwareDownload.Phase.FAILED && !running)
            rows += RowItem(
                a.getString(R.string.settings_system_pending, version), detail,
                mark = when {
                    failed -> Mark.FAILED
                    status.phase == FirmwareInstall.Phase.RUNNING || running -> Mark.BUSY
                    else -> Mark.NEXT
                },
                enabled = !DownloadService.running() && !DownloadService.cleaning() && !systemBusy,
                keywords = "system install pending 安装 取消",
            ) {
                if (!DownloadService.running() && !DownloadService.cleaning() && !systemBusy) {
                    val modal = Dialogs.sheet(a)
                        .setTitle(a.getString(R.string.settings_system_pending_title, version))
                        .setMessage(detail)
                        .setNegativeButton(R.string.settings_system_pending_cancel) { _, _ ->
                            if (DownloadService.running() || DownloadService.cleaning() || systemBusy) return@setNegativeButton
                            val confirm = Dialogs.sheet(a)
                                .setTitle(a.getString(R.string.settings_system_cancel_title, version))
                                .setMessage(R.string.settings_system_cancel_detail)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(R.string.settings_system_cancel_action) { _, _ ->
                                    if (DownloadService.running() || DownloadService.cleaning() || systemBusy) {
                                        return@setPositiveButton
                                    }
                                    val app = a.applicationContext
                                    PhoneSystems.cancelAndDiscard(app, pending)
                                    FirmwareInstall.status.phase = FirmwareInstall.Phase.IDLE
                                    FirmwareInstall.status.error = null
                                    FirmwareDownload.resetStatus()
                                    FirmwareDownload.status.phase = FirmwareDownload.Phase.IDLE
                                    FirmwareDownload.status.error = null
                                    FirmwareDownload.status.noSpace = false
                                    a.changed()
                                }.create()
                            Dialogs.danger(confirm)
                            confirm.show()
                        }
                        .setPositiveButton(R.string.firmware_resume) { _, _ ->
                            if (release != null) a.resumeIos18(release)
                        }.create()
                    Dialogs.danger(modal, android.content.DialogInterface.BUTTON_NEGATIVE)
                    modal.show()
                }
            }
        } else {
            val releases = profile.allReleases()
            val available = releases.filter { release ->
                installed.none { it.build == release.build } && !PhoneSystems.installedAtKey(a, release.build)
            }
            val installEnabled = !DownloadService.running() && !DownloadService.cleaning() && !systemBusy
            fun present(release: FirmwareRelease) =
                installed.any { it.build == release.build } || PhoneSystems.installedAtKey(a, release.build)
            fun option(release: FirmwareRelease) = Option(
                if (release.build == FirmwareRelease.IOS_18.build)
                    a.getString(R.string.settings_system_version_experimental, release.version)
                else "iOS ${release.version}",
                listOfNotNull(
                    release.build,
                    Setup.bytes(release.downloadTotal()),
                    if (present(release)) a.getString(R.string.welcome_installed) else null,
                    if (release.build == FirmwareRelease.IOS_18.build)
                        a.getString(R.string.welcome_phone_firmware_experimental) else null,
                ).joinToString(" · "),
            )
            rows += ChoiceItem(
                title = a.getString(R.string.settings_system_add),
                value = a.getString(
                    if (available.isEmpty()) R.string.settings_system_add_none else R.string.settings_system_add_value,
                ),
                options = { releases.map(::option) },
                selected = -1,
                note = a.getString(R.string.settings_system_add_note),
                enabled = installEnabled,
                icon = Device.PHONE.tile(),
                keywords = "ios 18 18.6.2 27.2.1 27.3.1 22G100 24B156 24C101 ipsw 安装 添加 多系统 下拉 版本",
            ) { i ->
                val release = releases[i]
                if (!present(release)) a.installIos18(release)
                else a.say(a.getString(R.string.settings_system_already_installed, release.version))
            }
        }
        if (a.hasDeletableSystems()) rows += RowItem(
            a.getString(R.string.settings_delete_system),
            a.getString(R.string.settings_delete_system_hint),
            icon = Device.PHONE.tile(),
            action = true,
            danger = true,
            keywords = "remove uninstall storage 存储 空间 卸载 删除 多系统",
        ) { a.deleteSystem() }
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
