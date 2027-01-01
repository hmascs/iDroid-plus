// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// What the settings do to a whole system: each asks first, and starts nothing twice.

private var startingSafely = false
private var shuttingDown = false
private var working = false

/** Whether a system is being started, changed or deleted: another of these must wait for it. */
internal val systemBusy get() = startingSafely || working || SystemDeletion.running

/**
 * Does [work] on a system aside, under a [dialog], if it takes long, that stays until it is done;
 * [then] is told what became of it, if this is still open.
 */
internal fun <T> SettingsActivity.work(name: String, dialog: Dialogs.Builder?, work: () -> T, then: (Result<T>) -> Unit) {
    if (startingSafely || working) return
    working = true
    val shown = dialog?.setCancelable(false)?.show()
    thread(name = name) {
        val result = runCatching(work)
        runOnUiThread {
            working = false
            if (isFinishing || isDestroyed) return@runOnUiThread
            shown?.dismiss()
            then(result)
        }
    }
}

/**
 * Makes the app the other device: the one that runs is powered off, and the app opens again as the
 * other, at the guide's firmware step if that one has none yet. Not while a firmware is downloaded
 * or installed: that is the current device's.
 */
internal fun SettingsActivity.switchTo(d: Device) {
    if (DownloadService.running()) return say(R.string.settings_device_busy)
    Dialogs.builder(this).setTitle(getString(R.string.settings_device_switch, d.name(this)))
        .setMessage(
            if (Kernel.companionRunning(this)) getString(R.string.companion_switch)
            else getString(R.string.settings_device_switch_detail, Device.current(this).name(this)),
        )
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val app = applicationContext
            thread(name = "switch device") {
                Kernel.switchTo(app, d)
                runOnUiThread {
                    // In a desktop window, a window of its own shape (DesktopWindow.openAs).
                    if (DesktopWindow.openAs(this, d)) finish()
                    else reopen(Intent(app, MainActivity::class.java))
                }
            }
        }.show()
}

internal fun SettingsActivity.switchPhone(profile: PhoneProfile) {
    if (busy() || systemBusy || profile == PhoneProfiles.current(this)) return
    val title = getString(R.string.settings_device_switch, profile.name)
    Dialogs.builder(this).setTitle(title)
        .setMessage(
            if (Kernel.companionRunning(this)) getString(R.string.companion_switch)
            else getString(R.string.settings_device_switch_detail, Device.PHONE.name(this)),
        )
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val app = applicationContext
            work("switch iPhone", Dialogs.builder(this).setTitle(title),
                { Kernel.switchPhone(app, profile) },
            ) { result ->
                result.onSuccess { reopen(Intent(app, MainActivity::class.java)) }
                    .onFailure {
                        Dialogs.builder(this).setTitle(R.string.phone_switch_failed)
                            .setMessage(it.localizedMessage).setPositiveButton(android.R.string.ok, null).show()
                    }
            }
        }.show()
}

/** Offers to restart the running iPhone so the selected sales identity and Siri AI setup apply now. */
internal fun SettingsActivity.promptDeviceProfileRestart() {
    val app = applicationContext
    val restart = Device.current(app) == Device.PHONE && Kernel.running(app) && Device.PHONE.installed(app)
    if (!restart || busy() || systemBusy || DownloadService.running()) {
        say(R.string.settings_device_profile_saved)
        return
    }
    Dialogs.builder(this).setTitle(R.string.settings_device_profile_restart_title)
        .setMessage(R.string.settings_device_profile_restart_detail)
        .setNegativeButton(R.string.settings_device_profile_later, null)
        .setPositiveButton(R.string.settings_device_profile_restart_action) { _, _ ->
            if (busy() || systemBusy || DownloadService.running()) return@setPositiveButton
            work("apply device profile", Dialogs.builder(this).setTitle(R.string.settings_device_profile_restart_title),
                { Kernel.restartSystem(app, Device.PHONE) },
            ) { result ->
                result.onSuccess { reopen(Intent(app, MainActivity::class.java)) }
                    .onFailure { say(R.string.settings_device_profile_restart_failed) }
            }
        }.show()
}

/** Switches between installed systems of the same iPhone model (PhoneSystems), on the main page. */
internal fun SettingsActivity.switchSystem(system: PhoneSystems.Entry) {
    if (system.active || busy() || systemBusy) return
    if (DownloadService.running() || DownloadService.cleaning()) return say(R.string.settings_device_busy)
    val label = system.label(this)
    val title = getString(R.string.settings_device_switch, label)
    Dialogs.builder(this).setTitle(title)
        .setMessage(getString(R.string.settings_system_switch_detail, label))
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val app = applicationContext
            work("switch system", Dialogs.builder(this).setTitle(title),
                { Kernel.switchPhoneSystem(app, system.key) },
            ) { result ->
                result.onSuccess { reopen(Intent(app, MainActivity::class.java)) }
                    .onFailure {
                        Dialogs.builder(this).setTitle(R.string.settings_system_switch_failed)
                            .setMessage(it.localizedMessage).setPositiveButton(android.R.string.ok, null).show()
                    }
            }
        }.show()
}

internal enum class Maintenance(val title: Int, val question: Int, val button: Int, val failure: Int) {
    RESTART(R.string.settings_restart_system, R.string.settings_restart_system_confirm,
        R.string.settings_restart_system_action, R.string.settings_restart_system_failed),
    REPARSE(R.string.settings_reparse_system, R.string.settings_reparse_system_confirm,
        R.string.settings_reparse_system_action, R.string.settings_reparse_system_failed),
    SETUP(R.string.settings_guest_setup, R.string.settings_guest_setup_confirm,
        R.string.settings_guest_setup_restart, R.string.settings_guest_setup_failed),
}

internal fun SettingsActivity.maintain(device: Device, action: Maintenance) {
    if (systemBusy || busy()) return
    val app = applicationContext
    fun dialog() = Dialogs.builder(this).setTitle(action.title)
    dialog().setMessage(getString(action.question, device.system))
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(action.button) { _, _ ->
            if (systemBusy || busy()) return@setPositiveButton
            work("guest-maintenance", dialog(), {
                when (action) {
                    Maintenance.RESTART -> Kernel.restartSystem(app, device)
                    Maintenance.REPARSE -> Kernel.reparseSystem(app, device)
                    Maintenance.SETUP -> Kernel.reopenSetup(app, device)
                }
            }) { result ->
                result.onSuccess {
                    val screen = Intent(this, MainActivity::class.java)
                    if (action == Maintenance.SETUP) screen.action = MainActivity.ACTION_GUEST_SETUP
                    else if (device == Device.MAC) screen.action = MainActivity.ACTION_GUEST_RESTARTED
                    reopen(screen)
                }.onFailure {
                    Log.w("iDroid", "Guest maintenance failed ($action)", it)
                    say(action.failure)
                }
            }
        }.show()
}

/** One start without what may keep iOS from starting (Kernel.safeBoot). */
internal fun SettingsActivity.startSafely() {
    if (systemBusy || busy()) return
    if (Setup.needed(this)) return reopen(Intent(this, SetupActivity::class.java))
    Dialogs.builder(this).setTitle(R.string.safe_start).setMessage(R.string.safe_detail)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            if (systemBusy) return@setPositiveButton
            startingSafely = true
            val app = applicationContext
            thread(name = "safe boot") {
                val failure = try {
                    if (Kernel.safeBoot(app) == Kernel.State.RUNNING) null else ""
                } catch (e: Exception) {
                    " " + e.message
                }
                runOnUiThread {
                    startingSafely = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (failure != null) say(getString(R.string.safe_failed) + failure)
                    else reopen(Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_GUEST_RESTARTED))
                }
            }
        }.show()
}

/** Gives the databases of Keychain and trustd the owners they have on an iPhone, where those got lost. */
internal fun SettingsActivity.repairPermissions() {
    if (systemBusy || busy()) return
    val device = Device.current(this)
    val app = applicationContext
    fun dialog() = Dialogs.builder(this).setTitle(R.string.repair_perms)
    dialog().setMessage(device.words(getString(R.string.repair_perms_confirm_message)))
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.repair_perms_action) { _, _ ->
            work("repair-perms", dialog().setMessage(R.string.repair_perms_running), { repair(app, device) }) { result ->
                result.onSuccess { (repaired, skipped) ->
                    dialog().setMessage(when {
                        repaired > 0 && skipped > 0 -> getString(R.string.repair_perms_done_updated_skipped, repaired, skipped)
                        repaired > 0 -> getString(R.string.repair_perms_done_updated, repaired)
                        skipped > 0 -> getString(R.string.repair_perms_done_skipped, skipped)
                        else -> getString(R.string.repair_perms_done_clean)
                    }).setNegativeButton(R.string.repair_perms_later, null)
                        .setPositiveButton(R.string.repair_perms_restart) { _, _ -> reopen(Intent(this, MainActivity::class.java)) }
                        .show()
                }.onFailure {
                    val why = if (it is ExecutionException) it.cause ?: it else it
                    dialog().setMessage(getString(R.string.repair_perms_failed, why.message ?: "$why"))
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            }
        }.show()
}

/** How many files fwprep repaired, and how many it left as they are. */
private fun repair(app: Context, device: Device): Pair<Int, Int> {
    val home = device.home(app)
    val root = File(home, "root")
    val fwprep = File(app.applicationInfo.nativeLibraryDir, "libfwprep.so")
    // Before anything is stopped for it.
    if (!fwprep.exists()) throw IOException("libfwprep.so missing")
    if (!root.isDirectory) throw IOException("root directory missing")
    if (DownloadService.running()) throw IOException(app.getString(R.string.settings_device_busy))
    // On the IPA installer's worker between its tasks, then under the locks of Kernel and
    // WatchActivity: neither Android's unpacking nor an installation in the guest is cut short.
    return Installer.between { Kernel.runOfflineMaintenance(app, device) {
        val process = ProcessBuilder(*Pin.wrap(fwprep.path, "repair-perms", "-root", root.path))
            .redirectError(File(home, "fwprep-perms.log")).start()
        var result = 0 to 0
        var error: String? = null
        var completed = false
        try {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("repair-perms interrupted")
            }
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (Thread.currentThread().isInterrupted) {
                        throw InterruptedIOException("repair-perms interrupted")
                    }
                    val words = line.trim().split(' ')
                    when (words[0]) {
                        "repaired" -> result =
                            (words.getOrNull(1)?.toIntOrNull() ?: 0) to (words.getOrNull(3)?.toIntOrNull() ?: 0)  // "repaired N skipped M"
                        "error" -> error = line.substringAfter(' ')
                    }
                }
            }
            val exit = try {
                process.waitFor()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
            completed = true
            if (exit != 0) throw IOException(error ?: "fwprep exited with $exit")
        } finally {
            closeQuietly(process.outputStream)
            closeQuietly(process.inputStream)
            closeQuietly(process.errorStream)
            if (!completed && !reapRepairProcess(process)) {
                Log.w("iDroid", "fwprep repair-perms did not exit after forced termination")
            }
        }
        result
    } }
}

private fun closeQuietly(stream: Closeable?) {
    if (stream == null) return
    try {
        stream.close()
    } catch (_: IOException) {
        // Closing helper pipes during cleanup must not mask the original result or failure.
    }
}

private fun reapRepairProcess(process: java.lang.Process, reapSeconds: Long = 5L): Boolean {
    process.destroyForcibly()
    var interrupted = Thread.interrupted()
    var reaped = false
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(reapSeconds)
    val maxStep = TimeUnit.MILLISECONDS.toNanos(100)
    try {
        while (true) {
            if (!process.isAlive) {
                reaped = true
                break
            }
            val left = deadline - System.nanoTime()
            if (left <= 0) {
                reaped = !process.isAlive
                break
            }
            try {
                if (process.waitFor(minOf(left, maxStep), TimeUnit.NANOSECONDS)) {
                    reaped = true
                    break
                }
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
    return reaped
}

private class DeletionTarget(
    val device: Device,
    val phoneKey: String?,
    val profile: PhoneProfile?,
    val name: String,
    val system: String,
    val label: String,
    val detail: String,
    val active: Boolean,
)

/** Whether Settings has any installed system to offer for deletion. */
internal fun SettingsActivity.hasDeletableSystems(): Boolean =
    Device.listed().any { d ->
        if (d == Device.PHONE) {
            PhoneProfile.values().any { it.supported() && PhoneSystems.installed(this, it).isNotEmpty() }
        } else {
            d.installed(this)
        }
    }

/** Every installed system at once: all phone models and their slots, plus the other devices. */
private fun SettingsActivity.deletionTargets(): List<DeletionTarget> {
    val targets = mutableListOf<DeletionTarget>()
    for (d in Device.listed()) {
        if (d == Device.PHONE) {
            val currentProfile = PhoneProfiles.current(this)
            for (profile in PhoneProfile.values()) {
                if (!profile.supported()) continue
                for (system in PhoneSystems.installed(this, profile)) {
                    val version = system.label(this)
                    val active = profile == currentProfile && system.active
                    val detail = listOfNotNull(
                        system.build,
                        if (active) getString(R.string.settings_system_active) else null,
                        if (profile != currentProfile) profile.name else null,
                    ).joinToString(" · ")
                    targets += DeletionTarget(
                        d, system.key, profile, profile.name, version,
                        "${profile.name} · $version", detail, active,
                    )
                }
            }
        } else if (d.installed(this)) {
            val name = d.name(this)
            val version = d.installedVersion(this) ?: d.version
            targets += DeletionTarget(
                d, null, null, name, d.system,
                name, "${d.system} $version",
                d == Device.current(this),
            )
        }
    }
    return targets
}

/** Starts adding another supported iOS system beside the running one. */
internal fun SettingsActivity.installIos18(release: FirmwareRelease) {
    if (DownloadService.running() || DownloadService.cleaning() || systemBusy) return
    val profile = PhoneProfiles.current(this)
    if (profile.release(release.build) != release) return
    val size = Setup.bytes(release.downloadTotal())
    Dialogs.builder(this).setTitle(getString(R.string.settings_system_install_title, release.version))
        .setItems(
            arrayOf(getString(R.string.settings_system_install_18_download),
                    getString(R.string.settings_system_install_18_local)),
            arrayOf(
                getString(R.string.settings_system_install_download_detail, size, release.version),
                getString(R.string.settings_system_install_local_detail, release.version, release.build),
            ),
        ) { _, which ->
            if (which == 0) startIos18Download(release)
            else PhoneSystems.pickLocalIpsw(this, release.build, release.version)
        }
        .setNegativeButton(android.R.string.cancel, null).show()
}

internal fun SettingsActivity.resumeIos18(release: FirmwareRelease) {
    startIos18Download(release)
}

private fun SettingsActivity.startIos18Download(release: FirmwareRelease) {
    fun begin(anyNetwork: Boolean) {
        if (DownloadService.running() || DownloadService.cleaning() || systemBusy) return
        val app = applicationContext
        if (!PhoneSystems.beginInstall(app, release.build)) {
            Notices.show(this, R.string.settings_system_install_unavailable)
            return
        }
        if (!Setup.slotStorageOk(app, false)) {
            PhoneSystems.cancelInstall(app, release.build)
            Notices.show(this, getString(R.string.settings_system_install_no_space,
                Setup.bytes(Setup.slotStorageNeeded(app, false))))
            return
        }
        FirmwareDownload.resetStatus()
        FirmwareInstall.status.phase = FirmwareInstall.Phase.IDLE
        FirmwareInstall.status.error = null
        if (!DownloadService.start(app, anyNetwork)) {
            PhoneSystems.cancelInstall(app, release.build)
            Notices.show(this, R.string.firmware_service_failed)
            return
        }
        FirmwareDownload.status.phase = FirmwareDownload.Phase.CONNECTING
        Notices.show(this, getString(R.string.settings_system_install_18_started, release.version))
        changed()
    }
    if (!FirmwareDownload.metered(this)) {
        begin(false)
        return
    }
    Dialogs.builder(this).setTitle(getString(R.string.settings_system_install_title, release.version))
        .setMessage(getString(R.string.settings_system_install_metered, release.version, Setup.bytes(release.downloadTotal())))
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.maintenance_any) { _, _ -> begin(true) }
        .show()
}

/** Deletes one of the systems, with its apps and data, to free its storage. */
internal fun SettingsActivity.deleteSystem() {
    if (SystemDeletion.running || busy()) return  // the deletion says when it is done
    val installed = deletionTargets()
    if (installed.isEmpty()) return
    Dialogs.builder(this).setTitle(R.string.settings_delete_system_choose)
        .setItems(installed.map { it.label }.toTypedArray(), installed.map { it.detail }.toTypedArray()) { _, i ->
            confirmDeletion(installed[i])
        }
        .setNegativeButton(android.R.string.cancel, null).show()
}

private fun SettingsActivity.confirmDeletion(target: DeletionTarget) {
    val current = target.device == Device.current(this)
    // Only the system that is booted now is powered off; deleting another phone slot leaves the
    // running system alone.
    val now = current && (target.device != Device.PHONE || target.active)
    val after = if (now) "\n\n" + getString(R.string.settings_delete_system_running, target.name) else ""
    Dialogs.danger(Dialogs.builder(this)
        .setTitle(getString(R.string.settings_delete_system_confirm, target.system, target.name))
        .setMessage(getString(R.string.settings_delete_system_confirm_detail, target.name) + after)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.settings_delete_system_delete) { _, _ ->
            if (SystemDeletion.running || busy()) return@setPositiveButton  // begun while this was asked
            SystemDeletion.running = true
            val app = applicationContext
            thread(name = "delete system") {
                val moved = try {
                    // Between the IPA worker's tasks: none is unpacking into this root as it goes,
                    // and the ones after leave it alone.
                    Installer.between {
                        val key = target.phoneKey
                        if (key != null) {
                            val profile = target.profile ?: PhoneProfiles.current(app)
                            Kernel.deletePhoneSystem(app, profile, key)
                        } else {
                            Kernel.deleteSystem(app, target.device)
                        }
                    }
                } catch (e: Exception) {
                    Log.e("iDroid", "cannot delete the system ${target.label}", e)
                    false
                }
                runOnUiThread {
                    // Deleting a non-active system leaves everything running. If the active one
                    // was deleted and another remains, start that fallback. When none is left,
                    // stay here and let this deletion count as a skipped first-run guide, with
                    // the version picker right below, instead of trapping the user in setup.
                    if (now) {
                        if (target.device.installed(app)) {
                            reopen(Intent(app, MainActivity::class.java))
                        } else if (target.device == Device.PHONE) {
                            Setup.skipFirstRun(app)
                            changed()
                        } else {
                            reopen(Intent(app, SetupActivity::class.java).putExtra(SetupActivity.FIRMWARE_STEP, true))
                        }
                    } else {
                        changed()
                    }
                    SystemDeletion.finish(app, if (moved) null else app.getString(R.string.settings_delete_system_failed))
                }
            }
        }.show())
}

/** Stops every system that runs and closes the app, so that Android has all of its memory back. */
internal fun SettingsActivity.shutDownAll() {
    if (shuttingDown) return
    if (DownloadService.running()) return say(R.string.settings_device_busy)
    Dialogs.danger(Dialogs.builder(this).setTitle(R.string.settings_shutdown_all_confirm)
        .setMessage(R.string.settings_shutdown_all_confirm_detail)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.settings_shutdown_all_action) { _, _ ->
            if (shuttingDown) return@setPositiveButton
            shuttingDown = true
            LocationLink.stop(this)
            thread(name = "shutdown-all") {
                Kernel.shutdownAll(this)
                runOnUiThread {
                    MainActivity.closeTask()
                    if (!isFinishing && !isDestroyed) finishAndRemoveTask()
                    // Android may keep the process without its tasks: it ends once they are gone.
                    Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 300)
                }
            }
        }.show())
}
