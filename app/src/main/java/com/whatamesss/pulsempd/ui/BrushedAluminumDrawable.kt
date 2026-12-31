package com.whatamesss.pulsempd.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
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
 * clipped to the face, a bright center highlight that darkens while pressed,
 * bevel edge, and a persistent bright ring while remote focus is on the button.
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
        isFilterBitmap = true
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val centerHighlightColor = ContextCompat.getColor(context, R.color.btn_center_highlight)
    private val centerShadowColor = ContextCompat.getColor(context, R.color.btn_center_shadow)

    private var enabled = true
    private var focusedState = false
    private var pressedState = false

    private var grainHeight = -1
    private var grainBitmap: Bitmap? = null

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
        val faceHeight = max(1, face.height().roundToInt())
        ensureGrain(faceHeight)

        facePath.reset()
        facePath.addRoundRect(face, face.height() / 2f, face.height() / 2f, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(facePath)
        grainBitmap?.let { canvas.drawBitmap(it, null, face, grainPaint) }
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

        val centerColor = if (enabled && !pressedState) centerHighlightColor else centerShadowColor
        val centerRadius = face.height() / 2f
        centerPaint.shader = RadialGradient(
            0f,
            0f,
            centerRadius,
            centerColor,
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.save()
        canvas.clipPath(facePath)
        canvas.translate(face.centerX(), face.centerY())
        canvas.scale(face.width() / face.height(), 1f)
        canvas.drawCircle(0f, 0f, centerRadius, centerPaint)
        canvas.restore()
    }

    private fun ensureGrain(height: Int) {
        if (height == grainHeight && grainBitmap != null) return
        grainHeight = height
        val random = Random(GRAIN_SEED)
        val raw = IntArray(height)
        for (y in 0 until height) {
            val bucket = random.nextInt(100)
            val index = when {
                bucket < 34 -> 0 // light hairline
                bucket < 68 -> 1 // dark hairline
                bucket < 86 -> 2 // stronger light streak
                else -> 3 // stronger dark streak
            }
            raw[y] = GRAIN_COLORS[index]
        }
        val blurred = blurGrainRows(raw)
        grainBitmap = Bitmap.createBitmap(1, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            for (y in 0 until height) {
                bitmap.setPixel(0, y, blurred[y])
            }
        }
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
            Color.argb(28, 255, 255, 255),
            Color.argb(38, 0, 0, 0),
            Color.argb(60, 255, 255, 255),
            Color.argb(94, 0, 0, 0),
        )
    }
}

private val GRAIN_BLUR_WEIGHTS = intArrayOf(
    1, 2, 4, 8, 14, 22, 33, 47, 62, 77, 90, 99, 106,
    99, 90, 77, 62, 47, 33, 22, 14, 8, 4, 2, 1,
)

/** Soften the one-pixel grain lines with a small vertical blur. */
private fun blurGrainRows(source: IntArray): IntArray {
    val blurred = IntArray(source.size)
    val half = GRAIN_BLUR_WEIGHTS.size / 2
    for (y in source.indices) {
        var alphaSum = 0
        var redSum = 0
        var greenSum = 0
        var blueSum = 0
        for (tap in GRAIN_BLUR_WEIGHTS.indices) {
            val sy = (y + tap - half).coerceIn(0, source.size - 1)
            val color = source[sy]
            val weight = GRAIN_BLUR_WEIGHTS[tap]
            val alpha = Color.alpha(color)
            alphaSum += weight * alpha
            redSum += weight * alpha * Color.red(color)
            greenSum += weight * alpha * Color.green(color)
            blueSum += weight * alpha * Color.blue(color)
        }
        if (alphaSum == 0) continue
        val alpha = (alphaSum.toFloat() / GRAIN_BLUR_WEIGHTS.sum() + 0.5f)
            .roundToInt().coerceIn(0, 255)
        val red = (redSum.toFloat() / alphaSum + 0.5f).roundToInt().coerceIn(0, 255)
        val green = (greenSum.toFloat() / alphaSum + 0.5f).roundToInt().coerceIn(0, 255)
        val blue = (blueSum.toFloat() / alphaSum + 0.5f).roundToInt().coerceIn(0, 255)
        blurred[y] = Color.argb(alpha, red, green, blue)
    }
    return blurred
}
