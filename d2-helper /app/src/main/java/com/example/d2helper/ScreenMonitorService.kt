package com.example.d2helper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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

class ScreenMonitorService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val CHANNEL_ID = "d2_helper_v32"
        private const val HP_ORB_X = 0.27f
        private const val HP_ORB_Y = 0.89f
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var thaiOcr: ThaiOcrEngine
    private var mediaProjection: MediaProjection? = null
    private var mpCallback: MediaProjection.Callback? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var lastOcrMs = 0L
    private var lastMapSummary = "-"

    private val captureLoop = object : Runnable {
        override fun run() {
            if (AppState.captureActive) grabAndAnalyze()
            handler.postDelayed(this, 550L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thaiOcr = ThaiOcrEngine(this)
        thaiOcr.initAsync { _, msg ->
            if (!AppState.debugLine.startsWith("จับภาพไม่ได้") &&
                !AppState.debugLine.startsWith("FGS ผิดพลาด") &&
                !AppState.debugLine.startsWith("OCR:")
            ) {
                AppState.debugLine = "${if (AppState.captureActive) "CAP:ON" else "CAP:OFF"} | $msg"
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!startNotif()) return START_NOT_STICKY
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION") val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (code == android.app.Activity.RESULT_OK && data != null) {
            setupProjection(code, data)
            handler.removeCallbacks(captureLoop)
            handler.post(captureLoop)
        } else {
            AppState.debugLine = "CAP:OFF | ไม่ได้รับสิทธิ์แชร์หน้าจอ (code=$code)"
        }
        return START_NOT_STICKY
    }

    private fun startNotif(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(CHANNEL_ID, "D2 Helper v3.2", NotificationManager.IMPORTANCE_LOW)
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
            }
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
            else @Suppress("DEPRECATION") Notification.Builder(this)
            val notif = b.setContentTitle("D2 Helper v3.2")
                .setContentText("OCR ไทย + มินิแมพหลบกำแพง")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(101, notif)
            }
            true
        } catch (e: Exception) {
            AppState.captureActive = false
            AppState.debugLine = "FGS ผิดพลาด: ${e.javaClass.simpleName}: ${e.message}"
            false
        }
    }

    private fun setupProjection(code: Int, data: Intent) {
        releaseProjection()
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val dm = resources.displayMetrics
            val w = dm.widthPixels.coerceAtLeast(1)
            val h = dm.heightPixels.coerceAtLeast(1)
            val mp = mgr.getMediaProjection(code, data)
            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (mediaProjection !== mp) return
                    AppState.captureActive = false
                    AppState.isRunning = false
                    AppState.lastStatus = "⚠ ระบบตัดภาพหน้าจอ กรุณากดเริ่มใหม่"
                    AppState.debugLine = "CAP:OFF | MediaProjection หยุดทำงาน"
                }
            }
            mp.registerCallback(cb, handler)
            mediaProjection = mp
            mpCallback = cb
            imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mp.createVirtualDisplay(
                "D2Cap32",
                w,
                h,
                dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                handler
            )
            AppState.captureActive = true
            AppState.debugLine = "CAP:ON | กำลังเริ่มสแกน..."
        } catch (e: Exception) {
            AppState.captureActive = false
            AppState.debugLine = "จับภาพไม่ได้: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun grabAndAnalyze() {
        val image = try { imageReader?.acquireLatestImage() } catch (_: Exception) { null } ?: return
        var bmp: Bitmap? = null
        try {
            val pl = image.planes[0]
            val ps = pl.pixelStride.coerceAtLeast(1)
            val pad = (pl.rowStride - ps * image.width).coerceAtLeast(0)
            bmp = Bitmap.createBitmap(image.width + pad / ps, image.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(pl.buffer)
            val w = image.width.coerceAtLeast(1)
            val h = image.height.coerceAtLeast(1)

            AppState.lastHpPercent = estimateHp(bmp, w, h)
            val topBar = detectEnemyBar(bmp, w, h)
            val fieldEnemy = detectEnemyTarget(bmp, w, h)
            AppState.enemyBarVisible = topBar || fieldEnemy
            if (AppState.isRunning && AppState.enemyBarVisible) {
                HelperAccessibilityService.instance?.notifyMonsterMatched()
            }

            val mapRes = MinimapNavigator.scan(bmp, w, h)
            AppState.wallScores = mapRes.wallScores
            AppState.bestOpenDir = mapRes.bestDir
            lastMapSummary = mapRes.blockedSummary

            val colorLoot = LootFilter.checkRarityColors(
                bmp, w, h, AppState.lootMagicBlue, AppState.lootRareYellow, AppState.lootUniqueGold, AppState.lootSetGreen
            )
            if (colorLoot.shouldPickup) {
                AppState.lootTriggerReason = colorLoot.reason
                AppState.lastLootTriggerMs = System.currentTimeMillis()
            }

            val now = System.currentTimeMillis()
            if (now - lastOcrMs >= 1100L) {
                lastOcrMs = now
                thaiOcr.recognizeRoiAsync(bmp, 0.20f, 0.20f, 0.80f, 0.76f) { text ->
                    AppState.lastDetectedText = text
                    val clean = text.replace("\n", " ").take(26)
                    AppState.debugLine = "CAP:ON | OCR: ${if (clean.isBlank()) "-" else clean} | $lastMapSummary"

                    val textLoot = LootFilter.checkText(text, AppState.lootGold, AppState.lootPotions, AppState.lootItems)
                    if (textLoot.shouldPickup) {
                        AppState.lootTriggerReason = textLoot.reason
                        AppState.lastLootTriggerMs = System.currentTimeMillis()
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try { image.close() } catch (_: Exception) {}
            try { if (bmp != null && !bmp.isRecycled) bmp.recycle() } catch (_: Exception) {}
        }
    }

    private fun estimateHp(bmp: Bitmap, w: Int, h: Int): Int {
        val cx = (w * HP_ORB_X).toInt().coerceIn(2, (bmp.width - 3).coerceAtLeast(2))
        val cy = (h * HP_ORB_Y).toInt().coerceIn(0, bmp.height - 1)
        val hh = (h * 0.06f).toInt().coerceAtLeast(10)
        var red = 0; var tot = 0; var y = (cy - hh).coerceAtLeast(0)
        val endY = (cy + hh).coerceAtMost(bmp.height - 1)
        while (y <= endY) {
            for (dx in -2..2 step 2) {
                val px = bmp.getPixel((cx + dx).coerceIn(0, bmp.width - 1), y)
                if (Color.red(px) > 110 && Color.red(px) > Color.green(px) * 1.6 && Color.red(px) > Color.blue(px) * 1.6) red++
                tot++
            }
            y += 3
        }
        return if (tot > 0) (red * 100 / tot).coerceIn(0, 100) else 100
    }

    private fun detectEnemyBar(bmp: Bitmap, w: Int, h: Int): Boolean {
        val x0 = (w * 0.36f).toInt().coerceIn(0, bmp.width - 1)
        val x1 = (w * 0.64f).toInt().coerceIn(0, bmp.width - 1)
        val y0 = (h * 0.04f).toInt().coerceIn(0, bmp.height - 1)
        val y1 = (h * 0.14f).toInt().coerceIn(0, bmp.height - 1)
        var hits = 0; var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val px = bmp.getPixel(x, y)
                if (Color.red(px) > 145 && Color.green(px) < 55 && Color.blue(px) < 55) hits++
                x += 6
            }
            y += 5
        }
        return hits >= 12
    }

    private fun detectEnemyTarget(bmp: Bitmap, w: Int, h: Int): Boolean {
        val x0 = (w * 0.14f).toInt().coerceIn(0, bmp.width - 1)
        val x1 = (w * 0.86f).toInt().coerceIn(0, bmp.width - 1)
        val y0 = (h * 0.16f).toInt().coerceIn(0, bmp.height - 1)
        val y1 = (h * 0.76f).toInt().coerceIn(0, bmp.height - 1)
        var total = 0; var sumX = 0L; var sumY = 0L
        var y = y0
        while (y <= y1) {
            var rowRed = 0; var rowX = 0L
            var x = x0
            while (x <= x1) {
                val px = bmp.getPixel(x, y)
                if (Color.red(px) > 180 && Color.green(px) < 70 && Color.blue(px) < 70) {
                    rowRed++; rowX += x
                }
                x += 4
            }
            if (rowRed >= 4) {
                total += rowRed; sumX += rowX; sumY += y.toLong() * rowRed
            }
            y += 4
        }
        if (total >= 6) {
            val tx = (sumX.toFloat() / total) / w
            val ty = (sumY.toFloat() / total) / h
            val dx = tx - 0.50f
            val dy = ty - 0.50f
            val dist = kotlin.math.sqrt(dx * dx + dy * dy)
            AppState.enemyFound = true
            AppState.enemyDist = dist
            AppState.enemyDirX = if (dist > 0.01f) dx / dist else 0f
            AppState.enemyDirY = if (dist > 0.01f) dy / dist else 0f
            return true
        }
        AppState.enemyFound = false
        AppState.enemyDist = 99f
        AppState.enemyDirX = 0f
        AppState.enemyDirY = 0f
        return false
    }

    private fun releaseProjection() {
        val oldMp = mediaProjection
        val oldCb = mpCallback
        mediaProjection = null
        mpCallback = null
        AppState.captureActive = false
        if (oldMp != null && oldCb != null) {
            try { oldMp.unregisterCallback(oldCb) } catch (_: Exception) {}
        }
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { oldMp?.stop() } catch (_: Exception) {}
        virtualDisplay = null
        imageReader = null
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        releaseProjection()
        thaiOcr.release()
    }
}
