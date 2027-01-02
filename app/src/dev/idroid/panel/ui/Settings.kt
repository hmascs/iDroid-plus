// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** One setting. The page that shows it says what it is; this package says what it looks like. */
sealed interface Item {
    /** What it is called, and what the search on the settings' first page finds it by. */
    val title: String
    val icon: Tile? get() = null
    /** Other names for it, for the search alone. */
    val keywords: String get() = ""
}

/** A row's icon: a sign, white on a tile of its own colour ([Hue]). */
class Tile(val sign: Signs, val color: Color)

/** On or off. A switch that is not [enabled] is shown greyed out and cannot be changed. */
class SwitchItem(
    override val title: String, val on: Boolean, override val keywords: String = "",
    val enabled: Boolean = true, val onChange: (Boolean) -> Unit,
) : Item

/**
 * One of [options], from a menu that asks for them as it opens, with a [note] on all of them above.
 * One not [enabled] shows its [value] alone. [again]: to choose the one in effect does something too.
 */
class ChoiceItem(
    override val title: String,
    val value: String,
    val options: () -> List<Option>,
    val selected: Int,
    val note: String? = null,
    val enabled: Boolean = true,
    val again: Boolean = false,
    override val icon: Tile? = null,
    override val keywords: String = "",
    val onPick: (Int) -> Unit,
) : Item

/** What stands at the end of a row that is no setting: what became of a check, or where the row leads. */
enum class Mark { OK, WARNING, FAILED, BUSY, NEXT }

/** What can be read, and, where it has an [onClick], tapped. [action]: its title is what is done, not what it is of. */
class RowItem(
    override val title: String,
    val detail: CharSequence? = null,
    override val icon: Tile? = null,
    val mark: Mark? = null,
    val action: Boolean = false,
    val danger: Boolean = false,
    /** Whether it is the one chosen of its section, which a tick shows, or null where nothing is chosen. */
    val selected: Boolean? = null,
    val enabled: Boolean = true,
    /** How it is set now, at the end of the row; a [detail] is what there is to say of it. */
    val value: String? = null,
    override val keywords: String = "",
    val onClick: (() -> Unit)? = null,
) : Item

/** A sentence or two of what is to know, with an [icon] of what it is about or the [mark] of a warning. */
class NoteItem(val text: CharSequence, override val icon: Tile? = null, val mark: Mark? = null) : Item {
    override val title = text.toString()
}

/** What is neither: drawn by the page. [texts]: what can be read in it, for the search. */
class CustomItem(
    override val title: String, override val keywords: String = "", val texts: List<String> = emptyList(),
    val standalone: Boolean = false,
    val content: @Composable () -> Unit,
) : Item

/**
 * Rows that belong together. The rows have a title and a value only: what does not go without
 * saying is the [footer], in a sentence or two, and a row that needs one of its own is a section.
 */
class Section(val items: List<Item>, val header: String? = null, val footer: String? = null)

/** Brings a row that was searched for into view and tints it twice. */
@Composable
internal fun Pointed(wanted: Boolean, row: @Composable () -> Unit) {
    if (!wanted) return row()
    val reduce = LocalReduceMotion.current
    val request = remember { BringIntoViewRequester() }
    val tint = remember { Animatable(0f) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val margin = with(LocalDensity.current) { 180.dp.toPx() }
    LaunchedEffect(reduce) {
        delay(250)
        // Clear of the header and of a bar at the bottom.
        request.bringIntoView(Rect(0f, -margin, size.width.toFloat(), size.height + margin))
        if (!reduce) repeat(2) {
            tint.animateTo(1f, tween(320))
            tint.animateTo(0f, tween(480))
        }
    }
    Box(
        Modifier.bringIntoViewRequester(request).onSizeChanged { size = it }.drawWithContent {
            drawContent()
            if (tint.value > 0) drawRect(Palette.Action, alpha = .22f * tint.value)
        },
    ) { row() }
}

/** A title with its [value] and [sign] at the end, or below it where the two need more than the row has. */
@Composable
internal fun Named(title: String, ink: Color, value: String, modifier: Modifier, sign: @Composable () -> Unit) = FlowRow(
    modifier,
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    itemVerticalAlignment = Alignment.CenterVertically,
) {
    Text(title, Modifier.padding(end = 12.dp), color = ink)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(value, Modifier.weight(1f, fill = false), color = LocalPalette.current.secondary)
        sign()
    }
}

/** [tile] at the size of a row's, or larger where a page begins with it. */
@Composable
fun IconTile(tile: Tile, size: Dp = 30.dp) = Box(
    Modifier.size(size).background(tile.color, RoundedCornerShape(size * .27f)), Alignment.Center,
) { Sign(tile.sign, size * .64f, Color.White) }

@Composable
internal fun MarkSign(mark: Mark) {
    val palette = LocalPalette.current
    when (mark) {
        Mark.OK -> Sign(Signs.Check, 21.dp, palette.ok)
        Mark.WARNING -> Sign(Signs.Warning, 21.dp, palette.warn)
        Mark.FAILED -> Sign(Signs.Warning, 21.dp, palette.danger)
        Mark.BUSY -> Spinner(21.dp, palette.secondary)
        Mark.NEXT -> Sign(Signs.Next, 15.dp, palette.secondary)
    }
}
