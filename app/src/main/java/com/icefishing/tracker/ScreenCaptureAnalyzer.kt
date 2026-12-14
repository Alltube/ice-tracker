package com.icefishing.tracker

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread

/**
 * Calibrated directly to the Honor X9c Ice Fishing UI:
 * - Top-right green 7s betting countdown badge: x [0.78..0.95], y [0.06..0.14]
 * - Leftmost recent-result dot in the history strip: x [0.065..0.095], y [0.468..0.492]
 *
 * When the green timer appears ("PLACE YOUR BETS"), the leftmost dot shows the exact
 * outcome of the spin that just ended. It confirms 2 consecutive samples and logs once
 * per betting window.
 */
class ScreenCaptureAnalyzer(
    private val context: Context,
    private val onStatusUpdate: (String) -> Unit,
    private val onAutoDetectedOutcome: ((SpinOutcome) -> Unit)? = null
) {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var lastAnalyzedAtMs = 0L
    private var lastAutoLoggedAtMs = 0L
    private var lastCandidate: SpinOutcome? = null
    private var stableFrames = 0
    private var loggedCurrentRound = false

    var autoLogEnabled = false

    fun start(resultCode: Int, data: Intent) {
        stop()
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mediaProjection = manager.getMediaProjection(resultCode, data) ?: run {
            onStatusUpdate("Capture unavailable")
            return
        }

        val metrics = context.resources.displayMetrics
        val width = (metrics.widthPixels / 2).coerceAtLeast(360)
        val height = (metrics.heightPixels / 2).coerceAtLeast(640)
        val density = metrics.densityDpi

        val thread = HandlerThread("ScreenCaptureAnalyzer").apply { start() }
        val handler = Handler(thread.looper)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastAnalyzedAtMs >= SAMPLE_INTERVAL_MS) {
                    lastAnalyzedAtMs = now
                    inspectSample(image, now)
                }
            } finally {
                image.close()
            }
        }, handler)

        mediaProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                onStatusUpdate("Screen capture stopped")
            }
        }, handler)

        val display = mediaProjection.createVirtualDisplay(
            "IceFishingCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )

        projection = mediaProjection
        virtualDisplay = display
        imageReader = reader
        workerThread = thread
        workerHandler = handler
        onStatusUpdate("Scanning Honor X9c layout (${width}x$height)")
    }

    private fun inspectSample(image: Image, nowMs: Long) {
        val plane = image.planes.firstOrNull() ?: return
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride

        // Verify screen isn't blank (FLAG_SECURE)
        val centerOffset = (image.height / 2) * rowStride + (image.width / 2) * pixelStride
        if (centerOffset + 2 < buffer.limit()) {
            val cr = buffer.get(centerOffset).toInt() and 0xFF
            val cg = buffer.get(centerOffset + 1).toInt() and 0xFF
            val cb = buffer.get(centerOffset + 2).toInt() and 0xFF
            if (cr == 0 && cg == 0 && cb == 0) {
                onStatusUpdate("Blank frame (possible FLAG_SECURE)")
                return
            }
        }

        val isBettingOpen = detectGreenTimerBadge(image, buffer, pixelStride, rowStride)
        if (!isBettingOpen) {
            loggedCurrentRound = false
            stableFrames = 0
            lastCandidate = null
            onStatusUpdate("Spinning / waiting for betting timer")
            return
        }

        // Read the leftmost dot (latest result) in the horizontal history strip
        val xStart = (image.width * 0.065f).toInt().coerceIn(0, image.width - 1)
        val xEnd = (image.width * 0.095f).toInt().coerceIn(xStart + 1, image.width)
        val yStart = (image.height * 0.468f).toInt().coerceIn(0, image.height - 1)
        val yEnd = (image.height * 0.492f).toInt().coerceIn(yStart + 1, image.height)

        var sumR = 0
        var sumG = 0
        var sumB = 0
        var sampled = 0

        for (y in yStart until yEnd step 2) {
            for (x in xStart until xEnd step 2) {
                val offset = y * rowStride + x * pixelStride
                if (offset + 2 >= buffer.limit()) continue
                sumR += buffer.get(offset).toInt() and 0xFF
                sumG += buffer.get(offset + 1).toInt() and 0xFF
                sumB += buffer.get(offset + 2).toInt() and 0xFF
                sampled++
            }
        }

        if (sampled == 0) return
        val r = sumR / sampled
        val g = sumG / sampled
        val b = sumB / sampled

        val detected = classifyDotRgb(r, g, b)
        if (detected == null) {
            stableFrames = 0
            onStatusUpdate("Betting open (dot unclear)")
            return
        }

        if (detected == lastCandidate) {
            stableFrames++
        } else {
            lastCandidate = detected
            stableFrames = 1
        }

        if (autoLogEnabled && !loggedCurrentRound && stableFrames >= 2 &&
            (nowMs - lastAutoLoggedAtMs) >= ROUND_COOLDOWN_MS
        ) {
            loggedCurrentRound = true
            lastAutoLoggedAtMs = nowMs
            onAutoDetectedOutcome?.invoke(detected)
            onStatusUpdate("Auto-logged: ${detected.label}")
        } else {
            onStatusUpdate("Betting open | Last: ${detected.shortTag} ($stableFrames/2)")
        }
    }

    private fun detectGreenTimerBadge(
        image: Image,
        buffer: java.nio.ByteBuffer,
        pixelStride: Int,
        rowStride: Int
    ): Boolean {
        val xStart = (image.width * 0.78f).toInt().coerceIn(0, image.width - 1)
        val xEnd = (image.width * 0.95f).toInt().coerceIn(xStart + 1, image.width)
        val yStart = (image.height * 0.06f).toInt().coerceIn(0, image.height - 1)
        val yEnd = (image.height * 0.14f).toInt().coerceIn(yStart + 1, image.height)
        var greenCount = 0
        var total = 0
        for (y in yStart until yEnd step 4) {
            for (x in xStart until xEnd step 4) {
                val offset = y * rowStride + x * pixelStride
                if (offset + 2 >= buffer.limit()) continue
                val r = buffer.get(offset).toInt() and 0xFF
                val g = buffer.get(offset + 1).toInt() and 0xFF
                val b = buffer.get(offset + 2).toInt() and 0xFF
                total++
                if (g > 130 && g > r + 35 && g > b + 25) greenCount++
            }
        }
        return total > 0 && greenCount > (total * 0.14f)
    }

    private fun classifyDotRgb(r: Int, g: Int, b: Int): SpinOutcome? {
        return when {
            // Saturated red (HUGE REDS)
            r > 165 && g < 95 && b < 95 -> SpinOutcome.HUGE_REDS
            // Orange (BIG ORANGES)
            r > 175 && g in 85..175 && b < 95 -> SpinOutcome.BIG_ORANGES
            // Deep royal blue (LIL' BLUES)
            b > 155 && r < 95 && g < 150 && (b - r) > 65 -> SpinOutcome.LIL_BLUES
            // Ice-blue leaf (LEAF 2)
            b > 155 && g > 130 && (b - r) in 20..85 -> SpinOutcome.LEAF_BLUE
            // Bright white leaf (LEAF 1)
            r > 190 && g > 190 && b > 190 -> SpinOutcome.LEAF_WHITE
            else -> null
        }
    }

    fun stop() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        projection?.stop()
        projection = null
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
    }

    companion object {
        private const val SAMPLE_INTERVAL_MS = 500L
        private const val ROUND_COOLDOWN_MS = 7000L
    }
}
