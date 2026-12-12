package app.amethyst.bubble

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View

/**
 * The learned-correction chip: a small glass pill floating above the bubble for five
 * seconds after a correction is promoted to an exact dictionary replacement. The bar
 * at its bottom drains over those five seconds; tapping anywhere on the pill cancels
 * the learning. It is the bubble-native form of the desktop countdown toast: a system
 * toast cannot carry a button, and the user who keeps notifications off never sees
 * the notification form at all.
 */
class LearnChipView(context: Context) : View(context) {

    /** What was learned, already worded ("AMBA → Amber"). */
    var text: String = ""

    /** When the chip leaves by itself (elapsed-realtime ms). */
    var deadline: Long = 0

    /** How long the chip stays, for the draining bar. */
    var durationMs: Long = DURATION_MS

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(24, 24, 28)
        alpha = 235
        style = Paint.Style.FILL
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 255, 176, 32)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * resources.displayMetrics.density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(242, 242, 242)
        textSize = 15f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 176, 32)
        style = Paint.Style.FILL
    }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 176, 32)
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 2f * resources.displayMetrics.density
        val pill = RectF(inset, inset, width - inset, height - inset)
        val radius = pill.height() / 2f
        canvas.drawRoundRect(pill, radius, radius, pillPaint)
        canvas.drawRoundRect(pill, radius, radius, rimPaint)

        val crossR = pill.height() * 0.26f
        val crossCx = pill.right - crossR - 12f * resources.displayMetrics.density
        val cy = pill.centerY()
        // The cancel cross: a ring with an X, the chip's one affordance.
        canvas.drawCircle(crossCx, cy, crossR, rimPaint)
        val xInset = crossR * 0.45f
        canvas.drawLine(crossCx - xInset, cy - xInset, crossCx + xInset, cy + xInset, crossPaint)
        canvas.drawLine(crossCx + xInset, cy - xInset, crossCx - xInset, cy + xInset, crossPaint)

        val avail = (crossCx - pill.left - crossR - 16f * resources.displayMetrics.density)
        var shown = text
        if (textPaint.measureText(shown) > avail) {
            while (shown.isNotEmpty() && textPaint.measureText("$shown…") > avail) {
                shown = shown.dropLast(1)
            }
            shown = "$shown…"
        }
        val textY = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(shown, pill.left + 16f * resources.displayMetrics.density, textY, textPaint)

        // The draining countdown along the pill's bottom edge.
        val remaining = (deadline - SystemClock.elapsedRealtime()).coerceIn(0, durationMs)
        val fraction = if (durationMs > 0) remaining.toFloat() / durationMs else 0f
        val barInset = 14f * resources.displayMetrics.density
        val barTop = pill.bottom - 7f * resources.displayMetrics.density
        val barBottom = pill.bottom - 4f * resources.displayMetrics.density
        if (fraction > 0f) {
            canvas.drawRoundRect(
                RectF(pill.left + barInset, barTop, pill.left + barInset + (pill.width() - barInset * 2) * fraction, barBottom),
                (barBottom - barTop) / 2f,
                (barBottom - barTop) / 2f,
                barPaint,
            )
        }
    }

    companion object {
        const val DURATION_MS = 5_000L
    }
}
