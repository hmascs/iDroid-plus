// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Context
import android.content.DialogInterface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import dev.idroid.panel.ui.GlassPrefs
import dev.idroid.panel.ui.GlassTier
import dev.idroid.panel.ui.IdroidTheme
import dev.idroid.panel.ui.LocalDialogWindow
import dev.idroid.panel.ui.LocalGlassStrength
import dev.idroid.panel.ui.LocalGlassTier
import dev.idroid.panel.ui.ModalAction
import dev.idroid.panel.ui.ModalActions
import dev.idroid.panel.ui.ModalFrame
import dev.idroid.panel.ui.RichText
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.ScreenNotices
import dev.idroid.panel.ui.SettingRow
import dev.idroid.panel.ui.Spinner
import dev.idroid.panel.ui.Type
import dev.idroid.panel.ui.hasLiquidGlass

/** Java callers can replace listeners, post results and enable actions while the window is open. */
open class PlatformDialog internal constructor(context: Context, private val b: Dialogs.Builder) :
    ComponentDialog(context, R.style.Idroid_Dialog_Transparent) {
    private val from = context
    private val sheet = b.sheet || b.items != null
    private var heading by mutableStateOf(b.title?.toString().orEmpty())
    private var detail by mutableStateOf(b.message)
    private val main = Handler(Looper.getMainLooper())
    internal val notices = ScreenNotices()
    internal var closing by mutableStateOf(false)
        private set
    private val owner = Dialogs.activity(context)
    private val host get() = (owner as? LifecycleOwner)?.lifecycle
    private val observer = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            // A stopped window no longer receives animation frames.
            if (closing) removeWindow()
        }

        override fun onDestroy(owner: LifecycleOwner) = removeWindow()
    }

    // These attached, non-drawing handles keep Button.post and setOnClickListener working
    // for existing clients. The visible Glasmio actions own focus and accessibility.
    private class Handle(context: Context, val which: Int) : Button(context) {
        private var onEnabled: ((Boolean) -> Unit)? = null
        var label by mutableStateOf("")
        var available by mutableStateOf(isEnabled)
        var destructive by mutableStateOf(false)

        init {
            visibility = GONE
            onEnabled = { available = it }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    label = s?.toString().orEmpty()
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }

        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            onEnabled?.invoke(enabled)
        }
    }

    private fun action(which: Int, value: Dialogs.Builder.Action?) = value?.let {
        Handle(from, which).apply {
            text = value.label
            setOnClickListener { answer(value.onClick, which) }
        }
    }

    private val buttons = listOfNotNull(
        action(DialogInterface.BUTTON_POSITIVE, b.positive),
        action(DialogInterface.BUTTON_NEUTRAL, b.neutral),
        action(DialogInterface.BUTTON_NEGATIVE, b.negative ?: if (sheet && b.cancelable)
            Dialogs.Builder.Action(from.getString(android.R.string.cancel), null) else null),
    )

    init {
        setCancelable(b.cancelable)
        b.onCancel?.let { setOnCancelListener(it) }
        owner?.let { setOwnerActivity(it) }
        val tier = GlassTier.of(from)
        val dark = Dialogs.palette(from).dark
        setContentView(FrameLayout(context).apply {
            for (button in buttons) addView(button)
            addView(ComposeView(context).apply {
                setContent {
                    CompositionLocalProvider(
                        LocalGlassTier provides tier,
                        LocalGlassStrength provides GlassPrefs.strength(from),
                        LocalDialogWindow provides true,
                    ) {
                        IdroidTheme(dark) {
                            Box(Modifier.fillMaxSize()) {
                                ModalFrame(heading, sheet, closing,
                                    if (b.cancelable) ::cancel else null, ::removeWindow) { Body() }
                                notices.Host()
                            }
                        }
                    }
                }
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
        window?.apply {
            WindowCompat.setDecorFitsSystemWindows(this, false)
            WindowCompat.getInsetsController(this, decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            @Suppress("DEPRECATION")
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setWindowAnimations(0)
            // Native guest surfaces have no Compose recording. Only Android can blur them.
            if (Build.VERSION.SDK_INT >= 31 && tier != GlassTier.SOLID && (!hasLiquidGlass || owner !is ScreenActivity)) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply { blurBehindRadius = (12 * from.resources.displayMetrics.density).toInt() }
            }
        }
    }

    override fun onStart() {
        closing = false
        super.onStart()
        host?.addObserver(observer)
        Notices.attach(this)
    }

    override fun onStop() {
        Notices.detach(this)
        host?.removeObserver(observer)
        super.onStop()
    }

    override fun dismiss() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { dismiss() }
            return
        }
        if (!isShowing || owner?.isFinishing == true || owner?.isDestroyed == true ||
            host?.currentState?.isAtLeast(Lifecycle.State.STARTED) == false ||
            window?.decorView?.isAttachedToWindow != true) {
            removeWindow()
        } else closing = true
    }

    private fun removeWindow() = super.dismiss()

    fun getButton(which: Int): Button? = buttons.find { it.which == which }

    override fun setTitle(title: CharSequence?) { heading = title?.toString().orEmpty() }

    fun setMessage(message: CharSequence?) { detail = message }

    internal fun danger(which: Int) {
        buttons.find { it.which == which }?.destructive = true
    }

    private fun answer(listener: DialogInterface.OnClickListener?, which: Int) {
        if (closing || !isShowing) return
        dismiss()
        listener?.onClick(this, which)
    }

    @Composable
    private fun Body() {
        val message = detail?.takeIf { it.isNotEmpty() }
        if (message != null) SelectionContainer {
            RichText(message, Modifier.fillMaxWidth()
                .padding(horizontal = if (sheet) 16.dp else 8.dp, vertical = if (sheet) 12.dp else 0.dp), Type.subhead)
        }
        b.content?.invoke()
        b.view?.let { view ->
            AndroidView(
                factory = {
                    (view.parent as? ViewGroup)?.removeView(view)
                    view
                },
                modifier = Modifier.fillMaxWidth().padding(if (sheet) 12.dp else 4.dp),
            )
        }
        b.items?.forEachIndexed { index, item ->
            SettingRow(RowItem(item.label.toString(), item.detail, selected = b.chosen?.let { it == index }) {
                answer(b.onItem, index)
            }, index > 0)
        }
        if (buttons.isNotEmpty()) ModalActions(sheet, message != null || b.content != null || b.view != null || b.items != null) {
            for (button in buttons) {
                ModalAction(button.label, button.which == DialogInterface.BUTTON_POSITIVE,
                    button.destructive, button.available && !closing) {
                    if (!closing && isShowing && button.isEnabled) button.performClick()
                }
            }
        } else if (!b.cancelable && b.view == null && b.content == null && b.items == null) {
            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                Spinner(26.dp, Dialogs.palette(from).tint)
            }
        }
    }
}
