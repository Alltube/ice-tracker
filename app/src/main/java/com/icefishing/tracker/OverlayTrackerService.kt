package com.icefishing.tracker

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.core.app.NotificationCompat

class OverlayTrackerService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var repository: SpinRepository
    private var overlayView: View? = null
    private var captureAnalyzer: ScreenCaptureAnalyzer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val repoListener: () -> Unit = { refreshStats() }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        repository = SpinRepository(this)
        repository.addListener(repoListener)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val dataIntent = getProjectionData(intent)
        val autoLog = intent?.getBooleanExtra(EXTRA_AUTO_LOG, false) ?: false
        val hasProjection = resultCode == Activity.RESULT_OK && dataIntent != null

        startAsForeground(hasProjection)
        showOverlayIfNeeded()

        if (hasProjection && dataIntent != null) {
            if (captureAnalyzer == null) {
                captureAnalyzer = ScreenCaptureAnalyzer(
                    context = this,
                    onStatusUpdate = { status ->
                        mainHandler.post {
                            overlayView?.findViewById<TextView>(R.id.tvOverlayCaptureStatus)?.text = status
                        }
                    },
                    onAutoDetectedOutcome = { outcome ->
                        mainHandler.post { repository.record(outcome) }
                    }
                )
            }
            captureAnalyzer?.autoLogEnabled = autoLog
            captureAnalyzer?.start(resultCode, dataIntent)
        } else {
            overlayView?.findViewById<TextView>(R.id.tvOverlayCaptureStatus)?.text =
                "Overlay-only mode (tap buttons to log)"
        }

        refreshStats()
        return START_STICKY
    }

    @Suppress("DEPRECATION")
    private fun getProjectionData(intent: Intent?): Intent? {
        if (intent == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
    }

    private fun startAsForeground(hasProjection: Boolean) {
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Ice Fishing Tracker Active")
            .setContentText(
                if (hasProjection) "Floating stats & screen capture running"
                else "Floating stats overlay running"
            )
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val type = if (hasProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun showOverlayIfNeeded() {
        if (overlayView != null) return

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_popup, null)
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 30
            y = 160
        }

        attachDragHandler(view.findViewById(R.id.overlayHeader), params, view)

        view.findViewById<Button>(R.id.btnAddLeafWhite).setOnClickListener {
            repository.record(SpinOutcome.LEAF_WHITE)
        }
        view.findViewById<Button>(R.id.btnAddLeafBlue).setOnClickListener {
            repository.record(SpinOutcome.LEAF_BLUE)
        }
        view.findViewById<Button>(R.id.btnAddBlue).setOnClickListener {
            repository.record(SpinOutcome.LIL_BLUES)
        }
        view.findViewById<Button>(R.id.btnAddOrange).setOnClickListener {
            repository.record(SpinOutcome.BIG_ORANGES)
        }
        view.findViewById<Button>(R.id.btnAddRed).setOnClickListener {
            repository.record(SpinOutcome.HUGE_REDS)
        }
        view.findViewById<Button>(R.id.btnOverlayUndo).setOnClickListener {
            repository.undoLast()
        }
        view.findViewById<Button>(R.id.btnOverlayClose).setOnClickListener {
            stopSelf()
        }

        windowManager.addView(view, params)
        overlayView = view
    }

    private fun attachDragHandler(
        dragHandle: View,
        params: WindowManager.LayoutParams,
        rootView: View
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        dragHandle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(rootView, params)
                    true
                }
                else -> false
            }
        }
    }

    private fun refreshStats() {
        mainHandler.post {
            overlayView?.findViewById<TextView>(R.id.tvOverlayStats)?.text =
                repository.buildReport().formatOverlay()
        }
    }

    override fun onDestroy() {
        repository.removeListener(repoListener)
        captureAnalyzer?.stop()
        captureAnalyzer = null
        overlayView?.let { windowManager.removeView(it) }
        overlayView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Ice Fishing Tracker",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val ACTION_STOP = "com.icefishing.tracker.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_AUTO_LOG = "auto_log"
        private const val CHANNEL_ID = "ice_fishing_tracker_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
