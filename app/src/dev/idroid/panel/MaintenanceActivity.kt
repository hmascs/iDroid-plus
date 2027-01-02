// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.idroid.panel.SystemMaintenance.Outcome
import dev.idroid.panel.SystemMaintenance.Status
import dev.idroid.panel.SystemMaintenance.Task
import dev.idroid.panel.ui.Mark
import dev.idroid.panel.ui.NoteItem
import dev.idroid.panel.ui.Page
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section
import dev.idroid.panel.ui.SectionCard
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class MaintenanceActivity : ScreenActivity() {
    private val device by lazy { Device.current(this) }
    private val model by lazy { device.model(this) }
    /** What a system update prepares: the release version selection chose, or the latest. */
    private fun target() = device.downloadFirmware(this)
    private val launch get() = intent.getBooleanExtra("launch", false)
    private val home get() = device.home(this)
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if (it != null) begin(Task.EXPORT, it)
    }
    private val check = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) begin(Task.VERIFY, it)
    }
    private val restore = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) confirm(R.string.maintenance_import, R.string.maintenance_restore, danger = true) { begin(Task.IMPORT, it) }
    }

    private fun begin(action: Task, uri: Uri? = null, metered: Boolean = false) {
        if (device != Device.current(this) || model != device.model(this)) {
            finish()
            return
        }
        SystemMaintenance.start(this, device, action, uri, metered)
        changed()
    }

    private fun openGuest() {
        if (SystemMaintenance.active != null) return
        SystemMaintenance.result = null
        startActivity(Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_GUEST_RESTARTED)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun leave() {
        if (SystemMaintenance.active != null) moveTaskToBack(true)
        else if (launch) openGuest() else finish()
    }

    private fun confirm(title: Int, message: Int, danger: Boolean = false, yes: () -> Unit) {
        val modal = Dialogs.sheet(this).setTitle(title).setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(getString(title)) { _, _ -> yes() }.create()
        if (danger) Dialogs.danger(modal)
        modal.show()
    }

    private fun update(version: String) {
        val target = target()
        val remaining = (target.downloadTotal() - FirmwareDownload.have(this)).coerceAtLeast(0)
        val message = getString(R.string.maintenance_offer, version, target.version,
            Setup.bytes(remaining), Setup.bytes(home.usableSpace)) +
            (if (target.build == FirmwareRelease.IOS_273.build) "\n\n" + getString(R.string.maintenance_ios273_warning) else "")
        val metered = remaining > 0 && FirmwareDownload.metered(this)
        val dialog = Dialogs.sheet(this).setTitle(getString(R.string.maintenance_update, target.version))
            .setMessage(if (metered) message + "\n\n" + getString(R.string.firmware_metered, Setup.bytes(remaining)) else message)
            .setNegativeButton(R.string.update_later) { _, _ -> if (launch) openGuest() }
            .setPositiveButton(R.string.maintenance_apply) { _, _ -> begin(Task.UPDATE) }
        if (metered) dialog.setNeutralButton(R.string.maintenance_any) { _, _ -> begin(Task.UPDATE, metered = true) }
        dialog.show()
    }

    /** The releases a system update can prepare: those newer than the installed build. */
    private fun choosable(installed: String): List<FirmwareRelease> =
        // fwprep -upgrade only accepts the 24C101 target; older slots such as iOS 18.6.2
        // (22G100) and 27.2.1 (24B156) therefore update straight to 27.3.1.
        listOf(FirmwareRelease.IOS_273).filter {
            installed.matches(Regex("[0-9]+(\\.[0-9]+){1,3}")) && UpdateVersion.compare(it.version, installed) > 0
        }

    private fun pickVersion(installed: String) {
        val releases = choosable(installed)
        val current = target()
        val labels = releases.map { "iOS ${it.version} · ${it.build} · ${Setup.bytes(it.downloadTotal())}" }.toTypedArray()
        val dialog = Dialogs.builder(this).setTitle(getString(R.string.maintenance_pick_version))
        if (releases.any { it.build == FirmwareRelease.IOS_273.build })
            dialog.setMessage(getString(R.string.maintenance_ios273_warning))
        dialog.setChoices(labels, releases.indexOf(current).coerceAtLeast(0)) { _, which ->
                if (Device.PHONE.chooseUpdateFirmware(this, releases[which])) changed()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun progress(job: SystemMaintenance): String {
        if (DownloadService.installing()) {
            val s = FirmwareInstall.status
            return FirmwareInstall.stepText(this, s.step) + " · " + (100 * s.done / FirmwareInstall.total()).coerceIn(0, 100) + "%"
        }
        if (job.downloading) {
            val s = FirmwareDownload.status
            if (s.phase == FirmwareDownload.Phase.WAITING && s.metered) return Setup.waitingForWifi(this)
            return getString(R.string.firmware_progress, Setup.bytes(s.done), Setup.bytes(target().downloadTotal()))
        }
        return job.detail + if (job.bytes > 0) " · " + Setup.bytes(job.bytes) else ""
    }

    @Composable
    override fun Content() {
        var offered by rememberSaveable { mutableStateOf(!launch || SystemMaintenance.active != null) }
        var release by remember { mutableStateOf("") }
        var progressText by remember { mutableStateOf("") }
        var outcome by remember { mutableStateOf<Outcome?>(null) }
        var busy by remember { mutableStateOf(SystemMaintenance.active != null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(revision) {
            if (device != Device.current(this@MaintenanceActivity) || model != device.model(this@MaintenanceActivity) ||
                !device.installed(this@MaintenanceActivity)) {
                finish()
                return@LaunchedEffect
            }
            while (true) {
                val job = SystemMaintenance.active ?: break
                offered = true
                busy = true
                outcome = null
                progressText = progress(job)
                delay(500)
            }
            busy = false
            release = withContext(Dispatchers.IO) {
                runCatching { SystemMaintenance.version(this@MaintenanceActivity, device) }.getOrDefault("")
            }
            failed = release.isBlank()
            outcome = SystemMaintenance.result?.takeIf { it.device == device && it.model == model }
            val v = release.substringBefore(' ')
            if (!offered) {
                offered = true
                if (failed || !File(home, "root.previous").exists()) openGuest()
            }
        }
        BackHandler { leave() }
        Page(getString(R.string.maintenance_title), getString(R.string.back), ::leave) {
            if (busy || (!failed && release.isBlank())) {
                SectionCard(Section(listOfNotNull(
                    NoteItem(progressText.ifBlank { getString(R.string.maintenance_check) }, mark = Mark.BUSY),
                    if (SystemMaintenance.active?.downloading == true)
                        RowItem(getString(R.string.firmware_pause), action = true) { DownloadService.pause(this@MaintenanceActivity) }
                    else null,
                )))
                return@Page
            }
            val v = release.substringBefore(' ')
            val system = File(home, "root.previous").isDirectory
            val data = File(home, "data.previous-" + release.substringAfter(' ')).isDirectory
            val canUpdate = device == Device.PHONE && !system
                && v.matches(Regex("[0-9]+(\\.[0-9]+){1,3}"))
                && UpdateVersion.compare(target().version, v) > 0
            val last = outcome
            val resumeUpdate = canUpdate && last?.task == Task.UPDATE && last.status != Status.SUCCESS
            SectionCard(Section(listOfNotNull(
                NoteItem(if (failed) getString(R.string.maintenance_unavailable) else device.system + " " + release + " · " +
                    getString(R.string.device_storage_ok, Setup.bytes(home.usableSpace)), mark = if (failed) Mark.FAILED else null),
                if (device == Device.PHONE) NoteItem(getString(R.string.maintenance_ios273_warning), mark = Mark.WARNING) else null,
                last?.let { NoteItem(it.message, mark = when (it.status) {
                    Status.SUCCESS -> Mark.OK
                    Status.FAILED -> Mark.FAILED
                    Status.PAUSED, null -> null
                }) },
                if (canUpdate && choosable(v).size > 1) RowItem(
                    getString(R.string.maintenance_pick_version),
                    "iOS " + target().version + " · " + target().build,
                    action = true,
                ) { pickVersion(v) } else null,
                if (canUpdate) RowItem(
                    getString(if (resumeUpdate) R.string.ui_retry else R.string.maintenance_update, target().version),
                    action = true,
                ) { update(v) } else null,
                if (failed) RowItem(getString(R.string.ui_retry), action = true) { changed() } else null,
                RowItem(getString(R.string.maintenance_open, device.system), action = true) { openGuest() },
            )))
            if (!failed) SectionCard(Section(listOfNotNull(
                RowItem(getString(R.string.maintenance_export), action = true) {
                    confirm(R.string.maintenance_export, R.string.maintenance_sensitive) {
                        export.launch("iDroid-" + model + "-" + release.substringAfter(' ') + ".iddata")
                    }
                },
                RowItem(getString(R.string.maintenance_verify), action = true) { check.launch(arrayOf("*/*")) },
                if (!data) RowItem(getString(R.string.maintenance_import), action = true) { restore.launch(arrayOf("*/*")) } else null,
            ), footer = getString(R.string.maintenance_sensitive)))
            val recovery = buildList<RowItem> {
                fun action(task: Task, title: Int, danger: Boolean) {
                    add(RowItem(getString(title), action = true, danger = danger) {
                        confirm(title, if (danger) R.string.maintenance_delete else R.string.maintenance_swap, danger) { begin(task) }
                    })
                }
                if (system) {
                    action(Task.ROLLBACK, R.string.maintenance_rollback, false)
                    action(Task.CLEAR_SYSTEM, R.string.maintenance_clear_system, true)
                }
                if (data) {
                    action(Task.UNDO, R.string.maintenance_undo, false)
                    action(Task.CLEAR_DATA, R.string.maintenance_clear_data, true)
                }
                if (FirmwareStaging.exists(home) || File(home, "data.new").exists() || FirmwareStaging.trash(home).exists())
                    action(Task.CLEAR_TEMP, R.string.maintenance_clear_temp, true)
            }
            if (recovery.isNotEmpty()) SectionCard(Section(recovery, footer = getString(R.string.maintenance_recovery)))
        }
    }
}
