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
import rikka.shizuku.Shizuku

class ShizukuTouchController(private val context: Context? = null) {

    companion object {
        private const val TAG = "ShizukuTouchController"
        private const val MOVE_THROTTLE_MS = 12L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("MacroTouchWorker").apply { start() }
    private val workerHandler = Handler(workerThread.looper)

    @Volatile
    private var touchService: ITouchService? = null

    @Volatile
    private var isBound = false

    @Volatile
    private var isHolding = false

    @Volatile
    private var lastMoveDispatchMs = 0L

    @Volatile
    var lastStatus: String = "Connecting to Shizuku..."
        private set

    var onStatusChanged: ((ready: Boolean, status: String) -> Unit)? = null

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
            isHolding = false
            notifyStatus(false, "ERR:TouchUserService disconnected")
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
        try {
            if (isBound) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to unbind TouchUserService", t)
        } finally {
            touchService = null
            isBound = false
            isHolding = false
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

    private fun ensureBoundIfNeeded() {
        if (!isBound && isShizukuReady()) {
            bind()
        }
    }

    fun injectDown(x: Float, y: Float) {
        ensureBoundIfNeeded()
        isHolding = true
        lastMoveDispatchMs = 0L
        workerHandler.post {
            val svc = touchService
            if (svc == null) {
                notifyStatus(false, "ERR:TouchService not ready")
                return@post
            }
            try {
                svc.injectDown(x, y)
                val st = svc.status ?: "OK"
                if (st.startsWith("ERR:")) {
                    notifyStatus(false, st)
                }
            } catch (t: Throwable) {
                notifyStatus(false, "ERR:injectDown (${t.message})")
            }
        }
    }

    fun injectMove(x: Float, y: Float) {
        if (!isHolding) return
        val now = System.currentTimeMillis()
        if (now - lastMoveDispatchMs < MOVE_THROTTLE_MS) return
        lastMoveDispatchMs = now

        workerHandler.post {
            try {
                touchService?.injectMove(x, y)
            } catch (t: Throwable) {
                Log.e(TAG, "injectMove failed", t)
            }
        }
    }

    fun injectUp(x: Float, y: Float) {
        if (!isHolding) return
        isHolding = false
        workerHandler.post {
            try {
                touchService?.injectUp(x, y)
            } catch (t: Throwable) {
                Log.e(TAG, "injectUp failed", t)
            }
        }
    }

    fun injectTap(x: Float, y: Float) {
        ensureBoundIfNeeded()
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

    fun releaseIfHolding(x: Float, y: Float) {
        if (isHolding) {
            injectUp(x, y)
        }
    }

    fun destroy() {
        isHolding = false
        onStatusChanged = null
        unbind()
        workerHandler.removeCallbacksAndMessages(null)
        workerThread.quitSafely()
    }
}
