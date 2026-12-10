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

/**
 * The page ground: a warm vertical falloff from the surface colour at the top to the
 * background below, with one soft amber glow pooled at the top - the hearth behind the
 * cards. The glow is quiet (a few percent) and never behind text that needs contrast.
 */
@Composable
fun AmberBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val background = AmberPalette.Background
    val surface = AmberPalette.Surface
    val glow = AmberPalette.Flame.copy(alpha = 0.10f)
    Box(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(surface, background))),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.minDimension * 1.1f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glow, Color.Transparent),
                    center = Offset(size.width * 0.5f, -size.height * 0.12f),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(size.width * 0.5f, -size.height * 0.12f),
            )
        }
        content()
    }
}
