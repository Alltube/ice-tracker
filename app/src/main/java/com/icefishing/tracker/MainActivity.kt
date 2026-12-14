package com.icefishing.tracker

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var repository: SpinRepository
    private lateinit var tvStatsSummary: TextView
    private val repoListener: () -> Unit = { runOnUiThread { renderSummary() } }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            startOverlayService(result.resultCode, result.data, autoLog = true)
        } else {
            Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Service runs regardless; notification visibility is optional. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        repository = SpinRepository(this)
        repository.addListener(repoListener)
        tvStatsSummary = findViewById(R.id.tvStatsSummary)

        requestNotificationsIfNeeded()

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Floating pop-up permission already granted", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnStartWithCapture).setOnClickListener {
            if (!ensureOverlayPermission()) return@setOnClickListener
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(manager.createScreenCaptureIntent())
        }

        findViewById<Button>(R.id.btnStartOverlayOnly).setOnClickListener {
            if (!ensureOverlayPermission()) return@setOnClickListener
            startOverlayService(RESULT_CANCELED, null, autoLog = false)
        }

        findViewById<Button>(R.id.btnStopService).setOnClickListener {
            val stopIntent = Intent(this, OverlayTrackerService::class.java).apply {
                action = OverlayTrackerService.ACTION_STOP
            }
            startService(stopIntent)
        }

        findViewById<Button>(R.id.btnClearHistory).setOnClickListener {
            repository.clear()
        }

        renderSummary()
    }

    override fun onResume() {
        super.onResume()
        renderSummary()
    }

    override fun onDestroy() {
        repository.removeListener(repoListener)
        super.onDestroy()
    }

    private fun ensureOverlayPermission(): Boolean {
        if (Settings.canDrawOverlays(this)) return true
        Toast.makeText(this, "Grant floating pop-up permission first", Toast.LENGTH_SHORT).show()
        return false
    }

    private fun startOverlayService(resultCode: Int, data: Intent?, autoLog: Boolean) {
        val intent = Intent(this, OverlayTrackerService::class.java).apply {
            putExtra(OverlayTrackerService.EXTRA_RESULT_CODE, resultCode)
            putExtra(OverlayTrackerService.EXTRA_AUTO_LOG, autoLog)
            if (data != null) {
                putExtra(OverlayTrackerService.EXTRA_RESULT_DATA, data)
            }
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun renderSummary() {
        tvStatsSummary.text = repository.buildReport().formatDashboard()
    }
}
