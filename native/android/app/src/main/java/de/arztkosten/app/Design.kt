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
    var darkMode = false
    val navy get() = if (darkMode) Color.rgb(220, 235, 248) else Color.rgb(17, 31, 55)
    val hero = Color.rgb(17, 31, 55)
    val navySoft get() = if (darkMode) Color.rgb(174, 200, 220) else Color.rgb(37, 54, 81)
    val teal get() = if (darkMode) Color.rgb(50, 216, 206) else Color.rgb(16, 164, 160)
    val tealLight get() = if (darkMode) Color.rgb(27, 74, 79) else Color.rgb(226, 249, 246)
    val orange get() = if (darkMode) Color.rgb(255, 175, 106) else Color.rgb(194, 111, 53)
    val orangeLight get() = if (darkMode) Color.rgb(72, 52, 39) else Color.rgb(255, 243, 228)
    val background get() = if (darkMode) Color.rgb(13, 24, 35) else Color.rgb(246, 248, 251)
    val white = Color.WHITE
    val surface get() = if (darkMode) Color.rgb(24, 39, 53) else Color.WHITE
    val ink get() = if (darkMode) Color.rgb(224, 237, 249) else Color.rgb(29, 42, 64)
    val muted get() = if (darkMode) Color.rgb(165, 185, 201) else Color.rgb(103, 120, 141)
    val inputBackground get() = if (darkMode) Color.rgb(10, 30, 44) else Color.WHITE
    val inputText get() = if (darkMode) Color.rgb(249, 252, 255) else Color.rgb(17, 31, 55)
    val inputHint get() = if (darkMode) Color.rgb(180, 203, 220) else Color.rgb(88, 109, 128)
    val inputBorder get() = if (darkMode) Color.rgb(82, 134, 145) else Color.rgb(165, 185, 201)
    val border get() = if (darkMode) Color.rgb(53, 71, 86) else Color.rgb(225, 233, 241)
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
    fun card(context: Context, color: Int = surface): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(color, dp(context, 18).toFloat(), if (color == surface) border else null)
            setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18))
        }
    fun gap(context: Context, size: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(context, size))
    }
    fun button(context: Context, label: String, primary: Boolean = true, onClick: () -> Unit): TextView =
        text(context, label, 15f, if (primary) white else ink, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(context, 52)
            background = RippleDrawable(
                ColorStateList.valueOf(if (primary) 0x44FFFFFF else 0x220A4058),
                shape(if (primary) hero else tealLight, dp(context, 14).toFloat()),
                null
            )
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }
}
