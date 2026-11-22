package de.arztkosten.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

object Brand {
    val navy = Color.rgb(17, 31, 55)
    val navySoft = Color.rgb(37, 54, 81)
    val teal = Color.rgb(16, 164, 160)
    val tealLight = Color.rgb(226, 249, 246)
    val orange = Color.rgb(194, 111, 53)
    val orangeLight = Color.rgb(255, 243, 228)
    val background = Color.rgb(246, 248, 251)
    val white = Color.WHITE
    val ink = Color.rgb(29, 42, 64)
    val muted = Color.rgb(103, 120, 141)
    val border = Color.rgb(225, 233, 241)
    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    fun shape(color: Int, radius: Float = 18f, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
            if (stroke != null) setStroke(1, stroke)
        }
    fun text(context: Context, value: String, size: Float = 15f, color: Int = ink, weight: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (weight) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = true
            gravity = Gravity.CENTER_VERTICAL
        }
    fun card(context: Context, color: Int = white): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(color, dp(context, 18).toFloat(), if (color == white) border else null)
            setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18))
        }
    fun gap(context: Context, size: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(context, size))
    }
    fun button(context: Context, label: String, primary: Boolean = true, onClick: () -> Unit): TextView =
        text(context, label, 15f, if (primary) white else navy, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(context, 52)
            background = RippleDrawable(
                ColorStateList.valueOf(if (primary) 0x44FFFFFF else 0x220A4058),
                shape(if (primary) navy else tealLight, dp(context, 14).toFloat()),
                null
            )
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }
}
