// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.idroid.panel.ui.AppLayout
import dev.idroid.panel.ui.ChoiceItem
import dev.idroid.panel.ui.GlassPrefs
import dev.idroid.panel.ui.GlassTier
import dev.idroid.panel.ui.CustomItem
import dev.idroid.panel.ui.LocalPalette
import dev.idroid.panel.ui.NoteItem
import dev.idroid.panel.ui.Option
import dev.idroid.panel.ui.Palette
import dev.idroid.panel.ui.Section
import dev.idroid.panel.ui.Sign
import dev.idroid.panel.ui.Signs
import dev.idroid.panel.ui.Slider
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.SwitchItem
import dev.idroid.panel.ui.Text
import dev.idroid.panel.ui.Type
import kotlin.math.roundToInt

/**
 * The display and graphics: the app's look and its window's brightness, which change at once, and
 * what iOS is drawn with, which most of the time takes a boot ([BootedSettings]).
 */
internal class DisplayPage(a: SettingsActivity) : SettingsPage(a) {
    override val title = R.string.settings_cat_display

    /** Once shown a switch stays while the page does, so that a tap by mistake can be taken back. */
    private var offersCpu = false
    private var offersImmersive = false

    override fun sections(): List<Section> = buildList {
        val device = device
        add(appearance())
        add(glass())
        if (device == Device.PHONE) phone()
        add(brightness(device))
        if (device == Device.MAC) add(mac())
        graphics(device)
    }

    private fun appearance() = Section(
        header = text(R.string.settings_appearance),
        items = buildList {
            val layout = a.layout
            add(ChoiceItem(text(R.string.layout_title), text(layout.title),
                { AppLayout.entries.map { Option(text(it.title), text(it.detail)) } },
                layout.ordinal, keywords = "layout cards lists interface 界面 布局 卡片 列表",
            ) {
                AppLayout.entries[it].save(a)
                a.changed()
            })
            add(CustomItem(
                text(R.string.settings_theme), "theme dark light 主题 深色 浅色",
                listOf(text(R.string.theme_light), text(R.string.theme_dark)),
            ) { Themes() })
            val following = a.look == ThemePrefs.SYSTEM
            add(SwitchItem(text(R.string.theme_system), following, "theme dark light 主题 深色 浅色") { follow ->
                choose(if (follow) ThemePrefs.SYSTEM else if (a.dark(a.look)) ThemePrefs.DARK else ThemePrefs.LIGHT)
            })
        },
    )

    private fun glass(): Section {
        val supported = GlassTier.supported()
        val enabled = GlassPrefs.enabled(a)
        return Section(
            header = text(R.string.liquid_glass),
            footer = when {
                !supported -> text(R.string.liquid_glass_unavailable)
                enabled && GlassTier.of(a) == GlassTier.SOLID && a.glassStrength > 0 ->
                    text(R.string.liquid_glass_limited)
                else -> text(R.string.liquid_glass_strength_detail)
            },
            items = if (!supported) listOf(NoteItem(text(R.string.liquid_glass_off)))
            else listOf(
                SwitchItem(text(R.string.liquid_glass), enabled, "glass blur refraction 液态玻璃 模糊 折射") {
                    GlassPrefs.enable(a, it)
                    a.changed()
                },
                CustomItem(text(R.string.liquid_glass_strength), "glass intensity 强度 透明度") {
                    val strength = a.glassStrength
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(text(R.string.liquid_glass_strength), style = Type.callout)
                            Text(a.getString(R.string.liquid_glass_percent, strength), style = Type.callout,
                                color = LocalPalette.current.secondary)
                        }
                        Slider(text(R.string.liquid_glass_strength), strength / 100f, enabled) {
                            a.changeGlassStrength((it * 100).roundToInt())
                        }
                    }
                },
            ),
        )
    }

    private fun choose(mode: Int) {
        ThemePrefs.setMode(a, mode)
        a.changed()
    }

    private fun MutableList<Section>.phone() {
        val prefs = a.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
        val now = Device.phoneDisplay(
            a, prefs.getInt(PhoneDisplay.WIDTH, PhoneDisplay.DEFAULT_WIDTH),
            prefs.getInt(PhoneDisplay.SCALE, PhoneDisplay.DEFAULT_SCALE),
        )
        val widths = listOf(PhoneDisplay.AUTO, PhoneDisplay.IPHONE_14) + PhoneDisplay.WIDTHS.toList()
        val scales = listOf(PhoneDisplay.AUTO, 2, 3)
        val islands = listOf("off", "activities", "always")
        val auto = option(R.string.phone_points_auto, 0, "", 0).label
        fun points(n: Int) = text(R.string.phone_points_short, n)
        add(Section(
            header = text(R.string.phone_display),
            items = listOfNotNull(
                ChoiceItem(
                    text(R.string.phone_zoom),
                    when (now.requestedWidth) {
                        PhoneDisplay.AUTO -> "$auto · ${points(fit(now).points)}"
                        PhoneDisplay.IPHONE_14 -> "iPhone 14"
                        else -> points(now.points)
                    },
                    { widths.map { width(it, now) } },
                    widths.indexOf(now.requestedWidth),
                    note = text(R.string.phone_zoom_detail),
                    keywords = "zoom points display size resolution 缩放 显示大小 分辨率",
                ) { prefs.edit().putInt(PhoneDisplay.WIDTH, widths[it]).apply(); a.changed() }.takeIf { !Device.olderIOS(a) },
                ChoiceItem(
                    text(R.string.phone_quality),
                    if (now.quality == PhoneDisplay.AUTO) "$auto · ${now.scale}×" else "${now.scale}×",
                    {
                        scales.map {
                            val at = Device.phoneDisplay(a, now.requestedWidth, it)
                            Option(if (it == PhoneDisplay.AUTO) "$auto · ${at.scale}×" else "$it×", at.mode().replace('x', '×'))
                        }
                    },
                    scales.indexOf(now.quality),
                    keywords = "quality render scale resolution 画质 渲染 分辨率",
                ) { prefs.edit().putInt(PhoneDisplay.SCALE, scales[it]).apply(); a.changed() },
                islands.indexOf(panel.getString(Kernel.DYNAMIC_ISLAND, "off")).coerceAtLeast(0).let { at ->
                    val names = listOf(
                        R.string.settings_dynamic_island_off, R.string.settings_dynamic_island_activities,
                        R.string.settings_dynamic_island_always,
                    ).map { text(it) }
                    ChoiceItem(
                        text(R.string.settings_dynamic_island), names[at], { names.map { Option(it) } }, at,
                        keywords = "dynamic island notch cutout live activity 灵动岛 刘海 遮挡 实时活动",
                    ) { panel.edit().putString(Kernel.DYNAMIC_ISLAND, islands[it]).apply(); a.changed() }
                }.takeIf { !Device.olderIOS(a) },
            ),
        ))
        fun switch(title: Int, footer: Int, store: SharedPreferences, key: String, keywords: String) = add(Section(
            footer = text(footer),
            items = listOf(SwitchItem(text(title), store.getBoolean(key, false), keywords) {
                store.edit().putBoolean(key, it).apply()
                a.changed()
            }),
        ))
        offersImmersive = offersImmersive || Device.offersImmersive(a)
        // The iPhone 14's own size stays as it is.
        if (offersImmersive && now.requestedWidth != PhoneDisplay.IPHONE_14 && !Device.olderIOS(a)) switch(
            R.string.phone_immersive, R.string.phone_immersive_detail, prefs, PhoneDisplay.IMMERSIVE,
            "tall screen immersive aspect black bars 全屏 黑边",
        )
        switch(
            R.string.phone_pixel_perfect, R.string.phone_pixel_perfect_detail, prefs, PhoneDisplay.PIXEL_PERFECT,
            "pixel perfect alignment 像素 精确 对齐",
        )
        switch(
            R.string.settings_lock_screen, R.string.settings_lock_screen_detail, panel, LockScreen.LOCK_PREF,
            "lock screen cover sheet passcode wake sleep side button 锁屏 锁定 密码 唤醒 鎖定畫面 密碼",
        )
    }

    /** What Auto makes of this screen: on the CPU at 2x, whatever the quality above says (Kernel.boot). */
    private fun fit(now: PhoneDisplay): PhoneDisplay =
        Device.phoneDisplay(a, PhoneDisplay.AUTO, if (Gpu.cpuChosen(a)) 2 else now.scale)

    /** A width of the interface size's menu. */
    private fun width(requested: Int, now: PhoneDisplay): Option {
        if (requested == PhoneDisplay.IPHONE_14) return option(R.string.phone_points_iphone14)
        if (requested != PhoneDisplay.AUTO) {
            val native = Device.phoneDisplay(a, requested, 3).nativeFit()
            return Option(
                text(R.string.phone_points_short, requested),
                if (native) option(R.string.phone_points_native, requested).detail else null,
            )
        }
        val fit = fit(now)
        if (Gpu.cpuChosen(a)) return option(R.string.phone_points_auto_cpu, fit.points, fit.mode())
        return option(
            when (fit.autoFit()) {
                PhoneDisplay.AutoFit.NATIVE -> R.string.phone_points_auto_native
                PhoneDisplay.AutoFit.FITS -> R.string.phone_points_auto
                PhoneDisplay.AutoFit.MIN_WIDTH -> R.string.phone_points_auto_min
                else -> R.string.phone_points_auto_fallback
            },
            fit.points, fit.mode(), fit.scale,
        )
    }

    /** A text of the form "name · what it means", in its two parts. */
    private fun option(text: Int, vararg args: Any): Option {
        val parts = text(text, *args).split(" · ", limit = 2)
        return Option(parts[0], parts.getOrNull(1))
    }

    private fun brightness(device: Device) = Section(
        header = text(R.string.panel_brightness),
        footer = text(R.string.panel_guest_detail).takeIf { device.iphone() },
        items = buildList {
            add(SwitchItem(text(R.string.panel_brightness_follow), WindowBrightness.follows(a), "auto screen 自动亮度 屏幕") {
                WindowBrightness.follow(a, it)
                a.changed()
            })
            add(CustomItem(text(R.string.panel_brightness), "brightness screen 亮度 屏幕") { Brightness() })
            if (device.iphone())
                add(switch(R.string.panel_guest, WindowBrightness.GUEST, keywords = "guest brightness dim 调光") {
                    MainActivity.refreshBrightnessFromPrefs()
                })
        },
    )

    private fun mac(): Section {
        // The monitor of a computer decides both while iDroid shows macOS there.
        val elsewhere = text(R.string.settings_mac_resolution_desktop_override)
            .takeIf { MacDesktopPrefs.load(a).enabled }
        val turned = Device.MacOrientation.current(a)
        val orientations = Device.MacOrientation.entries
        val (w, h, dpi) = Device.macLocalDisplayMetrics(a)
        val caps = MacDesktop.localResolutionChoiceCaps(
            Device.MacResolutionCap.entries.map { it.maxWidth }.toIntArray(), w, h, dpi,
        )
        val cap = MacDesktop.selectedLocalResolutionIndex(caps, Device.MacResolutionCap.current(a).maxWidth, w, h, dpi)
        val sizes = caps.map {
            val (x, y) = MacDesktop.resolveLocalGeometry(it, w, h, dpi, turned == Device.MacOrientation.PORTRAIT)
            Option(if (it == 0) text(R.string.settings_mac_resolution_auto_detail, "$x×$y") else "$x×$y")
        }
        return Section(
            header = text(R.string.phone_display),
            footer = text(R.string.settings_mac_resolution_help),
            items = listOf(
                ChoiceItem(
                    text(R.string.settings_mac_orientation), elsewhere ?: text(turned.label),
                    { orientations.map { Option(text(it.label)) } }, turned.ordinal, enabled = elsewhere == null,
                    keywords = "display orientation portrait landscape vertical horizontal 方向 横屏 竖屏",
                ) { orientations[it].save(a); a.changed() },
                ChoiceItem(
                    text(R.string.settings_mac_resolution), elsewhere ?: sizes[cap].label, { sizes }, cap,
                    enabled = elsewhere == null, keywords = "display resolution scale dpi 分辨率 缩放 显示",
                ) { Device.MacResolutionCap.fromMaxWidth(caps[it]).save(a); a.changed() },
            ),
        )
    }

    private fun MutableList<Section>.graphics(device: Device) {
        val refresh = Gpu.RefreshMode.current(a)
        val modes = Gpu.RefreshMode.entries.filter { device.ios() || it != Gpu.RefreshMode.FIXED }
        add(Section(listOfNotNull(
            // visionOS draws at 60 Hz, whatever is chosen (Gpu.options).
            if (device == Device.VISION) null else ChoiceItem(
                text(R.string.settings_refresh), text(refresh.label),
                { modes.map { Option(text(it.label), text(it.detail)) } }, modes.indexOf(refresh),
                keywords = "refresh rate hz 120hz 90hz 60hz 30hz fps promotion 刷新率 高刷 限帧 卡顿",
            ) { modes[it].save(a); a.changed() },
            SwitchItem(text(R.string.settings_performance), PerformanceOverlay.enabled(a), "fps frame rate overlay 性能 浮层 帧率") {
                PerformanceOverlay.setEnabled(a, it)
                a.changed()
            },
        ), header = text(R.string.settings_graphics_performance)))

        // Both compatibility switches render the guest in a safer way; keep them together.
        val compatibility = buildList {
            if (device.ios()) add(SwitchItem(
                text(R.string.settings_renderbox_gpu), Gpu.renderBoxGpuEnabled(a),
                "swiftui renderbox gpu blank white empty text font 空白 白屏 字体 文字 渲染",
            ) {
                Gpu.setRenderBoxGpu(a, it)
                a.changed()
            })
            val cpu = Gpu.cpuChosen(a)
            offersCpu = offersCpu || cpu
            if (offersCpu) add(SwitchItem(
                text(R.string.settings_cpu_rendering), cpu, "cpu software gpu 软件 渲染 显卡",
            ) {
                Gpu.chooseCpu(a, it)
                a.changed()
            })
        }
        if (compatibility.isNotEmpty()) add(Section(
            compatibility,
            header = text(R.string.settings_render_compatibility),
            footer = listOfNotNull(
                if (device.ios()) text(R.string.settings_renderbox_gpu_detail) else null,
                if (offersCpu) {
                    if (device.iphone()) text(R.string.settings_cpu_rendering_lighter)
                    else words(R.string.settings_cpu_rendering_detail)
                } else null,
            ).joinToString("\n\n").ifEmpty { null },
        ))

        val bundled = Gpu.carriesBundledDriver(a)
        val turnipCapable = Gpu.carriesTurnip(a)
        if (!bundled && !turnipCapable) return
        val advanced = buildList {
            if (bundled) {
                val drivers = Gpu.driverModes(a)
                val preferred = Gpu.DriverMode.current(a)
                val driver = drivers.indexOf(preferred).coerceAtLeast(0)
                add(ChoiceItem(
                    text(R.string.settings_gpu_driver), text(drivers[driver].label),
                    { drivers.map { mode ->
                        val detail = when (mode) {
                            Gpu.DriverMode.SYSTEM -> text(R.string.graphics_system_detail)
                            Gpu.DriverMode.AUTO -> text(R.string.graphics_auto_detail)
                            else -> null
                        }
                        Option(text(mode.label), detail)
                    } }, driver,
                    keywords = "gpu driver vulkan adreno mali mesa turnip panvk white screen missing labels 骁龙 显卡 驱动 白屏 缺字 图标文字",
                ) { drivers[it].save(a); a.changed() })
            }
            if (turnipCapable) {
                val turnip = Gpu.TurnipMode.current(a)
                add(ChoiceItem(
                    text(R.string.settings_turnip_mode), text(turnip.label),
                    { Gpu.TurnipMode.entries.map { Option(text(it.label)) } }, turnip.ordinal,
                    keywords = "vulkan gpu ubwc sysmem flicker 显卡 渲染 安全模式 闪屏 闪烁",
                ) { Gpu.TurnipMode.entries[it].save(a); a.changed() })
                if (Gpu.DriverMode.current(a) == Gpu.DriverMode.TURNIP &&
                    (turnip == Gpu.TurnipMode.UBWC || turnip == Gpu.TurnipMode.UBWC_HINT)) {
                    add(RowItem(
                        text(R.string.graphics_safe_action), text(R.string.graphics_safe_restart),
                        action = true, keywords = "turnip flicker 闪屏 闪烁",
                    ) {
                        Gpu.TurnipMode.SAFE.save(a)
                        a.changed()
                    })
                }
            }
        }
        add(Section(
            advanced,
            header = text(R.string.settings_advanced_graphics),
            footer = if (turnipCapable) {
                if (bundled && Gpu.DriverMode.current(a) == Gpu.DriverMode.TURNIP)
                    text(R.string.graphics_white_screen_help) + "\n\n" + text(R.string.settings_turnip_help)
                else text(R.string.settings_turnip_help)
            } else null,
        ))
    }

    // ---- what only this page draws ----

    @Composable
    private fun Brightness() {
        var level by remember(a.revision) { mutableIntStateOf(WindowBrightness.level(a)) }
        Slider(
            text(R.string.panel_brightness), level / 100f, enabled = !WindowBrightness.follows(a),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            level = (it * 100).roundToInt()
            WindowBrightness.level(a, level)
        }
    }

    @Composable
    private fun Themes() = Row(
        Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 16.dp, vertical = 16.dp),
        Arrangement.SpaceEvenly,
    ) {
        val dark = a.dark(a.look)
        Thumbnail(text(R.string.theme_light), Palette.Light, !dark) { choose(ThemePrefs.LIGHT) }
        Thumbnail(text(R.string.theme_dark), Palette.Dark, dark) { choose(ThemePrefs.DARK) }
    }

    /** The settings in small, in one of the two looks. */
    @Composable
    private fun Thumbnail(name: String, colors: Palette, on: Boolean, onClick: () -> Unit) {
        val palette = LocalPalette.current
        Column(
            Modifier.clip(RoundedCornerShape(20.dp)).selectable(on, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.size(62.dp, 104.dp).clip(RoundedCornerShape(14.dp)).background(colors.background)
                    .border(1.dp, palette.separator, RoundedCornerShape(14.dp)).padding(7.dp, 12.dp),
                Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(26.dp, 5.dp).clip(CircleShape).background(colors.ink))
                for (height in listOf(22, 34)) Box(
                    Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(6.dp)).background(colors.card),
                ) {
                    Box(Modifier.offset(6.dp, 8.dp).size(18.dp, 4.dp).clip(CircleShape).background(colors.separator))
                    Box(
                        Modifier.align(Alignment.TopEnd).offset(-6.dp, 7.dp).size(10.dp, 6.dp)
                            .clip(CircleShape).background(if (height == 22) Palette.On else Palette.Action),
                    )
                }
            }
            Text(name, style = Type.subhead)
            Box(
                Modifier.size(22.dp).clip(CircleShape)
                    .then(
                        if (on) Modifier.background(Palette.Action)
                        else Modifier.border(1.5.dp, palette.secondary, CircleShape),
                    ),
                Alignment.Center,
            ) { if (on) Sign(Signs.Check, 15.dp, Color.White) }
        }
    }
}
