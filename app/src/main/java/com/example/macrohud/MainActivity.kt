package com.example.macrohud

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_CODE_SHIZUKU = 1001
        private const val REQ_CODE_NOTIFICATIONS = 1002
    }

    private lateinit var tvShizukuServiceStatus: TextView
    private lateinit var tvShizukuPermStatus: TextView
    private lateinit var tvOverlayStatus: TextView

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refreshStatus() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { refreshStatus() }
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQ_CODE_SHIZUKU) {
                runOnUiThread {
                    val msg = if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        "Shizuku permission granted"
                    } else {
                        "Shizuku permission denied"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    refreshStatus()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvShizukuServiceStatus = findViewById(R.id.tvShizukuServiceStatus)
        tvShizukuPermStatus = findViewById(R.id.tvShizukuPermStatus)
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)

        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {
        }

        findViewById<Button>(R.id.btnGrantShizuku).setOnClickListener {
            requestShizukuPermission()
        }

        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener {
            requestOverlayPermission()
        }

        findViewById<Button>(R.id.btnStartHud).setOnClickListener {
            startOverlayService()
        }

        findViewById<Button>(R.id.btnStopHud).setOnClickListener {
            stopService(Intent(this, OverlayHudService::class.java))
            Toast.makeText(this, "MacroHUD stopped", Toast.LENGTH_SHORT).show()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_CODE_NOTIFICATIONS
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun refreshStatus() {
        val shizukuRunning = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }

        val shizukuGranted = if (shizukuRunning) {
            try {
                !Shizuku.isPreV11() &&
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }

        val overlayGranted = Settings.canDrawOverlays(this)

        updateStatusLabel(tvShizukuServiceStatus, shizukuRunning, "CONNECTED", "NOT RUNNING")
        updateStatusLabel(tvShizukuPermStatus, shizukuGranted, "GRANTED", "NOT GRANTED")
        updateStatusLabel(tvOverlayStatus, overlayGranted, "GRANTED", "NOT GRANTED")
    }

    private fun updateStatusLabel(tv: TextView, ok: Boolean, okText: String, failText: String) {
        tv.text = if (ok) okText else failText
        tv.setTextColor(if (ok) Color.parseColor("#00E676") else Color.parseColor("#FF5252"))
    }

    private fun requestShizukuPermission() {
        try {
            if (!Shizuku.pingBinder()) {
                Toast.makeText(
                    this,
                    "Shizuku service is not running. Start Shizuku first.",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
            if (Shizuku.isPreV11()) {
                Toast.makeText(this, "Shizuku v11+ is required.", Toast.LENGTH_LONG).show()
                return
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Shizuku permission already granted", Toast.LENGTH_SHORT).show()
                refreshStatus()
            } else {
                Shizuku.requestPermission(REQ_CODE_SHIZUKU)
            }
        } catch (e: Throwable) {
            Toast.makeText(this, "Shizuku error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestOverlayPermission() {
        if (Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Overlay permission already granted", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun startOverlayService() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow Display Over Other Apps first", Toast.LENGTH_SHORT).show()
            requestOverlayPermission()
            return
        }

        val shizukuReady = try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }

        if (!shizukuReady) {
            Toast.makeText(
                this,
                "Shizuku not connected/granted. HUD will open, but touch injection requires Shizuku.",
                Toast.LENGTH_LONG
            ).show()
        }

        val serviceIntent = Intent(this, OverlayHudService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
        Toast.makeText(this, "MacroHUD started", Toast.LENGTH_SHORT).show()
    }
}
