// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.content.Context
import android.content.DialogInterface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.idroid.panel.ui.GlassPrefs
import dev.idroid.panel.ui.GlassTier
import dev.idroid.panel.ui.IdroidTheme
import dev.idroid.panel.ui.LocalDialogWindow
import dev.idroid.panel.ui.LocalGlassTier
import dev.idroid.panel.ui.LocalGlassStrength
import dev.idroid.panel.ui.RichText
import dev.idroid.panel.ui.RowItem
import dev.idroid.panel.ui.SettingRow
import dev.idroid.panel.ui.Type
import io.github.neoruaa.glasmio.ui.GlasmioActionSheet
import io.github.neoruaa.glasmio.ui.GlasmioAlertButton
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertSurface

/** Java callers can replace listeners, post results and enable actions while the window is open. */
open class PlatformDialog internal constructor(context: Context, private val b: Dialogs.Builder) :
    ComponentDialog(context, R.style.Idroid_Dialog_Transparent) {
    private val from = context
    private val sheet = b.sheet || b.items != null
    private var heading by mutableStateOf(b.title?.toString().orEmpty())
    private var detail by mutableStateOf(b.message)
    private val motion = Animatable(0f)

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
        Dialogs.activity(context)?.let { setOwnerActivity(it) }
        val tier = GlassTier.of(from)
        setContentView(FrameLayout(context).apply {
            for (button in buttons) addView(button)
            addView(ComposeView(context).apply {
                setContent {
                    CompositionLocalProvider(
                        LocalGlassTier provides tier,
                        LocalGlassStrength provides GlassPrefs.strength(from),
                        LocalDialogWindow provides true,
                    ) {
                        IdroidTheme(Dialogs.palette(from).dark) { WindowContent() }
                    }
                }
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
        window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setWindowAnimations(0)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.32f)
            if (tier != GlassTier.SOLID) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply { blurBehindRadius = (12 * from.resources.displayMetrics.density).toInt() }
            }
        }
    }

    fun getButton(which: Int): Button? = buttons.find { it.which == which }

    override fun setTitle(title: CharSequence?) { heading = title?.toString().orEmpty() }

    fun setMessage(message: CharSequence?) { detail = message }

    internal fun danger(which: Int) {
        buttons.find { it.which == which }?.destructive = true
    }

    private fun answer(listener: DialogInterface.OnClickListener?, which: Int) {
        if (!isShowing) return
        dismiss()
        listener?.onClick(this, which)
    }

    @Composable
    private fun WindowContent() {
        LaunchedEffect(Unit) { motion.animateTo(1f, spring(.84f, 520f)) }
        Box(Modifier.fillMaxSize()) {
            if (b.cancelable) Box(Modifier.fillMaxSize()
                .clickable(interactionSource = null, indication = null) { cancel() })
            val position = if (sheet) Alignment.BottomCenter else Alignment.Center
            // Scroll the entire dialog so its last action remains reachable with the keyboard up.
            Box(Modifier.align(position).padding(WindowInsets.safeDrawing.asPaddingValues())
                .widthIn(max = if (sheet) 540.dp else 350.dp)
                .graphicsLayer {
                    val p = motion.value
                    alpha = p.coerceIn(0f, 1f)
                    if (sheet) translationY = (1f - p) * size.height
                    else {
                        scaleX = .92f + .08f * p
                        scaleY = scaleX
                    }
                }
                .verticalScroll(rememberScrollState()).padding(12.dp)
                .semantics { paneTitle = heading }) {
                if (sheet) GlasmioActionSheet(title = heading) { Body() }
                else GlasmioAlertSurface(title = heading) { Body() }
            }
        }
    }

    @Composable
    private fun Body() {
        detail?.takeIf { it.isNotEmpty() }?.let {
            SelectionContainer {
                RichText(it, Modifier.fillMaxWidth().padding(if (sheet) 16.dp else 8.dp), Type.subhead)
            }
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
        for (button in buttons) {
            val role = when {
                button.destructive -> GlasmioAlertButtonRole.Destructive
                button.which == DialogInterface.BUTTON_POSITIVE -> GlasmioAlertButtonRole.Default
                else -> GlasmioAlertButtonRole.Cancel
            }
            GlasmioAlertButton(
                text = button.label, modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = if (sheet) 10.dp else 0.dp, vertical = if (sheet) 6.dp else 0.dp),
                role = role, enabled = button.available,
                onClick = { if (isShowing && button.isEnabled) button.performClick() },
            )
        }
    }
}
