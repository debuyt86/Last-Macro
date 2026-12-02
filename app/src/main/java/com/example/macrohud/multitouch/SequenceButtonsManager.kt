package com.example.macrohud.multitouch

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class SequenceButtonsManager(
    private val context: Context,
    private val helper: MultiTouchWindowHelper,
    private val configStore: HudConfigStore,
    private val onInjectTap: (Float, Float) -> Unit
) {
    companion object {
        private const val LONG_PRESS_LOCK_MS = 4500L
        private const val MOVE_SLOP_PX = 18f
    }

    private data class SequenceButtonHolder(
        val state: HudButtonState,
        val container: FrameLayout,
        val mainCircle: TextView,
        val removeBadge: TextView,
        val layoutParams: WindowManager.LayoutParams,
        var lockToggleRunnable: Runnable? = null
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sequenceHolders = mutableMapOf<Int, SequenceButtonHolder>()
    private val sequenceRunnables = mutableListOf<Runnable>()
    private var timingDialog: AlertDialog? = null

    fun rebuild() {
        sequenceHolders.values.forEach { holder ->
            holder.lockToggleRunnable?.let { mainHandler.removeCallbacks(it) }
            try {
                helper.windowManager.removeView(holder.container)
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
        val containerSize = helper.dp(56)
        val circleSize = helper.dp(46)
        val badgeSize = helper.dp(18)
        val (screenW, screenH) = helper.getScreenBounds()

        val container = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }

        val circle = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }

        val circleParams = FrameLayout.LayoutParams(circleSize, circleSize).apply {
            gravity = Gravity.BOTTOM or Gravity.START
        }

        val removeBadge = TextView(context).apply {
            text = "−"
            gravity = Gravity.CENTER
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EF4444"))
                setStroke(helper.dp(1), Color.WHITE)
            }
        }

        val badgeParams = FrameLayout.LayoutParams(badgeSize, badgeSize).apply {
            gravity = Gravity.TOP or Gravity.END
        }

        container.addView(circle, circleParams)
        container.addView(removeBadge, badgeParams)

        val winParams = helper.createMultiTouchParams(
            width = containerSize,
            height = containerSize,
            touchable = !configStore.isMasterLocked
        ).apply {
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

        updateButtonVisuals(holder, totalCount)

        removeBadge.setOnClickListener {
            if (holder.state.isLocked || configStore.isMasterLocked) return@setOnClickListener
            if (configStore.activeButtonCount <= 1) {
                Toast.makeText(context, "Minimum 1 button required.", Toast.LENGTH_SHORT).show()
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
            if (event.deviceId <= 0 || configStore.isMasterLocked) return@setOnTouchListener false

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
                            updateButtonVisuals(holder, configStore.activeButtonCount)
                            Toast.makeText(
                                context,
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
                        val (maxW, maxH) = helper.getScreenBounds()
                        winParams.x = (initialX + rawDx.toInt())
                            .coerceIn(0, (maxW - containerSize).coerceAtLeast(0))
                        winParams.y = (initialY + rawDy.toInt())
                            .coerceIn(0, (maxH - containerSize).coerceAtLeast(0))
                        helper.windowManager.updateViewLayout(container, winParams)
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
        helper.windowManager.addView(container, winParams)
    }

    fun updateTouchability() {
        val masterLocked = configStore.isMasterLocked
        sequenceHolders.values.forEach { holder ->
            if (masterLocked) {
                holder.layoutParams.flags =
                    holder.layoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                holder.layoutParams.flags =
                    holder.layoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            if (holder.container.isAttachedToWindow) {
                try {
                    helper.windowManager.updateViewLayout(holder.container, holder.layoutParams)
                } catch (_: Throwable) {
                }
            }
            updateButtonVisuals(holder, configStore.activeButtonCount)
        }
    }

    private fun updateButtonVisuals(holder: SequenceButtonHolder, totalCount: Int) {
        val locked = holder.state.isLocked
        val masterLocked = configStore.isMasterLocked
        val isB2ReleaseMode = (holder.state.id == 2 && configStore.isB2ReleaseTapEnabled)

        holder.mainCircle.apply {
            text = if (isB2ReleaseMode) "B2\nREL" else "B${holder.state.id}"
            alpha = if (masterLocked) 0.72f else 0.88f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    when {
                        locked && isB2ReleaseMode -> Color.parseColor("#0284C7")
                        locked -> Color.parseColor("#059669")
                        else -> Color.parseColor("#334155")
                    }
                )
                setStroke(
                    helper.dp(2),
                    when {
                        locked && isB2ReleaseMode -> Color.parseColor("#7DD3FC")
                        locked -> Color.parseColor("#6EE7B7")
                        else -> Color.parseColor("#94A3B8")
                    }
                )
            }
        }

        holder.removeBadge.visibility =
            if (!locked && !masterLocked && totalCount > 1) View.VISIBLE else View.GONE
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

        configStore.activeButtonCount = remaining.size
        remaining.forEachIndexed { index, state ->
            configStore.saveSequenceButton(state.copy(id = index + 1))
        }
        rebuild()
    }

    private fun animateButtonFire(holder: SequenceButtonHolder) {
        val circle = holder.mainCircle
        circle.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#FACC15"))
            setStroke(helper.dp(3), Color.WHITE)
        }
        circle.setTextColor(Color.parseColor("#0F172A"))

        val grow = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(circle, View.SCALE_X, 1.0f, 1.32f),
                ObjectAnimator.ofFloat(circle, View.SCALE_Y, 1.0f, 1.32f)
            )
            duration = 90L
        }
        val shrink = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(circle, View.SCALE_X, 1.32f, 1.0f),
                ObjectAnimator.ofFloat(circle, View.SCALE_Y, 1.32f, 1.0f)
            )
            duration = 160L
            interpolator = OvershootInterpolator(1.6f)
        }

        AnimatorSet().apply {
            playSequentially(grow, shrink)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    circle.setTextColor(Color.WHITE)
                    updateButtonVisuals(holder, configStore.activeButtonCount)
                }
            })
            start()
        }
    }

    private fun fireSingleButton(holder: SequenceButtonHolder) {
        if (!holder.state.isLocked || !configStore.isMasterLocked) return
        val loc = IntArray(2)
        holder.mainCircle.getLocationOnScreen(loc)
        val tapX = loc[0] + (holder.mainCircle.width / 2f)
        val tapY = loc[1] + (holder.mainCircle.height / 2f)

        animateButtonFire(holder)
        helper.spawnTouchRipple(tapX, tapY, Color.parseColor("#38BDF8"))
        onInjectTap(tapX, tapY)
    }

    /**
     * Trigger PRESS (ACTION_DOWN) par call hota hai:
     * Agar B2 Release Tap ON hai, toh B1 turant Press par tap hoga (GG Game Space style).
     */
    fun executeOnPress() {
        cancelPendingSequence()

        if (!configStore.isMasterLocked || !configStore.isB2ReleaseTapEnabled) return

        val b1Holder = sequenceHolders[1] ?: return
        if (!b1Holder.state.isLocked) return

        val delayMs = b1Holder.state.delayMs.coerceAtLeast(0L)
        if (delayMs == 0L) {
            fireSingleButton(b1Holder)
        } else {
            val tapRunnable = Runnable {
                fireSingleButton(b1Holder)
            }
            sequenceRunnables.add(tapRunnable)
            mainHandler.postDelayed(tapRunnable, delayMs)
        }
    }

    /**
     * Trigger RELEASE (ACTION_UP) par call hota hai:
     * - B2 Release Tap ON: B2 (Release Tap) -> B3 -> B4 order mein chalenge.
     * - B2 Release Tap OFF: B1 -> B2 -> B3 -> B4 sab release par chalenge.
     */
    fun executeLockedSequenceOnce() {
        cancelPendingSequence()

        val activeCount = configStore.activeButtonCount.coerceIn(1, 4)
        val startId = if (configStore.isB2ReleaseTapEnabled) 2 else 1

        val lockedHolders = (startId..activeCount)
            .mapNotNull { sequenceHolders[it] }
            .filter { it.state.isLocked }

        if (lockedHolders.isEmpty()) return

        var cumulativeDelayMs = 0L
        for (holder in lockedHolders) {
            val stepDelay: Long = holder.state.delayMs.coerceAtLeast(0L)
            cumulativeDelayMs += stepDelay

            val tapRunnable = Runnable {
                fireSingleButton(holder)
            }
            sequenceRunnables.add(tapRunnable)
            mainHandler.postDelayed(tapRunnable, cumulativeDelayMs)
        }
    }

    fun cancelPendingSequence() {
        for (r in sequenceRunnables) {
            mainHandler.removeCallbacks(r)
        }
        sequenceRunnables.clear()
    }

    fun openTimingDialog() {
        timingDialog?.dismiss()

        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(helper.dp(20), helper.dp(16), helper.dp(20), helper.dp(8))
        }

        // GG Game Space B2 Release Tap Mode Toggle
        val cbReleaseTap = CheckBox(context).apply {
            text = "B2 Release Tap Mode (Press: B1 | Release: B2→B3→B4)"
            isChecked = configStore.isB2ReleaseTapEnabled
            textSize = 13f
            setPadding(0, 0, 0, helper.dp(10))
        }
        root.addView(cbReleaseTap)

        val activeCount = configStore.activeButtonCount.coerceIn(1, 4)
        val delayInputs = mutableMapOf<Int, EditText>()

        for (id in 1..activeCount) {
            val state = configStore.getSequenceButton(id)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, helper.dp(6), 0, helper.dp(6))
            }

            val roleTag = when {
                id == 1 && cbReleaseTap.isChecked -> "PRESS"
                id == 2 && cbReleaseTap.isChecked -> "RELEASE"
                else -> if (state.isLocked) "LOCKED" else "UNLOCKED"
            }

            val label = TextView(context).apply {
                text = "B$id ($roleTag) delay (ms):"
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }

            val input = EditText(context).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(state.delayMs.toString())
                setSelection(text.length)
                minWidth = helper.dp(90)
                gravity = Gravity.CENTER
            }

            delayInputs[id] = input
            row.addView(label)
            row.addView(input)
            root.addView(row)
        }

        val addBtn = Button(context).apply {
            text = "+ Add Button ($activeCount/4)"
            isEnabled = activeCount < 4
            setOnClickListener {
                val current = configStore.activeButtonCount
                if (current < 4) {
                    configStore.isB2ReleaseTapEnabled = cbReleaseTap.isChecked
                    delayInputs.forEach { (id, editText) ->
                        val parsed = editText.text.toString().toLongOrNull() ?: 45L
                        val st = configStore.getSequenceButton(id)
                        configStore.saveSequenceButton(st.copy(delayMs = parsed.coerceAtLeast(0L)))
                    }
                    configStore.activeButtonCount = current + 1
                    rebuild()
                    openTimingDialog()
                }
            }
        }

        val addParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = helper.dp(12)
        }
        root.addView(addBtn, addParams)
        scroll.addView(root)

        val dialog = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Sequence Timing & B2 Release")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                configStore.isB2ReleaseTapEnabled = cbReleaseTap.isChecked
                delayInputs.forEach { (id, editText) ->
                    val parsed = editText.text.toString().toLongOrNull() ?: 0L
                    val st = configStore.getSequenceButton(id)
                    val updated = st.copy(delayMs = parsed.coerceAtLeast(0L))
                    configStore.saveSequenceButton(updated)
                    sequenceHolders[id]?.let { holder ->
                        holder.state.delayMs = updated.delayMs
                        updateButtonVisuals(holder, configStore.activeButtonCount)
                    }
                }
                Toast.makeText(
                    context,
                    if (configStore.isB2ReleaseTapEnabled) {
                        "Saved: B2 Release Tap ON"
                    } else {
                        "Saved: Standard Sequence Mode"
                    },
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .create()

        dialog.window?.setType(helper.overlayLayoutType())
        timingDialog = dialog
        dialog.show()
    }

    fun clampToBounds() {
        val (screenW, screenH) = helper.getScreenBounds()
        sequenceHolders.values.forEach { holder ->
            val w = if (holder.container.width > 0) holder.container.width else helper.dp(56)
            val h = if (holder.container.height > 0) holder.container.height else helper.dp(56)
            holder.layoutParams.x =
                holder.layoutParams.x.coerceIn(0, (screenW - w).coerceAtLeast(0))
            holder.layoutParams.y =
                holder.layoutParams.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
            holder.state.x = holder.layoutParams.x
            holder.state.y = holder.layoutParams.y
            configStore.saveSequenceButton(holder.state)
            try {
                helper.windowManager.updateViewLayout(holder.container, holder.layoutParams)
            } catch (_: Throwable) {
            }
        }
    }

    fun destroy() {
        cancelPendingSequence()
        timingDialog?.dismiss()
        timingDialog = null

        sequenceHolders.values.forEach { holder ->
            holder.lockToggleRunnable?.let { mainHandler.removeCallbacks(it) }
            try {
                helper.windowManager.removeView(holder.container)
            } catch (_: Throwable) {
            }
        }
        sequenceHolders.clear()
        mainHandler.removeCallbacksAndMessages(null)
    }
}
