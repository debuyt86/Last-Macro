package com.example.macrohud

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.example.macrohud.joystickfix.PassiveTouchMonitor
import rikka.shizuku.Shizuku

class ShizukuTouchController(private val context: Context? = null) {

    companion object {
        private const val TAG = "ShizukuTouchController"
        private const val POLL_INTERVAL_MS = 16L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("MacroTouchWorker").apply { start() }
    private val workerHandler = Handler(workerThread.looper)

    @Volatile
    private var touchService: ITouchService? = null

    @Volatile
    private var isBound = false

    @Volatile
    private var isPollingPassive = false

    @Volatile
    var lastStatus: String = "Connecting to Shizuku..."
        private set

    var onStatusChanged: ((ready: Boolean, status: String) -> Unit)? = null
    var onPassiveTriggerEvent: ((event: Int) -> Unit)? = null

    private val appId: String
        get() = context?.packageName ?: BuildConfig.APPLICATION_ID

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(appId, TouchUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("touch_service")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null && service.pingBinder()) {
                touchService = ITouchService.Stub.asInterface(service)
                isBound = true
                refreshStatusAsync()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            touchService = null
            isBound = false
            isPollingPassive = false
            notifyStatus(false, "ERR:TouchUserService disconnected")
        }
    }

    private val passivePollRunnable = object : Runnable {
        override fun run() {
            if (!isPollingPassive) return
            val svc = touchService
            if (svc != null) {
                try {
                    var ev = svc.pollPassiveTriggerEvent()
                    while (ev != PassiveTouchMonitor.EVENT_NONE) {
                        val dispatched = ev
                        mainHandler.post {
                            onPassiveTriggerEvent?.invoke(dispatched)
                        }
                        ev = svc.pollPassiveTriggerEvent()
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "pollPassiveTriggerEvent failed", t)
                }
            }
            if (isPollingPassive) {
                workerHandler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }
    }

    fun isShizukuReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun isConnected(): Boolean = isBound && touchService != null

    fun bind() {
        if (!isShizukuReady()) {
            notifyStatus(false, "ERR:Shizuku not running or permission not granted")
            return
        }
        if (isBound) {
            refreshStatusAsync()
            return
        }
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to bind TouchUserService", t)
            notifyStatus(false, "ERR:Bind failed (${t.message})")
        }
    }

    fun unbind() {
        stopPassiveMonitor()
        try {
            if (isBound) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to unbind TouchUserService", t)
        } finally {
            touchService = null
            isBound = false
        }
    }

    fun refreshStatusAsync() {
        workerHandler.post {
            val svc = touchService
            if (svc == null) {
                notifyStatus(false, "ERR:Shizuku TouchService not connected")
                return@post
            }
            try {
                val st = svc.status ?: "ERR:Empty status"
                notifyStatus(st.startsWith("OK"), st)
            } catch (t: Throwable) {
                notifyStatus(false, "ERR:IPC failed (${t.message})")
            }
        }
    }

    private fun notifyStatus(ready: Boolean, msg: String) {
        lastStatus = msg
        mainHandler.post {
            onStatusChanged?.invoke(ready, msg)
        }
    }

    fun startPassiveMonitor(
        centerX: Float,
        centerY: Float,
        radius: Float,
        screenW: Int,
        screenH: Int,
        rotation: Int,
        onResult: (started: Boolean) -> Unit
    ) {
        workerHandler.post {
            val svc = touchService
            if (svc == null) {
                mainHandler.post { onResult(false) }
                return@post
            }
            val started = try {
                svc.startPassiveMonitor(centerX, centerY, radius, screenW, screenH, rotation)
            } catch (t: Throwable) {
                Log.e(TAG, "startPassiveMonitor failed", t)
                false
            }

            if (started) {
                if (!isPollingPassive) {
                    isPollingPassive = true
                    workerHandler.removeCallbacks(passivePollRunnable)
                    workerHandler.post(passivePollRunnable)
                }
            }
            mainHandler.post { onResult(started) }
        }
    }

    fun stopPassiveMonitor() {
        isPollingPassive = false
        workerHandler.removeCallbacks(passivePollRunnable)
        workerHandler.post {
            try {
                touchService?.stopPassiveMonitor()
            } catch (_: Throwable) {
            }
        }
    }

    fun injectTap(x: Float, y: Float) {
        if (!isBound && isShizukuReady()) {
            bind()
        }
        workerHandler.post {
            val svc = touchService
            if (svc == null) {
                notifyStatus(false, "ERR:TouchService not ready")
                return@post
            }
            try {
                svc.injectTap(x, y)
                val st = svc.status ?: "OK"
                if (st.startsWith("ERR:")) {
                    notifyStatus(false, st)
                }
            } catch (t: Throwable) {
                notifyStatus(false, "ERR:injectTap (${t.message})")
            }
        }
    }

    fun destroy() {
        onStatusChanged = null
        onPassiveTriggerEvent = null
        unbind()
        workerHandler.removeCallbacksAndMessages(null)
        workerThread.quitSafely()
    }
}
