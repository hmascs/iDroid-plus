// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.icu.text.ListFormatter
import android.net.Uri
import android.os.Bundle
import android.view.Display
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import dev.idroid.panel.ui.ActionBar
import dev.idroid.panel.ui.AppLayout
import dev.idroid.panel.ui.AlertButton
import dev.idroid.panel.ui.EmptyState
import dev.idroid.panel.ui.LocalOverlay
import dev.idroid.panel.ui.LocalPalette
import dev.idroid.panel.ui.LocalReduceMotion
import dev.idroid.panel.ui.Mark
import dev.idroid.panel.ui.Page
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.SearchField
import dev.idroid.panel.ui.Section
import dev.idroid.panel.ui.SectionCard
import dev.idroid.panel.ui.Signs
import dev.idroid.panel.ui.SettingsTabs
import dev.idroid.panel.ui.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/**
 * The app's settings, which the launcher's shortcut opens (a long press on the app's icon,
 * res/xml/shortcuts.xml): a page of [Pages], the first one if none is asked for. The three tabs share a window. Other pages
 * open above their parent so that Back returns to it. Settings are
 * a task of their own (AndroidManifest.xml): opening them leaves iOS's where it is.
 */
class SettingsActivity : ScreenActivity() {
    internal lateinit var reports: ReportReader
        private set
    private lateinit var model: String
    private var entry by mutableStateOf(Pages.MAIN)
    private var tabbed = false
    private var opening = false
    private val tabs = mutableMapOf<Pages, SettingsPage>()
    private lateinit var page: SettingsPage
    /** The title of a row to point out: what was searched for. */
    private var focus by mutableStateOf<String?>(null)
    private var inFront by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reports = ViewModelProvider(this)[ReportReader::class.java]
        model = Device.current(this).model(this)
        val wanted = intent.getStringExtra(EXTRA_PAGE)
        tabbed = wanted == null
        val selected = if (tabbed) savedInstanceState?.getString(EXTRA_PAGE) else wanted
        entry = Pages.entries.find { it.name == selected } ?: if (tabbed) landing() else Pages.MAIN
        if (tabbed && entry == Pages.SUPPORT && layout == AppLayout.CARDS) entry = Pages.MAIN
        page = entry.make(this)
        if (tabbed) tabs[entry] = page
        if (!page.available) finish()
        focus = if (savedInstanceState == null) intent.getStringExtra(EXTRA_FOCUS)
            else savedInstanceState.getString(EXTRA_FOCUS)
        WindowBrightness.apply(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(EXTRA_PAGE, entry.name)
        outState.putString(EXTRA_FOCUS, focus)
        super.onSaveInstanceState(outState)
    }

    private fun landing() = if (layout == AppLayout.CARDS) Pages.DEVICE else Pages.MAIN

    private fun selectTab(next: Pages) {
        if (!tabbed || next == entry || opening || !inFront) return
        val target = tabs.getOrPut(next) { next.make(this) }
        if (!target.available) return
        page.left()
        focus = null
        page = target
        entry = next
        changed()
        target.shown()
    }

    override fun onStart() {
        super.onStart()
        HostPrivilege.addListener(privilege)
        KeyboardCapture.addStatusListener(refresh)
        panel.registerOnSharedPreferenceChangeListener(elsewhere)
        getSystemService(DisplayManager::class.java).registerDisplayListener(displays, null)
    }

    override fun onStop() {
        HostPrivilege.removeListener(privilege)
        KeyboardCapture.removeStatusListener(refresh)
        panel.unregisterOnSharedPreferenceChangeListener(elsewhere)
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displays)
        page.left()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        // Each page has a window of its own, and the brightness is the window's.
        WindowBrightness.apply(this)
        // Another device than the one whose settings these are.
        if (Device.current(this).model(this) != model) return if (tabbed || entry == Pages.MAIN) recreate() else finish()
        opening = false
        inFront = true
        if (tabbed && entry == Pages.SUPPORT && layout == AppLayout.CARDS) selectTab(Pages.MAIN)
        else page.shown()
    }

    override fun onPause() {
        inFront = false
        super.onPause()
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        PackagesPage.picked(this, requestCode, resultCode, data)
        InstallActivity.picked(this, requestCode, resultCode, data)
        AndroidFolder.picked(this, requestCode, resultCode, data)
        PhoneSystems.picked(this, requestCode, resultCode, data)
        StoreCredentials.picked(this, requestCode, resultCode, data)
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (permissions.isEmpty() || grantResults.isEmpty()) return  // the question was cut short
        page.answered(requestCode, permissions[0], grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
        changed()
    }

    // What a page shows and something else than a tap on it changes.

    private val panel get() = getSharedPreferences("panel", MODE_PRIVATE)
    private val refresh = Runnable { runOnUiThread { changed() } }
    private val privilege = HostPrivilege.Listener { refresh.run() }
    private val elsewhere = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (MacTouchMode.changed(key) || key == PanelView.PAD_ZOOM || key == IconCache.REBUILD + model) changed()
    }
    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = changed()
        override fun onDisplayRemoved(id: Int) = changed()
        // The phone's own changes with every step of its brightness.
        override fun onDisplayChanged(id: Int) = if (id != Display.DEFAULT_DISPLAY) changed() else Unit
    }

    // ---- what is drawn ----

    @Composable
    override fun Content() {
        val selected = entry
        val current = page
        val reduce = LocalReduceMotion.current
        val landing = landing()
        val states = rememberSaveableStateHolder()
        val mainScroll = rememberScrollState()
        val deviceScroll = rememberScrollState()
        val supportScroll = rememberScrollState()
        val scroll = when (selected) {
            Pages.DEVICE -> deviceScroll
            Pages.SUPPORT -> supportScroll
            else -> mainScroll
        }
        val scope = rememberCoroutineScope()
        val keyboard = LocalFocusManager.current
        val changeTab: (Pages) -> Unit = {
            keyboard.clearFocus()
            selectTab(it)
        }
        BackHandler(tabbed && selected != landing) { changeTab(landing) }
        var waiting by remember { mutableIntStateOf(0) }
        LaunchedEffect(revision, selected) {
            waiting = if (selected == Pages.MAIN) 0 else withContext(Dispatchers.IO) {
                BootedSettings.waiting(applicationContext)
            }
        }
        val showRestart = selected != Pages.MAIN && waiting > 0
        val bottom: (@Composable () -> Unit)? = if (!tabbed && !showRestart) null else {
            {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AnimatedVisibility(
                        showRestart,
                        enter = expandVertically(if (reduce) snap() else spring(.86f, 510f)),
                        exit = shrinkVertically(if (reduce) snap() else spring(1f, 600f)),
                    ) {
                        val before = remember { waiting }
                        Restart(if (waiting > 0) waiting else before)
                    }
                    if (tabbed) SettingsTabs(selected, changeTab) {
                        keyboard.clearFocus()
                        scope.launch { scroll.animateScrollTo(0, if (reduce) snap() else spring(.92f, 400f)) }
                    }
                }
            }
        }
        val index = when (selected) {
            Pages.MAIN -> if (layout == AppLayout.CARDS) 1 else 0
            Pages.DEVICE -> if (layout == AppLayout.CARDS) 0 else 1
            else -> 2
        }
        val sections by remember(revision, current) { derivedStateOf { current.sections() } }
        // Read the result here too, so a completed report can be presented exactly once.
        val rows = sections
        val point = focus
        // AnimatedContent composes both panes during a transition. Give each pane its own
        // lambda slot so that an outgoing pane keeps its content and its saveable state key.
        // The key includes the pane index: switching the layout moves the selected tab to
        // another index while the old and new panes are briefly composed together, and a
        // SaveableStateProvider key used by two live panes throws.
        val body: @Composable ColumnScope.() -> Unit = key(selected) {
            {
                states.SaveableStateProvider("${selected.name}@$index") {
                    if (selected == Pages.MAIN) Main(rows, point) else {
                        current.Header()
                        if (rows.isEmpty()) EmptyState(Signs.Info, getString(R.string.settings_empty))
                        else rows.forEach { SectionCard(it, point) }
                    }
                }
            }
        }
        Page(
            getString(current.title), getString(R.string.back), if (tabbed) null else ::finish, bottom,
            scroll = scroll, pane = index, animateBack = !tabbed, content = body,
        )
        if (inFront) SideEffect { if (current === page) current.settle() }
    }

    /** The first page: the others, or, while something is typed below, what of them has it. */
    @Composable
    private fun Main(sections: List<Section>, point: String?) {
        var query by rememberSaveable { mutableStateOf("") }
        val typed = query.isNotBlank()
        var attempt by remember { mutableIntStateOf(0) }
        var index by remember(typed, revision, attempt) { mutableStateOf<List<SettingsSearch.Row>?>(null) }
        var found by remember(query, index) { mutableStateOf<List<SettingsSearch.Row>?>(null) }
        var failed by remember(typed, revision, attempt) { mutableStateOf(false) }
        LaunchedEffect(typed, revision, attempt) {
            if (!typed) return@LaunchedEffect
            try {
                index = withContext(Dispatchers.Default) { search.index() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
        LaunchedEffect(query, index) {
            val current = index ?: return@LaunchedEffect
            delay(120)
            found = withContext(Dispatchers.Default) { SettingsSearch.find(current, query) }
        }
        BackHandler(typed) { query = "" }
        SearchField(query, getString(R.string.settings_search_hint), getString(android.R.string.cancel)) {
            query = it
            focus = null
        }
        if (!typed) {
            if (sections.isEmpty()) EmptyState(Signs.Info, getString(R.string.settings_empty))
            else sections.forEach { SectionCard(it, point) }
            return
        }
        if (failed) return SectionCard(Section(listOf(
            RowItem(getString(R.string.ui_retry), getString(R.string.search_failed), mark = Mark.FAILED,
                action = true) { attempt++ },
        )))
        val rows = found ?: return SectionCard(Section(listOf(
            RowItem(getString(R.string.search_loading), mark = Mark.BUSY),
        )))
        if (rows.isEmpty()) return EmptyState(Signs.Search, getString(R.string.settings_search_empty))
        SectionCard(Section(rows.map { row ->
            RowItem(row.title, row.place, row.page.icon, Mark.NEXT) {
                if (row.page != Pages.MAIN) open(row.page, row.title) else {
                    query = ""
                    focus = row.title
                }
            }
        }))
    }

    private val search by lazy { SettingsSearch(this) }

    /** What the changes made wait for, and the one button that ends the wait. */
    @Composable
    private fun Restart(waiting: Int) {
        val overlay = LocalOverlay.current
        val device = Device.current(this)
        ActionBar(
            resources.getQuantityString(R.plurals.settings_waiting, waiting, waiting),
            device.words(getString(R.string.settings_waiting_detail)).toString(),
            getString(R.string.settings_waiting_restart),
        ) {
            val question = getString(R.string.settings_serial_restart, device.system)
            if (DownloadService.running() || Installer.busy()) overlay.alert(
                question, getString(R.string.settings_device_busy), AlertButton(getString(android.R.string.ok)),
            ) else overlay.alert(
                question, getString(R.string.settings_waiting_restart_detail, ending(device)),
                AlertButton(getString(R.string.update_later)),
                AlertButton(getString(R.string.settings_waiting_restart), danger = true) {
                    val app = applicationContext
                    thread(name = "restart guest") {
                        Kernel.restart(app)
                        runOnUiThread { reopen(Intent(app, MainActivity::class.java)) }
                    }
                },
            )
        }
    }

    /** The systems that a restart of [device]'s ends: the watch beside the iPhone goes with it. */
    private fun ending(device: Device): String =
        if (!Kernel.companionRunning(this)) device.system
        else ListFormatter.getInstance(resources.configuration.locales[0]).format(device.system, Device.WATCH.system)

    // ---- where rows lead ----

    internal fun open(page: Pages, focus: String? = null) {
        if (opening || isFinishing) return
        if (tabbed && focus == null && (page == Pages.DEVICE || (page == Pages.SUPPORT && layout == AppLayout.GROUPED)))
            return selectTab(page)
        opening = true
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_PAGE, page.name).putExtra(EXTRA_FOCUS, focus))
    }

    /** [screen] as if the app had just been started with it: what of the system was shown is over. */
    internal fun reopen(screen: Intent) {
        startActivity(screen.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    /** Android's page of the app, with what it may do. */
    internal fun openPermissions() = openAndroid(
        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        Intent(android.provider.Settings.ACTION_SETTINGS),
    )

    /** The first of [pages] of Android's settings that this phone has. */
    internal fun openAndroid(vararg pages: Intent) {
        for (page in pages) try {
            return startActivity(page)
        } catch (_: ActivityNotFoundException) {
            // The next one, then.
        }
        say(pages.last().action.orEmpty())
    }

    internal fun say(text: Int) = say(getString(text))
    internal fun say(text: String) = Notices.show(this, text)

    /** Whether a download or an installation is at work, which says so: ending the system would break it. */
    internal fun busy(): Boolean {
        if (DownloadService.running()) say(R.string.settings_device_busy)
        else if (Installer.busy()) say(Installer.busyMessage())
        else return false
        return true
    }

    companion object {
        private const val EXTRA_PAGE = "page"
        private const val EXTRA_FOCUS = "focus"
    }
}
