package com.whatamesss.pulsempd.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import com.whatamesss.pulsempd.R

/**
 * A compact row that distributes its children evenly across the full width,
 * or wraps overflowing children onto centered lines on narrow screens.
 */
class WrappingRowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr) {

    private val horizontalGap =
        resources.getDimensionPixelSize(R.dimen.remote_row_horizontal_gap)
    private val verticalGap =
        resources.getDimensionPixelSize(R.dimen.remote_row_vertical_gap)
    private var rows: List<List<View>> = emptyList()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val availableWidth = if (widthMode == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        }
        val children = (0 until childCount)
            .map { getChildAt(it) }
            .filter { it.visibility != GONE }
        children.forEach { measureChild(it, widthMeasureSpec, heightMeasureSpec) }
        rows = buildRows(children, availableWidth)

        val contentWidth = rows.maxOfOrNull(::rowWidth) ?: 0
        val contentHeight = rows.sumOf(::rowHeight) +
            verticalGap * (rows.size - 1).coerceAtLeast(0)
        val measuredWidth = if (widthMode == MeasureSpec.UNSPECIFIED) {
            contentWidth + paddingLeft + paddingRight
        } else {
            widthSize
        }
        setMeasuredDimension(
            resolveSize(measuredWidth, widthMeasureSpec),
            resolveSize(contentHeight + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var y = paddingTop
        rows.forEach { row ->
            val rowWidth = rowWidth(row)
            val rowHeight = rowHeight(row)
            val singleLine = rows.size == 1
            val gap = if (singleLine) {
                val free = (width - paddingLeft - paddingRight - rowWidth).coerceAtLeast(0)
                free / (row.size + 1)
            } else {
                horizontalGap
            }
            var x = if (singleLine) {
                paddingLeft + gap
            } else {
                paddingLeft +
                    ((width - paddingLeft - paddingRight - rowWidth).coerceAtLeast(0) / 2)
            }
            row.forEach { child ->
                val childTop = y + (rowHeight - child.measuredHeight) / 2
                child.layout(
                    x,
                    childTop,
                    x + child.measuredWidth,
                    childTop + child.measuredHeight,
                )
                x += child.measuredWidth + gap
            }
            y += rowHeight + verticalGap
        }
    }

    private fun buildRows(children: List<View>, availableWidth: Int): List<List<View>> {
        val result = mutableListOf<List<View>>()
        var current = mutableListOf<View>()
        var currentWidth = 0
        children.forEach { child ->
            val needed = if (current.isEmpty()) {
                child.measuredWidth
            } else {
                currentWidth + horizontalGap + child.measuredWidth
            }
            if (current.isNotEmpty() && needed > availableWidth) {
                result += current
                current = mutableListOf()
                currentWidth = 0
            }
            current += child
            currentWidth = if (current.size == 1) {
                child.measuredWidth
            } else {
                currentWidth + horizontalGap + child.measuredWidth
            }
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    private fun rowWidth(row: List<View>): Int =
        row.sumOf { it.measuredWidth } + horizontalGap * (row.size - 1)

    private fun rowHeight(row: List<View>): Int =
        row.maxOfOrNull { it.measuredHeight } ?: 0

    override fun generateDefaultLayoutParams(): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams =
        LayoutParams(context, attrs)

    override fun generateLayoutParams(params: LayoutParams?): LayoutParams =
        LayoutParams(requireNotNull(params))
}
