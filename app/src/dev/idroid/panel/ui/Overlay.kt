// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect

/** One choice of a menu. */
class Option(val label: String, val detail: String? = null)

/**
 * A button of an alert; [danger] for one that ends or deletes something. One that has a [wait] can
 * be pressed after so many seconds, the time the alert takes to read, and says [waiting] until then.
 */
class AlertButton(
    val label: String, val danger: Boolean = false, val wait: Int = 0, val waiting: (Int) -> String = { label },
    val onClick: () -> Unit = {},
)

/** What lies over a [Screen]: one menu or alert at a time, in the same window, whose content its glass shows. */
@Stable
class Overlay {
    internal sealed interface Shown { val title: String }
    internal class Menu(
        override val title: String, val anchor: Rect, val options: List<Option>, val selected: Int, val note: String?,
        val onPick: (Int) -> Unit,
    ) : Shown
    internal class Alert(override val title: String, val message: CharSequence, val buttons: List<AlertButton>) : Shown

    internal var shown by mutableStateOf<Shown?>(null)
    internal var closing by mutableStateOf(false)
    val open get() = shown != null && !closing

    /** A menu out of the row it belongs to; [anchor] is that row, in the window. [note]: small, above the options. */
    fun menu(
        title: String, anchor: Rect, options: List<Option>, selected: Int, note: String? = null, onPick: (Int) -> Unit,
    ) = show(Menu(title, anchor, options, selected, note, onPick))

    /** The last action is the one asked for. */
    fun alert(title: String, message: CharSequence, vararg buttons: AlertButton) =
        show(Alert(title, message, buttons.toList()))

    fun dismiss() {
        if (shown != null) closing = true
    }

    internal fun closed(what: Shown) {
        if (shown === what) {
            shown = null
            closing = false
        }
    }

    /**
     * Closes [what] for the choice made in it. False if it was closing already: it stays on the
     * screen and can be touched until it has faded, and a second touch must do nothing.
     */
    internal fun answer(what: Shown): Boolean {
        if (shown !== what || closing) return false
        dismiss()
        return true
    }

    private fun show(what: Shown) {
        closing = false
        shown = what
    }
}
