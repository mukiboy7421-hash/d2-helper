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
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val handler = Handler(Looper.getMainLooper())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastPotionTime = 0L
    private var lastOcrTime = 0L
    private var ocrBusy = false
    private var lastCenterSignature: IntArray? = null

    private val itemKeywords = listOf(
        "potion", "scroll", "ring", "amulet", "rune", "gem", "charm",
        "sword", "axe", "bow", "helm", "armor", "shield", "boots",
        "gloves", "belt", "wand", "staff", "cap", "sash", "key", "tome"
    )

    private val loop = object : Runnable {
        override fun run() {
            if (AppState.isRunning) {
                processLatestFrame()
            }
            handler.postDelayed(this, 450L)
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
            .setContentTitle("D2 Helper ${HelperAccessibilityService.APP_VERSION}")
            .setContentText("เช็กเลือด + ชื่อมอน/NPC + เก็บของตรงตามติ๊ก")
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
            if (diff / sig.size < 4) {
                HelperAccessibilityService.stuckCount++
            } else {
                HelperAccessibilityService.stuckCount = 0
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
            HelperAccessibilityService.instance?.tapNormalized(AppState.potionBtnX, AppState.potionBtnY, "ปั้มเลือด")
        }
        HelperAccessibilityService.instance?.updateHud()
    }

    private fun runOcr(fullBitmap: Bitmap) {
        ocrBusy = true
        try {
            // Read whole visible playfield (avoiding bottom bar) so drops and map name are seen
            val cropHeight = (fullBitmap.height * 0.78f).toInt().coerceAtLeast(160)
            val crop = Bitmap.createBitmap(fullBitmap, 0, 0, fullBitmap.width, cropHeight)
            fullBitmap.recycle()

            val input = InputImage.fromBitmap(crop, 0)
            recognizer.process(input)
                .addOnSuccessListener { result ->
                    val text = result.text.trim()
                    if (text.isNotEmpty()) {
                        evaluateDetectedText(text)
                    }
                    crop.recycle()
                    ocrBusy = false
                }
                .addOnFailureListener {
                    crop.recycle()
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

        if (HelperAccessibilityService.lootGoldEnabled &&
            (lower.contains("gold") || lower.contains("coin") || lower.contains("ทอง"))
        ) {
            HelperAccessibilityService.sawGoldRecentlyUntil = now + 2200L
        }

        if (HelperAccessibilityService.lootItemsEnabled &&
            itemKeywords.any { lower.contains(it) }
        ) {
            HelperAccessibilityService.sawItemRecentlyUntil = now + 2200L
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
            HelperAccessibilityService.blockAttackUntil = now + 2200L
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
                HelperAccessibilityService.blockAttackUntil = 0L
                AppState.lastStatus = "กำลังตี ${matchedMonster.name} ✓"
            } else {
                HelperAccessibilityService.blockAttackUntil = now + 2000L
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
