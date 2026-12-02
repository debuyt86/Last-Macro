package com.example.macrohud.multitouch

import android.content.Context
import android.content.SharedPreferences

data class HudButtonState(
    val id: Int,
    var x: Int,
    var y: Int,
    var delayMs: Long,
    var isLocked: Boolean
)

class HudConfigStore(context: Context) {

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

    // GG Game Space style: ON hone par B1 Press par chalega, aur B2 (Release Tap) -> B3 -> B4 Release par chalenge
    var isB2ReleaseTapEnabled: Boolean
        get() = prefs.getBoolean("b2_release_tap_enabled", true)
        set(value) = prefs.edit().putBoolean("b2_release_tap_enabled", value).apply()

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
