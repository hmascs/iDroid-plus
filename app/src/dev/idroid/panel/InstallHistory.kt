// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.idroid.panel.ui.LocalPalette
import dev.idroid.panel.ui.ModalAction
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import dev.idroid.panel.ui.Spinner
import dev.idroid.panel.ui.Text
import dev.idroid.panel.ui.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What became of the apps given to the running system to install, and how far those under way are. */
internal class InstallHistory private constructor(private val activity: Activity) {
    private val device = Device.current(activity)
    private val jobs = InstallJobs(device.home(activity))
    private data class Receipt(val id: String, val name: String, val stage: String, val bytes: Long, val detail: String, val finished: Boolean)

    private fun open() {
        Dialogs.sheet(activity).setTitle(R.string.ipa_history).setContent { History() }.show()
    }

    @Composable
    private fun History() {
        val palette = LocalPalette.current
        var rows by remember { mutableStateOf<List<Receipt>?>(null) }
        var failed by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        // A new Job instance is returned on every read. Publish only changes in visible fields.
        // The poll belongs to the window, including when the owner is destroyed.
        LaunchedEffect(attempt) {
            failed = false
            while (true) {
                val snapshot = withContext(Dispatchers.IO) {
                    try {
                        jobs.list().map { Receipt(it.id, it.name, it.stage, it.bytes, it.detail, it.finished()) }
                    } catch (_: SecurityException) {
                        null
                    }
                }
                if (snapshot == null) {
                    failed = true
                    break
                }
                rows = snapshot
                delay(450)
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                failed -> {
                    Text(activity.getString(R.string.history_unreadable), color = palette.danger)
                    ModalAction(activity.getString(R.string.ui_retry), true, false, true) { attempt++ }
                }
                rows == null -> Spinner(24.dp, palette.tint, Modifier.align(Alignment.CenterHorizontally))
                rows.isNullOrEmpty() -> Text(activity.getString(R.string.ipa_none))
            }
            rows?.forEachIndexed { index, job ->
                key(job.id) {
                    if (index > 0) Box(Modifier.fillMaxWidth().height(.5.dp).background(palette.separator))
                    Entry(job)
                }
            }
            Text(activity.getString(R.string.ipa_note), style = Type.footnote, color = palette.secondary)
        }
    }

    @Composable
    private fun Entry(job: Receipt) {
        val palette = LocalPalette.current
        val running = job.stage != "recovery" && !job.finished
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(job.name, style = Type.callout, maxLines = 2)
                Text(device.words(activity.getString(stage(job.stage))).toString(), style = Type.subhead, color = when {
                    running -> palette.secondary
                    job.stage == "installed" -> palette.ok
                    job.stage in setOf("failed", "invalid", "unpack_failed") -> palette.danger
                    else -> palette.warn
                })
                if (job.detail.isNotEmpty() && job.stage != "installed")
                    Text(detail(job.detail).toString(), style = Type.footnote)
                val at = job.id
                var facts = "${at.substring(4, 6)}/${at.substring(6, 8)} ${at.substring(9, 11)}:${at.substring(11, 13)}"
                if (job.bytes > 0) facts += " · " + activity.getString(R.string.ipa_unpacked, Setup.bytes(job.bytes))
                Text(facts, style = Type.footnote, color = palette.secondary)
            }
            if (running) Spinner(22.dp, palette.tint)
        }
    }

    // The daemon's receipt itself stays as it is. A diagnostic that is not known is shown as it is.
    private fun detail(receipt: String): CharSequence {
        val problem = executableProblem(receipt)
        return when {
            problem != 0 -> activity.getString(problem)
            receipt.startsWith("Its Info.plist") -> activity.getString(R.string.ipa_bad_info)
            receipt.startsWith("The IPA file does not have one app") -> activity.getString(R.string.ipa_bad_payload)
            receipt.startsWith("LaunchServices did not") -> device.words(activity.getString(R.string.ipa_register_reason))
            receipt.startsWith("Cannot move") || receipt.startsWith("Cannot preserve") ->
                activity.getString(R.string.ipa_move_reason)
            receipt.startsWith("Installation was interrupted") -> activity.getString(R.string.ipa_interrupted_reason)
            else -> receipt
        }
    }

    companion object {
        @JvmStatic
        fun show(activity: Activity) {
            if (!activity.isFinishing && !activity.isDestroyed) InstallHistory(activity).open()
        }

        @JvmStatic
        fun executableProblem(receipt: String) = when {
            receipt.startsWith("Its executable is missing") || receipt == "Its executable is cut short." ->
                R.string.ipa_bad_executable
            receipt == "It has no 64-bit ARM code." -> R.string.ipa_no_arm64
            // Old receipts contain instructions that no longer apply.
            receipt == "It is encrypted by the App Store. Only decrypted IPA files can be installed." ||
                receipt.startsWith("This app is encrypted by the App Store.") ||
                receipt.startsWith("The FairPlay credential") || receipt.startsWith("FairPlay decryption failed") ->
                R.string.ipa_store_encrypted
            else -> 0
        }

        private fun stage(stage: String) = when (stage) {
            "queued" -> R.string.ipa_queued_job
            "unpacking" -> R.string.ipa_unpacking
            "waiting" -> R.string.ipa_waiting
            "checking" -> R.string.ipa_checking
            "moving" -> R.string.ipa_moving
            "registering" -> R.string.ipa_registering
            "installed" -> R.string.ipa_installed
            "restoring" -> R.string.ipa_restoring
            "restored" -> R.string.ipa_restored
            "recovery" -> R.string.ipa_recovery
            "invalid" -> R.string.ipa_invalid
            "failed" -> R.string.ipa_failed
            "unpack_failed" -> R.string.ipa_unpack_failed
            "interrupted" -> R.string.ipa_interrupted
            "unknown" -> R.string.ipa_no_receipt
            else -> R.string.ipa_result_unknown
        }
    }
}
