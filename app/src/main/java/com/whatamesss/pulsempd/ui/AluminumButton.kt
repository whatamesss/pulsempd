package com.whatamesss.pulsempd.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.whatamesss.pulsempd.R

/** Material button with the drawn brushed-aluminum pill background. */
class AluminumButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialButtonStyle,
) : MaterialButton(context, attrs, defStyleAttr) {
    init {
        defaultFocusHighlightEnabled = false
        val cornerRadius = 48f * resources.displayMetrics.density
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            this.cornerRadius = cornerRadius
            setColor(Color.WHITE)
        }
        val rippleColor = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.btn_ripple)
        )
        background = RippleDrawable(
            rippleColor,
            BrushedAluminumDrawable(context),
            mask,
        )
    }
}
