package com.example.macrohud

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku

class ShizukuTouchController(private val context: Context? = null) {

    companion object {
        private const val TAG = "ShizukuTouchController"
        private const val MOVE_THROTTLE_MS = 16L // ~60Hz throttling taaki UI/Binder jam na ho
    }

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
                Log.d(TAG, "TouchUserService connected")
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            touchService = null
            isBound = false
            isHolding = false
            Log.d(TAG, "TouchUserService disconnected")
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
        if (!isShizukuReady() || isBound) return
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to bind TouchUserService", t)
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
            try {
                touchService?.injectDown(x, y)
            } catch (t: Throwable) {
                Log.e(TAG, "injectDown failed", t)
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
            try {
                touchService?.injectTap(x, y)
            } catch (t: Throwable) {
                Log.e(TAG, "injectTap failed", t)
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
        unbind()
        workerHandler.removeCallbacksAndMessages(null)
        workerThread.quitSafely()
    }
}
