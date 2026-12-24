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
        private const val CHANNEL_ID = "d2_helper_monitor_v3"
        private const val HP_ORB_X = 0.27f
        private const val HP_ORB_Y = 0.89f
    }

    private val handler = Handler(Looper.getMainLooper())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var mediaProjection: MediaProjection? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var ocrBusy = false
    private var lastOcrMs = 0L

    private val captureLoop = object : Runnable {
        override fun run() {
            grabAndAnalyze()
            handler.postDelayed(this, 600L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)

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
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(CHANNEL_ID, "D2 Helper v3.0", NotificationManager.IMPORTANCE_LOW)
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
            else @Suppress("DEPRECATION") Notification.Builder(this)
            val notif = builder
                .setContentTitle("D2 Helper v3.0")
                .setContentText("กำลังเฝ้าดู HP แถบเลือดมอน และของตก")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build()
            startForeground(101, notif)
        } catch (_: Exception) {}
    }

    private fun setupProjection(resultCode: Int, data: Intent) {
        releaseProjection()
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val dm = resources.displayMetrics
            val w = dm.widthPixels.coerceAtLeast(1)
            val h = dm.heightPixels.coerceAtLeast(1)
            mediaProjection = mgr.getMediaProjection(resultCode, data)
            imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "D2CaptureV3", w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, handler
            )
        } catch (_: Exception) {
            releaseProjection()
        }
    }

    private fun grabAndAnalyze() {
        val reader = imageReader ?: return
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        var bmp: Bitmap? = null
        try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride.coerceAtLeast(1)
            val rowPadding = (plane.rowStride - pixelStride * image.width).coerceAtLeast(0)
            bmp = Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(plane.buffer)

            val w = image.width.coerceAtLeast(1)
            val h = image.height.coerceAtLeast(1)
            AppState.lastHpPercent = estimateRedOrbHp(bmp, w, h)
            AppState.enemyBarVisible = detectEnemyHealthBar(bmp, w, h)
            AppState.goldLabelVisible = detectGoldLabelPixels(bmp, w, h)

            if (AppState.isRunning && AppState.enemyBarVisible) {
                HelperAccessibilityService.instance?.notifyMonsterMatched()
            }

            val now = System.currentTimeMillis()
            if (now - lastOcrMs >= 950L && !ocrBusy) {
                lastOcrMs = now
                ocrBusy = true
                val cropH = (h * 0.78f).toInt().coerceIn(1, bmp.height)
                val cropW = w.coerceIn(1, bmp.width)
                val cropped = Bitmap.createBitmap(bmp, 0, 0, cropW, cropH)
                recognizer.process(InputImage.fromBitmap(cropped, 0))
                    .addOnSuccessListener { visionText ->
                        val text = visionText.text
                        AppState.lastDetectedText = text
                        val lower = text.lowercase()

                        if (AppState.autoMapOcrEnabled) {
                            MonsterDatabase.areas.firstOrNull { lower.contains(it.name.lowercase()) }?.let {
                                AppState.currentAreaId = it.id
                            }
                        }
                        if (AppState.isRunning) {
                            val sel = AppState.getSelectedMonsters(this, AppState.currentAreaId)
                            val hit = sel.any { m ->
                                val clean = m.trim().lowercase()
                                clean.isNotEmpty() && lower.contains(clean) &&
                                    MonsterDatabase.allNpcs.none { it.equals(m, true) }
                            }
                            if (hit) HelperAccessibilityService.instance?.notifyMonsterMatched()
                        }
                    }
                    .addOnCompleteListener {
                        ocrBusy = false
                        if (!cropped.isRecycled) cropped.recycle()
                    }
            }
        } catch (_: Exception) {
            ocrBusy = false
        } finally {
            try { image.close() } catch (_: Exception) {}
            try { if (bmp != null && !bmp.isRecycled) bmp.recycle() } catch (_: Exception) {}
        }
    }

    private fun estimateRedOrbHp(bmp: Bitmap, w: Int, h: Int): Int {
        val cx = (w * HP_ORB_X).toInt().coerceIn(2, (bmp.width - 3).coerceAtLeast(2))
        val cy = (h * HP_ORB_Y).toInt().coerceIn(0, bmp.height - 1)
        val halfH = (h * 0.06f).toInt().coerceAtLeast(10)
        var red = 0; var total = 0
        var y = (cy - halfH).coerceAtLeast(0)
        val endY = (cy + halfH).coerceAtMost(bmp.height - 1)
        while (y <= endY) {
            for (dx in -2..2 step 2) {
                val px = bmp.getPixel((cx + dx).coerceIn(0, bmp.width - 1), y)
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                if (r > 110 && r > g * 1.6 && r > b * 1.6) red++
                total++
            }
            y += 3
        }
        return if (total > 0) (red * 100 / total).coerceIn(0, 100) else 100
    }

    // ตรวจแถบเลือดมอนสเตอร์สีแดงบริเวณกลางจอบน
    private fun detectEnemyHealthBar(bmp: Bitmap, w: Int, h: Int): Boolean {
        val startX = (w * 0.36f).toInt().coerceIn(0, bmp.width - 1)
        val endX = (w * 0.64f).toInt().coerceIn(0, bmp.width - 1)
        val startY = (h * 0.04f).toInt().coerceIn(0, bmp.height - 1)
        val endY = (h * 0.14f).toInt().coerceIn(0, bmp.height - 1)
        var redHits = 0
        var y = startY
        while (y <= endY) {
            var x = startX
            while (x <= endX) {
                val px = bmp.getPixel(x, y)
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                if (r > 145 && g < 55 && b < 55) redHits++
                x += 6
            }
            y += 5
        }
        return redHits >= 12
    }

    // ตรวจกลุ่มพิกเซลสีทอง/เหลืองบริเวณรอบตัวละคร (ช่วยเสริมตอนเกมแสดง "ทอง" ภาษาไทย)
    private fun detectGoldLabelPixels(bmp: Bitmap, w: Int, h: Int): Boolean {
        val startX = (w * 0.30f).toInt().coerceIn(0, bmp.width - 1)
        val endX = (w * 0.70f).toInt().coerceIn(0, bmp.width - 1)
        val startY = (h * 0.30f).toInt().coerceIn(0, bmp.height - 1)
        val endY = (h * 0.68f).toInt().coerceIn(0, bmp.height - 1)
        var goldHits = 0
        var y = startY
        while (y <= endY) {
            var x = startX
            while (x <= endX) {
                val px = bmp.getPixel(x, y)
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                if (r > 205 && g > 175 && b < 95) goldHits++
                x += 10
            }
            y += 10
        }
        return goldHits >= 8
    }

    private fun releaseProjection() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { mediaProjection?.stop() } catch (_: Exception) {}
        virtualDisplay = null; imageReader = null; mediaProjection = null
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        releaseProjection()
        try { recognizer.close() } catch (_: Exception) {}
    }
}
