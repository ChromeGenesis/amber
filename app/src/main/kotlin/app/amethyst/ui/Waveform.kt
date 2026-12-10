package app.amethyst.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.amethyst.ui.theme.AmberPalette
import kotlin.math.max

/**
 * A recording's shape, played bars first. Tapping or dragging seeks: [onSeek] gets the
 * position as a 0..1 fraction. The bars are [peaks] from [app.amethyst.core.audio.WaveformPeaks];
 * an empty list still gives a line to aim at.
 */
@Composable
fun Waveform(
    peaks: List<Float>,
    progress: Float,
    onSeek: (Float) -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    played: Color = AmberPalette.Primary,
    rest: Color = AmberPalette.Muted,
) {
    val shown = progress.coerceIn(0f, 1f)
    val seek = { x: Float, width: Float -> onSeek((x / width).coerceIn(0f, 1f)) }
    Canvas(
        modifier
            .semantics { this.contentDescription = contentDescription }
            .pointerInput(peaks) {
                detectTapGestures { offset -> seek(offset.x, size.width.toFloat()) }
            }
            .pointerInput(peaks) {
                detectDragGestures(
                    onDragStart = { offset -> seek(offset.x, size.width.toFloat()) },
                    onDrag = { change, _ -> seek(change.position.x, size.width.toFloat()) },
                )
            },
    ) {
        val center = size.height / 2
        if (peaks.isEmpty()) {
            drawRoundRect(
                rest.copy(alpha = 0.3f),
                topLeft = Offset(0f, center - 1.5.dp.toPx()),
                size = Size(size.width, 3.dp.toPx()),
                cornerRadius = CornerRadius(1.5.dp.toPx()),
            )
        } else {
            val slot = size.width / peaks.size
            val barWidth = max(1.dp.toPx(), slot * 0.62f)
            val maxHeight = (size.height - 4.dp.toPx()).coerceAtLeast(2.dp.toPx())
            peaks.forEachIndexed { index, peak ->
                val height = (peak.coerceIn(0f, 1f) * maxHeight).coerceAtLeast(2.dp.toPx())
                val left = index * slot + (slot - barWidth) / 2
                val color = if ((index + 1f) / peaks.size <= shown) played else rest.copy(alpha = 0.4f)
                drawRoundRect(
                    color,
                    topLeft = Offset(left, center - height / 2),
                    size = Size(barWidth, height),
                    cornerRadius = CornerRadius(barWidth / 2),
                )
            }
        }
        if (shown > 0f) {
            val x = shown * size.width
            drawLine(played, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.5.dp.toPx())
        }
    }
}
