package com.example.d2helper

import android.app.Activity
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
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.abs

class ScreenMonitorService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL_ID = "d2_helper_monitor"
        // Top-right glove / interact / pickup button calibrated from your screenshot
        private const val PICKUP_BTN_X = 0.95f
        private const val PICKUP_BTN_Y = 0.34f
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val handler = Handler(Looper.getMainLooper())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastPotionTime = 0L
    private var lastOcrTime = 0L
    private var lastActionTime = 0L
    private var lastPickupTime = 0L
    private var blockAttackUntil = 0L
    private var sawGoldRecentlyUntil = 0L
    private var stepCounter = 0
    private var walkAngleIndex = 0
    private var ocrBusy = false
    private var lastCenterSignature: IntArray? = null
    private var stuckCount = 0

    private val walkAngles = doubleArrayOf(
        0.0,
        Math.PI * 0.25,
        Math.PI * 0.5,
        Math.PI * 0.75,
        Math.PI,
        Math.PI * 1.25,
        Math.PI * 1.5,
        Math.PI * 1.75
    )

    private val loop = object : Runnable {
        override fun run() {
            if (AppState.isRunning) {
                processLatestFrame()
                runAutoWalkAttackLoot()
            }
            handler.postDelayed(this, 350L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)
        startForeground(1, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)

        if (code == Activity.RESULT_OK && data != null) {
            setupProjection(code, data)
            handler.removeCallbacks(loop)
            handler.post(loop)
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "D2 Helper Monitor",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("D2 Helper กำลังทำงาน")
            .setContentText("เดินทั้งแมพ + ตี + เก็บของ/เงิน + ปั้มเลือด")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }

    private fun setupProjection(code: Int, data: Intent) {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mgr.getMediaProjection(code, data)
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val dpi = dm.densityDpi

        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection?.createVirtualDisplay(
            "D2Monitor",
            w,
            h,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )
    }

    private fun runAutoWalkAttackLoot() {
        val svc = HelperAccessibilityService.instance ?: return
        val now = System.currentTimeMillis()
        if (now - lastActionTime < 1000L) return
        lastActionTime = now

        // Periodic item/gold pickup according to toggles
        val goldAllowed = HelperAccessibilityService.lootGoldEnabled
        val itemsAllowed = HelperAccessibilityService.lootItemsEnabled
        val sawGold = now < sawGoldRecentlyUntil
        if (now - lastPickupTime > 2200L) {
            if (sawGold && goldAllowed) {
                lastPickupTime = now
                svc.tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y)
                AppState.lastStatus = "เก็บเงิน!"
                svc.updateHud()
                return
            } else if (!sawGold && itemsAllowed) {
                lastPickupTime = now
                svc.tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y)
                AppState.lastStatus = "เก็บของ!"
                svc.updateHud()
                return
            }
        }

        val blocked = now < blockAttackUntil
        stepCounter++

        if (HelperAccessibilityService.autoWalkEnabled && (blocked || stepCounter % 3 == 0)) {
            val angle = walkAngles[walkAngleIndex % walkAngles.size]
            if (stuckCount >= 2) {
                walkAngleIndex += 3
                stuckCount = 0
                AppState.lastStatus = "หลบกำแพง!"
            } else {
                AppState.lastStatus = if (blocked) "เลี่ยง NPC/มอน" else "กำลังเดินสำรวจ"
                if (stepCounter % 9 == 0) walkAngleIndex++
            }
            svc.dragJoystick(angle, 780L)
            svc.updateHud()
            return
        }

        if (!blocked && AppState.autoAttackEnabled) {
            svc.tapNormalized(AppState.attackBtnX, AppState.attackBtnY)
            AppState.lastStatus = "กดตี!"
            svc.updateHud()
        }
    }

    private fun processLatestFrame() {
        val reader = imageReader ?: return
        val image = reader.acquireLatestImage() ?: return
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val bitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)

            checkHpAndPotion(bitmap)
            checkStuckMovement(bitmap)

            val now = System.currentTimeMillis()
            if (!ocrBusy && now - lastOcrTime > 1000L) {
                lastOcrTime = now
                runOcr(bitmap)
            } else {
                bitmap.recycle()
            }
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }

    private fun checkStuckMovement(bitmap: Bitmap) {
        if (!HelperAccessibilityService.autoWalkEnabled) return
        val sig = IntArray(16)
        var idx = 0
        for (gx in 0..3) {
            for (gy in 0..3) {
                val px = (bitmap.width * (0.30f + gx * 0.13f)).toInt().coerceIn(0, bitmap.width - 1)
                val py = (bitmap.height * (0.35f + gy * 0.10f)).toInt().coerceIn(0, bitmap.height - 1)
                val c = bitmap.getPixel(px, py)
                sig[idx++] = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            }
        }
        val prev = lastCenterSignature
        if (prev != null) {
            var diff = 0
            for (i in sig.indices) {
                diff += abs(sig[i] - prev[i])
            }
            val avgDiff = diff / sig.size
            if (avgDiff < 4) {
                stuckCount++
            } else {
                stuckCount = 0
            }
        }
        lastCenterSignature = sig
    }

    private fun checkHpAndPotion(bitmap: Bitmap) {
        val cx = (AppState.hpOrbX * bitmap.width).toInt().coerceIn(5, bitmap.width - 6)
        val cy = (AppState.hpOrbY * bitmap.height).toInt().coerceIn(5, bitmap.height - 6)

        var redCount = 0
        var total = 0
        for (dx in -8..8 step 4) {
            for (dy in -8..8 step 4) {
                val px = (cx + dx).coerceIn(0, bitmap.width - 1)
                val py = (cy + dy).coerceIn(0, bitmap.height - 1)
                val p = bitmap.getPixel(px, py)
                val r = Color.red(p)
                val g = Color.green(p)
                val b = Color.blue(p)
                total++
                if (r > 120 && r > g * 1.5 && r > b * 1.5) {
                    redCount++
                }
            }
        }

        val approxPct = if (total > 0) (redCount * 100) / total else 100
        AppState.lastHpPercent = approxPct

        val now = System.currentTimeMillis()
        if (approxPct < AppState.hpThreshold && now - lastPotionTime > AppState.potionCooldownMs) {
            lastPotionTime = now
            HelperAccessibilityService.instance?.tapNormalized(AppState.potionBtnX, AppState.potionBtnY)
            AppState.lastStatus = "กดปั้มเลือด!"
        }
        HelperAccessibilityService.instance?.updateHud()
    }

    private fun runOcr(fullBitmap: Bitmap) {
        ocrBusy = true
        try {
            val cropHeight = (fullBitmap.height * 0.36f).toInt().coerceAtLeast(120)
            val topCrop = Bitmap.createBitmap(fullBitmap, 0, 0, fullBitmap.width, cropHeight)
            fullBitmap.recycle()

            val input = InputImage.fromBitmap(topCrop, 0)
            recognizer.process(input)
                .addOnSuccessListener { result ->
                    val text = result.text.trim()
                    if (text.isNotEmpty()) {
                        evaluateDetectedText(text)
                    }
                    topCrop.recycle()
                    ocrBusy = false
                }
                .addOnFailureListener {
                    topCrop.recycle()
                    ocrBusy = false
                }
        } catch (_: Exception) {
            fullBitmap.recycle()
            ocrBusy = false
        }
    }

    private fun evaluateDetectedText(rawText: String) {
        val lower = rawText.lowercase()
        val now = System.currentTimeMillis()

        if (lower.contains("gold") || lower.contains("ทอง")) {
            sawGoldRecentlyUntil = now + 2200L
        }

        if (lower.contains("nightmare")) {
            AppState.difficulty = "Nightmare"
        } else if (lower.contains("hell")) {
            AppState.difficulty = "Hell"
        } else if (lower.contains("normal")) {
            AppState.difficulty = "Normal"
        }

        if (AppState.autoMapOcrEnabled) {
            for (area in MonsterDatabase.areas) {
                if (lower.contains(area.name.lowercase()) && area.id != AppState.currentAreaId) {
                    AppState.currentAreaId = area.id
                    AppState.savePrefs(this)
                    HelperAccessibilityService.instance?.refreshMonsterList()
                    break
                }
            }
        }

        val matchedNpc = MonsterDatabase.allNpcs.firstOrNull { lower.contains(it.lowercase()) }
        if (matchedNpc != null) {
            blockAttackUntil = now + 2500L
            AppState.lastDetectedText = "NPC: $matchedNpc"
            AppState.lastStatus = "หยุดตี (เจอ NPC)"
            HelperAccessibilityService.instance?.updateHud()
            return
        }

        val area = MonsterDatabase.areas.find { it.id == AppState.currentAreaId }
        val matchedMonster = area?.monsters?.firstOrNull { lower.contains(it.name.lowercase()) }
        if (matchedMonster != null) {
            val selected = AppState.getSelectedMonsters(this, area.id)
            AppState.lastDetectedText = "${matchedMonster.name} (Lv.${area.levelFor(AppState.difficulty)})"
            if (selected.contains(matchedMonster.name)) {
                blockAttackUntil = 0L
                AppState.lastStatus = "กำลังตี ${matchedMonster.name} ✓"
            } else {
                blockAttackUntil = now + 2200L
                AppState.lastStatus = "ข้าม (ไม่ได้ติ๊ก)"
            }
            HelperAccessibilityService.instance?.updateHud()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(loop)
        virtualDisplay?.release()
        imageReader?.close()
        projection?.stop()
        recognizer.close()
        super.onDestroy()
    }
}
