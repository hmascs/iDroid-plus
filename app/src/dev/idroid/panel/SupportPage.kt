// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.idroid.panel.ui.LogEditor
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
        val model = device.model(a)
        a.reports.ready(model)?.let { result ->
            if (result.presented) return
            val modal = if (result.preview != null) preview(result) else crashes(result.entries.orEmpty())
            result.presented = true
            modal.setOnDismissListener {
                result.presented = false
                if (!a.isChangingConfigurations && !a.isDestroyed) a.reports.done(result)
            }
            return
        }
        if (a.reports.forModel(model)?.reading == true) return
        val zip = Logs.take(model) ?: return
        LogShare.share(a, zip)
    }

    override fun sections(): List<Section> = buildList {
        val device = device
        val ios = device.ios()
        val writing = LocalLogs.enabled(a)
        val access = LocalLogs.hasAccess(a)
        val model = device.model(a)
        val busy = Logs.busy(model)
        val failure = Logs.failure(model)
        val report = a.reports.forModel(model)
        fun reportRow(title: Int, keywords: String): RowItem {
            val mine = report?.title == title
            val loading = mine && report.reading
            val failed = mine && report.failed
            return RowItem(
                text(title),
                when {
                    loading -> text(if (title == R.string.logs_text) R.string.logs_collecting else R.string.crashes_reading)
                    failed -> text(R.string.report_retry)
                    else -> null
                },
                mark = if (loading) Mark.BUSY else if (failed) Mark.FAILED else Mark.NEXT,
                enabled = !busy && report?.reading != true, keywords = keywords,
            ) { a.reports.read(a.applicationContext, device, title) }
        }
        add(Section(
            listOf(
                link(R.string.settings_feedback, keywords = "feedback github issue bug 反馈 报告", onClick = ::report),
                RowItem(
                    text(R.string.settings_logs),
                    if (busy) text(R.string.logs_collecting) else failure?.let { a.getString(R.string.logs_failed, it) },
                    mark = if (busy) Mark.BUSY else if (failure != null) Mark.FAILED else Mark.NEXT,
                    enabled = !busy && report?.reading != true, keywords = "zip diagnostic kernel export 诊断 导出",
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
                R.string.rebuild_icons, IconCache.REBUILD + device.model(a), keywords = "repair cache placeholder blank 修复 缓存 空白",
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
    private fun preview(report: ReportReader.Report) =
        Dialogs.builder(a).setTitle(R.string.logs_text).setMessage(R.string.logs_text_detail)
            .setContent { LogEditor(report.preview.orEmpty()) { report.preview = it } }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.exit_share) { _, _ -> LogShare.shareSummary(a, report.preview.orEmpty()) }
            .show()

    private fun crashes(found: List<AppCrashes.Entry>): Dialogs.Modal {
        val report = buildList {
            add(a.getString(R.string.crashes_scope, AppCrashes.GROUPS, AppCrashes.LIMIT / 1024))
            if (found.isEmpty()) add(a.getString(R.string.crashes_empty))
            for (e in found) add(a.getString(
                if (e.extension) R.string.crashes_extension else R.string.crashes_app, e.process, e.signal, e.count,
            ))
        }.joinToString("\n\n")
        return Dialogs.builder(a).setTitle(R.string.crashes_title).setMessage(report)
            .setPositiveButton(android.R.string.ok, null).show()
    }
}

/** Survives rotation without holding an Activity or saving a log excerpt in the instance state. */
internal class ReportReader : ViewModel() {
    class Report(
        val model: String, val title: Int, val reading: Boolean = false, val failed: Boolean = false,
        var preview: String? = null, val entries: List<AppCrashes.Entry>? = null,
    ) {
        var presented = false
    }

    private var current by mutableStateOf<Report?>(null)
    fun forModel(model: String) = current?.takeIf { it.model == model }

    fun ready(model: String) = forModel(model)?.takeIf { !it.reading && !it.failed }

    fun done(result: Report) {
        if (current === result) current = null
    }

    fun read(app: Context, device: Device, title: Int) {
        val model = device.model(app)
        if (forModel(model)?.reading == true) return
        val home = device.home(app)
        val request = Report(model, title, reading = true)
        current = request
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    if (title == R.string.logs_text) Report(model, title, preview = LogShare.excerpt(app, home))
                    else Report(model, title, entries = AppCrashes.read(File(home, "ikernel.log")))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Report(model, title, failed = true)
            }
            if (current === request) current = result.takeIf { model == Device.current(app).model(app) }
        }
    }
}

/**
 * The logs' archive being made, for as long as the process: a page opened later finds it. It is
 * shared once, by the page that is in front then, and only as the device whose logs it has.
 */
private object Logs {
    private var generation = 0L
    private var of by mutableStateOf<String?>(null)
    private var collecting by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var made by mutableStateOf<File?>(null)

    fun busy(model: String) = collecting && of == model
    fun failure(model: String) = error.takeIf { of == model }
    fun take(model: String) = made.takeIf { of == model }?.also { made = null }

    fun collect(c: Context, device: Device) {
        val model = device.model(c)
        if (busy(model)) return
        val request = ++generation
        of = model
        collecting = true
        error = null
        made = null
        val app = c.applicationContext
        val home = device.home(app)
        thread(name = "logs") {
            val result = runCatching { LogShare.collect(app, device, home) }
            Handler(Looper.getMainLooper()).post {
                // Asked for again meanwhile, as another device: that one's are on the way.
                if (generation != request || Device.current(app).model(app) != model) {
                    result.getOrNull()?.delete()
                    if (generation == request) {
                        collecting = false
                        of = null
                    }
                    return@post
                }
                collecting = false
                result.onSuccess { made = it }.onFailure { error = it.message.orEmpty() }
            }
        }
    }
}
