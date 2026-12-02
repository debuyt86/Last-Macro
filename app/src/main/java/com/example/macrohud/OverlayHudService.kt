package com.example.macrohud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.Surface
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.macrohud.joystickfix.PassiveTouchMonitor
import com.example.macrohud.multitouch.HoldDragTriggerView
import com.example.macrohud.multitouch.HudConfigStore
import com.example.macrohud.multitouch.MultiTouchWindowHelper
import com.example.macrohud.multitouch.SequenceButtonsManager

class OverlayHudService : Service() {

    companion object {
        private const val CHANNEL_ID = "macrohud_overlay_channel"
        private const val NOTIFICATION_ID = 4041
    }

    private lateinit var windowManager: WindowManager
    private lateinit var configStore: HudConfigStore
    private lateinit var windowHelper: MultiTouchWindowHelper
    private lateinit var touchController: ShizukuTouchController
    private lateinit var holdDragTrigger: HoldDragTriggerView
    private lateinit var sequenceManager: SequenceButtonsManager

    private var topBarView: LinearLayout? = null
    private var topBarParams: WindowManager.LayoutParams? = null
    private var statusDotView: TextView? = null
    private var btnMasterLock: TextView? = null
    private var lastErrorToastTime = 0L

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        configStore = HudConfigStore(this)
        windowHelper = MultiTouchWindowHelper(this, windowManager)
        touchController = ShizukuTouchController(this)

        touchController.onStatusChanged = { ready, msg ->
            updateStatusDot(ready)
            if (ready && configStore.isMasterLocked) {
                syncPassiveMonitorState()
            }
            if (!ready && msg.startsWith("ERR:")) {
                val now = System.currentTimeMillis()
                if (now - lastErrorToastTime > 3000L) {
                    lastErrorToastTime = now
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }

        touchController.onPassiveTriggerEvent = { event ->
            if (configStore.isMasterLocked) {
                when (event) {
                    PassiveTouchMonitor.EVENT_PRESSED -> {
                        sequenceManager.cancelPendingSequence()
                        holdDragTrigger.setExternalPressedState(true)
                    }
                    PassiveTouchMonitor.EVENT_RELEASED -> {
                        holdDragTrigger.setExternalPressedState(false)
                        sequenceManager.executeLockedSequenceOnce()
                    }
                }
            }
        }
        touchController.bind()

        sequenceManager = SequenceButtonsManager(
            context = this,
            helper = windowHelper,
            configStore = configStore,
            onInjectTap = { x, y -> touchController.injectTap(x, y) }
        )

        holdDragTrigger = HoldDragTriggerView(
            context = this,
            helper = windowHelper,
            configStore = configStore,
            onPressStart = { sequenceManager.cancelPendingSequence() },
            onReleaseTrigger = { sequenceManager.executeLockedSequenceOnce() }
        )

        startAsSpecialUseForegroundService()
        createTopControlBar()
        holdDragTrigger.attach()
        sequenceManager.rebuild()
        syncPassiveMonitorState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        touchController.bind()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun getCurrentDisplayRotation(): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display?.rotation ?: Surface.ROTATION_0
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.rotation
            }
        } catch (_: Throwable) {
            Surface.ROTATION_0
        }
    }

    private fun syncPassiveMonitorState() {
        if (!configStore.isMasterLocked) {
            touchController.stopPassiveMonitor()
            holdDragTrigger.setPassThroughMode(false)
            return
        }

        val (cx, cy, radius) = holdDragTrigger.getScreenCenterAndRadius()
        val (screenW, screenH) = windowHelper.getScreenBounds()
        val rotation = getCurrentDisplayRotation()

        touchController.startPassiveMonitor(
            centerX = cx,
            centerY = cy,
            radius = radius,
            screenW = screenW,
            screenH = screenH,
            rotation = rotation
        ) { started ->
            // Agar passive monitor start ho gaya toh HOLD DRAG 100% pass-through ho jayega (Zero Joystick Drop)
            holdDragTrigger.setPassThroughMode(started && configStore.isMasterLocked)
        }
    }

    private fun startAsSpecialUseForegroundService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MacroHUD Overlay Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps floating game HUD controls active"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MacroHUD Active")
            .setContentText("Floating HUD overlay is running")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createTopControlBar() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(windowHelper.dp(6), windowHelper.dp(4), windowHelper.dp(6), windowHelper.dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC111827"))
                cornerRadius = windowHelper.dp(20).toFloat()
                setStroke(windowHelper.dp(1), Color.parseColor("#374151"))
            }
        }

        val statusDot = TextView(this).apply {
            text = "🔴"
            textSize = 12f
            setPadding(windowHelper.dp(4), windowHelper.dp(4), windowHelper.dp(6), windowHelper.dp(4))
            setOnClickListener {
                touchController.bind()
                touchController.refreshStatusAsync()
                Toast.makeText(
                    this@OverlayHudService,
                    "Shizuku: ${touchController.lastStatus}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        val btnTime = TextView(this).apply {
            text = "⏱️ Time"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F8FAFC"))
            setPadding(windowHelper.dp(10), windowHelper.dp(6), windowHelper.dp(10), windowHelper.dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = windowHelper.dp(14).toFloat()
            }
            setOnClickListener {
                sequenceManager.openTimingDialog()
            }
        }

        val lockBtn = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(windowHelper.dp(10), windowHelper.dp(6), windowHelper.dp(10), windowHelper.dp(6))
            setOnClickListener {
                toggleMasterLock()
            }
        }

        val lockParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = windowHelper.dp(6)
        }

        bar.addView(statusDot)
        bar.addView(btnTime)
        bar.addView(lockBtn, lockParams)

        val (screenW, _) = windowHelper.getScreenBounds()
        val params = windowHelper.createMultiTouchParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true
        ).apply {
            x = (screenW - windowHelper.dp(210)).coerceAtLeast(windowHelper.dp(12))
            y = windowHelper.dp(16)
        }

        topBarView = bar
        topBarParams = params
        statusDotView = statusDot
        btnMasterLock = lockBtn
        updateMasterLockVisuals()
        updateStatusDot(touchController.isConnected() && touchController.lastStatus.startsWith("OK"))

        windowManager.addView(bar, params)
    }

    private fun updateStatusDot(ready: Boolean) {
        statusDotView?.text = if (ready) "🟢" else "🔴"
    }

    private fun toggleMasterLock() {
        sequenceManager.cancelPendingSequence()

        configStore.isMasterLocked = !configStore.isMasterLocked
        if (configStore.isMasterLocked) {
            touchController.bind()
        }
        updateMasterLockVisuals()
        holdDragTrigger.updateVisuals(isPressed = false)
        sequenceManager.updateTouchability()
        syncPassiveMonitorState()

        Toast.makeText(
            this,
            if (configStore.isMasterLocked) "LOCKED: Joystick-Safe Mode ON" else "UNLOCKED: Drag HUD",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateMasterLockVisuals() {
        val locked = configStore.isMasterLocked
        btnMasterLock?.apply {
            text = if (locked) "🔒 B4" else "🔓 B4"
            setTextColor(if (locked) Color.parseColor("#4ADE80") else Color.parseColor("#FBBF24"))
            background = GradientDrawable().apply {
                setColor(if (locked) Color.parseColor("#143326") else Color.parseColor("#332711"))
                cornerRadius = windowHelper.dp(14).toFloat()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clampTopBarToBounds()
        holdDragTrigger.clampToBounds()
        sequenceManager.clampToBounds()
        if (configStore.isMasterLocked) {
            syncPassiveMonitorState()
        }
    }

    private fun clampTopBarToBounds() {
        val bar = topBarView ?: return
        val barParams = topBarParams ?: return
        val (screenW, screenH) = windowHelper.getScreenBounds()
        val w = if (bar.width > 0) bar.width else windowHelper.dp(200)
        val h = if (bar.height > 0) bar.height else windowHelper.dp(42)

        barParams.x = barParams.x.coerceIn(0, (screenW - w).coerceAtLeast(0))
        barParams.y = barParams.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
        try {
            windowManager.updateViewLayout(bar, barParams)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        touchController.stopPassiveMonitor()
        sequenceManager.destroy()
        holdDragTrigger.detach()
        windowHelper.clearActiveRipples()

        topBarView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        topBarView = null
        topBarParams = null

        touchController.destroy()
        super.onDestroy()
    }
}
