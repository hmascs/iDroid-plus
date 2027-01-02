// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.text.AnnotatedString
import dev.idroid.panel.ui.GlassPrefs
import dev.idroid.panel.ui.GlassTier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.idroid.panel.ui.AppLayout
import org.robolectric.RuntimeEnvironment
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.view.PixelCopy
import android.os.Looper
import android.view.Window
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Render the real settings window in an empty sandbox, without starting any guest services. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class, qualifiers = "zh-rCN-w393dp-h852dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassScreenTest {
    @Before fun emptyLibraryDirectory() {
        val app = RuntimeEnvironment.getApplication()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(90))
        // An uninstalled test APK has no extracted native libraries.
        app.applicationInfo.nativeLibraryDir = app.getDir("empty-libs", 0).absolutePath
    }

    // Drain the final frame after destroying each Compose window.
    @After fun drain() = settle()

    @Test fun settings() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use {
            val screen = it.get().window
            settle()
            val rendered = capture(screen, "settings")
            checkLightBackdrop(rendered)
        }
    }

    @Test fun switchingTabsKeepsNavigation() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use {
            val screen = it.get().window
            settle()
            screen.press(it.get().getString(R.string.settings_device))
            settle()
            capture(screen, "device")
            screen.checkSelection(it.get().getString(R.string.settings_device))
            screen.press(it.get().getString(R.string.tab_support))
            settle()
            capture(screen, "support")
            screen.checkSelection(it.get().getString(R.string.tab_support))
            screen.press(it.get().getString(R.string.settings_title))
            settle()
            assertTrue(screen.nodes().any { row -> row.has(it.get().getString(R.string.settings_cat_display)) })
        }
    }

    @Test fun cards() {
        AppLayout.CARDS.save(RuntimeEnvironment.getApplication())
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use {
            settle()
            val image = capture(it.get().window, "cards")
            checkLightBackdrop(image)
        }
    }

    @Test fun display() {
        val app = RuntimeEnvironment.getApplication()
        val intent = Intent(app, SettingsActivity::class.java).putExtra("page", "DISPLAY")
        Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use {
            settle()
            val window = it.get().window
            val pixels = capture(window, "display")
            assertTrue("Page must be visible", (1 until pixels.height step 8).any { y ->
                (1 until pixels.width step 8).any { x -> Color.green(pixels.getPixel(x, y)) < 150 }
            })
            val scroll = window.nodes().last {
                (it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f
            }
            assertTrue(scroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 320f))
            settle()
            capture(window, "display-compact")
            assertTrue(scroll.config[SemanticsProperties.VerticalScrollAxisRange].value() > 100f)
        }
    }

    @Test fun windowDialogAcceptsOnlyOneAnswer() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            val owner = controller.get()
            settle()
            var answers = 0
            val modal = Dialogs.builder(owner)
                .setTitle("应用界面设置")
                .setMessage("保存后，此界面将使用新的显示设置。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("应用") { _, _ -> answers++ }.show()
            val screen = requireNotNull(modal.window)
            val primary = requireNotNull(modal.getButton(DialogInterface.BUTTON_POSITIVE))
            primary.isEnabled = false
            settle()
            assertTrue(screen.nodes().any { it.has("应用") && it.config.contains(SemanticsProperties.Disabled) })
            primary.isEnabled = true
            settle()
            capture(screen, "dialog")
            val action = screen.nodes().first { it.has("应用") && it.config.contains(SemanticsActions.OnClick) }
                .config[SemanticsActions.OnClick].action!!
            assertTrue(action())
            assertTrue(action())
            settle()
            assertEquals(1, answers)
            assertTrue(!modal.isShowing)
        }
    }

    @Test fun sheetSelectsAndDismisses() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            settle()
            val owner = controller.get()
            val choices = Array(30) { "选项 ${it + 1}" }
            var picked = -1
            val sheet = Dialogs.sheet(owner).setTitle("系统选项")
                .setChoices(choices, 2) { _, i -> picked = i }.show()
            val window = requireNotNull(sheet.window)
            settle()
            capture(window, "sheet")
            window.checkSelection(choices[2])
            val rows = window.nodes()
            assertTrue(rows.any { (it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f })
            window.press(choices[3])
            settle()
            assertEquals(3, picked)
            assertTrue(!sheet.isShowing)
        }
    }

    @Test fun whiteScreenHelpFollowsDriverChoice() {
        val app = RuntimeEnvironment.getApplication()
        val lib = File(app.applicationInfo.nativeLibraryDir)
        // Only availability is probed. The window never loads either file.
        val bundled = listOf(File(lib, "libidroid_vulkan.so"), File(lib, Gpu.TURNIP))
        val previous = Gpu.DriverMode.current(app)
        val mode = Gpu.TurnipMode.current(app)
        try {
            bundled.forEach { assertTrue(it.createNewFile()) }
            Gpu.DriverMode.TURNIP.save(app)
            Gpu.TurnipMode.UBWC.save(app)
            val intent = Intent(app, SettingsActivity::class.java).putExtra("page", "DISPLAY")
            Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use { controller ->
                val activity = controller.get()
                val display = DisplayPage(activity)
                val hint = activity.getString(R.string.graphics_white_screen_help)
                val group = display.sections().single { it.footer?.contains(hint) == true }
                val safe = activity.getString(R.string.graphics_safe_action)
                val action = group.items.filterIsInstance<dev.idroid.panel.ui.RowItem>().single { it.title == safe }
                checkNotNull(action.onClick).invoke()
                assertEquals(Gpu.TurnipMode.SAFE, Gpu.TurnipMode.current(activity))
                assertEquals(Gpu.DriverMode.TURNIP, Gpu.DriverMode.current(activity))
                assertTrue(display.sections().flatMap { it.items }.none { it.title == safe })
                val driver = group.items.filterIsInstance<dev.idroid.panel.ui.ChoiceItem>().single { it.title == activity.getString(R.string.settings_gpu_driver) }
                val system = driver.options().indexOfFirst { it.label == activity.getString(R.string.settings_gpu_driver_system) }
                assertTrue(system >= 0)
                driver.onPick(system)
                settle()
                assertEquals(Gpu.DriverMode.SYSTEM, Gpu.DriverMode.current(activity))
                assertTrue(display.sections().none { it.footer?.contains(hint) == true })
                assertEquals(Gpu.TurnipMode.SAFE, Gpu.TurnipMode.current(activity))
            }
        } finally {
            mode.save(app)
            previous.save(app)
            bundled.forEach { it.delete() }
        }
    }

    @Test fun displayLayoutChoice() {
        val app = RuntimeEnvironment.getApplication()
        val intent = Intent(app, SettingsActivity::class.java).putExtra("page", "DISPLAY")
        Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use { controller ->
            val activity = controller.get()
            val window = activity.window
            settle()
            window.press(activity.getString(R.string.layout_title))
            settle()
            capture(window, "layout")
            window.press(activity.getString(R.string.layout_cards))
            settle()
            assertEquals(AppLayout.CARDS, AppLayout.of(activity))
            assertTrue(window.nodes().none { it.has(activity.getString(R.string.layout_grouped)) })
        }
    }

    @Test fun layoutChangeKeepsActiveSearch() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val window = activity.window
            settle()
            val query = activity.getString(R.string.liquid_glass)
            val field = window.nodes().first { it.config.contains(SemanticsActions.SetText) }
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(query)))
            settle()
            // The display subpage changes the order of the tabs while its parent stays alive.
            for (layout in listOf(AppLayout.CARDS, AppLayout.GROUPED)) {
                layout.save(activity)
                activity.changed()
                settle()
                assertEquals(query, window.nodes().single { it.config.contains(SemanticsActions.SetText) }
                    .config.getOrNull(SemanticsProperties.EditableText)?.text)
            }
        }
    }

    @Test fun searchSurvivesSwitchAndRecreation() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val window = activity.window
            settle()
            // On the compatibility build the glass section is explanatory text, not an action.
            val query = activity.getString(if (GlassTier.supported()) R.string.liquid_glass else R.string.layout_title)
            val field = window.nodes().first { it.config.contains(SemanticsActions.SetText) }
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(query)))
            settle()
            capture(window, "search")
            assertTrue(window.nodes().any { it.has(query) && it.config.contains(SemanticsActions.OnClick) })
            window.press(activity.getString(R.string.settings_device))
            settle()
            window.press(activity.getString(R.string.settings_title))
            settle()
            assertTrue(window.nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == query })
            controller.recreate()
            settle()
            assertTrue(controller.get().window.nodes().any {
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == query
            })
        }
    }

    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w760dp-h330dp-land-mdpi")
    fun shortRtlWindowKeepsActionsReachable() {
        val app = RuntimeEnvironment.getApplication()
        val oldScale = app.resources.configuration.fontScale
        RuntimeEnvironment.setFontScale(1.45f)
        try {
            Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
                val activity = controller.get()
                settle()
                capture(activity.window, "rtl-landscape")
                val message = activity.getString(R.string.liquid_glass_strength_detail)
                val dialog = Dialogs.builder(activity).setTitle(activity.getString(R.string.liquid_glass))
                    .setMessage(List(6) { message }.joinToString("\n"))
                    .setPositiveButton(android.R.string.ok, null).show()
                settle()
                val window = requireNotNull(dialog.window)
                val range = window.nodes().last {
                    (it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f
                }
                assertTrue(range.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 5000f))
                settle()
                capture(window, "rtl-dialog")
                val label = activity.getString(android.R.string.ok)
                val action = window.nodes().first { it.has(label) && it.config.contains(SemanticsActions.OnClick) }
                assertTrue(action.boundsInWindow.height > 0 && action.boundsInWindow.bottom <= window.decorView.height)
                window.press(label)
                settle()
                assertTrue(!dialog.isShowing)
            }
        } finally {
            RuntimeEnvironment.setFontScale(oldScale)
        }
    }

    @Test fun reducedEffectsAndFinalSliderValue() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.changeGlassStrength(25)
            activity.changeGlassStrength(0)
            controller.pause()
            assertEquals(0, GlassPrefs.strength(activity))
            assertEquals(GlassTier.SOLID, GlassTier.of(activity))
            controller.resume()
            settle()
            capture(activity.window, "reduced")
        }
    }

    private fun View.roots(): List<RootForTest> = when (this) {
        is RootForTest -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).roots() }
        else -> emptyList()
    }

    private fun SemanticsNode.flatten(): List<SemanticsNode> = listOf(this) + children.flatMap { it.flatten() }

    private fun Window.nodes() = decorView.roots().flatMap { it.semanticsOwner.rootSemanticsNode.flatten() }
    private fun SemanticsNode.has(label: String) =
        config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true

    private fun Window.checkSelection(label: String) {
        assertTrue("Tab $label must be selected", nodes().any {
            it.has(label) && it.config.getOrNull(SemanticsProperties.Selected) == true
        })
    }

    private fun Window.press(label: String) {
        val nodes = nodes()
        val target = nodes.lastOrNull { it.has(label) && it.config.contains(SemanticsActions.OnClick) }
        checkNotNull(target) { "Missing action $label" }
        assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke())
    }

    private fun settle() {
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(180))
            Thread.yield()
        }
    }

    private fun checkLightBackdrop(image: Bitmap) {
        // Sample both gutters because the highlights move and some areas stay white.
        val samples = listOf(1, image.width - 2).flatMap { x ->
            (2..21).map { step -> image.getPixel(x, image.height * step / 24) }
        }
        assertTrue("Light backdrop should keep dark text readable", samples.all {
            Color.alpha(it) == 255 && Color.luminance(it) > .70f
        })
        val tinted = samples.filter {
            val channels = listOf(Color.red(it), Color.green(it), Color.blue(it))
            channels.max() - channels.min() >= 4
        }
        assertTrue("Expected a varying tint along the margins", tinted.distinct().size >= 2)
    }

    private fun capture(window: Window, name: String): Bitmap {
        val view = window.decorView
        view.invalidate()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(view.width > 0 && view.height > 0)
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        var copied = false
        PixelCopy.request(window, image, { copied = it == PixelCopy.SUCCESS }, Handler(Looper.getMainLooper()))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(copied)
        System.getProperty("idroid.ui.capture")?.let { directory ->
            File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return image
    }
}
