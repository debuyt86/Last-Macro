package com.example.macrohud

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.InputType
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
import kotlin.math.hypot

class OverlayHudService : Service() {

    companion object {
        private const val CHANNEL_ID = "macrohud_overlay_channel"
        private const val NOTIFICATION_ID = 4041
        private const val MIN_SEQ_BUTTONS = 1
        private const val MAX_SEQ_BUTTONS = 4
        private const val LONG_PRESS_LOCK_MS = 4500L
        private const val PREFS_NAME = "macrohud_prefs"
    }

    private data class FloatingNode(
        val view: View,
        val params: WindowManager.LayoutParams,
        val widthPx: Int,
        val heightPx: Int
    )

    private data class SequenceButtonState(
        val id: Int, // 1..4 -> B1..B4
        var delayMs: Long = 100L,
        var isLocked: Boolean = false,
        var node: FloatingNode? = null,
        var circleView: TextView? = null,
        var removeBadge: TextView? = null
    )

    private lateinit var windowManager: WindowManager
    private lateinit var touchController: ShizukuTouchController
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeSequenceRunnables = mutableListOf<Runnable>()

    private var isMainHoldLocked = false
    private var isHoldingFire = false
    private var lastInjectedX = 0f
    private var lastInjectedY = 0f

    private var topBarNode: FloatingNode? = null
    private var lockToggleBtn: TextView? = null
    private var holdDragNode: FloatingNode? = null
    private var holdDragView: TextView? = null
    private var timingDialog: AlertDialog? = null

    private val sequenceButtons = LinkedHashMap<Int, SequenceButtonState>()
    private var touchSlopPx = 18

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        touchSlopPx = ViewConfiguration.get(this).scaledTouchSlop
        touchController = ShizukuTouchController(this)
        touchController.bind()

        startForegroundNotification()
        setupTopBar()
        setupHoldDragButton()
        setupDefaultSequenceButtons()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MacroHUD Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MacroHUD Active")
            .setContentText("Floating HUD overlay is running")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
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

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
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

    private fun createOverlayParams(x: Int, y: Int, w: Int, h: Int): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        return WindowManager.LayoutParams(
            w,
            h,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun makePillDrawable(fillColor: Int, strokeColor: Int, radiusDp: Int = 18): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fillColor)
            setStroke(dp(2), strokeColor)
        }
    }

    private fun makeCircleDrawable(fillColor: Int, strokeColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            setStroke(dp(2), strokeColor)
        }
    }

    // -------------------------------------------------------------------------
    // Top HUD Control Bar ("⏱️ Time" & "🔓 B4" / "🔒 B4")
    // -------------------------------------------------------------------------
    private fun setupTopBar() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        val timeBtn = TextView(this).apply {
            text = "⏱️ Time"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = makePillDrawable(Color.parseColor("#CC1E222B"), Color.parseColor("#00E5FF"))
            setOnClickListener { openTimingDialog() }
        }

        val lockBtn = TextView(this).apply {
            text = "🔓 B4"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = makePillDrawable(Color.parseColor("#CC1E222B"), Color.parseColor("#FFB300"))
            setOnClickListener { toggleMainHoldLock() }
        }
        lockToggleBtn = lockBtn

        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(1))
        }

        container.addView(timeBtn)
        container.addView(spacer)
        container.addView(lockBtn)

        val width = dp(164)
        val height = dp(42)
        val (screenW, _) = getScreenBounds()
        val params = createOverlayParams(
            x = (screenW - width - dp(16)).coerceAtLeast(dp(8)),
            y = dp(36),
            w = width,
            h = height
        )

        windowManager.addView(container, params)
        topBarNode = FloatingNode(container, params, width, height)
    }

    private fun toggleMainHoldLock() {
        isMainHoldLocked = !isMainHoldLocked
        cancelPendingSequence()

        if (!isMainHoldLocked && isHoldingFire) {
            isHoldingFire = false
            touchController.injectUp(lastInjectedX, lastInjectedY)
        }

        lockToggleBtn?.apply {
            text = if (isMainHoldLocked) "🔒 B4" else "🔓 B4"
            background = makePillDrawable(
                if (isMainHoldLocked) Color.parseColor("#CC1B5E20") else Color.parseColor("#CC1E222B"),
                if (isMainHoldLocked) Color.parseColor("#00E676") else Color.parseColor("#FFB300")
            )
        }

        updateHoldDragAppearance()
        Toast.makeText(
            this,
            if (isMainHoldLocked) "HOLD DRAG LOCKED (Active)" else "HOLD DRAG UNLOCKED (Move Mode)",
            Toast.LENGTH_SHORT
        ).show()
    }

    // -------------------------------------------------------------------------
    // Main "HOLD\nDRAG" Floating Fire Trigger Button
    // -------------------------------------------------------------------------
    @SuppressLint("ClickableViewAccessibility")
    private fun setupHoldDragButton() {
        val size = dp(68)
        val (screenW, screenH) = getScreenBounds()
        val params = createOverlayParams(
            x = (screenW * 0.78f).toInt().coerceIn(0, (screenW - size).coerceAtLeast(0)),
            y = (screenH * 0.65f).toInt().coerceIn(0, (screenH - size).coerceAtLeast(0)),
            w = size,
            h = size
        )

        val btn = TextView(this).apply {
            text = "HOLD\nDRAG"
            textSize = 11f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        holdDragView = btn
        updateHoldDragAppearance()

        var initialParamX = 0
        var initialParamY = 0
        var initialRawX = 0f
        var initialRawY = 0f
        var anchorCenterX = 0f
        var anchorCenterY = 0f

        btn.setOnTouchListener { _, event ->
            if (!isMainHoldLocked) {
                // UNLOCKED MODE: Position freely, never inject or run macros
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initialParamX = params.x
                        initialParamY = params.y
                        initialRawX = event.rawX
                        initialRawY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val (sw, sh) = getScreenBounds()
                        params.x = (initialParamX + (event.rawX - initialRawX).toInt())
                            .coerceIn(0, (sw - size).coerceAtLeast(0))
                        params.y = (initialParamY + (event.rawY - initialRawY).toInt())
                            .coerceIn(0, (sh - size).coerceAtLeast(0))
                        safeUpdateViewLayout(btn, params)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            } else {
                // LOCKED MODE: Live hold/drag injection + one-shot sequence on release
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        cancelPendingSequence()
                        initialRawX = event.rawX
                        initialRawY = event.rawY
                        anchorCenterX = params.x + size / 2f
                        anchorCenterY = params.y + size / 2f
                        lastInjectedX = anchorCenterX
                        lastInjectedY = anchorCenterY
                        isHoldingFire = true
                        touchController.injectDown(lastInjectedX, lastInjectedY)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (isHoldingFire) {
                            val dx = event.rawX - initialRawX
                            val dy = event.rawY - initialRawY
                            val (sw, sh) = getScreenBounds()
                            lastInjectedX = (anchorCenterX + dx).coerceIn(0f, sw.toFloat())
                            lastInjectedY = (anchorCenterY + dy).coerceIn(0f, sh.toFloat())
                            touchController.injectMove(lastInjectedX, lastInjectedY)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (isHoldingFire) {
                            isHoldingFire = false
                            touchController.injectUp(lastInjectedX, lastInjectedY)
                            triggerLockedSequenceOnce()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        windowManager.addView(btn, params)
        holdDragNode = FloatingNode(btn, params, size, size)
    }

    private fun updateHoldDragAppearance() {
        holdDragView?.background = if (isMainHoldLocked) {
            makeCircleDrawable(Color.parseColor("#99D50000"), Color.parseColor("#FF5252"))
        } else {
            makeCircleDrawable(Color.parseColor("#99263238"), Color.parseColor("#FFB300"))
        }
    }

    // -------------------------------------------------------------------------
    // Programmable Sequence Buttons (B1 to B4)
    // -------------------------------------------------------------------------
    private fun setupDefaultSequenceButtons() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        for (id in 1..3) {
            val savedDelay = prefs.getLong("delay_b$id", 100L)
            addSequenceButton(id, savedDelay)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addSequenceButton(id: Int, initialDelayMs: Long = 100L): Boolean {
        if (sequenceButtons.size >= MAX_SEQ_BUTTONS || sequenceButtons.containsKey(id)) {
            return false
        }

        val containerSize = dp(58)
        val circleSize = dp(48)
        val badgeSize = dp(20)
        val (screenW, screenH) = getScreenBounds()

        val startX = (screenW * (0.25f + (id - 1) * 0.14f)).toInt()
            .coerceIn(0, (screenW - containerSize).coerceAtLeast(0))
        val startY = (screenH * 0.45f).toInt()
            .coerceIn(0, (screenH - containerSize).coerceAtLeast(0))

        val root = FrameLayout(this)

        val circle = TextView(this).apply {
            text = "B$id"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = makeCircleDrawable(Color.parseColor("#AA1E222B"), Color.parseColor("#00E5FF"))
        }
        val circleLp = FrameLayout.LayoutParams(circleSize, circleSize).apply {
            gravity = Gravity.BOTTOM or Gravity.START
        }
        root.addView(circle, circleLp)

        val removeBadge = TextView(this).apply {
            text = "−"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = makeCircleDrawable(Color.parseColor("#E53935"), Color.WHITE)
            setOnClickListener { removeSequenceButton(id) }
        }
        val badgeLp = FrameLayout.LayoutParams(badgeSize, badgeSize).apply {
            gravity = Gravity.TOP or Gravity.END
        }
        root.addView(removeBadge, badgeLp)

        val params = createOverlayParams(startX, startY, containerSize, containerSize)
        val node = FloatingNode(root, params, containerSize, containerSize)

        val state = SequenceButtonState(
            id = id,
            delayMs = initialDelayMs,
            isLocked = false,
            node = node,
            circleView = circle,
            removeBadge = removeBadge
        )

        var downParamX = 0
        var downParamY = 0
        var downRawX = 0f
        var downRawY = 0f
        var longPressTriggered = false
        var movedBeyondSlop = false

        val longPressRunnable = Runnable {
            if (!movedBeyondSlop) {
                longPressTriggered = true
                state.isLocked = !state.isLocked
                updateSequenceButtonAppearance(state)
                Toast.makeText(
                    this,
                    if (state.isLocked) "B${state.id} LOCKED" else "B${state.id} UNLOCKED",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        circle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downParamX = params.x
                    downParamY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    longPressTriggered = false
                    movedBeyondSlop = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_LOCK_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!movedBeyondSlop && hypot(dx.toDouble(), dy.toDouble()) > touchSlopPx) {
                        movedBeyondSlop = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (!state.isLocked && movedBeyondSlop) {
                        val (sw, sh) = getScreenBounds()
                        params.x = (downParamX + dx.toInt())
                            .coerceIn(0, (sw - containerSize).coerceAtLeast(0))
                        params.y = (downParamY + dy.toInt())
                            .coerceIn(0, (sh - containerSize).coerceAtLeast(0))
                        safeUpdateViewLayout(root, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    longPressTriggered
                }
                else -> false
            }
        }

        windowManager.addView(root, params)
        sequenceButtons[id] = state
        return true
    }

    private fun updateSequenceButtonAppearance(state: SequenceButtonState) {
        if (state.isLocked) {
            state.circleView?.background = makeCircleDrawable(
                Color.parseColor("#B31B5E20"),
                Color.parseColor("#00E676")
            )
            state.removeBadge?.visibility = View.GONE
        } else {
            state.circleView?.background = makeCircleDrawable(
                Color.parseColor("#AA1E222B"),
                Color.parseColor("#00E5FF")
            )
            state.removeBadge?.visibility = View.VISIBLE
        }
    }

    private fun removeSequenceButton(id: Int) {
        if (sequenceButtons.size <= MIN_SEQ_BUTTONS) {
            Toast.makeText(this, "At least 1 sequence button is required", Toast.LENGTH_SHORT).show()
            return
        }
        val state = sequenceButtons.remove(id) ?: return
        state.node?.let { safeRemoveView(it.view) }
    }

    // -------------------------------------------------------------------------
    // Post-Release Sequence Execution (Locked Buttons Only, Runs Once)
    // -------------------------------------------------------------------------
    private fun cancelPendingSequence() {
        for (r in activeSequenceRunnables) {
            mainHandler.removeCallbacks(r)
        }
        activeSequenceRunnables.clear()
    }

    private fun triggerLockedSequenceOnce() {
        cancelPendingSequence()

        val lockedButtons = sequenceButtons.values
            .filter { it.isLocked && it.node != null }
            .sortedBy { it.id }

        if (lockedButtons.isEmpty()) return

        var cumulativeDelayMs = 0L
        for (btn in lockedButtons) {
            val node = btn.node ?: continue
            val tapX = node.params.x + dp(24).toFloat()
            val tapY = node.params.y + node.heightPx - dp(24).toFloat()

            val stepRunnable = Runnable {
                if (isMainHoldLocked && btn.isLocked) {
                    touchController.injectTap(tapX, tapY)
                }
            }
            activeSequenceRunnables.add(stepRunnable)
            mainHandler.postDelayed(stepRunnable, cumulativeDelayMs)
            cumulativeDelayMs += btn.delayMs.coerceAtLeast(0L)
        }
    }

    // -------------------------------------------------------------------------
    // Custom Delay Timing Dialog ("⏱️ Time")
    // -------------------------------------------------------------------------
    private fun openTimingDialog() {
        timingDialog?.dismiss()

        val themedContext = ContextThemeWrapper(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
        val scroll = ScrollView(themedContext)
        val layout = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }
        scroll.addView(layout)

        val inputMap = LinkedHashMap<Int, EditText>()
        val sortedButtons = sequenceButtons.values.sortedBy { it.id }

        for (btn in sortedButtons) {
            val row = LinearLayout(themedContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }

            val label = TextView(themedContext).apply {
                val lockTag = if (btn.isLocked) "🔒" else "🔓"
                text = "B${btn.id} ($lockTag) delay (ms):"
                textSize = 14f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val input = EditText(themedContext).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(btn.delayMs.toString())
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            inputMap[btn.id] = input
            row.addView(label)
            row.addView(input)
            layout.addView(row)
        }

        val addBtn = Button(themedContext).apply {
            text = "+ Add Button (${sequenceButtons.size}/$MAX_SEQ_BUTTONS)"
            isEnabled = sequenceButtons.size < MAX_SEQ_BUTTONS
            setOnClickListener {
                val nextId = (1..MAX_SEQ_BUTTONS).firstOrNull { !sequenceButtons.containsKey(it) }
                if (nextId != null) {
                    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    addSequenceButton(nextId, prefs.getLong("delay_b$nextId", 100L))
                    openTimingDialog()
                }
            }
        }
        layout.addView(addBtn)

        val dialog = AlertDialog.Builder(themedContext)
            .setTitle("Sequence Delays (ms)")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                val editor = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                for ((id, editText) in inputMap) {
                    val parsed = editText.text.toString().toLongOrNull()?.coerceIn(0L, 10000L) ?: 100L
                    sequenceButtons[id]?.delayMs = parsed
                    editor.putLong("delay_b$id", parsed)
                }
                editor.apply()
                Toast.makeText(this, "Delays saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .create()

        dialog.window?.setType(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
        )
        dialog.show()
        timingDialog = dialog
    }

    // -------------------------------------------------------------------------
    // Orientation Clamping & Safe Cleanup
    // -------------------------------------------------------------------------
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val (screenW, screenH) = getScreenBounds()

        fun clampNode(node: FloatingNode?) {
            if (node == null) return
            node.params.x = node.params.x.coerceIn(0, (screenW - node.widthPx).coerceAtLeast(0))
            node.params.y = node.params.y.coerceIn(0, (screenH - node.heightPx).coerceAtLeast(0))
            safeUpdateViewLayout(node.view, node.params)
        }

        clampNode(topBarNode)
        clampNode(holdDragNode)
        sequenceButtons.values.forEach { clampNode(it.node) }
    }

    private fun safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, params)
            }
        } catch (_: Throwable) {
        }
    }

    private fun safeRemoveView(view: View) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.removeViewImmediate(view)
            }
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        cancelPendingSequence()
        mainHandler.removeCallbacksAndMessages(null)

        if (isHoldingFire) {
            isHoldingFire = false
            touchController.injectUp(lastInjectedX, lastInjectedY)
        }

        timingDialog?.dismiss()
        timingDialog = null

        topBarNode?.let { safeRemoveView(it.view) }
        holdDragNode?.let { safeRemoveView(it.view) }
        sequenceButtons.values.forEach { it.node?.let { n -> safeRemoveView(n.view) } }
        sequenceButtons.clear()

        touchController.unbind()
        super.onDestroy()
    }
}
