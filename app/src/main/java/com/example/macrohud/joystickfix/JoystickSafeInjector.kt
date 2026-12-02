package com.example.macrohud.joystickfix

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

class JoystickSafeInjector {

    companion object {
        private const val TAG = "JoystickSafeInjector"
        private const val INJECT_MODE_ASYNC = 0
        private const val TAP_HOLD_MS = 35L
        private const val JOYSTICK_MOVE_THROTTLE_MS = 12L
        private const val VIRTUAL_MT_SLOT = 9
    }

    private var inputManagerObj: Any? = null
    private var injectMethod: Method? = null
    private var setDisplayIdMethod: Method? = null

    @Volatile
    var statusMessage: String = "INIT"
        private set

    // 2-Pointer Joystick Takeover state (used when /dev/input write is blocked by SELinux)
    private var isJoystickTakeoverActive = false
    private var takeoverDownTime = 0L
    private var takeoverJoyX = 0f
    private var takeoverJoyY = 0f
    private var lastJoyMoveInjectMs = 0L

    private var mtTrackingCounter = 9001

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
     * Pehle hardware /dev/input Slot 9 try karta hai (0% joystick drop).
     * Agar non-root Shizuku par SELinux block kare, toh real SOURCE_TOUCHSCREEN
     * 2-pointer injection chalata hai jisme Pointer 0 joystick hold rakhta hai
     * aur Pointer 1 B1/B2/B3 par real finger tap karta hai.
     */
    fun injectJoystickSafeTap(
        tapX: Float,
        tapY: Float,
        monitor: PassiveTouchMonitor
    ) {
        // Method 1: Hardware Multi-Touch Slot 9 (if writable)
        val devPath = monitor.getDevicePath()
        val rawPair = monitor.mapScreenToRaw(tapX, tapY)
        if (devPath != null && rawPair != null && tryKernelSlotTap(devPath, rawPair.first, rawPair.second)) {
            return
        }

        // Method 2: Real SOURCE_TOUCHSCREEN + TOOL_TYPE_FINGER (Free Fire MAX 100% compatible)
        if (monitor.isJoystickFingerDown) {
            val joyX = monitor.joystickX
            val joyY = monitor.joystickY

            if (!isJoystickTakeoverActive) {
                takeoverDownTime = SystemClock.uptimeMillis()
                takeoverJoyX = joyX
                takeoverJoyY = joyY
                isJoystickTakeoverActive = true
                lastJoyMoveInjectMs = takeoverDownTime

                // Pointer 0 se joystick ko exact thumb position par hold karein
                injectSingleTouch(
                    downTime = takeoverDownTime,
                    eventTime = takeoverDownTime,
                    action = MotionEvent.ACTION_DOWN,
                    x = takeoverJoyX,
                    y = takeoverJoyY
                )
            } else {
                takeoverJoyX = joyX
                takeoverJoyY = joyY
            }

            // Pointer 1 se B1/B2/B3 par real finger tap karein (joystick hold rakhte hue)
            val pointerDownAction =
                (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) or MotionEvent.ACTION_POINTER_DOWN
            injectDualTouch(
                downTime = takeoverDownTime,
                eventTime = SystemClock.uptimeMillis(),
                action = pointerDownAction,
                joyX = takeoverJoyX,
                joyY = takeoverJoyY,
                tapX = tapX,
                tapY = tapY,
                tapPressure = 1f
            )

            try {
                Thread.sleep(TAP_HOLD_MS)
            } catch (_: InterruptedException) {
            }

            val pointerUpAction =
                (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) or MotionEvent.ACTION_POINTER_UP
            injectDualTouch(
                downTime = takeoverDownTime,
                eventTime = SystemClock.uptimeMillis(),
                action = pointerUpAction,
                joyX = takeoverJoyX,
                joyY = takeoverJoyY,
                tapX = tapX,
                tapY = tapY,
                tapPressure = 0f
            )
        } else {
            // Joystick hold nahi hai toh simple real touchscreen tap bhejein
            releaseJoystickTakeover()
            val downTime = SystemClock.uptimeMillis()
            injectSingleTouch(downTime, downTime, MotionEvent.ACTION_DOWN, tapX, tapY)
            try {
                Thread.sleep(TAP_HOLD_MS)
            } catch (_: InterruptedException) {
            }
            val upTime = SystemClock.uptimeMillis()
            injectSingleTouch(downTime, upTime, MotionEvent.ACTION_UP, tapX, tapY)
        }
    }

    fun onLiveJoystickMove(x: Float, y: Float) {
        if (!isJoystickTakeoverActive) return
        takeoverJoyX = x
        takeoverJoyY = y
        val now = SystemClock.uptimeMillis()
        if (now - lastJoyMoveInjectMs < JOYSTICK_MOVE_THROTTLE_MS) return
        lastJoyMoveInjectMs = now

        injectSingleTouch(
            downTime = takeoverDownTime,
            eventTime = now,
            action = MotionEvent.ACTION_MOVE,
            x = takeoverJoyX,
            y = takeoverJoyY
        )
    }

    fun releaseJoystickTakeover() {
        if (!isJoystickTakeoverActive) return
        isJoystickTakeoverActive = false
        val now = SystemClock.uptimeMillis()
        injectSingleTouch(
            downTime = takeoverDownTime,
            eventTime = now,
            action = MotionEvent.ACTION_UP,
            x = takeoverJoyX,
            y = takeoverJoyY
        )
    }

    private fun tryKernelSlotTap(devPath: String, rawX: Int, rawY: Int): Boolean {
        val file = File(devPath)
        if (!file.canWrite()) return false

        return try {
            val trackingId = mtTrackingCounter++
            if (mtTrackingCounter > 60000) mtTrackingCounter = 9001

            val downCmd = "sendevent $devPath 3 47 $VIRTUAL_MT_SLOT && " +
                "sendevent $devPath 3 57 $trackingId && " +
                "sendevent $devPath 3 53 $rawX && " +
                "sendevent $devPath 3 54 $rawY && " +
                "sendevent $devPath 0 0 0"
            val p1 = ProcessBuilder("sh", "-c", downCmd).start()
            if (p1.waitFor() != 0) return false

            try {
                Thread.sleep(TAP_HOLD_MS)
            } catch (_: InterruptedException) {
            }

            val upCmd = "sendevent $devPath 3 47 $VIRTUAL_MT_SLOT && " +
                "sendevent $devPath 3 57 -1 && " +
                "sendevent $devPath 0 0 0"
            val p2 = ProcessBuilder("sh", "-c", upCmd).start()
            p2.waitFor() == 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun injectSingleTouch(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float
    ) {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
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
        dispatchMotionEvent(downTime, eventTime, action, 1, props, coords)
    }

    private fun injectDualTouch(
        downTime: Long,
        eventTime: Long,
        action: Int,
        joyX: Float,
        joyY: Float,
        tapX: Float,
        tapY: Float,
        tapPressure: Float
    ) {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            },
            MotionEvent.PointerProperties().apply {
                id = 1
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                x = joyX
                y = joyY
                pressure = 1f
                size = 1f
            },
            MotionEvent.PointerCoords().apply {
                x = tapX
                y = tapY
                pressure = tapPressure
                size = 1f
            }
        )
        dispatchMotionEvent(downTime, eventTime, action, 2, props, coords)
    }

    private fun dispatchMotionEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        pointerCount: Int,
        props: Array<MotionEvent.PointerProperties>,
        coords: Array<MotionEvent.PointerCoords>
    ) {
        if (inputManagerObj == null || injectMethod == null) {
            initInputManager()
        }
        val activeIm = inputManagerObj ?: return
        val activeMethod = injectMethod ?: return

        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            pointerCount,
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
            try {
                setDisplayIdMethod?.invoke(event, 0)
            } catch (_: Throwable) {
            }

            val result = activeMethod.invoke(activeIm, event, INJECT_MODE_ASYNC)
            if (result is Boolean && !result) {
                statusMessage = "ERR:injectInputEvent returned false"
            } else if (statusMessage.startsWith("ERR:")) {
                statusMessage = "OK:TouchReady"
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
