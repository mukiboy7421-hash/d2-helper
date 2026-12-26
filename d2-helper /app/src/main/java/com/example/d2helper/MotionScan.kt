package com.example.d2helper

import android.graphics.Bitmap
import kotlin.math.abs

// หยุดยืนแล้วเทียบภาพ 2 เฟรม หาสิ่งที่ขยับ (มอนเลือดเต็มที่ยังไม่มีหลอดเลือด)
object MotionScan {
    // ย่อภาพเป็นตาราง 594x270 (ค่าเดียวกับที่ใช้ทดสอบกับคลิปจริง)
    private const val SW = 594
    private const val SH = 270
    private const val COLS = SW / 4
    private const val ROWS = SH / 4

    @Volatile private var startAt = 0L // 0 = ไม่ได้สแกน
    val active: Boolean get() = startAt != 0L
    @Volatile var done = false
    @Volatile var found = false
    @Volatile var x = 0f
    @Volatile var y = 0f
    private var first: IntArray? = null
    private var firstMs = 0L

    @Synchronized fun request(at: Long) {
        startAt = at
        first = null
        done = false
        found = false
    }

    @Synchronized fun cancel() { startAt = 0L; first = null }

    @Synchronized fun feed(bmp: Bitmap, w: Int, h: Int, now: Long) {
        if (startAt == 0L || now < startAt) return
        val before = first
        if (before == null) {
            first = sample(bmp, w, h)
            firstMs = now
            return
        }
        if (now - firstMs < 350L) return
        val target = findMover(before, sample(bmp, w, h))
        if (target != null) {
            x = target.first
            y = target.second
            found = true
        }
        startAt = 0L
        done = true
    }

    private fun sample(bmp: Bitmap, w: Int, h: Int): IntArray {
        val full = IntArray(w * h)
        bmp.getPixels(full, 0, w, 0, 0, w, h)
        return IntArray(SW * SH) { i ->
            val x = ((i % SW) * w + w / 2) / SW
            val y = ((i / SW) * h + h / 2) / SH
            val p = full[y * w + x]
            (((p shr 16) and 255) * 299 + ((p shr 8) and 255) * 587 + (p and 255) * 114) / 1000
        }
    }

    // ค่าเฉลี่ยรอบจุด (ใช้หักล้างแสงรอบตัวละครที่กะพริบ)
    private fun localMean(a: IntArray): FloatArray {
        val sum = LongArray((SW + 1) * (SH + 1))
        for (y in 0 until SH) {
            var row = 0L
            for (x in 0 until SW) {
                row += a[y * SW + x]
                sum[(y + 1) * (SW + 1) + x + 1] = sum[y * (SW + 1) + x + 1] + row
            }
        }
        return FloatArray(SW * SH) { i ->
            val x0 = maxOf(0, i % SW - 6)
            val x1 = minOf(SW, i % SW + 6)
            val y0 = maxOf(0, i / SW - 6)
            val y1 = minOf(SH, i / SW + 6)
            val total = sum[y1 * (SW + 1) + x1] - sum[y0 * (SW + 1) + x1] -
                sum[y1 * (SW + 1) + x0] + sum[y0 * (SW + 1) + x0]
            total.toFloat() / ((x1 - x0) * (y1 - y0))
        }
    }

    // คืนตำแหน่ง (สัดส่วนของจอ) ของกลุ่มที่ขยับซึ่งใกล้ตัวละครที่สุด
    private fun findMover(a: IntArray, b: IntArray): Pair<Float, Float>? {
        val ma = localMean(a)
        val mb = localMean(b)
        val moving = BooleanArray(COLS * ROWS)
        // ระดับ 3 = 16 (ค่าที่ทดสอบกับคลิปจริง)
        val threshold = floatArrayOf(22f, 19f, 16f, 13f, 11f)[AppState.sensitivity.coerceIn(1, 5) - 1]
        for (cy in 0 until ROWS) for (cx in 0 until COLS) {
            val fx = (cx + 0.5f) / COLS
            val fy = (cy + 0.5f) / ROWS
            if (fx < 0.06f || fx > 0.90f || fy < 0.07f || fy > 0.74f) continue // ขอบและแถบล่าง
            if (fx > 0.83f && fy > 0.27f) continue                            // ปุ่มด้านขวา
            if (fx > 0.76f && fy > 0.50f) continue // ปุ่ม ✎ แก้ไข เป้าเล็ง และปุ่มสกิล
            if (fx < 0.42f && fy < 0.17f) continue // แถบลอยของบอทและปุ่มเมนู
            if (fx > 0.44f && fx < 0.56f && fy > 0.32f && fy < 0.58f) continue // ตัวละครกับธง
            var count = 0
            for (j in 0 until 4) for (i in 0 until 4) {
                val k = (cy * 4 + j) * SW + cx * 4 + i
                if (abs(a[k] - b[k] * (ma[k] + 4f) / (mb[k] + 4f)) > threshold) count++
            }
            moving[cy * COLS + cx] = count >= 4
        }
        val stack = IntArray(COLS * ROWS)
        var best: Pair<Float, Float>? = null
        var bestDist = Float.MAX_VALUE
        for (start in moving.indices) {
            if (!moving[start]) continue
            var top = 0
            stack[top++] = start
            moving[start] = false
            var size = 0
            var sumX = 0
            var sumY = 0
            var minX = COLS; var maxX = 0; var minY = ROWS; var maxY = 0
            while (top > 0) {
                val k = stack[--top]
                val kx = k % COLS
                val ky = k / COLS
                size++
                sumX += kx
                sumY += ky
                minX = minOf(minX, kx); maxX = maxOf(maxX, kx)
                minY = minOf(minY, ky); maxY = maxOf(maxY, ky)
                for (ny in ky - 1..ky + 1) for (nx in kx - 1..kx + 1) {
                    if (nx < 0 || ny < 0 || nx >= COLS || ny >= ROWS) continue
                    val n = ny * COLS + nx
                    if (moving[n]) {
                        moving[n] = false
                        stack[top++] = n
                    }
                }
            }
            if (size < 4 || size > 70 || maxX - minX >= 12 || maxY - minY >= 14) continue
            val px = (sumX.toFloat() / size + 0.5f) / COLS
            val py = (sumY.toFloat() / size + 0.5f) / ROWS
            val dx = (px - 0.5f) * 2.2f
            val dy = py - 0.46f
            val d = dx * dx + dy * dy
            if (d < bestDist) {
                bestDist = d
                best = Pair(px, py)
            }
        }
        return best
    }
}
