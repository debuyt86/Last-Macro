package com.example.macrohud.multitouch

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView

class HoldDragTriggerView(
    private val context: Context,
    private val helper: MultiTouchWindowHelper,
    private val configStore: HudConfigStore,
    private val onPressStart: () -> Unit,
    private val onReleaseTrigger: () -> Unit
) {
    private var buttonView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun attach() {
        if (buttonView != null) return

        val sizePx = helper.dp(64)
        val (screenW, screenH) = helper.getScreenBounds()

        val button = TextView(context).apply {
            text = "HOLD\nDRAG"
            gravity = Gravity.CENTER
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }

        val params = helper.createMultiTouchParams(
            width = sizePx,
            height = sizePx,
            touchable = true
        ).apply {
            x = configStore.holdButtonX.coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
            y = configStore.holdButtonY.coerceIn(0, (screenH - sizePx).coerceAtLeast(0))
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var activePointerId = MotionEvent.INVALID_POINTER_ID

        button.setOnTouchListener { v, event ->
            if (event.deviceId <= 0) return@setOnTouchListener false

            val locked = configStore.isMasterLocked

            if (!locked) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        activePointerId = event.getPointerId(0)
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val (maxW, maxH) = helper.getScreenBounds()
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        params.x = (initialX + dx).coerceIn(0, (maxW - v.width).coerceAtLeast(0))
                        params.y = (initialY + dy).coerceIn(0, (maxH - v.height).coerceAtLeast(0))
                        helper.windowManager.updateViewLayout(v, params)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        configStore.holdButtonX = params.x
                        configStore.holdButtonY = params.y
                        true
                    }
                    else -> false
                }
            } else {
                // Fallback mode (only used if passive getevent monitor is unavailable)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        activePointerId = event.getPointerId(0)
                        setExternalPressedState(true)
                        onPressStart()
                        true
                    }
                    MotionEvent.ACTION_MOVE -> true
                    MotionEvent.ACTION_POINTER_UP -> {
                        val pointerIndex = event.actionIndex
                        if (event.getPointerId(pointerIndex) == activePointerId) {
                            activePointerId = MotionEvent.INVALID_POINTER_ID
                            setExternalPressedState(false)
                            onReleaseTrigger()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                            activePointerId = MotionEvent.INVALID_POINTER_ID
                            setExternalPressedState(false)
                            onReleaseTrigger()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        buttonView = button
        layoutParams = params
        updateVisuals(isPressed = false)
        helper.windowManager.addView(button, params)
    }

    /**
     * Passive monitor active hone par HOLD DRAG ko FLAG_NOT_TOUCHABLE bana deta hai
     * taaki left-hand joystick par kabhi koi interference ya cancel na ho.
     */
    fun setPassThroughMode(passThrough: Boolean) {
        val v = buttonView ?: return
        val p = layoutParams ?: return
        p.flags = if (passThrough) {
            p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (v.isAttachedToWindow) {
            try {
                helper.windowManager.updateViewLayout(v, p)
            } catch (_: Throwable) {
            }
        }
    }

    fun getScreenCenterAndRadius(): Triple<Float, Float, Float> {
        val v = buttonView
        val p = layoutParams
        val defaultSize = helper.dp(64).toFloat()
        if (v != null && v.isAttachedToWindow && v.width > 0) {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            val radius = v.width / 2f
            return Triple(loc[0] + radius, loc[1] + v.height / 2f, radius)
        }
        val radius = defaultSize / 2f
        return Triple((p?.x ?: 650) + radius, (p?.y ?: 420) + radius, radius)
    }

    fun setExternalPressedState(pressed: Boolean) {
        val v = buttonView ?: return
        animatePress(v, pressed)
        updateVisuals(isPressed = pressed)
    }

    fun updateVisuals(isPressed: Boolean) {
        val locked = configStore.isMasterLocked
        buttonView?.apply {
            alpha = if (isPressed) 1.0f else 0.85f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    when {
                        isPressed -> Color.parseColor("#F59E0B")
                        locked -> Color.parseColor("#DC2626")
                        else -> Color.parseColor("#2563EB")
                    }
                )
                setStroke(
                    helper.dp(if (isPressed) 3 else 2),
                    when {
                        isPressed -> Color.parseColor("#FEF08A")
                        locked -> Color.parseColor("#FCA5A5")
                        else -> Color.parseColor("#93C5FD")
                    }
                )
            }
        }
    }

    private fun animatePress(view: View, pressed: Boolean) {
        val targetScale = if (pressed) 0.88f else 1.0f
        view.animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .setDuration(if (pressed) 70L else 130L)
            .setInterpolator(if (pressed) DecelerateInterpolator() else OvershootInterpolator(1.8f))
            .start()
    }

    fun clampToBounds() {
        val v = buttonView ?: return
        val p = layoutParams ?: return
        val (screenW, screenH) = helper.getScreenBounds()
        val w = if (v.width > 0) v.width else helper.dp(64)
        val h = if (v.height > 0) v.height else helper.dp(64)

        p.x = p.x.coerceIn(0, (screenW - w).coerceAtLeast(0))
        p.y = p.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
        configStore.holdButtonX = p.x
        configStore.holdButtonY = p.y
        try {
            helper.windowManager.updateViewLayout(v, p)
        } catch (_: Throwable) {
        }
    }

    fun detach() {
        buttonView?.let {
            try {
                helper.windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        buttonView = null
        layoutParams = null
    }
}
