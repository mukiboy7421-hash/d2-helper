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

    fun release() {
        executor.execute {
            try { tess?.recycle() } catch (_: Exception) {}
            tess = null
            ready = false
        }
        executor.shutdown()
    }
}
