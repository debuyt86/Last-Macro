package com.example.macrohud

import com.example.macrohud.joystickfix.JoystickSafeInjector
import com.example.macrohud.joystickfix.PassiveTouchMonitor
import java.util.concurrent.Executors
import kotlin.system.exitProcess

class TouchUserService : ITouchService.Stub() {

    private val executor = Executors.newSingleThreadExecutor()
    private val safeInjector = JoystickSafeInjector()
    private val passiveMonitor = PassiveTouchMonitor()

    override fun injectDown(x: Float, y: Float) {
        // Unused in joystick-safe mode
    }

    override fun injectMove(x: Float, y: Float) {
        // Unused in joystick-safe mode
    }

    override fun injectUp(x: Float, y: Float) {
        // Unused in joystick-safe mode
    }

    override fun injectTap(x: Float, y: Float) {
        executor.execute {
            safeInjector.injectJoystickSafeTap(x, y)
        }
    }

    override fun getStatus(): String {
        return safeInjector.statusMessage
    }

    override fun startPassiveMonitor(
        centerX: Float,
        centerY: Float,
        radius: Float,
        screenW: Int,
        screenH: Int,
        rotation: Int
    ): Boolean {
        return passiveMonitor.start(centerX, centerY, radius, screenW, screenH, rotation)
    }

    override fun stopPassiveMonitor() {
        passiveMonitor.stop()
    }

    override fun pollPassiveTriggerEvent(): Int {
        return passiveMonitor.pollEvent()
    }

    override fun destroy() {
        passiveMonitor.stop()
        executor.shutdownNow()
        exitProcess(0)
    }
}
