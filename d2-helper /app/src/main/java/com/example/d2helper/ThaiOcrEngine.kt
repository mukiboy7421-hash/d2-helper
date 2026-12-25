package com.example.d2helper

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.util.concurrent.Executors

class ThaiOcrEngine(private val context: Context) {
    private val executor = Executors.newSingleThreadExecutor()
    private var tess: TessBaseAPI? = null
    @Volatile private var ready = false
    @Volatile private var busy = false

    fun initAsync(onReady: (Boolean, String) -> Unit) {
        executor.execute {
            try {
                val baseDir = context.filesDir
                val tessDir = File(baseDir, "tessdata")
                if (!tessDir.exists()) tessDir.mkdirs()

                listOf("tha.traineddata", "eng.traineddata").forEach { name ->
                    val out = File(tessDir, name)
                    if (!out.exists() || out.length() < 10_000L) {
                        context.assets.open("tessdata/$name").use { input ->
                            out.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }

                val api = TessBaseAPI()
                val ok = api.init(baseDir.absolutePath, "tha+eng")
                if (ok) {
                    api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
                    tess = api
                    ready = true
                    onReady(true, "OCR ไทย+อังกฤษ พร้อมใช้")
                } else {
                    api.recycle()
                    onReady(false, "เริ่ม Tesseract ไม่สำเร็จ")
                }
            } catch (e: Exception) {
                onReady(false, "โหลดไฟล์ภาษาไม่สำเร็จ: ${e.message}")
            }
        }
    }

    // ตัดเฉพาะโซนรอบตัวละคร (ROI) เพื่อความเร็วและความแม่นยำ
    fun recognizeRoiAsync(
        source: Bitmap,
        leftPct: Float,
        topPct: Float,
        rightPct: Float,
        bottomPct: Float,
        onResult: (String) -> Unit
    ) {
        if (!ready || busy || source.isRecycled) return
        val x0 = (source.width * leftPct).toInt().coerceIn(0, source.width - 1)
        val y0 = (source.height * topPct).toInt().coerceIn(0, source.height - 1)
        val x1 = (source.width * rightPct).toInt().coerceIn(x0 + 1, source.width)
        val y1 = (source.height * bottomPct).toInt().coerceIn(y0 + 1, source.height)
        val crop = try {
            Bitmap.createBitmap(source, x0, y0, x1 - x0, y1 - y0)
        } catch (_: Exception) { return }

        busy = true
        executor.execute {
            try {
                val api = tess ?: return@execute
                api.setImage(crop)
                val text = api.getUTF8Text()?.trim() ?: ""
                api.clear()
                onResult(text)
            } catch (_: Exception) {
                onResult("")
            } finally {
                try { if (!crop.isRecycled) crop.recycle() } catch (_: Exception) {}
                busy = false
            }
        }
    }

    val isIdle: Boolean get() = ready && !busy

    // อ่านป้ายชื่อทีละป้าย: ขยาย 3 เท่า และกลับเป็นตัวดำพื้นขาวให้อ่านง่าย
    fun recognizeLabelsAsync(
        crops: List<Bitmap>,
        isWanted: (Int, String) -> Boolean,
        onResult: (List<String>) -> Unit
    ) {
        if (!isIdle) return
        busy = true
        executor.execute {
            try {
                val api = tess ?: return@execute
                val texts = ArrayList<String>()
                for ((index, crop) in crops.withIndex()) {
                    val big = Bitmap.createScaledBitmap(crop, crop.width * 3, crop.height * 3, true)
                        .copy(Bitmap.Config.ARGB_8888, true)
                    val px = IntArray(big.width * big.height)
                    big.getPixels(px, 0, big.width, 0, 0, big.width, big.height)
                    // ป้ายตัวหนังสือขาว: เก็บเฉพาะสีขาว ตัดกองทอง/ฉากหลังออก
                    val isWhite = BooleanArray(px.size) { i ->
                        val r = (px[i] shr 16) and 255
                        val g = (px[i] shr 8) and 255
                        val b = px[i] and 255
                        minOf(r, g, b) > 135 && maxOf(r, g, b) - minOf(r, g, b) < 50
                    }
                    val useWhite = isWhite.count { it } > px.size * 0.03f
                    for (i in px.indices) {
                        val p = px[i]
                        val v = if (useWhite) (if (isWhite[i]) 0 else 255)
                        else 255 - (((p shr 16) and 255) + ((p shr 8) and 255) + (p and 255)) / 3
                        px[i] = (255 shl 24) or (v shl 16) or (v shl 8) or v
                    }
                    big.setPixels(px, 0, big.width, 0, 0, big.width, big.height)
                    api.setImage(big)
                    val text = api.getUTF8Text()?.trim() ?: ""
                    api.clear()
                    big.recycle()
                    texts.add(text)
                    if (isWanted(index, text)) break // เจอแล้วไม่ต้องอ่านต่อ
                }
                onResult(texts)
            } catch (_: Exception) {
            } finally {
                crops.forEach { if (!it.isRecycled) it.recycle() }
                busy = false
            }
        }
    }

    fun release() {
        executor.execute {
            try { tess?.recycle() } catch (_: Exception) {}
            tess = null
            ready = false
        }
        executor.shutdown()
    }
}
