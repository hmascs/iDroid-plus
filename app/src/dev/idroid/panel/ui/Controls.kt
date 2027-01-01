// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** How much of something long is done, between 0 and 1, around [content]. */
@Composable
fun Ring(done: Float, content: @Composable ColumnScope.() -> Unit) {
    val track = LocalPalette.current.fill
    val fraction = if (done.isFinite()) done.coerceIn(0f, 1f) else 0f
    val shown by animateFloatAsState(
        fraction, if (LocalReduceMotion.current) snap() else spring(.92f, 500f), label = "ring",
    )
    Box(
        Modifier.widthIn(max = 212.dp).fillMaxWidth().aspectRatio(1f).semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }.drawBehind {
            val line = minOf(14.dp.toPx(), size.minDimension / 8f)
            val at = Offset(line / 2, line / 2)
            val around = Size(size.width - line, size.height - line)
            drawArc(track, 0f, 360f, false, at, around, style = Stroke(line))
            if (shown > 0f) drawArc(
                Palette.Action, -90f, 360f * shown, false, at, around, style = Stroke(line, cap = StrokeCap.Round),
            )
        },
        Alignment.Center,
    ) { Column(horizontalAlignment = Alignment.CenterHorizontally, content = content) }
}

/** A friendly placeholder for a screen with no rows or a search with no matches. */
@Composable
fun EmptyState(sign: Signs, title: String, detail: String? = null, modifier: Modifier = Modifier) = Column(
    modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 56.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    IconTile(Tile(sign, Hue.Grey), 52.dp)
    Text(title, style = Type.headline, align = TextAlign.Center)
    detail?.let {
        Text(it, style = Type.subhead, color = LocalPalette.current.secondary, align = TextAlign.Center)
    }
}
