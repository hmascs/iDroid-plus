// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import dev.idroid.panel.ui.GlassTier
import dev.idroid.panel.ui.IdroidTheme
import dev.idroid.panel.ui.LocalEmbedded
import dev.idroid.panel.ui.LocalGlassTier
import dev.idroid.panel.ui.QuietButton
import dev.idroid.panel.ui.ScreenNotices
import java.lang.ref.WeakReference

/** A small Compose island over a native guest surface. Do not paint a wallpaper over the guest. */
private fun embedded(activity: Activity, content: @Composable () -> Unit) = ComposeView(activity).apply {
    setContent {
        CompositionLocalProvider(LocalEmbedded provides true, LocalGlassTier provides GlassTier.SOLID) {
            IdroidTheme(true, content)
        }
    }
}

internal class GuestButton(activity: Activity, label: String, click: Runnable) : FrameLayout(activity) {
    var text by mutableStateOf(label)

    init {
        addView(embedded(activity) { QuietButton(text, Modifier.fillMaxWidth(), true, click::run) },
            LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
}

/** Native callbacks use the window they came from. A background service may have no window. */
object Notices {
    private val main = Handler(Looper.getMainLooper())
    private val dialogs = mutableListOf<WeakReference<PlatformDialog>>()

    internal fun attach(dialog: PlatformDialog) {
        dialogs.add(WeakReference(dialog))
    }

    internal fun detach(dialog: PlatformDialog) {
        dialogs.removeAll { it.get() == null || it.get() === dialog }
    }

    @JvmStatic fun show(context: Context, message: Int) = show(context, context.getString(message))

    @JvmStatic fun show(context: Context, message: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { show(context, message) }
            return
        }
        val activity = Dialogs.activity(context)
        if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
            val front = dialogs.asReversed().firstNotNullOfOrNull { ref ->
                ref.get()?.takeIf { it.ownerActivity === activity && it.isShowing && !it.closing }
            }
            if (front != null) return front.notices.show(activity, message)
            when (activity) {
                is ScreenActivity -> return activity.notices.show(activity, message)
                is MainActivity -> return activity.guestNotices.show(activity, message)
            }
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}

/** Attach only on first use. A full-screen Compose host would intercept panel input. */
internal class GuestNotices {
    private val notices = ScreenNotices()
    private var attached = false

    fun show(activity: MainActivity, message: String) {
        if (!attached) {
            activity.addContentView(embedded(activity) { notices.Host() }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            attached = true
        }
        notices.show(activity, message)
    }
}
