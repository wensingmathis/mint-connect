package com.mintconnect.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object Ui {
    val background = Color.rgb(245, 247, 251)
    val primary = Color.rgb(49, 92, 155)
    val text = Color.rgb(32, 38, 48)
    val secondary = Color.rgb(92, 103, 120)

    fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    fun text(
        context: Context,
        value: CharSequence,
        size: Float = 16f,
        color: Int = text,
        bold: Boolean = false,
    ): TextView = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(context, 4), dp(context, 5), dp(context, 4), dp(context, 5))
    }

    fun button(context: Context, value: CharSequence, action: (() -> Unit)? = null): Button = Button(context).apply {
        text = value
        if (action != null) setOnClickListener { action() }
        minHeight = dp(context, 48)
    }

    fun column(context: Context, padding: Int = 16): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(context, padding), dp(context, padding), dp(context, padding), dp(context, padding))
        setBackgroundColor(Ui.background)
    }

    fun row(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun scroll(context: Context, child: View): ScrollView = ScrollView(context).apply {
        addView(child, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setBackgroundColor(Ui.background)
    }
}
