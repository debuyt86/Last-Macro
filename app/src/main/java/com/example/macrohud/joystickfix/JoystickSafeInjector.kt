package com.example.macrohud.joystickfix

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

class JoystickSafeInjector {

    companion object {
        private const val TAG = "JoystickSafeInjector"
        private const val INJECT_MODE_ASYNC = 0
        private const val TAP_HOLD_MS = 35L
    }

    private var inputManagerObj: Any? = null
    private var injectMethod: Method? = null
    private var setDisplayIdMethod: Method? = null

    @Volatile
    var statusMessage: String = "INIT"
        private set

    init {
        initInputManager()
    }

    private fun initInputManager() {
        try {
            setDisplayIdMethod = MotionEvent::class.java.getMethod(
                "setDisplayId",
                Int::class.javaPrimitiveType
            )
        } catch (_: Throwable) {
            setDisplayIdMethod = null
        }

        try {
            val globalClass = Class.forName("android.hardware.input.InputManagerGlobal")
            val instance = globalClass.getMethod("getInstance").invoke(null)
            val method = globalClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            if (instance != null) {
                inputManagerObj = instance
                injectMethod = method
                statusMessage = "OK:InputManagerGlobal"
                return
            }
        } catch (_: Throwable) {
        }

        try {
            val imClass = Class.forName("android.hardware.input.InputManager")
            val instance = imClass.getMethod("getInstance").invoke(null)
            val method = imClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            if (instance != null) {
                inputManagerObj = instance
                injectMethod = method
                statusMessage = "OK:InputManager"
                return
            }
            statusMessage = "ERR:InputManager null"
        } catch (t: Throwable) {
            val realErr = if (t is InvocationTargetException) t.targetException else t
            statusMessage = "ERR:Init (${realErr?.javaClass?.simpleName}: ${realErr?.message})"
            Log.e(TAG, statusMessage, realErr)
        }
    }

    /**
     * SOURCE_MOUSE + BUTTON_PRIMARY use karta hai taaki Android InputDispatcher
     * left-hand SOURCE_TOUCHSCREEN joystick ko ACTION_CANCEL na bheje.
     */
    fun injectJoystickSafeTap(x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        injectMouseEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, MotionEvent.BUTTON_PRIMARY)
        try {
            Thread.sleep(TAP_HOLD_MS)
        } catch (_: InterruptedException) {
        }
        val upTime = SystemClock.uptimeMillis()
        injectMouseEvent(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0)
    }

    private fun injectMouseEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        buttonState: Int
    ) {
        if (inputManagerObj == null || injectMethod == null) {
            initInputManager()
        }
        val activeIm = inputManagerObj ?: return
        val activeMethod = injectMethod ?: return

        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            }
        )

        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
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
            buttonState,
            1f,
            1f,
            -1,
            0,
            InputDevice.SOURCE_MOUSE,
            0
        )

        try {
            try {
                setDisplayIdMethod?.invoke(event, 0)
            } catch (_: Throwable) {
            }

            val result = activeMethod.invoke(activeIm, event, INJECT_MODE_ASYNC)
            if (result is Boolean && !result) {
                statusMessage = "ERR:injectInputEvent returned false"
            } else if (statusMessage.startsWith("ERR:")) {
                statusMessage = "OK:JoystickSafe"
            }
        } catch (t: Throwable) {
            val realErr = if (t is InvocationTargetException) t.targetException else t
            statusMessage = if (realErr is SecurityException) {
                "ERR:SecurityException - Enable 'USB debugging (Security settings)'"
            } else {
                "ERR:${realErr?.javaClass?.simpleName}: ${realErr?.message}"
            }
            Log.e(TAG, statusMessage, realErr)
        } finally {
            event.recycle()
        }
    }
}
