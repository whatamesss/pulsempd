package com.whatamesss.pulsempd.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Brush-aluminum pill: vertical metal gradient, horizontal hairline grain
 * clipped to the face, bevel edge, and a persistent bright ring while remote
 * focus is on the button.
 */
class BrushedAluminumDrawable(context: Context) : Drawable() {
    private val density = context.resources.displayMetrics.density

    private val idle = Palette(
        top = ContextCompat.getColor(context, R.color.btn_face_top),
        bottom = ContextCompat.getColor(context, R.color.btn_face_bottom),
        edge = ContextCompat.getColor(context, R.color.btn_edge),
        highlight = ContextCompat.getColor(context, R.color.btn_highlight),
    )
    private val focused = Palette(
        top = ContextCompat.getColor(context, R.color.btn_face_top_focused),
        bottom = ContextCompat.getColor(context, R.color.btn_face_bottom_focused),
        edge = ContextCompat.getColor(context, R.color.btn_edge_focused),
        highlight = ContextCompat.getColor(context, R.color.btn_highlight_focused),
    )
    private val pressed = Palette(
        top = ContextCompat.getColor(context, R.color.btn_face_top_pressed),
        bottom = ContextCompat.getColor(context, R.color.btn_face_bottom_pressed),
        edge = ContextCompat.getColor(context, R.color.btn_edge_pressed),
        highlight = ContextCompat.getColor(context, R.color.btn_highlight),
    )
    private val disabled = Palette(
        top = ContextCompat.getColor(context, R.color.btn_face_top_disabled),
        bottom = ContextCompat.getColor(context, R.color.btn_face_bottom_disabled),
        edge = ContextCompat.getColor(context, R.color.btn_edge_disabled),
        highlight = ContextCompat.getColor(context, R.color.btn_highlight),
    )

    private val boundsRect = RectF()
    private val faceRect = RectF()
    private val clipPath = Path()
    private val facePath = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grainPaint = Paint().apply {
        style = Paint.Style.STROKE
        isAntiAlias = false
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var enabled = true
    private var focusedState = false
    private var pressedState = false

    private var grainWidth = -1
    private var grainHeight = -1
    private var grainBuckets = Array(GRAIN_COLORS.size) { FloatArray(0) }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val newEnabled = state.contains(android.R.attr.state_enabled)
        val newFocused = state.contains(android.R.attr.state_focused)
        val newPressed = state.contains(android.R.attr.state_pressed)
        val changed = newEnabled != enabled || newFocused != focusedState || newPressed != pressedState
        if (changed) {
            enabled = newEnabled
            focusedState = newFocused
            pressedState = newPressed
            invalidateSelf()
        }
        return changed
    }

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.width() <= 0 || bounds.height() <= 0) return
        boundsRect.set(bounds)
        val radius = bounds.height() / 2f
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, radius, radius, Path.Direction.CW)

        val palette = resolvePalette()
        val ring = if (palette === focused) FOCUS_RING_DP * density else 0f
        val bottomInset = when {
            palette === focused -> FOCUS_RING_DP * density
            palette === disabled -> 1f * density
            else -> 2f * density
        }

        canvas.save()
        canvas.clipPath(clipPath)
        edgePaint.color = palette.edge
        canvas.drawRect(boundsRect, edgePaint)

        faceRect.set(
            bounds.left + ring,
            bounds.top + ring,
            bounds.right - ring,
            bounds.bottom - bottomInset,
        )
        val faceRadius = faceRect.height() / 2f
        fillPaint.shader = LinearGradient(
            0f,
            faceRect.top,
            0f,
            faceRect.bottom,
            palette.top,
            palette.bottom,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(faceRect, faceRadius, faceRadius, fillPaint)
        drawGrainAndHighlight(canvas, faceRect, palette)
        canvas.restore()
    }

    private fun drawGrainAndHighlight(canvas: Canvas, face: RectF, palette: Palette) {
        val faceWidth = max(1, face.width().roundToInt())
        val faceHeight = max(1, face.height().roundToInt())
        ensureGrain(faceWidth, faceHeight)

        facePath.reset()
        facePath.addRoundRect(face, face.height() / 2f, face.height() / 2f, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(facePath)
        canvas.translate(face.left, face.top)
        grainPaint.strokeWidth = 1f
        grainBuckets.forEachIndexed { index, segments ->
            if (segments.isNotEmpty()) {
                grainPaint.color = GRAIN_COLORS[index]
                canvas.drawLines(segments, grainPaint)
            }
        }
        canvas.restore()

        highlightPaint.shader = LinearGradient(
            0f,
            face.top,
            0f,
            face.top + face.height() * 0.55f,
            palette.highlight,
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.save()
        canvas.clipPath(facePath)
        canvas.drawRect(face, highlightPaint)
        canvas.restore()
    }

    private fun ensureGrain(width: Int, height: Int) {
        if (width == grainWidth && height == grainHeight) return
        grainWidth = width
        grainHeight = height
        val lists = Array(GRAIN_COLORS.size) { ArrayList<Float>() }
        val random = Random(GRAIN_SEED)
        val right = width.toFloat()
        for (y in 0 until height) {
            val bucket = random.nextInt(100)
            val index = when {
                bucket < 34 -> 0 // light hairline
                bucket < 68 -> 1 // dark hairline
                bucket < 86 -> 2 // stronger light streak
                else -> 3 // stronger dark streak
            }
            val lineY = y + 0.5f
            lists[index].add(0f)
            lists[index].add(lineY)
            lists[index].add(right)
            lists[index].add(lineY)
        }
        grainBuckets = Array(lists.size) { lists[it].toFloatArray() }
    }

    private fun resolvePalette(): Palette = when {
        !enabled -> disabled
        pressedState -> pressed
        focusedState -> focused
        else -> idle
    }

    override fun getOutline(outline: Outline) {
        val bounds = bounds
        if (bounds.isEmpty) {
            outline.setEmpty()
        } else {
            outline.setRoundRect(bounds, bounds.height() / 2f)
        }
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private data class Palette(
        val top: Int,
        val bottom: Int,
        val edge: Int,
        val highlight: Int,
    )

    private companion object {
        const val GRAIN_SEED = 0x5A17C0DE
        const val FOCUS_RING_DP = 2f
        val GRAIN_COLORS = intArrayOf(
            Color.argb(16, 255, 255, 255),
            Color.argb(14, 0, 0, 0),
            Color.argb(34, 255, 255, 255),
            Color.argb(30, 0, 0, 0),
        )
    }
}
