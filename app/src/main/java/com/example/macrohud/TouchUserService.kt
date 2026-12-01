package com.example.macrohud

import android.annotation.SuppressLint
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method
import kotlin.system.exitProcess

class TouchUserService : ITouchService.Stub() {

    private var inputManagerInstance: Any? = null
    private var injectInputEventMethod: Method? = null

    @Volatile
    private var activeDownTime: Long = 0L

    @Volatile
    private var isHolding: Boolean = false

    init {
        initInputManager()
    }

    @SuppressLint("PrivateApi")
    private fun initInputManager() {
        try {
            val clazz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    Class.forName("android.hardware.input.InputManagerGlobal")
                } catch (_: ClassNotFoundException) {
                    Class.forName("android.hardware.input.InputManager")
                }
            } else {
                Class.forName("android.hardware.input.InputManager")
            }

            val getInstance = clazz.getMethod("getInstance")
            inputManagerInstance = getInstance.invoke(null)
            injectInputEventMethod = clazz.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }

    private fun dispatchMotionEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        pointerId: Int = 7
    ) {
        val manager = inputManagerInstance ?: return
        val method = injectInputEventMethod ?: return

        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = pointerId
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) 0f else 1f
                size = 1f
            }
        )

        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )

        try {
            // 0 = INJECT_INPUT_EVENT_MODE_ASYNC (non-blocking, prevents UI freeze)
            method.invoke(manager, event, 0)
        } catch (e: Throwable) {
            e.printStackTrace()
        } finally {
            event.recycle()
        }
    }

    override fun injectDown(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        activeDownTime = now
        isHolding = true
        dispatchMotionEvent(now, now, MotionEvent.ACTION_DOWN, x, y, pointerId = 7)
    }

    override fun injectMove(x: Float, y: Float) {
        if (!isHolding) return
        val now = SystemClock.uptimeMillis()
        dispatchMotionEvent(activeDownTime, now, MotionEvent.ACTION_MOVE, x, y, pointerId = 7)
    }

    override fun injectUp(x: Float, y: Float) {
        if (!isHolding) return
        val now = SystemClock.uptimeMillis()
        isHolding = false
        dispatchMotionEvent(activeDownTime, now, MotionEvent.ACTION_UP, x, y, pointerId = 7)
    }

    override fun injectTap(x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        dispatchMotionEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, pointerId = 8)
        SystemClock.sleep(24)
        val upTime = SystemClock.uptimeMillis()
        dispatchMotionEvent(downTime, upTime, MotionEvent.ACTION_UP, x, y, pointerId = 8)
    }

    override fun destroy() {
        exitProcess(0)
    }
}
