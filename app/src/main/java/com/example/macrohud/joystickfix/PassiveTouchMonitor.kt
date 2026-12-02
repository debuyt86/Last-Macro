package com.example.macrohud.joystickfix

import android.util.Log
import android.view.Surface
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.hypot

class PassiveTouchMonitor {

    companion object {
        private const val TAG = "PassiveTouchMonitor"
        const val EVENT_NONE = 0
        const val EVENT_PRESSED = 1
        const val EVENT_RELEASED = 2
    }

    data class TouchDeviceInfo(
        val path: String,
        val maxX: Int,
        val maxY: Int
    )

    private data class SlotState(
        var rawX: Int = 0,
        var rawY: Int = 0,
        var isDown: Boolean = false,
        var pendingDown: Boolean = false,
        var pendingUp: Boolean = false,
        var isHoldTriggerSlot: Boolean = false
    )

    private var deviceInfo: TouchDeviceInfo? = null
    private var getEventProcess: Process? = null
    private var readerThread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var targetCenterX = 0f

    @Volatile
    private var targetCenterY = 0f

    @Volatile
    private var targetRadius = 60f

    @Volatile
    private var screenW = 1080

    @Volatile
    private var screenH = 2400

    @Volatile
    private var displayRotation = Surface.ROTATION_0

    @Volatile
    private var joystickSlotId: Int = -1

    @Volatile
    var isJoystickFingerDown: Boolean = false
        private set

    @Volatile
    var joystickX: Float = 0f
        private set

    @Volatile
    var joystickY: Float = 0f
        private set

    var onJoystickMove: ((Float, Float) -> Unit)? = null
    var onJoystickUp: ((Float, Float) -> Unit)? = null
    var onHoldTriggerDown: (() -> Unit)? = null

    private val eventQueue = ConcurrentLinkedQueue<Int>()

    fun getDevicePath(): String? = deviceInfo?.path

    fun mapScreenToRaw(screenX: Float, screenY: Float): Pair<Int, Int>? {
        val info = deviceInfo ?: return null
        val w = screenW.toFloat().coerceAtLeast(1f)
        val h = screenH.toFloat().coerceAtLeast(1f)
        val sx = (screenX / w).coerceIn(0f, 1f)
        val sy = (screenY / h).coerceIn(0f, 1f)

        val (nx, ny) = when (displayRotation) {
            Surface.ROTATION_90 -> Pair(1f - sy, sx)
            Surface.ROTATION_180 -> Pair(1f - sx, 1f - sy)
            Surface.ROTATION_270 -> Pair(sy, 1f - sx)
            else -> Pair(sx, sy)
        }

        val rawX = (nx.coerceIn(0f, 1f) * info.maxX).toInt()
        val rawY = (ny.coerceIn(0f, 1f) * info.maxY).toInt()
        return Pair(rawX, rawY)
    }

    fun start(
        centerX: Float,
        centerY: Float,
        radius: Float,
        width: Int,
        height: Int,
        rotation: Int
    ): Boolean {
        targetCenterX = centerX
        targetCenterY = centerY
        targetRadius = radius
        screenW = width.coerceAtLeast(1)
        screenH = height.coerceAtLeast(1)
        displayRotation = rotation

        if (running && getEventProcess != null) {
            return true
        }

        val info = deviceInfo ?: detectTouchscreenDevice() ?: return false
        deviceInfo = info

        return try {
            val proc = ProcessBuilder("getevent", "-l", info.path)
                .redirectErrorStream(true)
                .start()
            getEventProcess = proc
            running = true
            eventQueue.clear()

            readerThread = Thread({
                readLoop(proc, info)
            }, "PassiveTouchReader").apply {
                isDaemon = true
                start()
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start getevent passive monitor", t)
            stop()
            false
        }
    }

    fun pollEvent(): Int {
        return eventQueue.poll() ?: EVENT_NONE
    }

    fun stop() {
        running = false
        joystickSlotId = -1
        isJoystickFingerDown = false
        try {
            getEventProcess?.destroy()
        } catch (_: Throwable) {
        }
        getEventProcess = null
        readerThread = null
        eventQueue.clear()
    }

    private fun detectTouchscreenDevice(): TouchDeviceInfo? {
        return try {
            val proc = ProcessBuilder("getevent", "-p")
                .redirectErrorStream(true)
                .start()
            val reader = BufferedReader(InputStreamReader(proc.inputStream))

            var currentPath: String? = null
            var curMaxX = -1
            var curMaxY = -1
            val maxRegex = Regex("max\\s+(\\d+)")

            var found: TouchDeviceInfo? = null

            reader.useLines { lines ->
                for (line in lines) {
                    val trimmed = line.trim()
                    if (trimmed.startsWith("add device")) {
                        if (currentPath != null && curMaxX > 0 && curMaxY > 0) {
                            found = TouchDeviceInfo(currentPath!!, curMaxX, curMaxY)
                            break
                        }
                        val colonIdx = trimmed.indexOf(':')
                        currentPath = if (colonIdx >= 0) trimmed.substring(colonIdx + 1).trim() else null
                        curMaxX = -1
                        curMaxY = -1
                    } else if (trimmed.startsWith("0035") && trimmed.contains("max")) {
                        curMaxX = maxRegex.find(trimmed)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                    } else if (trimmed.startsWith("0036") && trimmed.contains("max")) {
                        curMaxY = maxRegex.find(trimmed)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                    }
                }
            }

            if (found == null && currentPath != null && curMaxX > 0 && curMaxY > 0) {
                found = TouchDeviceInfo(currentPath!!, curMaxX, curMaxY)
            }

            try {
                proc.destroy()
            } catch (_: Throwable) {
            }
            found
        } catch (t: Throwable) {
            Log.e(TAG, "detectTouchscreenDevice failed", t)
            null
        }
    }

    private fun readLoop(proc: Process, info: TouchDeviceInfo) {
        val slots = mutableMapOf<Int, SlotState>()
        var currentSlotId = 0

        try {
            val reader = BufferedReader(InputStreamReader(proc.inputStream))
            while (running) {
                val line = reader.readLine() ?: break
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size < 3) continue

                val type = parts[0]
                val code = parts[1]
                val valHex = parts[2]

                if (type == "EV_ABS") {
                    val value = valHex.toLongOrNull(16) ?: continue
                    when (code) {
                        "ABS_MT_SLOT" -> {
                            currentSlotId = value.toInt()
                        }
                        "ABS_MT_TRACKING_ID" -> {
                            val slot = slots.getOrPut(currentSlotId) { SlotState() }
                            if (value == 0xffffffffL || value < 0L) {
                                slot.pendingUp = true
                            } else {
                                slot.pendingDown = true
                            }
                        }
                        "ABS_MT_POSITION_X" -> {
                            val slot = slots.getOrPut(currentSlotId) { SlotState() }
                            slot.rawX = value.toInt()
                        }
                        "ABS_MT_POSITION_Y" -> {
                            val slot = slots.getOrPut(currentSlotId) { SlotState() }
                            slot.rawY = value.toInt()
                        }
                    }
                } else if (type == "EV_SYN" && code == "SYN_REPORT") {
                    for ((slotId, slot) in slots) {
                        if (slot.pendingDown) {
                            slot.pendingDown = false
                            slot.isDown = true
                            val (sx, sy) = mapRawToScreen(slot.rawX, slot.rawY, info)
                            val dist = hypot(
                                (sx - targetCenterX).toDouble(),
                                (sy - targetCenterY).toDouble()
                            )
                            if (dist <= targetRadius * 1.2f) {
                                slot.isHoldTriggerSlot = true
                                onHoldTriggerDown?.invoke()
                                eventQueue.offer(EVENT_PRESSED)
                            } else if (joystickSlotId == -1 || sx < screenW * 0.55f) {
                                // Left side / non-trigger finger ko joystick slot ke roop mein track karein
                                joystickSlotId = slotId
                                isJoystickFingerDown = true
                                joystickX = sx
                                joystickY = sy
                            }
                        } else if (slot.isDown && slotId == joystickSlotId) {
                            val (sx, sy) = mapRawToScreen(slot.rawX, slot.rawY, info)
                            joystickX = sx
                            joystickY = sy
                            onJoystickMove?.invoke(sx, sy)
                        }

                        if (slot.pendingUp) {
                            slot.pendingUp = false
                            slot.isDown = false
                            if (slot.isHoldTriggerSlot) {
                                slot.isHoldTriggerSlot = false
                                eventQueue.offer(EVENT_RELEASED)
                            }
                            if (slotId == joystickSlotId) {
                                val lastX = joystickX
                                val lastY = joystickY
                                joystickSlotId = -1
                                isJoystickFingerDown = false
                                onJoystickUp?.invoke(lastX, lastY)
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            if (running) {
                Log.e(TAG, "PassiveTouchMonitor readLoop error", t)
            }
        } finally {
            running = false
            joystickSlotId = -1
            isJoystickFingerDown = false
        }
    }

    private fun mapRawToScreen(rawX: Int, rawY: Int, info: TouchDeviceInfo): Pair<Float, Float> {
        val nx = (rawX.toFloat() / info.maxX.toFloat()).coerceIn(0f, 1f)
        val ny = (rawY.toFloat() / info.maxY.toFloat()).coerceIn(0f, 1f)
        val w = screenW.toFloat()
        val h = screenH.toFloat()

        return when (displayRotation) {
            Surface.ROTATION_90 -> Pair(ny * w, (1f - nx) * h)
            Surface.ROTATION_180 -> Pair((1f - nx) * w, (1f - ny) * h)
            Surface.ROTATION_270 -> Pair((1f - ny) * w, nx * h)
            else -> Pair(nx * w, ny * h)
        }
    }
}
