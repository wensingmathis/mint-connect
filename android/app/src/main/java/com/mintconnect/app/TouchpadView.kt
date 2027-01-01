package com.mintconnect.app

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/** Minimal relative touchpad; events are sent, never injected into Android. */
class TouchpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    var onMovement: (Float, Float) -> Unit = { _, _ -> }
    var onTap: () -> Unit = {}
    var onRightClick: () -> Unit = {}

    private var lastX = 0f
    private var lastY = 0f
    private var downAt = 0L
    private var moved = false

    init {
        isClickable = true
        isFocusable = true
        minimumHeight = Ui.dp(context, 190)
        setBackgroundColor(Color.rgb(224, 231, 241))
        contentDescription = "Pavé tactile distant"
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                downAt = System.currentTimeMillis()
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > 1f) {
                    moved = true
                    onMovement(dx, dy)
                    lastX = event.x
                    lastY = event.y
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    if (System.currentTimeMillis() - downAt > 650L) onRightClick() else onTap()
                }
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
