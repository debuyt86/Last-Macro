package com.example.macrohud

import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.InputType
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.abs

class OverlayHudService : Service() {

    companion object {
        private const val CHANNEL_ID = "macrohud_overlay_channel"
        private const val NOTIFICATION_ID = 4041
        private const val LONG_PRESS_LOCK_MS = 4500L
        private const val MOVE_SLOP_PX = 18f
    }

    private data class HudButtonState(
        val id: Int,
        var x: Int,
        var y: Int,
        var delayMs: Long,
        var isLocked: Boolean
    )

    private class HudConfigStore(context: Context) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences("macro_hud_prefs", Context.MODE_PRIVATE)

        var holdButtonX: Int
            get() = prefs.getInt("hold_x", 650)
            set(value) = prefs.edit().putInt("hold_x", value).apply()

        var holdButtonY: Int
            get() = prefs.getInt("hold_y", 420)
            set(value) = prefs.edit().putInt("hold_y", value).apply()

        var isMasterLocked: Boolean
            get() = prefs.getBoolean("master_locked", false)
            set(value) = prefs.edit().putBoolean("master_locked", value).apply()

        var activeButtonCount: Int
            get() = prefs.getInt("active_count", 3).coerceIn(1, 4)
            set(value) = prefs.edit().putInt("active_count", value.coerceIn(1, 4)).apply()

        fun getSequenceButton(id: Int): HudButtonState {
            val defaultX = 220 + (id - 1) * 140
            val defaultY = 260
            return HudButtonState(
                id = id,
                x = prefs.getInt("btn_${id}_x", defaultX),
                y = prefs.getInt("btn_${id}_y", defaultY),
                delayMs = prefs.getLong("btn_${id}_delay", 45L),
                isLocked = prefs.getBoolean("btn_${id}_locked", false)
            )
        }

        fun saveSequenceButton(state: HudButtonState) {
            prefs.edit()
                .putInt("btn_${state.id}_x", state.x)
                .putInt("btn_${state.id}_y", state.y)
                .putLong("btn_${state.id}_delay", state.delayMs.coerceAtLeast(0L))
                .putBoolean("btn_${state.id}_locked", state.isLocked)
                .apply()
        }
    }

    private data class SequenceButtonHolder(
        val state: HudButtonState,
        val container: FrameLayout,
        val mainCircle: TextView,
        val removeBadge: TextView,
        val layoutParams: WindowManager.LayoutParams,
        var lockToggleRunnable: Runnable? = null
    )

    private lateinit var windowManager: WindowManager
    private lateinit var configStore: HudConfigStore
    private lateinit var touchController: ShizukuTouchController

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sequenceRunnables = mutableListOf<Runnable>()

    private var topBarView: LinearLayout? = null
    private var topBarParams: WindowManager.LayoutParams? = null
    private var btnMasterLock: TextView? = null

    private var holdButtonView: TextView? = null
    private var holdButtonParams: WindowManager.LayoutParams? = null

    private val sequenceHolders = mutableMapOf<Int, SequenceButtonHolder>()
    private var timingDialog: AlertDialog? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        configStore = HudConfigStore(this)
        touchController = ShizukuTouchController(this)
        touchController.bind()

        startAsSpecialUseForegroundService()
        createTopControlBar()
        createHoldDragButton()
        rebuildSequenceButtons()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        touchController.bind()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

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

    private fun overlayLayoutType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun getScreenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    // -------------------------------------------------------------------------
    // 1. Top HUD Bar ("⏱️ Time" and "🔓 B4" / "🔒 B4")
    // -------------------------------------------------------------------------
    private fun createTopControlBar() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC111827"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#374151"))
            }
        }

        val btnTime = TextView(this).apply {
            text = "⏱️ Time"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F8FAFC"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener {
                openTimingDialog()
            }
        }

        val lockBtn = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                toggleMasterLock()
            }
        }

        val lockParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = dp(6)
        }

        bar.addView(btnTime)
        bar.addView(lockBtn, lockParams)

        val (screenW, _) = getScreenBounds()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW - dp(175)).coerceAtLeast(dp(12))
            y = dp(16)
        }

        topBarView = bar
        topBarParams = params
        btnMasterLock = lockBtn
        updateMasterLockVisuals()

        windowManager.addView(bar, params)
    }

    private fun toggleMasterLock() {
        cancelPendingSequence()
        val hp = holdButtonParams
        val hv = holdButtonView
        if (hp != null && hv != null) {
            val targetX = hp.x + (hv.width / 2f)
            val targetY = (hp.y - dp(8)).coerceAtLeast(10).toFloat()
            touchController.releaseIfHolding(targetX, targetY)
        }

        configStore.isMasterLocked = !configStore.isMasterLocked
        if (configStore.isMasterLocked) {
            touchController.bind()
        }
        updateMasterLockVisuals()
        updateHoldButtonVisuals()
        Toast.makeText(
            this,
            if (configStore.isMasterLocked) "HUD Locked (Live Trigger Ready)" else "HUD Unlocked (Drag to Position)",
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
                cornerRadius = dp(14).toFloat()
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2. Primary "HOLD\nDRAG" Button
    // -------------------------------------------------------------------------
    private fun createHoldDragButton() {
        val sizePx = dp(68)
        val (screenW, screenH) = getScreenBounds()

        val button = TextView(this).apply {
            text = "HOLD\nDRAG"
            gravity = Gravity.CENTER
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = configStore.holdButtonX.coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
            y = configStore.holdButtonY.coerceIn(0, (screenH - sizePx).coerceAtLeast(0))
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var activePointerId = MotionEvent.INVALID_POINTER_ID

        button.setOnTouchListener { v, event ->
            // Anti-Loop Guard: Injected/synthetic touches ko ignore karein
            if (event.deviceId <= 0) return@setOnTouchListener false

            val locked = configStore.isMasterLocked

            if (!locked) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        activePointerId = event.getPointerId(0)
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val (maxW, maxH) = getScreenBounds()
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        params.x = (initialX + dx).coerceIn(0, (maxW - v.width).coerceAtLeast(0))
                        params.y = (initialY + dy).coerceIn(0, (maxH - v.height).coerceAtLeast(0))
                        windowManager.updateViewLayout(v, params)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        configStore.holdButtonX = params.x
                        configStore.holdButtonY = params.y
                        true
                    }
                    else -> false
                }
            } else {
                // Button ke theek bahar (8dp upar) touch inject karein taaki overlay touch block na kare
                val baseTargetX = params.x + (v.width / 2f)
                val baseTargetY = (params.y - dp(8)).coerceAtLeast(10).toFloat()

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        cancelPendingSequence()

                        activePointerId = event.getPointerId(0)
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY

                        v.alpha = 0.95f
                        touchController.injectDown(baseTargetX, baseTargetY)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val pointerIndex = event.findPointerIndex(activePointerId)
                        if (pointerIndex >= 0) {
                            val dragDx = event.rawX - initialTouchX
                            val dragDy = event.rawY - initialTouchY
                            touchController.injectMove(baseTargetX + dragDx, baseTargetY + dragDy)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val dragDx = event.rawX - initialTouchX
                        val dragDy = event.rawY - initialTouchY

                        v.alpha = 0.82f
                        activePointerId = MotionEvent.INVALID_POINTER_ID

                        touchController.injectUp(baseTargetX + dragDx, baseTargetY + dragDy)
                        executeLockedSequenceOnce()
                        true
                    }
                    else -> false
                }
            }
        }

        holdButtonView = button
        holdButtonParams = params
        updateHoldButtonVisuals()
        windowManager.addView(button, params)
    }

    private fun updateHoldButtonVisuals() {
        val locked = configStore.isMasterLocked
        holdButtonView?.apply {
            alpha = 0.82f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    if (locked) Color.parseColor("#DC2626") else Color.parseColor("#2563EB")
                )
                setStroke(
                    dp(2),
                    if (locked) Color.parseColor("#FCA5A5") else Color.parseColor("#93C5FD")
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Programmable Sequence Buttons (B1..B4)
    // -------------------------------------------------------------------------
    private fun rebuildSequenceButtons() {
        sequenceHolders.values.forEach { holder ->
            holder.lockToggleRunnable?.let { mainHandler.removeCallbacks(it) }
            try {
                windowManager.removeView(holder.container)
            } catch (_: Throwable) {
            }
        }
        sequenceHolders.clear()

        val count = configStore.activeButtonCount.coerceIn(1, 4)
        for (id in 1..count) {
            val state = configStore.getSequenceButton(id)
            addSequenceButtonView(state, count)
        }
    }

    private fun addSequenceButtonView(state: HudButtonState, totalCount: Int) {
        val containerSize = dp(56)
        val circleSize = dp(46)
        val badgeSize = dp(18)
        val (screenW, screenH) = getScreenBounds()

        val container = FrameLayout(this)

        val circle = TextView(this).apply {
            text = "B${state.id}"
            gravity = Gravity.CENTER
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }

        val circleParams = FrameLayout.LayoutParams(circleSize, circleSize).apply {
            gravity = Gravity.BOTTOM or Gravity.START
        }

        val removeBadge = TextView(this).apply {
            text = "−"
            gravity = Gravity.CENTER
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EF4444"))
                setStroke(dp(1), Color.WHITE)
            }
        }

        val badgeParams = FrameLayout.LayoutParams(badgeSize, badgeSize).apply {
            gravity = Gravity.TOP or Gravity.END
        }

        container.addView(circle, circleParams)
        container.addView(removeBadge, badgeParams)

        val winParams = WindowManager.LayoutParams(
            containerSize,
            containerSize,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = state.x.coerceIn(0, (screenW - containerSize).coerceAtLeast(0))
            y = state.y.coerceIn(0, (screenH - containerSize).coerceAtLeast(0))
        }

        val holder = SequenceButtonHolder(
            state = state,
            container = container,
            mainCircle = circle,
            removeBadge = removeBadge,
            layoutParams = winParams
        )

        updateSequenceButtonVisuals(holder, totalCount)

        removeBadge.setOnClickListener {
            if (holder.state.isLocked) return@setOnClickListener
            val currentCount = configStore.activeButtonCount
            if (currentCount <= 1) {
                Toast.makeText(this, "Minimum 1 button required.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            removeSequenceButton(holder.state.id)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var movedBeyondSlop = false

        circle.setOnTouchListener { _, event ->
            if (event.deviceId <= 0) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = winParams.x
                    initialY = winParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    movedBeyondSlop = false

                    holder.lockToggleRunnable?.let { mainHandler.removeCallbacks(it) }
                    val toggleTask = Runnable {
                        if (!movedBeyondSlop) {
                            holder.state.isLocked = !holder.state.isLocked
                            configStore.saveSequenceButton(holder.state)
                            updateSequenceButtonVisuals(holder, configStore.activeButtonCount)
                            Toast.makeText(
                                this,
                                if (holder.state.isLocked) {
                                    "B${holder.state.id} LOCKED (Active in sequence)"
                                } else {
                                    "B${holder.state.id} UNLOCKED (Drag to move)"
                                },
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    holder.lockToggleRunnable = toggleTask
                    mainHandler.postDelayed(toggleTask, LONG_PRESS_LOCK_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val rawDx = event.rawX - initialTouchX
                    val rawDy = event.rawY - initialTouchY

                    if (!movedBeyondSlop && (abs(rawDx) > MOVE_SLOP_PX || abs(rawDy) > MOVE_SLOP_PX)) {
                        movedBeyondSlop = true
                        holder.lockToggleRunnable?.let { mainHandler.removeCallbacks(it) }
                    }

                    if (!holder.state.isLocked && movedBeyondSlop) {
                        val (maxW, maxH) = getScreenBounds()
                        winParams.x = (initialX + rawDx.toInt())
                            .coerceIn(0, (maxW - containerSize).coerceAtLeast(0))
                        winParams.y = (initialY + rawDy.toInt())
                            .coerceIn(0, (maxH - containerSize).coerceAtLeast(0))
                        windowManager.updateViewLayout(container, winParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holder.lockToggleRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (!holder.state.isLocked) {
                        holder.state.x = winParams.x
                        holder.state.y = winParams.y
                        configStore.saveSequenceButton(holder.state)
                    }
                    true
                }

                else -> false
            }
        }

        sequenceHolders[state.id] = holder
        windowManager.addView(container, winParams)
    }

    private fun updateSequenceButtonVisuals(holder: SequenceButtonHolder, totalCount: Int) {
        val locked = holder.state.isLocked
        holder.mainCircle.apply {
            alpha = 0.85f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    if (locked) Color.parseColor("#059669") else Color.parseColor("#334155")
                )
                setStroke(
                    dp(2),
                    if (locked) Color.parseColor("#6EE7B7") else Color.parseColor("#94A3B8")
                )
            }
        }

        holder.removeBadge.visibility =
            if (!locked && totalCount > 1) View.VISIBLE else View.GONE
    }

    private fun removeSequenceButton(removedId: Int) {
        val oldCount = configStore.activeButtonCount
        if (oldCount <= 1) return

        val remaining = mutableListOf<HudButtonState>()
        for (id in 1..oldCount) {
            if (id != removedId) {
                remaining.add(configStore.getSequenceButton(id))
            }
        }

        val newCount = remaining.size
        configStore.activeButtonCount = newCount
        remaining.forEachIndexed { index, state ->
            configStore.saveSequenceButton(state.copy(id = index + 1))
        }

        rebuildSequenceButtons()
    }

    // -------------------------------------------------------------------------
    // 4. Sequence Execution (Runs ONLY Locked Buttons Once per Release)
    // -------------------------------------------------------------------------
    private fun executeLockedSequenceOnce() {
        cancelPendingSequence()

        val activeCount = configStore.activeButtonCount.coerceIn(1, 4)
        val lockedHolders = (1..activeCount)
            .mapNotNull { sequenceHolders[it] }
            .filter { it.state.isLocked }

        if (lockedHolders.isEmpty()) return

        var cumulativeDelayMs = 0L
        for (holder in lockedHolders) {
            val stepDelay: Long = holder.state.delayMs.coerceAtLeast(0L)
            cumulativeDelayMs += stepDelay

            val tapRunnable = Runnable {
                if (holder.state.isLocked && configStore.isMasterLocked) {
                    val tapX = holder.layoutParams.x + (holder.mainCircle.width / 2f)
                    val tapY = (holder.layoutParams.y - dp(6)).coerceAtLeast(10).toFloat()
                    touchController.injectTap(tapX, tapY)
                }
            }
            sequenceRunnables.add(tapRunnable)
            mainHandler.postDelayed(tapRunnable, cumulativeDelayMs)
        }
    }

    private fun cancelPendingSequence() {
        for (r in sequenceRunnables) {
            mainHandler.removeCallbacks(r)
        }
        sequenceRunnables.clear()
    }

    // -------------------------------------------------------------------------
    // 5. Custom Delay Timing Menu ("⏱️ Time")
    // -------------------------------------------------------------------------
    private fun openTimingDialog() {
        timingDialog?.dismiss()

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }

        val activeCount = configStore.activeButtonCount.coerceIn(1, 4)
        val delayInputs = mutableMapOf<Int, EditText>()

        for (id in 1..activeCount) {
            val state = configStore.getSequenceButton(id)

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }

            val statusTag = if (state.isLocked) "LOCKED" else "UNLOCKED"
            val label = TextView(this).apply {
                text = "B$id ($statusTag) delay (ms):"
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }

            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(state.delayMs.toString())
                setSelection(text.length)
                minWidth = dp(90)
                gravity = Gravity.CENTER
            }

            delayInputs[id] = input
            row.addView(label)
            row.addView(input)
            root.addView(row)
        }

        val addBtn = Button(this).apply {
            text = "+ Add Button ($activeCount/4)"
            isEnabled = activeCount < 4
            setOnClickListener {
                val current = configStore.activeButtonCount
                if (current < 4) {
                    delayInputs.forEach { (id, editText) ->
                        val parsed = editText.text.toString().toLongOrNull() ?: 45L
                        val st = configStore.getSequenceButton(id)
                        configStore.saveSequenceButton(st.copy(delayMs = parsed.coerceAtLeast(0L)))
                    }
                    configStore.activeButtonCount = current + 1
                    rebuildSequenceButtons()
                    openTimingDialog()
                }
            }
        }

        val addParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(12)
        }
        root.addView(addBtn, addParams)
        scroll.addView(root)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Sequence Timing (ms)")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                delayInputs.forEach { (id, editText) ->
                    val parsed = editText.text.toString().toLongOrNull() ?: 0L
                    val st = configStore.getSequenceButton(id)
                    val updated = st.copy(delayMs = parsed.coerceAtLeast(0L))
                    configStore.saveSequenceButton(updated)
                    sequenceHolders[id]?.state?.delayMs = updated.delayMs
                }
                Toast.makeText(this, "Sequence delays saved.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .create()

        dialog.window?.setType(overlayLayoutType())
        timingDialog = dialog
        dialog.show()
    }

    // -------------------------------------------------------------------------
    // 6. Orientation & Lifecycle Safety
    // -------------------------------------------------------------------------
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clampAllViewsToBounds()
    }

    private fun clampAllViewsToBounds() {
        val (screenW, screenH) = getScreenBounds()

        val bar = topBarView
        val barParams = topBarParams
        if (bar != null && barParams != null) {
            val w = if (bar.width > 0) bar.width else dp(170)
            val h = if (bar.height > 0) bar.height else dp(42)
            barParams.x = barParams.x.coerceIn(0, (screenW - w).coerceAtLeast(0))
            barParams.y = barParams.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
            try {
                windowManager.updateViewLayout(bar, barParams)
            } catch (_: Throwable) {
            }
        }

        val hv = holdButtonView
        val hp = holdButtonParams
        if (hv != null && hp != null) {
            val w = if (hv.width > 0) hv.width else dp(68)
            val h = if (hv.height > 0) hv.height else dp(68)
            hp.x = hp.x.coerceIn(0, (screenW - w).coerceAtLeast(0))
            hp.y = hp.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
            configStore.holdButtonX = hp.x
            configStore.holdButtonY = hp.y
            try {
                windowManager.updateViewLayout(hv, hp)
            } catch (_: Throwable) {
            }
        }

        sequenceHolders.values.forEach { holder ->
            val w = if (holder.container.width > 0) holder.container.width else dp(56)
            val h = if (holder.container.height > 0) holder.container.height else dp(56)
            holder.layoutParams.x =
                holder.layoutParams.x.coerceIn(0, (screenW - w).coerceAtLeast(0))
            holder.layoutParams.y =
                holder.layoutParams.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
            holder.state.x = holder.layoutParams.x
            holder.state.y = holder.layoutParams.y
            configStore.saveSequenceButton(holder.state)
            try {
                windowManager.updateViewLayout(holder.container, holder.layoutParams)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onDestroy() {
        cancelPendingSequence()
        timingDialog?.dismiss()
        timingDialog = null

        val hp = holdButtonParams
        val hv = holdButtonView
        if (hp != null && hv != null) {
            val targetX = hp.x + (hv.width / 2f)
            val targetY = (hp.y - dp(8)).coerceAtLeast(10).toFloat()
            touchController.releaseIfHolding(targetX, targetY)
        }

        sequenceHolders.values.forEach { holder ->
            holder.lockToggleRunnable?.let { mainHandler.removeCallbacks(it) }
            try {
                windowManager.removeView(holder.container)
            } catch (_: Throwable) {
            }
        }
        sequenceHolders.clear()

        holdButtonView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        holdButtonView = null

        topBarView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        topBarView = null

        mainHandler.removeCallbacksAndMessages(null)
        touchController.destroy()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
