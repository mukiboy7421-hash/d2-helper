package com.example.d2helper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class ScreenMonitorService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val CHANNEL_ID = "d2_helper_monitor"
        private const val HP_ORB_X = 0.27f
        private const val HP_ORB_Y = 0.89f
    }

    private val handler = Handler(Looper.getMainLooper())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var mediaProjection: MediaProjection? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var isProcessing = false
    private var lastOcrMs = 0L

    private val captureLoop = object : Runnable {
        override fun run() {
            if (!isProcessing) {
                grabFrameAndAnalyze()
            }
            handler.postDelayed(this, 650L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        MonsterDatabase.load(this)

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, -1) ?: -1
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)

        if (resultCode != -1 && data != null) {
            setupProjection(resultCode, data)
            handler.removeCallbacks(captureLoop)
            handler.post(captureLoop)
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "D2 Helper Monitor",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("D2 Helper v1.8")
            .setContentText("กำลังเฝ้าดูเลือดและชื่อมอนสเตอร์")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
        startForeground(101, notif)
    }

    private fun setupProjection(resultCode: Int, data: Intent) {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val dm = resources.displayMetrics
        val width = dm.widthPixels.coerceAtLeast(1)
        val height = dm.heightPixels.coerceAtLeast(1)
        val dpi = dm.densityDpi

        mediaProjection?.stop()
        virtualDisplay?.release()
        imageReader?.close()

        mediaProjection = mgr.getMediaProjection(resultCode, data)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "D2Capture",
            width,
            height,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )
    }

    private fun grabFrameAndAnalyze() {
        val reader = imageReader ?: return
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val bmp = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            bmp.copyPixelsFromBuffer(buffer)

            // ตรวจเปอร์เซ็นต์ HP จากลูกแก้วสีแดง
            val hpPct = estimateRedOrbHp(bmp, image.width, image.height)
            AppState.lastHpPercent = hpPct

            val now = System.currentTimeMillis()
            if (now - lastOcrMs >= 900L && !isProcessing) {
                lastOcrMs = now
                isProcessing = true
                val cropH = (image.height * 0.78f).toInt().coerceIn(1, bmp.height)
                val cropW = image.width.coerceIn(1, bmp.width)
                val cropped = Bitmap.createBitmap(bmp, 0, 0, cropW, cropH)
                val input = InputImage.fromBitmap(cropped, 0)

                recognizer.process(input)
                    .addOnSuccessListener { visionText ->
                        val text = visionText.text
                        AppState.lastDetectedText = text
                        val lower = text.lowercase()

                        if (AppState.autoMapOcrEnabled) {
                            when {
                                lower.contains("hell") -> AppState.difficulty = "Hell"
                                lower.contains("nightmare") -> AppState.difficulty = "Nightmare"
                                lower.contains("normal") -> AppState.difficulty = "Normal"
                            }
                            MonsterDatabase.areas.firstOrNull {
                                lower.contains(it.name.lowercase())
                            }?.let { area ->
                                AppState.currentAreaId = area.id
                            }
                        }

                        if (AppState.isRunning) {
                            val selected = AppState.getSelectedMonsters(this, AppState.currentAreaId)
                            val hitMonster = selected.any { m ->
                                val clean = m.trim().lowercase()
                                clean.isNotEmpty() &&
                                    lower.contains(clean) &&
                                    MonsterDatabase.allNpcs.none { it.equals(m, true) }
                            }
                            if (hitMonster) {
                                HelperAccessibilityService.instance?.notifyMonsterMatched()
                            }
                        }
                    }
                    .addOnCompleteListener {
                        isProcessing = false
                        cropped.recycle()
                    }
            }
            bmp.recycle()
        } catch (_: Exception) {
            isProcessing = false
        } finally {
            image.close()
        }
    }

    private fun estimateRedOrbHp(bmp: Bitmap, w: Int, h: Int): Int {
        val cx = (w * HP_ORB_X).toInt().coerceIn(0, bmp.width - 1)
        val cy = (h * HP_ORB_Y).toInt().coerceIn(0, bmp.height - 1)
        val halfH = (h * 0.06f).toInt().coerceAtLeast(10)
        val startY = (cy - halfH).coerceAtLeast(0)
        val endY = (cy + halfH).coerceAtMost(bmp.height - 1)

        var redCount = 0
        var total = 0
        var y = startY
        while (y <= endY) {
            val px = bmp.getPixel(cx, y)
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            if (r > 110 && r > g * 1.6 && r > b * 1.6) {
                redCount++
            }
            total++
            y += 2
        }
        return if (total > 0) (redCount * 100 / total).coerceIn(0, 100) else 100
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        recognizer.close()
    }
}
