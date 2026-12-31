// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

/** What is behind the glass of a [Screen]: its scrolling content. */
val LocalBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * Glass over the page, for what floats: a button, a bar, a menu, an alert. Rows and cards are
 * never glass. [thick] is for glass that carries text of some length.
 */
@Composable
fun Modifier.glass(shape: RoundedCornerShape, thick: Boolean = false): Modifier =
    glass(shape, thick, LocalBackdrop.current ?: emptyBackdrop())

/**
 * [glass] that comes and goes with [layer]. It is drawn once, where it ends up,
 * and only that picture moves: blurring the page anew at every size takes a weak GPU 30 to 50 ms.
 */
@Composable
internal fun Modifier.popping(shape: RoundedCornerShape, layer: GraphicsLayerScope.() -> Unit): Modifier {
    val page = LocalBackdrop.current ?: return graphicsLayer(layer)
    val still = remember(page) { StillBackdrop(page) }
    return onPlaced { still.at = it.positionInRoot() }
        .graphicsLayer {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            layer()
        }
        .glass(shape, true, still)
}

/** The page as it is behind a place: glass that asks it does not follow its own layer's changes. */
private class StillBackdrop(val page: LayerBackdrop) : Backdrop {
    var at by mutableStateOf(Offset.Zero)

    override val isCoordinatesDependent get() = false

    override fun DrawScope.drawBackdrop(
        density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) = translate(-at.x, -at.y) { drawLayer(page.graphicsLayer) }
}

@Composable
private fun Modifier.glass(shape: RoundedCornerShape, thick: Boolean, backdrop: Backdrop): Modifier {
    val palette = LocalPalette.current
    val tier = LocalGlassTier.current
    if (tier == GlassTier.SOLID) {
        return shadow(12.dp, shape, ambientColor = Color(0x66000000), spotColor = Color(0x66000000))
            .background(palette.solidGlass, shape)
            .border(1.dp, palette.separator, shape)
            .clip(shape)
    }
    val surface = palette.glass.copy(alpha = if (thick) .84f else if (tier == GlassTier.LENS) .5f else .66f)
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            colorControls(saturation = 1.6f)
            blur((if (thick) 16.dp else 6.dp).toPx())
            if (tier == GlassTier.LENS) lens(12.dp.toPx(), 22.dp.toPx())
        },
        highlight = { if (palette.dark) Highlight.Default.copy(alpha = .6f) else Highlight.Default },
        shadow = { if (palette.dark) DarkShadow else LightShadow },
        onDrawSurface = { drawRect(surface) },
    )
}

private val LightShadow = Shadow(radius = 24.dp, color = Color(0x29141828))
private val DarkShadow = Shadow(radius = 24.dp, color = Color(0x80000000))
