package com.example.macrohud.multitouch

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator

class MultiTouchWindowHelper(
    private val context: Context,
    val windowManager: WindowManager
) {
    private val activeRippleViews = mutableSetOf<View>()

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    fun overlayLayoutType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    fun createMultiTouchParams(
        width: Int,
        height: Int,
        touchable: Boolean
    ): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }

        return WindowManager.LayoutParams(
            width,
            height,
            overlayLayoutType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    fun getScreenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    fun spawnTouchRipple(screenX: Float, screenY: Float, colorInt: Int) {
        val sizePx = dp(48)
        val ripple = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(3), colorInt)
            }
            scaleX = 0.3f
            scaleY = 0.3f
            alpha = 1.0f
        }

        val params = createMultiTouchParams(sizePx, sizePx, touchable = false).apply {
            x = (screenX - sizePx / 2f).toInt()
            y = (screenY - sizePx / 2f).toInt()
        }

        try {
            windowManager.addView(ripple, params)
            activeRippleViews.add(ripple)
        } catch (_: Throwable) {
            return
        }

        AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(ripple, View.SCALE_X, 0.3f, 1.5f),
                ObjectAnimator.ofFloat(ripple, View.SCALE_Y, 0.3f, 1.5f),
                ObjectAnimator.ofFloat(ripple, View.ALPHA, 1.0f, 0.0f)
            )
            duration = 280L
            interpolator = DecelerateInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    activeRippleViews.remove(ripple)
                    try {
                        windowManager.removeView(ripple)
                    } catch (_: Throwable) {
                    }
                }
            })
            start()
        }
    }

    fun clearActiveRipples() {
        activeRippleViews.toList().forEach { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
        }
        activeRippleViews.clear()
    }
}
