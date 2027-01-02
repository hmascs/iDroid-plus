// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.os.Bundle
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.idroid.panel.ui.Guide
import dev.idroid.panel.ui.GuideAction
import dev.idroid.panel.ui.GuidePage
import dev.idroid.panel.ui.LocalPalette
import dev.idroid.panel.ui.LocalReduceMotion
import dev.idroid.panel.ui.Overlay
import dev.idroid.panel.ui.Palette
import dev.idroid.panel.ui.Ring
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.Section
import dev.idroid.panel.ui.Spinner
import dev.idroid.panel.ui.Text
import dev.idroid.panel.ui.Type
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * The screen a system's deletion stays on from the moment it is confirmed until its files are
 * gone. It reports the bytes still to free, keeps the back gesture from leaving while it runs,
 * and keeps [SystemDeletion.screen] set so the stopped guest's panel cannot open the first-run
 * guide over it.
 */
class SystemDeletionActivity : ScreenActivity() {
    companion object {
        const val EXTRA_DEVICE = "device"
        const val EXTRA_PROFILE = "profile"
        const val EXTRA_KEY = "key"
        const val EXTRA_LABEL = "label"
        const val EXTRA_NAME = "name"
        const val EXTRA_SYSTEM = "system"
        const val EXTRA_ACTIVE = "active"
    }

    private val overlay = Overlay()
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SystemDeletion.screen = true
        if (!started) {
            started = true
            val app = applicationContext
            if (savedInstanceState == null) {
                // Fresh from the settings' confirmation: the deletion worker belongs to this screen.
                if (SystemDeletion.running) startDeletion()
                else markFailed()
            } else if (!SystemDeletion.running && !SystemDeletion.finished) {
                // Recreated after the app process went away: continue what was left of the deletion.
                if (Kernel.trash(app).exists()) SystemDeletion.finish(app, null, false)
                else markFailed()
            }
        }
    }

    override fun onDestroy() {
        SystemDeletion.screen = false
        super.onDestroy()
    }

    private fun markFailed() {
        SystemDeletion.finished = true
        SystemDeletion.failed = true
        SystemDeletion.running = false
    }

    private fun startDeletion() {
        val app = applicationContext
        val device = runCatching { Device.valueOf(intent.getStringExtra(EXTRA_DEVICE) ?: Device.PHONE.name) }
            .getOrDefault(Device.PHONE)
        val profileName = intent.getStringExtra(EXTRA_PROFILE)
        val profile = profileName?.let { runCatching { PhoneProfile.valueOf(it) }.getOrNull() }
        val key = if (intent.hasExtra(EXTRA_KEY)) intent.getStringExtra(EXTRA_KEY) else null
        val active = intent.getBooleanExtra(EXTRA_ACTIVE, false)
        val label = intent.getStringExtra(EXTRA_LABEL) ?: device.model(app)
        thread(name = "delete system") {
            val moved = try {
                // Between the IPA worker's tasks: none is unpacking into this root as it goes,
                // and the ones after leave it alone.
                Installer.between {
                    if (key != null) {
                        Kernel.deletePhoneSystem(app, profile ?: PhoneProfiles.current(app), key)
                    } else {
                        Kernel.deleteSystem(app, device)
                    }
                }
            } catch (e: Exception) {
                Log.e("iDroid", "cannot delete the system $label", e)
                false
            }
            // Deleting the last system of the active iPhone leaves the settings open on the
            // version picker, not on the first-run guide.
            if (moved && active && device == Device.PHONE && !device.installed(app)) {
                Setup.skipFirstRun(app)
            }
            SystemDeletion.finish(app, if (moved) null else app.getString(R.string.settings_delete_system_failed), false)
        }
    }

    private data class Progress(
        val finished: Boolean,
        val failed: Boolean,
        val total: Long,
        val done: Long,
        val freed: Long,
    )

    private fun progress() = Progress(
        SystemDeletion.finished, SystemDeletion.failed,
        SystemDeletion.totalBytes, SystemDeletion.doneBytes, SystemDeletion.freedBytes,
    )

    @Composable
    override fun Content() {
        var shown by remember { mutableStateOf(progress()) }
        LaunchedEffect(Unit) {
            while (true) {
                shown = progress()
                if (shown.finished) break
                delay(100)
            }
        }
        val finished = shown.finished
        val failed = shown.failed
        val label = intent.getStringExtra(EXTRA_LABEL) ?: getString(R.string.settings_delete_system)
        val system = intent.getStringExtra(EXTRA_SYSTEM) ?: ""
        val active = intent.getBooleanExtra(EXTRA_ACTIVE, false)
        val total = shown.total
        val done = if (total > 0) shown.done.coerceIn(0L, total) else 0L
        val fraction = if (total > 0) done.toFloat() / total else 0f
        val palette = LocalPalette.current
        BackHandler(enabled = !finished) { }
        Guide(
            GuidePage(
                step = 0,
                title = when {
                    !finished -> getString(R.string.system_deleting_title)
                    failed -> getString(R.string.system_deletion_failed_title)
                    else -> getString(R.string.system_deletion_done_title)
                },
                body = when {
                    !finished -> getString(R.string.system_deleting_body, label)
                    failed -> getString(R.string.system_deletion_failed_body)
                    else -> getString(R.string.system_deletion_done_body, Setup.bytes(shown.freed))
                },
                sections = listOf(Section(listOf(RowItem(
                    title = label,
                    detail = if (system.isNotEmpty()) system else null,
                    enabled = false,
                )))),
                action = if (finished) GuideAction(getString(R.string.system_deletion_done_action)) { finish() } else null,
                note = if (!finished) getString(R.string.system_deleting_keep) else null,
                picture = {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 28.dp).padding(top = 28.dp, bottom = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        when {
                            finished -> Ring(1f) {
                                Text(
                                    if (failed) "!" else "✓",
                                    style = Type.title,
                                    color = if (failed) palette.danger else palette.ok,
                                    align = TextAlign.Center,
                                )
                            }
                            total > 0 -> {
                                val percent = (fraction * 100f).roundToInt().coerceIn(0, 100)
                                Text("$percent%", style = Type.title, align = TextAlign.Center)
                                DeletionBar(fraction)
                                Text(
                                    getString(R.string.system_deleting_detail, Setup.bytes(done), Setup.bytes(total)),
                                    style = Type.footnote,
                                    color = palette.secondary,
                                    align = TextAlign.Center,
                                )
                            }
                            else -> {
                                Spinner(52.dp, palette.tint)
                                Text(
                                    getString(R.string.system_deleting_prepare),
                                    style = Type.callout,
                                    color = palette.secondary,
                                    align = TextAlign.Center,
                                )
                            }
                        }
                    }
                },
                onBack = null,
            ),
            getString(R.string.back),
            overlay,
        )
    }
}

/** A horizontal progress bar; spring motion unless the system asks for reduced motion. */
@Composable
private fun DeletionBar(fraction: Float) {
    val palette = LocalPalette.current
    val reduce = LocalReduceMotion.current
    val shown by animateFloatAsState(
        fraction.coerceIn(0f, 1f),
        if (reduce) snap() else spring(.9f, 420f),
        label = "deletion progress",
    )
    Box(
        Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))
            .background(palette.fill)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f) },
    ) {
        if (shown > 0f) Box(
            Modifier.fillMaxWidth(shown.coerceAtLeast(0.02f)).fillMaxHeight().background(Palette.Action),
        )
    }
}
