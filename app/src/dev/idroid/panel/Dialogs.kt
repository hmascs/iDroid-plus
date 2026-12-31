// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.EditText
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.idroid.panel.ui.Palette
import dev.idroid.panel.ui.dp
import dev.idroid.panel.ui.label
import dev.idroid.panel.ui.pressed
import dev.idroid.panel.ui.shape
import dev.idroid.panel.ui.typeface

/** Stable Java API for confirmation windows, custom fields and sheets over a running guest. */
object Dialogs {
    @JvmStatic
    fun builder(context: Context) = Builder(context, false)

    /**
     * For what is longer to read, or comes unasked: a sheet from below, with the negative button as
     * the cross, the positive one over the whole width and the neutral one as words below it.
     */
    @JvmStatic
    fun sheet(context: Context) = Builder(context, true)

    /** Marks a button of a dialog as one that deletes something or stops a running system. */
    @JvmStatic
    @JvmOverloads
    fun danger(dialog: Modal, which: Int = DialogInterface.BUTTON_POSITIVE) = dialog.apply { danger(which) }

    /** A field for text, for [Builder.setView]. */
    @JvmStatic
    fun field(context: Context) = EditText(context).apply {
        val palette = palette(context)
        val shape = shape(palette.fill, dp(14))
        typeface = typeface(context, 400)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTextColor(palette.ink.toArgb())
        setHintTextColor(palette.secondary.toArgb())
        background = shape
        minimumHeight = dp(50)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        if (Build.VERSION.SDK_INT >= 29) {
            textCursorDrawable = GradientDrawable().apply {
                setColor(palette.tint.toArgb())
                setSize(dp(2), 0)
            }
        }
        setOnFocusChangeListener { _, focused -> shape.setStroke(if (focused) dp(2) else 0, palette.tint.toArgb()) }
    }

    /** A quiet button of a field's height, to stand beside one. */
    @JvmStatic
    fun button(context: Context, label: Int, onClick: View.OnClickListener) =
        button(context, context.getString(label), 50, onClick).apply {
            val palette = palette(context)
            paint(this, palette, palette.fill, palette.tint, dp(14))
        }

    internal fun button(context: Context, label: CharSequence, height: Int, onClick: View.OnClickListener) =
        Button(context).apply {
            text = label
            isAllCaps = false
            typeface = typeface(context, 600)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            stateListAnimator = null
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(height)
            minimumHeight = dp(height)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener(onClick)
        }

    internal fun paint(button: Button, palette: Palette, fill: Color, ink: Color, radius: Int) {
        button.setTextColor(orDisabled(ink))
        button.background = pressed(palette, shape(fill, radius).apply { color = orDisabled(fill) })
    }

    private fun orDisabled(color: Color) = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(color.copy(alpha = color.alpha * .45f).toArgb(), color.toArgb()),
    )

    class Builder internal constructor(private val context: Context, internal val sheet: Boolean) {
        internal class Action(val label: CharSequence, val onClick: DialogInterface.OnClickListener?)
        internal class Item(val label: CharSequence, val detail: CharSequence?)

        internal var title: CharSequence? = null
        internal var message: CharSequence? = null
        internal var content: (@Composable () -> Unit)? = null
        internal var view: View? = null
        internal var items: List<Item>? = null
        internal var chosen: Int? = null
        internal var onItem: DialogInterface.OnClickListener? = null
        internal var positive: Action? = null
        internal var negative: Action? = null
        internal var neutral: Action? = null
        internal var cancelable = true
        internal var onCancel: DialogInterface.OnCancelListener? = null

        fun setTitle(text: Int) = setTitle(context.getString(text))
        fun setTitle(text: CharSequence?) = apply { title = text }
        fun setMessage(text: Int) = setMessage(context.getString(text))
        fun setMessage(text: CharSequence?) = apply { message = text }
        internal fun setContent(block: @Composable () -> Unit) = apply { content = block }
        fun setView(content: View) = apply { view = content }
        fun setCancelable(can: Boolean) = apply { cancelable = can }
        fun setOnCancelListener(listener: DialogInterface.OnCancelListener) = apply { onCancel = listener }

        /** Rows, one of which is an answer; what an entry of [details] says stands small below its label. */
        @JvmOverloads
        fun setItems(
            labels: Array<out CharSequence>, details: Array<out CharSequence?>? = null,
            listener: DialogInterface.OnClickListener,
        ) = apply {
            items = labels.mapIndexed { i, label -> Item(label, details?.get(i)) }
            onItem = listener
        }

        /** [setItems] of which one is in effect now. */
        fun setChoices(labels: Array<out CharSequence>, now: Int, listener: DialogInterface.OnClickListener) =
            setItems(labels, null, listener).apply { chosen = now }

        /** The main button. */
        fun setPositiveButton(label: Int, listener: DialogInterface.OnClickListener?) =
            setPositiveButton(context.getString(label), listener)
        fun setPositiveButton(label: CharSequence, listener: DialogInterface.OnClickListener?) =
            apply { positive = Action(label, listener) }
        fun setNegativeButton(label: Int, listener: DialogInterface.OnClickListener?) =
            setNegativeButton(context.getString(label), listener)
        fun setNegativeButton(label: CharSequence, listener: DialogInterface.OnClickListener?) =
            apply { negative = Action(label, listener) }
        fun setNeutralButton(label: Int, listener: DialogInterface.OnClickListener?) =
            setNeutralButton(context.getString(label), listener)
        fun setNeutralButton(label: CharSequence, listener: DialogInterface.OnClickListener?) =
            apply { neutral = Action(label, listener) }

        fun create() = Modal(context, this)
        fun show() = create().apply { show() }
    }

    class Modal internal constructor(context: Context, b: Builder) : PlatformDialog(context, b)

    internal fun palette(context: Context) = if (ThemePrefs.isDark(context)) Palette.Dark else Palette.Light

    internal fun activity(context: Context): Activity? {
        var at: Context? = context
        while (at is ContextWrapper) {
            if (at is Activity) return at
            at = at.baseContext
        }
        return null
    }
}
