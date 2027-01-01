// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Intent
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.idroid.panel.ui.AppLayout
import dev.idroid.panel.ui.ChoiceItem
import dev.idroid.panel.ui.CustomItem
import dev.idroid.panel.ui.DeviceCards
import dev.idroid.panel.ui.Mark
import dev.idroid.panel.ui.Option
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section
import dev.idroid.panel.ui.SwitchItem
import dev.idroid.panel.ui.confirmHaptic
import java.io.IOException

/** Which device iDroid is, and what belongs to the system on it. */
internal class DevicePage(a: SettingsActivity) : SettingsPage(a) {
    override val title = R.string.settings_device

    override fun sections(): List<Section> = buildList {
        val now = device
        val all = Device.listed()
        val here = now.installed(a)
        val devices = all.map { d ->
            val installed = d.installed(a)
            val version = if (installed) d.installedVersion(a) else d.downloadFirmware(a).version
            RowItem(
                d.name(a),
                listOfNotNull(d.system, version).joinToString(" ") + " · " + if (installed) text(R.string.welcome_installed)
                    else a.getString(R.string.welcome_download, Setup.bytes(d.downloadFirmware(a).downloadTotal())),
                icon = d.tile(), selected = d == now, keywords = "switch 切换",
                enabled = d != now || (a.layout == AppLayout.CARDS && installed),
            ) {
                if (d != now) a.switchTo(d)
                else if (!a.busy()) a.startActivity(Intent(a, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        add(Section(
            if (a.layout == AppLayout.CARDS) listOf(
                CustomItem(text(R.string.settings_device), "devices switch 切换 设备", devices.map { it.title }, standalone = true) {
                    DeviceCards(devices)
                },
            ) else devices,
            header = text(R.string.settings_device_switch_header),
        ))
        if (now == Device.PHONE) add(phoneModels(a, a.layout, PhoneProfiles.current(a),
            !DownloadService.running() && !systemBusy, a::switchPhone))

        // Sales identity and serial number are both what the guest reports about itself.
        add(Section(buildList {
            if (now == Device.PHONE && here) {
                val presets = DeviceModels.all()
                val chosen = DeviceModels.selected(a)
                add(ChoiceItem(
                    text(R.string.settings_device_profile),
                    DeviceModels.label(a, chosen),
                    { presets.map { Option(DeviceModels.label(a, it)) } },
                    presets.indexOf(chosen),
                    note = text(R.string.settings_device_profile_note),
                    keywords = "device model profile siri ai 设备型号 销售型号 国内版 智能 预设 地区",
                ) { i ->
                    val changed = presets[i] != chosen
                    DeviceModels.choose(a, presets[i])
                    a.changed()
                    if (changed) a.promptDeviceProfileRestart()
                })
            }
            add(RowItem(
                text(R.string.settings_serial), mark = Mark.NEXT, value = Kernel.effectiveSerial(a),
                keywords = "serial number 序列号 设备信息 关于本机",
                onClick = ::editSerial,
            ))
        }, header = text(R.string.settings_device_identity)))
        if (now == Device.WATCH) add(Section(
            listOf(SwitchItem(
                text(R.string.settings_watch_charger), BatteryLink.watchOnCharger(a), "nightstand 充电 床头",
            ) { BatteryLink.setWatchOnCharger(a, it); a.changed() }),
            footer = text(R.string.settings_watch_charger_on),
        ))
        val packages = PackagesPage(a)
        if (packages.available) add(Section(listOf(
            RowItem(
                text(packages.title), icon = Pages.PACKAGES.icon, mark = Mark.NEXT, value = packages.summary(),
                keywords = PackagesPage.NAMES,
            ) { a.open(Pages.PACKAGES) },
        )))
        val counts = FirmwareConnections.CHOICES
        add(Section(
            listOf(ChoiceItem(
                text(R.string.settings_download_connections), "${FirmwareConnectionChooser.get(a)}",
                { counts.map { Option(FirmwareConnectionChooser.label(a, it)) } },
                counts.indexOf(FirmwareConnectionChooser.get(a)), note = text(R.string.firmware_connections_hint),
                keywords = "parallel 并行 下载 固件",
            ) { panel.edit().putInt(FirmwareConnections.KEY, counts[it]).apply(); a.changed() }),
            header = text(R.string.settings_firmware_downloads),
        ))

        // Everything that restarts, repairs, resets or reads the guest stays in one card.
        val maintenance = buildList {
            if (here && now.ios()) add(RowItem(
                text(R.string.maintenance_title), mark = Mark.NEXT,
                keywords = "backup restore update 升级 导入 导出 备份 恢复",
            ) { a.startActivity(android.content.Intent(a, MaintenanceActivity::class.java)) })
            if (here) {
                add(RowItem(
                    text(R.string.settings_restart_system), text(R.string.settings_restart_system_detail),
                    action = true, keywords = "restart reboot 重启",
                ) { a.maintain(now, Maintenance.RESTART) })
                add(RowItem(
                    text(R.string.settings_reparse_system), text(R.string.settings_reparse_system_detail),
                    action = true, keywords = "reparse rebuild cache 解析 系统 缓存",
                ) { a.maintain(now, Maintenance.REPARSE) })
                if (now.ios()) add(RowItem(
                    text(R.string.settings_guest_setup), text(R.string.settings_guest_setup_detail),
                    action = true, keywords = "setup assistant 向导 激活",
                ) { a.maintain(now, Maintenance.SETUP) })
                if (now == Device.PHONE) add(action(
                    R.string.safe_start, "crash boot 启动失败 崩溃", onClick = a::startSafely,
                ))
            }
        }
        if (maintenance.isNotEmpty()) add(Section(maintenance, header = text(R.string.settings_system_maintenance)))
        if (now != Device.PHONE && a.hasDeletableSystems()) add(Section(listOf(action(
            R.string.settings_delete_system, "remove uninstall storage 存储 空间", danger = true, onClick = a::deleteSystem,
        ))))
    }

    /** The serial number the system says it has (Settings, General, About). */
    private fun editSerial() {
        val system = device.system
        val own = Kernel.serial(a)
        val unset = Kernel.defaultSerial(a)
        val gap = (10 * a.resources.displayMetrics.density).toInt()
        val field = Dialogs.field(a).apply {
            isSingleLine = true
            typeface = Typeface.MONOSPACE
            letterSpacing = .06f
            hint = unset
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(Kernel.MAX_SERIAL_LENGTH))
            setText(own)
            setSelection(length())
        }
        val random = Dialogs.button(a, R.string.settings_serial_random) {
            field.error = null
            field.setText(Kernel.randomSerial())
            field.setSelection(field.length())
        }
        // Below the field where its words would leave that too little room.
        random.measure(0, 0)
        val beside = random.measuredWidth <= 11 * gap
        val row = LinearLayout(a).apply {
            orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            addView(field, LinearLayout.LayoutParams(if (beside) 0 else MATCH_PARENT, WRAP_CONTENT, if (beside) 1f else 0f))
            addView(random, LinearLayout.LayoutParams(if (beside) WRAP_CONTENT else MATCH_PARENT, WRAP_CONTENT).apply {
                if (beside) marginStart = gap else topMargin = gap
            })
        }
        val dialog = Dialogs.sheet(a).setTitle(R.string.settings_serial)
            .setMessage(a.getString(R.string.settings_serial_detail, system, unset)).setView(row)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null).show()
        // Not the dialog's own answer: it stays open for a number that is none.
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
            val wanted = field.text.toString().trim()
            if (wanted.isNotEmpty() && !Kernel.isValidSerial(wanted)) {
                field.error = a.getString(R.string.settings_serial_invalid)
                return@setOnClickListener
            }
            try {
                Kernel.setSerial(a, wanted)
            } catch (e: IOException) {
                return@setOnClickListener a.say(a.getString(R.string.settings_serial_failed, e.message))
            }
            confirmHaptic(a.window.decorView)
            dialog.dismiss()
            a.changed()
        }
    }
}
