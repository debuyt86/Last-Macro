package com.example.macrohud

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

class TouchUserService : ITouchService.Stub() {

    companion object {
        private const val TAG = "TouchUserService"
        private const val INJECT_MODE_ASYNC = 0
        private const val MOVE_THROTTLE_MS = 12L
        private const val HOLD_HEARTBEAT_MS = 35L
    }

    private val executor = Executors.newSingleThreadScheduledExecutor()

    private var inputManagerObj: Any? = null
    private var injectMethod: Method? = null
    private var setDisplayIdMethod: Method? = null

    @Volatile
    private var statusMessage: String = "INIT"

    @Volatile
    private var isHolding = false

    @Volatile
    private var currentDownTime = 0L

    @Volatile
    private var lastMoveTime = 0L

    @Volatile
    private var currentHoldX = 0f

    @Volatile
    private var currentHoldY = 0f

    private var holdHeartbeatTask: ScheduledFuture<*>? = null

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

        // 1. Android 14+ (API 34+) ke liye InputManagerGlobal
        try {
            val globalClass = Class.forName("android.hardware.input.InputManagerGlobal")
            val getInstance = globalClass.getMethod("getInstance")
            val instance = getInstance.invoke(null)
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
        } catch (t: Throwable) {
            Log.w(TAG, "InputManagerGlobal unavailable, falling back to InputManager", t)
        }

        // 2. Android 7-13 ke liye InputManager fallback
        try {
            val imClass = Class.forName("android.hardware.input.InputManager")
            val getInstance = imClass.getMethod("getInstance")
            val instance = getInstance.invoke(null)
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
            statusMessage = "ERR:Init failed (${realErr?.javaClass?.simpleName}: ${realErr?.message})"
            Log.e(TAG, statusMessage, realErr)
        }
    }

    private fun injectEventSafe(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float
    ) {
        if (inputManagerObj == null || injectMethod == null) {
            initInputManager()
        }
        val activeIm = inputManagerObj ?: return
        val activeMethod = injectMethod ?: return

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
            try {
                setDisplayIdMethod?.invoke(event, 0)
            } catch (_: Throwable) {
            }

            val result = activeMethod.invoke(activeIm, event, INJECT_MODE_ASYNC)
            if (result is Boolean && !result) {
                statusMessage = "ERR:injectInputEvent returned false"
            } else if (statusMessage.startsWith("ERR:")) {
                statusMessage = "OK:Injected"
            }
        } catch (t: Throwable) {
            val realErr = if (t is InvocationTargetException) t.targetException else t
            statusMessage = if (realErr is SecurityException) {
                "ERR:SecurityException - Enable 'USB debugging (Security settings)' in Developer Options"
            } else {
                "ERR:${realErr?.javaClass?.simpleName}: ${realErr?.message}"
            }
            Log.e(TAG, statusMessage, realErr)
        } finally {
            event.recycle()
        }
    }

    private fun startHoldHeartbeat() {
        stopHoldHeartbeat()
        holdHeartbeatTask = executor.scheduleAtFixedRate({
            if (!isHolding) {
                stopHoldHeartbeat()
                return@scheduleAtFixedRate
            }
            val now = SystemClock.uptimeMillis()
            // Agar finger stationary hai, toh continuous hold banaye rakhne ke liye ACTION_MOVE bhejein
            if (now - lastMoveTime >= HOLD_HEARTBEAT_MS) {
                lastMoveTime = now
                injectEventSafe(currentDownTime, now, MotionEvent.ACTION_MOVE, currentHoldX, currentHoldY)
            }
        }, HOLD_HEARTBEAT_MS, HOLD_HEARTBEAT_MS, TimeUnit.MILLISECONDS)
    }

    private fun stopHoldHeartbeat() {
        holdHeartbeatTask?.cancel(false)
        holdHeartbeatTask = null
    }

    override fun injectDown(x: Float, y: Float) {
        executor.execute {
            stopHoldHeartbeat()
            val now = SystemClock.uptimeMillis()
            currentDownTime = now
            lastMoveTime = now
            currentHoldX = x
            currentHoldY = y
            isHolding = true
            injectEventSafe(now, now, MotionEvent.ACTION_DOWN, x, y)
            startHoldHeartbeat()
        }
    }

    override fun injectMove(x: Float, y: Float) {
        currentHoldX = x
        currentHoldY = y
        val now = SystemClock.uptimeMillis()
        if (!isHolding || (now - lastMoveTime) < MOVE_THROTTLE_MS) return
        lastMoveTime = now

        executor.execute {
            if (!isHolding) return@execute
            val eventTime = SystemClock.uptimeMillis()
            injectEventSafe(currentDownTime, eventTime, MotionEvent.ACTION_MOVE, currentHoldX, currentHoldY)
        }
    }

    override fun injectUp(x: Float, y: Float) {
        executor.execute {
            stopHoldHeartbeat()
            if (!isHolding) return@execute
            isHolding = false
            currentHoldX = x
            currentHoldY = y
            val eventTime = SystemClock.uptimeMillis()
            injectEventSafe(currentDownTime, eventTime, MotionEvent.ACTION_UP, x, y)
        }
    }

    override fun injectTap(x: Float, y: Float) {
        executor.execute {
            if (isHolding) {
                stopHoldHeartbeat()
                isHolding = false
                val clearTime = SystemClock.uptimeMillis()
                injectEventSafe(currentDownTime, clearTime, MotionEvent.ACTION_UP, currentHoldX, currentHoldY)
            }
            val downTime = SystemClock.uptimeMillis()
            injectEventSafe(downTime, downTime, MotionEvent.ACTION_DOWN, x, y)
            try {
                Thread.sleep(30L)
            } catch (_: InterruptedException) {
            }
            val upTime = SystemClock.uptimeMillis()
            injectEventSafe(downTime, upTime, MotionEvent.ACTION_UP, x, y)
        }
    }

    override fun getStatus(): String {
        return statusMessage
    }

    override fun destroy() {
        isHolding = false
        stopHoldHeartbeat()
        executor.shutdownNow()
        exitProcess(0)
    }
}
