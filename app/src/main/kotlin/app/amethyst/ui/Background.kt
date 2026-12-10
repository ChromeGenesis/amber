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
    // Small corner pools, not page washes: a warm white light at the top right,
    // a blue one low at the left, as in the Trademum app. Light theme keeps amber.
    val warm = if (dark) Color(0xFFFFD9A0) else Color(0xFFFFC978)
    val cool = if (dark) Color(0xFF5B8DEF) else Color(0xFF8FB4E8)
    val warmAlpha = if (dark) 0.16f else 0.24f
    val coolAlpha = if (dark) 0.14f else 0.22f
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
            // Warm light pool, bleeding off the top right corner.
            wash(
                center = Offset(size.width * 1.08f, -size.height * 0.10f),
                radius = size.minDimension * 0.85f,
                color = warm.copy(alpha = warmAlpha),
            )
            // Blue pool, anchored low left.
            wash(
                center = Offset(-size.width * 0.22f, size.height * 1.08f),
                radius = size.minDimension * 0.75f,
                color = cool.copy(alpha = coolAlpha),
            )
        }
        content()
    }
}
