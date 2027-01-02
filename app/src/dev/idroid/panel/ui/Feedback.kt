// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * One restrained success tick after a committed edit or a key action finishes.
 * No vibration on rows or switches: the UI should confirm, not chatter.
 */
fun confirmHaptic(view: View) {
    if (!view.isShown) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    } else {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
}

/** A heavier tick when a destructive action has just been confirmed. */
fun destructiveHaptic(view: View) {
    if (!view.isShown) return
    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
}
