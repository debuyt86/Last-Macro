package com.example.macrohud

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method
import java.util.concurrent.Executors
import kotlin.system.exitProcess

class TouchUserService : ITouchService.Stub() {

    companion object {
        private const val TAG = "TouchUserService"
        // 0 = INJECT_INPUT_EVENT_MODE_ASYNC (क्योंकि 1 या 2 से फोन फ्रीज़/डेडलॉक होता है)
        private const val INJECT_MODE_ASYNC = 0
        private const val MOVE_THROTTLE_MS = 16L // ~60 FPS, ताकि InputDispatcher जाम न हो
    }

    private val executor = Executors.newSingleThreadExecutor()

    private var inputManagerObj: Any? = null
    private var injectMethod: Method? = null

    @Volatile
    private var isHolding = false

    @Volatile
    private var currentDownTime = 0L

    @Volatile
    private var lastMoveTime = 0L

    init {
        initInputManager()
    }

    private fun initInputManager() {
        try {
            val imClass = Class.forName("android.hardware.input.InputManager")
            val getInstance = imClass.getMethod("getInstance")
            inputManagerObj = getInstance.invoke(null)
            injectMethod = imClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
        } catch (t: Throwable) {
            Log.e(TAG, "InputManager init failed", t)
        }
    }

    private fun injectEventSafe(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float
    ) {
        val im = inputManagerObj ?: return
        val method = injectMethod ?: return

        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            x,
            y,
            0
        )
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            method.invoke(im, event, INJECT_MODE_ASYNC)
        } catch (t: Throwable) {
            Log.e(TAG, "injectEventSafe failed action=$action", t)
        } finally {
            event.recycle()
        }
    }

    override fun injectDown(x: Float, y: Float) {
        executor.execute {
            if (isHolding) return@execute
            val now = SystemClock.uptimeMillis()
            currentDownTime = now
            lastMoveTime = now
            isHolding = true
            injectEventSafe(now, now, MotionEvent.ACTION_DOWN, x, y)
        }
    }

    override fun injectMove(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (!isHolding || (now - lastMoveTime) < MOVE_THROTTLE_MS) return
        lastMoveTime = now

        executor.execute {
            if (!isHolding) return@execute
            val eventTime = SystemClock.uptimeMillis()
            injectEventSafe(currentDownTime, eventTime, MotionEvent.ACTION_MOVE, x, y)
        }
    }

    override fun injectUp(x: Float, y: Float) {
        executor.execute {
            if (!isHolding) return@execute
            isHolding = false
            val eventTime = SystemClock.uptimeMillis()
            injectEventSafe(currentDownTime, eventTime, MotionEvent.ACTION_UP, x, y)
        }
    }

    override fun injectTap(x: Float, y: Float) {
        executor.execute {
            val downTime = SystemClock.uptimeMillis()
            injectEventSafe(downTime, downTime, MotionEvent.ACTION_DOWN, x, y)
            try {
                Thread.sleep(25L)
            } catch (_: InterruptedException) {
            }
            val upTime = SystemClock.uptimeMillis()
            injectEventSafe(downTime, upTime, MotionEvent.ACTION_UP, x, y)
        }
    }

    override fun destroy() {
        isHolding = false
        executor.shutdownNow()
        exitProcess(0)
    }
}
