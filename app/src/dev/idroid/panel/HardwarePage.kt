// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.idroid.panel.ui.SectionCard
import dev.idroid.panel.ui.Mark
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section
import dev.idroid.panel.ui.SwitchItem

/** What of this phone the system may use, and what Android lets iDroid do. */
internal class HardwarePage(a: SettingsActivity) : SettingsPage(a) {
    override val title = R.string.settings_cat_hardware

    /** A permission taken back in Android's settings turns off what it was for, as the switches show it. */
    override fun shown() {
        if (!device.iphone()) return
        if (MicLink.optedIn(a) && !MicLink.enabled(a)) MicLink.toggle(a, false)
        if (CellularLink.optedIn(a) && !CellularLink.granted(a)) CellularLink.toggle(a, false)
    }

    override fun sections(): List<Section> = buildList {
        val device = device
        if (device.iphone()) {
            camera()
            microphone()
            touchId()
        }
        if (device.ios()) audio()
        if (device.iphone() && CellularLink.supported(a)) cellular()
        add(permissions(device))
        if (device.ios()) add(Section(
            listOf(privilege(HostPrivilege.activeTier())),
            header = text(R.string.settings_privilege_group),
            footer = words(R.string.settings_privilege_detail),
        ))
    }

    private fun MutableList<Section>.camera() {
        val enabled = panel.getBoolean(CameraLink.ENABLED, true)
        val detected = panel.getStringSet(CameraLink.DETECTED_LENSES, null).orEmpty()
        val found = CameraLink.LENS_ORDER.filter { it in detected }.map { text(lensLabel(it)) }
        add(Section(
            listOfNotNull(
                switch(R.string.settings_camera, CameraLink.ENABLED, unset = true, keywords = "相机 摄像头"),
                if (!enabled) null else RowItem(
                    text(R.string.camera_lenses),
                    if (found.isEmpty()) text(R.string.camera_lenses_probe)
                    else text(R.string.camera_lenses_found, found.joinToString(", ")),
                    mark = Mark.NEXT, keywords = "camera lens telephoto zoom 超广角 长焦 镜头",
                ) { chooseLenses() },
                if (!enabled || !panel.getBoolean(CameraLink.HAS_WIDE, false)) null
                else switch(R.string.camera_wide, CameraLink.PREFER_WIDE, keywords = "wide angle lens 广角 镜头"),
            ),
            header = text(R.string.settings_camera_group),
            footer = text(R.string.settings_camera_detail),
        ))
    }

    private fun MutableList<Section>.microphone() {
        add(Section(
            listOf(SwitchItem(text(R.string.mic_input), MicLink.enabled(a), "audio siri 录音 语音 唤醒") {
                MicLink.toggle(a, it)
                a.changed()
            }),
            header = text(R.string.settings_microphone_group),
            footer = text(R.string.mic_siri_detail),
        ))
    }

    private fun MutableList<Section>.touchId() {
        if (!BiometricLink.supported(a)) return
        val biometric = BiometricLink.status(a)
        val selected = biometric == BiometricLink.OK && BiometricLink.enabled(a)
        val mesa = BiometricLink.nativePluginEnabled(a)
        // A missing permission is still askable: tapping the switch requests it. Only a
        // missing fingerprint sensor, enrolment or platform support greys the switch out.
        val canFingerprint = biometric == BiometricLink.OK || biometric == BiometricLink.NO_PERMISSION
        add(Section(
            listOfNotNull(
                SwitchItem(
                    text(R.string.settings_touch_id), selected,
                    "fingerprint touch id biometric unlock 指纹 解锁 生物识别",
                    enabled = canFingerprint,
                ) { on ->
                    if (!on) {
                        BiometricLink.setOptIn(a, false)
                        a.changed()
                    } else {
                        // Android's system prompt decides; the switch turns on only after it succeeds.
                        BiometricLink.authenticate(a) { ok ->
                            if (ok) BiometricLink.setOptIn(a, true)
                            a.changed()
                        }
                    }
                },
                // Experimental guest module (K90/libBKDM1 for iOS 26.6.2). Off by default: enabling
                // it on 27.2.1 can leave fonts and every app blank, while HasMesa alone stays usable.
                // Keep the opt-out reachable if Android loses enrolment while the plugin is active.
                if (selected || mesa) SwitchItem(
                    text(R.string.settings_touch_id_mesa), mesa,
                    "touch id mesa libbkdm1 biometrickitd plugin 插件 兼容",
                ) { on ->
                    BiometricLink.setMesaPluginEnabled(a, on)
                    a.changed()
                } else null,
            ),
            header = text(R.string.settings_touch_id_group),
            footer = when (biometric) {
                BiometricLink.OK -> text(when {
                    !selected -> R.string.touch_id_disabled_help
                    mesa -> R.string.settings_touch_id_detail
                    else -> R.string.settings_touch_id_detail_plugin
                })
                BiometricLink.NO_PERMISSION -> text(R.string.settings_touch_id_ask)
                BiometricLink.NOT_ENROLLED -> text(R.string.settings_touch_id_not_enrolled)
                else -> text(R.string.settings_touch_id_unavailable)
            },
        ))
    }

    private fun MutableList<Section>.audio() {
        val items = buildList {
            add(switch(
                R.string.settings_background_audio, BackgroundService.BACKGROUND_AUDIO,
                keywords = "music playback media lock screen 后台 听歌 音乐 锁屏",
            ) { BackgroundService.audioSettingsChanged() })
            if (device.iphone()) add(switch(
                R.string.settings_audio_effects, MainActivity.AUDIO_EFFECTS, keywords = "sound dolby equalizer 音效 均衡器",
            ) { BackgroundService.audioSettingsChanged() })
        }
        add(Section(
            items,
            header = text(R.string.settings_audio_group),
            footer = listOfNotNull(
                words(R.string.settings_background_audio_detail),
                if (device.iphone()) text(R.string.settings_audio_effects_detail) else null,
            ).joinToString("\n\n"),
        ))
    }

    private fun MutableList<Section>.cellular() {
        add(Section(
            listOf(SwitchItem(
                text(R.string.cellular_status), CellularLink.optedIn(a) && CellularLink.granted(a),
                "cellular sim carrier phone 蜂窝 双卡 运营商",
            ) { CellularLink.toggle(a, it); a.changed() }),
            header = text(R.string.settings_cellular_group),
            footer = text(R.string.cellular_status_detail),
        ))
    }

    private fun lensLabel(name: String) = when (name) {
        CameraLink.FRONT -> R.string.camera_lens_front
        CameraLink.ULTRA_WIDE -> R.string.camera_lens_ultra
        CameraLink.TELEPHOTO -> R.string.camera_lens_tele
        else -> R.string.camera_lens_back
    }

    private fun chooseLenses() {
        if (systemBusy) return
        if (a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(arrayOf(Manifest.permission.CAMERA), CameraLink.REQUEST)
            return
        }
        val app = a.applicationContext
        a.work("camera-lenses", Dialogs.builder(a).setTitle(R.string.camera_lenses_checking), {
            CameraLink.probeAuxiliary(app)
            CameraLink.detectedLenses(CameraLink.capabilities(app))
        }) { result ->
            val found = result.getOrNull()
            if (found.isNullOrEmpty()) {
                a.say(R.string.camera_lenses_unavailable)
                return@work
            }
            panel.edit().putStringSet(CameraLink.DETECTED_LENSES, found).apply()
            a.changed()
            showLenses(found)
        }
    }

    private fun showLenses(found: Set<String>) {
        var selected by mutableStateOf(CameraLink.enabledLenses(a, found).toSet())
        var needsRear by mutableStateOf(false)
        Dialogs.builder(a).setTitle(R.string.camera_lenses).setMessage(R.string.camera_lenses_detail)
            .setContent {
                SectionCard(Section(CameraLink.LENS_ORDER.filter { it in found }.map { lens ->
                    SwitchItem(a.getString(lensLabel(lens)), lens in selected) { checked ->
                        needsRear = !checked && lens != CameraLink.FRONT &&
                            selected.none { it != lens && it != CameraLink.FRONT }
                        if (!needsRear) selected = if (checked) selected + lens else selected - lens
                    }
                }, footer = if (needsRear) a.getString(R.string.camera_lenses_need_rear) else null))
            }.setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                panel.edit().putStringSet(CameraLink.LENSES, selected)
                    .putBoolean(CameraLink.HAS_WIDE, CameraLink.ULTRA_WIDE in selected).apply()
                a.say(R.string.camera_lenses_applied)
                a.changed()
            }.show()
    }

    private fun permissions(device: Device) = Section(buildList {
        fun state(allowed: Boolean) = text(if (allowed) R.string.permission_allowed else R.string.permission_denied)
        if (device.ios() || device == Device.MAC) add(link(
            R.string.location_access, state(LocationLink.granted(a)), "gps 位置 权限", a::openPermissions,
        ))
        if (Build.VERSION.SDK_INT >= 37) add(link(R.string.net_lan, state(lan()), "lan 局域网 权限", ::askLan))
        val free = Setup.batteryUnrestricted(a)
        add(RowItem(
            text(R.string.battery_item), if (free) null else words(R.string.battery_on),
            mark = if (free) Mark.NEXT else Mark.WARNING, value = if (free) text(R.string.battery_off) else null,
            keywords = "background unrestricted whitelist doze kill 后台 白名单 无限制 杀后台",
        ) { Setup.requestBatteryUnrestricted(a) })
    }, header = text(R.string.settings_permissions_group))

    private fun lan() = a.checkSelfPermission(LAN) == PackageManager.PERMISSION_GRANTED

    private fun askLan() {
        if (!lan() && (a.shouldShowRequestPermissionRationale(LAN) || !panel.getBoolean(LAN_ASKED, false)))
            a.requestPermissions(arrayOf(LAN), REQUEST_LAN)
        else a.openPermissions()
    }

    override fun answered(request: Int, permission: String, granted: Boolean) = when (request) {
        CameraLink.REQUEST -> if (granted) chooseLenses()
            else denied(permission, R.string.camera_lenses, R.string.camera_permission_off)
        REQUEST_LAN -> panel.edit().putBoolean(LAN_ASKED, true).apply()
        MicLink.REQUEST -> {
            MicLink.toggle(a, granted)
            if (!granted) denied(permission, R.string.mic_input, R.string.mic_denied)
            Unit
        }
        CellularLink.REQUEST ->
            if (CellularLink.granted(a)) CellularLink.toggle(a, true)
            else denied(permission, R.string.cellular_status, R.string.cellular_status_denied)
        BiometricLink.REQUEST ->
            if (granted) BiometricLink.authenticate(a) { ok ->
                if (ok) BiometricLink.setOptIn(a, true)
                a.changed()
            } else denied(permission, R.string.settings_touch_id, R.string.settings_touch_id_denied)
        else -> Unit
    }

    private companion object {
        const val LAN = Manifest.permission.ACCESS_LOCAL_NETWORK
        const val LAN_ASKED = "lanAsked"
        const val REQUEST_LAN = 37
    }
}
