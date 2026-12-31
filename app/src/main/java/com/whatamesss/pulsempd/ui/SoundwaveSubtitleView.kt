package com.whatamesss.pulsempd.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView
import com.whatamesss.pulsempd.R

/**
 * Subtitle that draws sound-wave arcs on both sides of its text. The arcs grow
 * taller and bulge farther outward, matching the waves in the launcher icon.
 */
class SoundwaveSubtitleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.2f * resources.displayMetrics.density
    }
    private val waveColors = intArrayOf(
        context.getColor(R.color.wave_inner),
        context.getColor(R.color.wave_middle),
        context.getColor(R.color.wave_outer),
    )
    private val wavePath = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val textLayout = layout ?: return
        if (textLayout.lineCount == 0) return

        val density = resources.displayMetrics.density
        val lineLeft = textLayout.getLineLeft(0) + totalPaddingLeft
        val lineRight = textLayout.getLineRight(0) + totalPaddingLeft
        val baseline = textLayout.getLineBaseline(0) + extendedPaddingTop
        val centerY = baseline + (paint.ascent() + paint.descent()) / 2f
        val textHeight = paint.descent() - paint.ascent()

        for (index in 0 until WAVE_COUNT) {
            wavePaint.color = waveColors[index]
            val offset = (4f + index * 3.5f) * density
            val bulge = (1.6f + index * 0.6f) * density
            // Stay within the text line height so the waves never make the
            // subtitle row look taller than the text itself. Keep the outer
            // pair at full size and shrink the inner waves proportionally.
            val scale = 0.58f + index * 0.21f
            val halfHeight = textHeight * 0.42f * scale
            drawWave(canvas, lineLeft - offset, centerY, halfHeight, -bulge)
            drawWave(canvas, lineRight + offset, centerY, halfHeight, bulge)
        }
    }

    private fun drawWave(
        canvas: Canvas,
        edgeX: Float,
        centerY: Float,
        halfHeight: Float,
        bulge: Float,
    ) {
        wavePath.reset()
        wavePath.moveTo(edgeX, centerY - halfHeight)
        wavePath.quadTo(edgeX + bulge * 2f, centerY, edgeX, centerY + halfHeight)
        canvas.drawPath(wavePath, wavePaint)
    }

    companion object {
        private const val WAVE_COUNT = 3
    }
}
