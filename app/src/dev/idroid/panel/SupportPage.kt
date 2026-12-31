// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.idroid.panel.ui.Mark
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section
import dev.idroid.panel.ui.SwitchItem
import java.io.File
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/** What there is for a system that does not do as it should: to tell of it, to look into it, to mend it. */
internal class SupportPage(a: SettingsActivity) : SettingsPage(a) {
    override val title = R.string.settings_cat_support

    private val diagnostics = BootDiagnostics()

    override fun shown() {
        LocalLogs.ensure(a)
        diagnostics.resume()
    }

    override fun answered(request: Int, permission: String, granted: Boolean) {
        if (request == LocalLogs.REQUEST) LocalLogs.ensure(a)
    }
    override fun left() = diagnostics.pause()

    override fun settle() {
        if (a.isDestroyed || a.isFinishing) return
        a.reports.take(device)?.let { result ->
            if (result.preview != null) preview(result.preview) else crashes(result.entries.orEmpty())
            return
        }
        val zip = Logs.take(device) ?: return
        LogShare.share(a, zip)
    }

    override fun sections(): List<Section> = buildList {
        val device = device
        val ios = device.ios()
        val writing = LocalLogs.enabled(a)
        val access = LocalLogs.hasAccess(a)
        val busy = Logs.busy(device)
        val failure = Logs.failure(device)
        val report = a.reports.forDevice(device)
        fun reportRow(title: Int, keywords: String): RowItem {
            val mine = report?.title == title
            val loading = mine && report?.reading == true
            val failed = mine && report?.failed == true
            return RowItem(
                text(title),
                when {
                    loading -> text(if (title == R.string.logs_text) R.string.logs_collecting else R.string.crashes_reading)
                    failed -> text(R.string.report_retry)
                    else -> null
                },
                mark = if (loading) Mark.BUSY else if (failed) Mark.FAILED else Mark.NEXT,
                enabled = report?.reading != true, keywords = keywords,
            ) { a.reports.read(a.applicationContext, device, title) }
        }
        add(Section(
            listOf(
                link(R.string.settings_feedback, keywords = "feedback github issue bug 反馈 报告", onClick = ::report),
                RowItem(
                    text(R.string.settings_logs),
                    if (busy) text(R.string.logs_collecting) else failure?.let { a.getString(R.string.logs_failed, it) },
                    mark = if (busy) Mark.BUSY else if (failure != null) Mark.FAILED else Mark.NEXT,
                    enabled = !busy, keywords = "zip diagnostic kernel export 诊断 导出",
                ) { Logs.collect(a, device) },
                reportRow(R.string.logs_text, "preview 预览"),
            ),
            footer = text(R.string.settings_logs_privacy),
        ))
        add(Section(
            listOf(
                SwitchItem(text(R.string.local_logs_enable), writing, "local logs logcat 本地日志 诊断") { on ->
                    panel.edit().putBoolean(LocalLogs.PREF, on).apply()
                    LocalLogs.ensure(a)
                    if (on && !LocalLogs.hasAccess(a)) LocalLogs.requestAccess(a)
                    a.changed()
                },
                RowItem(
                    text(R.string.local_logs),
                    when {
                        !access -> text(R.string.local_logs_grant)
                        writing -> text(R.string.local_logs_path, LocalLogs.dir().absolutePath)
                        else -> LocalLogs.dir().absolutePath
                    },
                    mark = if (access) null else Mark.WARNING,
                    onClick = if (access) null else ({ LocalLogs.requestAccess(a) }),
                ),
            ),
            footer = text(R.string.local_logs_help),
        ))
        add(Section(
            listOfNotNull(
                link(R.string.net_check, keywords = "connectivity dns 联网") { NetworkCheck.show(a, device) }.takeIf { ios },
                link(R.string.diag_title, keywords = "fps stats 帧率 统计") { diagnostics.show(a) },
                link(R.string.exit_title, keywords = "exit report crash 退出 崩溃") { ExitReport.preview(a) },
                reportRow(R.string.crashes_title, "launchd jetsam 闪退").takeIf { ios },
            ),
            header = text(R.string.settings_developer_diagnostics),
        ))
        if (!ios) return@buildList
        add(Section(
            listOf(switch(
                R.string.rebuild_icons, IconCache.REBUILD + device.model, keywords = "repair cache placeholder blank 修复 缓存 空白",
            )),
            footer = words(R.string.rebuild_icons_detail),
        ))
        if (device.installed(a)) add(Section(
            listOf(action(
                R.string.repair_perms, "owner keychain trustd sign-in 钥匙串 登录", onClick = a::repairPermissions,
            )),
            footer = words(R.string.repair_perms_detail),
        ))
    }

    /** Shows exactly what goes in the address before leaving the app; without it, for questions and ideas. */
    private fun report() {
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE
        val phone = "${Build.MANUFACTURER} ${Build.MODEL}, $soc, Android ${Build.VERSION.RELEASE}"
        val version = UpdateCheck.currentVersion(a)
        Dialogs.builder(a).setTitle(R.string.settings_feedback).setItems(
            arrayOf(a.getString(R.string.feedback_prefill), a.getString(R.string.feedback_chooser)),
            arrayOf("$version · $phone", null),
        ) { _, which ->
            val issues = UpdateCheck.SOURCE + "/issues/new"
            // The field ids in bug.yml. A body parameter bypasses the required form.
            UpdateCheck.open(a, if (which != 0) "$issues/choose" else Uri.parse(issues).buildUpon()
                .appendQueryParameter("template", "bug.yml").appendQueryParameter("version", version)
                .appendQueryParameter("device", phone).build().toString())
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** What of the logs fits in a report, to be read and changed before it is shared. */
    private fun preview(text: String) {
        val editor = Dialogs.field(a).apply {
            maxLines = 10
            textSize = 13f
            isSaveEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(40000))
            setText(text)
        }
        Dialogs.builder(a).setTitle(R.string.logs_text).setMessage(R.string.logs_text_detail).setView(editor)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.exit_share) { _, _ -> LogShare.shareSummary(a, editor.text.toString()) }
            .show()
    }

    private fun crashes(found: List<AppCrashes.Entry>) {
        val report = buildList {
            add(a.getString(R.string.crashes_scope, AppCrashes.GROUPS, AppCrashes.LIMIT / 1024))
            if (found.isEmpty()) add(a.getString(R.string.crashes_empty))
            for (e in found) add(a.getString(
                if (e.extension) R.string.crashes_extension else R.string.crashes_app, e.process, e.signal, e.count,
            ))
        }.joinToString("\n\n")
        Dialogs.builder(a).setTitle(R.string.crashes_title).setMessage(report)
            .setPositiveButton(android.R.string.ok, null).show()
    }
}

/** Survives rotation without holding an Activity or saving a log excerpt in the instance state. */
internal class ReportReader : ViewModel() {
    class Report(
        val device: Device, val title: Int, val reading: Boolean = false, val failed: Boolean = false,
        val preview: String? = null, val entries: List<AppCrashes.Entry>? = null,
    )

    private var current by mutableStateOf<Report?>(null)
    fun forDevice(device: Device) = current?.takeIf { it.device == device }

    fun take(device: Device) = forDevice(device)?.takeIf { !it.reading && !it.failed }?.also { current = null }

    fun read(app: Context, device: Device, title: Int) {
        if (forDevice(device)?.reading == true) return
        val request = Report(device, title, reading = true)
        current = request
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    if (title == R.string.logs_text) Report(device, title, preview = LogShare.excerpt(app))
                    else Report(device, title, entries = AppCrashes.read(File(device.home(app), "ikernel.log")))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Report(device, title, failed = true)
            }
            if (current === request) current = result.takeIf { device == Device.current(app) }
        }
    }
}

/**
 * The logs' archive being made, for as long as the process: a page opened later finds it. It is
 * shared once, by the page that is in front then, and only as the device whose logs it has.
 */
private object Logs {
    private var of by mutableStateOf<Device?>(null)
    private var collecting by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var made by mutableStateOf<File?>(null)

    fun busy(device: Device) = collecting && of == device
    fun failure(device: Device) = error.takeIf { of == device }
    fun take(device: Device) = made.takeIf { of == device }?.also { made = null }

    fun collect(c: Context, device: Device) {
        if (busy(device)) return
        of = device
        collecting = true
        error = null
        made = null
        val app = c.applicationContext
        thread(name = "logs") {
            val result = runCatching { LogShare.collect(app) }
            Handler(Looper.getMainLooper()).post {
                // Asked for again meanwhile, as another device: that one's are on the way.
                if (of != device) return@post
                collecting = false
                if (Device.current(app) != device) of = null
                else result.onSuccess { made = it }.onFailure { error = it.message.orEmpty() }
            }
        }
    }
}
