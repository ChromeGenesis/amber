package app.amethyst.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import app.amethyst.ui.theme.AmberPalette
import app.amethyst.ui.theme.LocalAmberColors

/**
 * The page ground behind the glass, after the recipe TrademumWeb uses: exactly two
 * washes, pinned behind the scrolling content so cards travel over the colour.
 *
 * - a warm amber wash bleeding off the top right;
 * - a cool wash anchored low left.
 *
 * Each wash holds a soft plateau, then finishes its falloff at about 56 percent of its
 * radius, well inside its box. Nothing reaches an edge, so no disc ever shows. The
 * cores run stronger than on the web, because Amber's glass is a translucent tint with
 * no backdrop blur to sample the glow: the colour must come through the tint itself.
 */
@Composable
fun AmberBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val dark = LocalAmberColors.current.dark
    val background = AmberPalette.Background
    val surface = AmberPalette.Surface
    val cool = AmberPalette.TrustCloud
    val warmAlpha = if (dark) 0.30f else 0.17f
    val coolAlpha = if (dark) 0.20f else 0.12f
    Box(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(surface, background))),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            fun wash(center: Offset, radius: Float, color: Color) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to color,
                            0.12f to color.copy(alpha = color.alpha * 0.92f),
                            0.28f to color.copy(alpha = color.alpha * 0.62f),
                            0.42f to color.copy(alpha = color.alpha * 0.26f),
                            0.56f to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            }
            // Warm primary wash, bleeding off the top right.
            wash(
                center = Offset(size.width * 1.02f, -size.height * 0.06f),
                radius = size.minDimension * 1.25f,
                color = AmberPalette.Flame.copy(alpha = warmAlpha),
            )
            // Cool wash, anchored low left.
            wash(
                center = Offset(-size.width * 0.18f, size.height * 1.04f),
                radius = size.minDimension * 1.1f,
                color = cool.copy(alpha = coolAlpha),
            )
        }
        content()
    }
}
