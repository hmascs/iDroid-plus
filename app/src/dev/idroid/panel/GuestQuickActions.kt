// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.idroid.panel.ui.LocalPalette
import dev.idroid.panel.ui.LocalReduceMotion
import dev.idroid.panel.ui.QuietButton
import dev.idroid.panel.ui.QuickIcon
import kotlin.concurrent.thread

/** What the running system can be told without its gestures: a panel of buttons over it, and the button that opens it. */
internal class GuestQuickActions(private val activity: MainActivity, private val panel: PanelView) {
    private val prefs = activity.getSharedPreferences("panel", Context.MODE_PRIVATE)
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == QuickButton.ENABLED) updateButton()
    }
    private var floating: QuickButton? = null
    private var active = false
    private var dialog: Dialog? = null
    private var restarting = false

    fun setActive(active: Boolean) {
        this.active = active
        if (active) prefs.registerOnSharedPreferenceChangeListener(changed)
        else {
            prefs.unregisterOnSharedPreferenceChangeListener(changed)
            close()
        }
        updateButton()
    }

    private fun updateButton() {
        val show = active && !restarting && dialog == null && prefs.getBoolean(QuickButton.ENABLED, true)
        if (show && floating == null) {
            floating = QuickButton(activity, prefs, ::show, panel)
                .also { it.attach(activity.findViewById(android.R.id.content)) }
        }
        floating?.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun close() {
        dialog?.dismiss()
        dialog = null
    }

    fun show() {
        if (restarting || dialog?.isShowing == true) return
        if (activity.isFinishing || activity.isDestroyed) return
        val shown = Dialogs.sheet(activity).setTitle(R.string.nav_title)
            .setContent { Board() }.create()
        dialog = shown
        shown.setOnDismissListener {
            if (it === dialog) dialog = null
            updateButton()
        }
        shown.show()
        updateButton()
    }

    private fun guest(command: Char) {
        if (!Installer.quickAction(activity, command.code.toByte()))
            Notices.show(activity, R.string.nav_unavailable)
    }

    private fun restart() {
        if (restarting) return
        restarting = true
        close()
        val app = activity.applicationContext
        Notices.show(activity, R.string.ui_restarting)
        thread(name = "restart guest") {
            val result = runCatching { Kernel.restartPhone(app) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (result.isSuccess) activity.recreate() else {
                    restarting = false
                    updateButton()
                    Dialogs.builder(activity).setMessage(R.string.settings_restart_system_failed)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.ui_retry) { _, _ -> confirmRestart(Kernel.companionRunning(activity)) }
                        .show()
                }
            }
        }
    }

    private fun confirmRestart(both: Boolean) {
        Dialogs.danger(
            Dialogs.builder(activity).setMessage(if (both) R.string.companion_restart else R.string.nav_confirm_restart)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> restart() }.show(),
        )
    }

    private fun invokeOnce(action: () -> Unit) {
        if (dialog?.isShowing != true || restarting) return
        close()
        action()
    }

    @Composable
    private fun Action(icon: Int, label: Int, on: Boolean = false, hold: (() -> Unit)? = null, tap: () -> Unit) {
        val ink = if (on) Color.White else LocalPalette.current.ink
        QuickIcon(on, { invokeOnce(tap) }, hold?.let { { invokeOnce(it) } }) {
            Image(painterResource(icon), activity.getString(label), Modifier.size(24.dp), colorFilter = ColorFilter.tint(ink))
        }
    }

    @Composable
    private fun Board() {
        val watch = remember { WatchActivity.available(activity) }
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 5) {
                Action(R.drawable.nav_home, R.string.tv_home, tap = panel::home)
                Action(R.drawable.ic_tray_back, R.string.nav_back) {
                    if (panel.backStart(0f, panel.height / 2f)) panel.backEnd(true)
                }
                Action(R.drawable.ic_tray_switcher, R.string.nav_switcher, tap = panel::appSwitcher)
                Action(R.drawable.nav_control, R.string.nav_control_hint, hold = { guest('N') }) { guest('C') }
                val pinned = activity.isScreenPinned
                Action(R.drawable.nav_pin, if (pinned) R.string.nav_unpin else R.string.nav_pin, pinned,
                    tap = activity::toggleScreenPin)
            }
            if (watch) {
                QuietButton(activity.getString(R.string.companion_open), Modifier.fillMaxWidth(), true) {
                    invokeOnce {
                        activity.unpinIfPinned()
                        activity.startActivity(Intent(activity, WatchActivity::class.java))
                    }
                }
                QuietButton(activity.getString(R.string.companion_remote), Modifier.fillMaxWidth(), true) {
                    invokeOnce { CompanionRemote.show(activity, Device.WATCH) }
                }
            }
            QuietButton(activity.getString(R.string.settings_title), Modifier.fillMaxWidth(), true) {
                invokeOnce {
                    activity.unpinIfPinned()
                    activity.startActivity(Intent(activity, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            HoldToRestart()
        }
    }

    /** Use elapsed time, independent of animation speed. Keyboard and TalkBack still ask for confirmation. */
    @Composable
    private fun HoldToRestart() {
        val view = LocalView.current
        val danger = LocalPalette.current.danger
        var started by remember { mutableLongStateOf(0L) }
        var fill by remember { mutableFloatStateOf(0f) }
        val scale = animateFloatAsState(
            if (started == 0L) 1f else .96f, if (LocalReduceMotion.current) snap() else spring(.7f, 500f),
        )
        LaunchedEffect(started) {
            while (started != 0L) withFrameMillis {
                fill = ((SystemClock.uptimeMillis() - started).toFloat() / HOLD_MS).coerceIn(0f, 1f)
            }
        }
        val gesture = Modifier.fillMaxWidth()
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(CircleShape).drawWithContent {
                drawContent()
                val width = size.width * fill
                drawRect(danger.copy(alpha = .24f),
                    Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f, 0f),
                    Size(width, size.height))
            }.pointerInput(view) {
                awaitEachGesture {
                    // Consume before the ordinary button sees the press. Never turn an early release into a click.
                    val down = awaitFirstDown(pass = PointerEventPass.Initial)
                    down.consume()
                    if (currentEvent.changes.size != 1) return@awaitEachGesture
                    started = SystemClock.uptimeMillis()
                    try {
                        val cancelled = withTimeoutOrNull(HOLD_MS) {
                            while (true) {
                                val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                                if (change.id != down.id || !change.pressed || change.isConsumed ||
                                    change.position.x !in 0f..size.width.toFloat() ||
                                    change.position.y !in 0f..size.height.toFloat()) break
                                change.consume()
                            }
                            true
                        }
                        if (cancelled == null && view.isShown && view.hasWindowFocus() && dialog?.isShowing == true) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            if (Kernel.companionRunning(activity)) confirmRestart(true) else restart()
                        }
                    } finally {
                        started = 0L
                        fill = 0f
                    }
                }
            }
        QuietButton(Device.current(activity).words(activity.getString(R.string.nav_restart)).toString(), gesture, true) {
            confirmRestart(Kernel.companionRunning(activity))
        }
    }

    companion object {
        const val ACTION = "dev.idroid.panel.GUEST_QUICK_ACTIONS"
        private const val HOLD_MS = 1500L
    }
}
