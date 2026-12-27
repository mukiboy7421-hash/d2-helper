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

class ScreenMonitorService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val CHANNEL_ID = "d2_helper_v32"
        private const val HP_ORB_X = 0.27f
        private const val HP_ORB_Y = 0.89f
    }

    // วิเคราะห์ภาพบน thread แยก ไม่ให้ไปหน่วงการเดิน/ตี
    private val worker = android.os.HandlerThread("d2-capture").apply { start() }
    private val handler = Handler(worker.looper)
    private lateinit var thaiOcr: ThaiOcrEngine
    private var mediaProjection: MediaProjection? = null
    private var mpCallback: MediaProjection.Callback? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var lastOcrMs = 0L
    private var bagFullUntilMs = 0L
    private var lastBossMs = 0L
    private var lastMapSummary = "-"

    private val captureLoop = object : Runnable {
        override fun run() {
            if (AppState.captureActive) {
                matchScreenSize()
                grabAndAnalyze()
            }
            handler.postDelayed(this, if (MotionScan.active) 80L else 200L)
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
            handler.removeCallbacks(captureLoop)
            handler.post {
                setupProjection(code, data)
                handler.post(captureLoop)
            }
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
                    AppState.captureLost = true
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
            AppState.captureLost = false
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
            Vision.findMonster(bmp, w, h)
            Vision.updateMotion(bmp, w, h)
            Vision.updateMap(bmp, w, h)
            MotionScan.feed(bmp, w, h, System.currentTimeMillis())
            AppState.attackIsSword = Vision.isSwordButton(bmp, w, h)
            AppState.enemyBarVisible = AppState.enemyFound

            val mapRes = MinimapNavigator.scan(bmp, w, h)
            AppState.wallScores = mapRes.wallScores
            AppState.bestOpenDir = mapRes.bestDir
            lastMapSummary = mapRes.blockedSummary

            val now = System.currentTimeMillis()
            // ระหว่างหามอนอ่านป้ายห่างขึ้น (ไม่งดเลย ไม่งั้นพลาดทอง)
            if (now - lastOcrMs >= (if (MotionScan.active) 1500L else 600L) && thaiOcr.isIdle) {
                lastOcrMs = now
                if (AppState.bossNames.isNotBlank() && now - lastBossMs >= 2000L) {
                    lastBossMs = now
                    scanBossName(bmp, w, h)
                } else {
                    scanLoot(bmp, w, h, now)
                }
            }
        } catch (e: Exception) {
            BotLog.add("วิเคราะห์ภาพผิดพลาด: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try { image.close() } catch (_: Exception) {}
            try { if (bmp != null && !bmp.isRecycled) bmp.recycle() } catch (_: Exception) {}
        }
    }

    private fun scanLoot(bmp: Bitmap, w: Int, h: Int, frameMs: Long) {
        if (LabelFinder.bagFullShown(bmp, w, h)) bagFullUntilMs = frameMs + 60_000L
        val bagFull = frameMs < bagFullUntilMs
        if (bagFull) AppState.debugLine = "CAP:ON | กระเป๋าเต็ม เก็บเฉพาะทอง"
        val goldOnly = !AppState.lootGear && !AppState.lootPotions
        val all = LabelFinder.find(bmp, w, h)
        // ป้ายทอง(Unique)/เขียว(Set) อ่านก่อนเสมอ เพื่อเตือน
        val rare = all.filter {
            (it.color == 3 || it.color == 4) && it.height >= h * 0.02f && it.width >= w * 0.035f
        }.take(2)
        val lootOn = AppState.lootGold || AppState.lootGear || AppState.lootPotions
        // อ่านได้ถึง 12 ป้าย เผื่อของกองซ้อนกัน
        val loot = if (!lootOn) emptyList() else all
            .filter { !goldOnly || it.width <= w * 0.078f } // ป้ายทองสั้น อ่านน้อยลง = เร็วขึ้น
            .filter { it !in rare }
            .take(12)
        val labels = rare + loot
        if (labels.isEmpty()) return
        val crops = labels.map {
            val left = (it.left - 4).coerceAtLeast(0)
            val top = (it.top - 4).coerceAtLeast(0)
            val cw = (it.width + 8).coerceAtMost(w - left)
            val ch = (it.height + 8).coerceAtMost(h - top)
            Bitmap.createBitmap(bmp, left, top, cw, ch).copy(Bitmap.Config.ARGB_8888, false)
        }
        thaiOcr.recognizeLabelsAsync(crops, { i, text -> pickReason(labels[i], text, bagFull) != null }) { texts ->
            for ((label, text) in rare.zip(texts)) {
                val t = text.replace(" ", "")
                if (t.count { it.isLetter() } >= 4 && !t.contains("ทอง")) {
                    val kind = if (label.color == 4) "ของเขียว (Set)" else "ของทอง (Unique)"
                    Alerts.fire(this, "rare$t", "⭐ เจอ$kind: ${text.take(30)}")
                }
            }
            for ((label, text) in labels.zip(texts)) {
                val reason = pickReason(label, text, bagFull) ?: continue
                LabelFinder.x = (label.left + label.width / 2f) / w
                LabelFinder.y = (label.top + label.height / 2f) / h
                LabelFinder.seenMs = frameMs
                AppState.lootTriggerReason = "$reason ${text.replace(" ", "").take(12)}"
                AppState.lastLootTriggerMs = System.currentTimeMillis()
                break
            }
            AppState.debugLine = "CAP:ON | ${if (bagFull) "กระเป๋าเต็ม " else ""}ป้าย: ${texts.joinToString(",").take(30)} | $lastMapSummary"
        }
    }

    // อ่านแถบชื่อมอนด้านบนจอ ถ้าตรงกับชื่อที่ตั้งไว้ให้เตือน
    private fun scanBossName(bmp: Bitmap, w: Int, h: Int) {
        val crop = Bitmap.createBitmap(bmp, (w * 0.36f).toInt(), (h * 0.02f).toInt(), (w * 0.28f).toInt(), (h * 0.05f).toInt())
            .copy(Bitmap.Config.ARGB_8888, false)
        thaiOcr.recognizeLabelsAsync(listOf(crop), { _, _ -> false }) { texts ->
            val seen = texts.firstOrNull()?.replace(" ", "")?.lowercase() ?: ""
            val hit = AppState.bossNames.split(",")
                .map { it.replace(" ", "").lowercase() }
                .firstOrNull { it.length >= 3 && seen.contains(it) }
            if (hit != null) Alerts.fire(this, "boss$hit", "👹 เจอมอนที่ตั้งไว้: ${texts.first().take(30)}")
        }
    }

    // คืนเหตุผลถ้าป้ายนี้ควรเก็บ ไม่งั้นคืน null
    private fun pickReason(label: Label, text: String, bagFull: Boolean): String? {
        val t = text.replace(" ", "")
        if (Regex("ทอง[0-9]").containsMatchIn(t)) return if (AppState.lootGold) "ทอง" else null
        if (bagFull) return null
        if (t.contains("ขวดยา")) return if (AppState.lootPotions) "ขวดยา" else null
        if (!AppState.lootGear) return null
        val byText = LootFilter.checkText(t, false, false, AppState.lootItems)
        return when {
            byText.shouldPickup -> byText.reason
            label.color == 1 && AppState.lootMagicBlue -> "ของฟ้า"
            label.color == 2 && AppState.lootRareYellow -> "ของเหลือง"
            label.color == 3 && AppState.lootUniqueGold -> "ของทอง(Unique)"
            label.color == 4 && AppState.lootSetGreen -> "ของเขียว(Set)"
            else -> null
        }
    }

    // หาระดับน้ำเลือดในลูกแก้ว: แถวบนสุดที่ยังเป็นสีแดง (ครึ่งล่างของลูกแก้วสีเข้ม)
    private fun estimateHp(bmp: Bitmap, w: Int, h: Int): Int {
        val top = (h * 0.845f).toInt()
        val bottom = (h * 0.975f).toInt().coerceAtMost(bmp.height - 1)
        val columns = floatArrayOf(0.262f, 0.270f, 0.285f)
        var run = 0
        for (y in top..bottom) {
            var red = 0
            for (fx in columns) {
                val p = bmp.getPixel((w * fx).toInt(), y)
                if (Color.red(p) > 55 && Color.red(p) > Color.green(p) * 2 && Color.red(p) > Color.blue(p) * 1.8f) red++
            }
            run = if (red >= 2) run + 1 else 0
            if (run >= 3) return ((bottom - (y - 2)) * 100 / (bottom - top)).coerceIn(1, 100)
        }
        return 0
    }

    // ปรับขนาดภาพจับตามจอจริง (กดเริ่มตอนจอตั้ง แต่เกมเป็นจอนอน)
    private fun matchScreenSize() {
        val vd = virtualDisplay ?: return
        val old = imageReader ?: return
        try {
            val manager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = manager.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") display.getRealMetrics(m)
            if (m.widthPixels == old.width && m.heightPixels == old.height) return
            val next = ImageReader.newInstance(m.widthPixels, m.heightPixels, PixelFormat.RGBA_8888, 2)
            vd.resize(m.widthPixels, m.heightPixels, m.densityDpi)
            vd.surface = next.surface
            imageReader = next
            old.close()
        } catch (e: Exception) {
            AppState.debugLine = "ปรับขนาดจอไม่ได้: ${e.message}"
        }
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
        handler.post {
            releaseProjection()
            worker.quitSafely()
        }
        thaiOcr.release()
    }
}
