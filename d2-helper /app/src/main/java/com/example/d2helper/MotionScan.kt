package com.example.d2helper

import android.graphics.Bitmap
import kotlin.math.abs

// หยุดยืนแล้วเทียบภาพ 2 เฟรม หาสิ่งที่ขยับ (มอนเลือดเต็มที่ยังไม่มีหลอดเลือด)
object MotionScan {
    private const val CELL = 16
    private const val STEP = 4

    @Volatile private var startAt = 0L // 0 = ไม่ได้สแกน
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

    @Synchronized fun feed(bmp: Bitmap, w: Int, h: Int, now: Long) {
        if (startAt == 0L || now < startAt) return
        val before = first
        if (before == null) {
            first = sample(bmp, w, h)
            firstMs = now
            return
        }
        if (now - firstMs < 350L) return
        val target = findMover(before, sample(bmp, w, h), w, h)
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
        val sw = w / STEP
        val sh = h / STEP
        return IntArray(sw * sh) { i ->
            val p = full[(i / sw) * STEP * w + (i % sw) * STEP]
            (((p shr 16) and 255) + ((p shr 8) and 255) + (p and 255)) / 3
        }
    }

    // คืนตำแหน่ง (สัดส่วนของจอ) ของกลุ่มที่ขยับซึ่งใกล้ตัวละครที่สุด
    fun findMover(a: IntArray, b: IntArray, w: Int, h: Int): Pair<Float, Float>? {
        if (a.size != b.size) return null
        val sw = w / STEP
        val per = CELL / STEP
        val cols = w / CELL
        val rows = h / CELL
        val moving = BooleanArray(cols * rows)
        for (cy in 0 until rows) for (cx in 0 until cols) {
            val fx = (cx + 0.5f) / cols
            val fy = (cy + 0.5f) / rows
            if (fx < 0.08f || fx > 0.83f || fy < 0.09f || fy > 0.73f) continue // ปุ่มและแถบ
            if (fx > 0.43f && fx < 0.57f && fy > 0.30f && fy < 0.60f) continue // ตัวละครกับธง
            var count = 0
            for (j in 0 until per) for (i in 0 until per) {
                val k = (cy * per + j) * sw + cx * per + i
                if (k < a.size && abs(a[k] - b[k]) > 22) count++
            }
            moving[cy * cols + cx] = count >= 2
        }
        val stack = IntArray(cols * rows)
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
            while (top > 0) {
                val k = stack[--top]
                val kx = k % cols
                val ky = k / cols
                size++
                sumX += kx
                sumY += ky
                for (ny in ky - 1..ky + 1) for (nx in kx - 1..kx + 1) {
                    if (nx < 0 || ny < 0 || nx >= cols || ny >= rows) continue
                    val n = ny * cols + nx
                    if (moving[n]) {
                        moving[n] = false
                        stack[top++] = n
                    }
                }
            }
            // เล็กไป = ใบไม้/ประกาย, ใหญ่ไป = ฉากเลื่อน
            if (size < 6 || size > 90) continue
            val px = (sumX.toFloat() / size + 0.5f) * CELL / w
            val py = (sumY.toFloat() / size + 0.5f) * CELL / h
            val dx = (px - 0.5f) * w
            val dy = (py - 0.46f) * h
            val d = dx * dx + dy * dy
            if (d < bestDist) {
                bestDist = d
                best = Pair(px, py)
            }
        }
        return best
    }
}
