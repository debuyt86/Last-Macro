package com.example.macrohud

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class ShizukuTouchController(private val context: Context) {

    @Volatile
    private var touchService: ITouchService? = null

    @Volatile
    private var isBound = false

    private val executor = Executors.newSingleThreadExecutor()

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, TouchUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("touch_service")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                touchService = ITouchService.Stub.asInterface(binder)
                isBound = true
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            touchService = null
            isBound = false
        }
    }

    fun bind() {
        try {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return
            if (!isBound) {
                Shizuku.bindUserService(userServiceArgs, connection)
            }
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }

    fun unbind() {
        try {
            if (isBound) {
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            }
        } catch (e: Throwable) {
            e.printStackTrace()
        } finally {
            touchService = null
            isBound = false
            executor.shutdownNow()
        }
    }

    fun injectDown(x: Float, y: Float) {
        executor.execute {
            try {
                touchService?.injectDown(x, y)
            } catch (_: Throwable) {
            }
        }
    }

    fun injectMove(x: Float, y: Float) {
        executor.execute {
            try {
                touchService?.injectMove(x, y)
            } catch (_: Throwable) {
            }
        }
    }

    fun injectUp(x: Float, y: Float) {
        executor.execute {
            try {
                touchService?.injectUp(x, y)
            } catch (_: Throwable) {
            }
        }
    }

    fun injectTap(x: Float, y: Float) {
        executor.execute {
            try {
                touchService?.injectTap(x, y)
            } catch (_: Throwable) {
            }
        }
    }
}
