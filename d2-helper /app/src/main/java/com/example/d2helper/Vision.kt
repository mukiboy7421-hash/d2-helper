package com.example.d2helper

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

object Vision {
    private var prev: IntArray? = null
    private var motionSum = 0f
    private var motionCount = 0
    private var seenFrames = 0
    private var lastSeenMs = 0L

    @Synchronized fun resetMotion() { motionSum = 0f; motionCount = 0 }
    @Synchronized fun averageMotion(): Float = if (motionCount == 0) -1f else motionSum / motionCount

    // วัดว่าฉากขยับไหม (ไม่นับกลางจอที่ตัวละครยืน) ใช้จับว่าเดินติด
    @Synchronized fun updateMotion(bmp: Bitmap, w: Int, h: Int) {
        val cur = IntArray(48 * 24)
        for (j in 0 until 24) for (i in 0 until 48) {
            val fx = 0.15f + 0.65f * i / 48f
            val fy = 0.10f + 0.62f * j / 24f
            if (fx > 0.42f && fx < 0.58f && fy > 0.28f && fy < 0.60f) continue
            val p = bmp.getPixel((w * fx).toInt(), (h * fy).toInt())
            cur[j * 48 + i] = (((p shr 16) and 255) + ((p shr 8) and 255) + (p and 255)) / 3
        }
        val old = prev
        if (old != null) {
            var d = 0
            for (k in cur.indices) d += abs(cur[k] - old[k])
            motionSum += d.toFloat() / cur.size
            motionCount++
        }
        prev = cur
    }

    // หาหลอดเลือดมอน = แถบสีแดงเตี้ย ๆ ทรงสี่เหลี่ยม บนล่างเป็นสีมืด แล้วเลือกตัวใกล้สุด
    fun findMonster(bmp: Bitmap, w: Int, h: Int) {
        val x0 = (w * 0.08f).toInt()
        val y0 = (h * 0.08f).toInt()
        val rw = (w * 0.85f).toInt() - x0
        val rh = (h * 0.76f).toInt() - y0
        val px = IntArray(rw * rh)
        bmp.getPixels(px, 0, rw, x0, y0, rw, rh)
        val red = BooleanArray(rw * rh) { k ->
            val p = px[k]
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            r > 130 && g < 70 && b < 70 && r > g * 2.4f
        }
        val stack = IntArray(rw * rh)
        val charX = w * 0.50f
        val charY = h * 0.46f
        var best = Float.MAX_VALUE
        var bestDx = 0f
        var bestDy = 0f
        for (start in red.indices) {
            if (!red[start]) continue
            var top = 0
            stack[top++] = start
            red[start] = false
            var minX = rw; var maxX = 0; var minY = rh; var maxY = 0; var count = 0
            while (top > 0) {
                val k = stack[--top]
                val x = k % rw
                val y = k / rw
                count++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x > 0 && red[k - 1]) { red[k - 1] = false; stack[top++] = k - 1 }
                if (x < rw - 1 && red[k + 1]) { red[k + 1] = false; stack[top++] = k + 1 }
                if (y > 0 && red[k - rw]) { red[k - rw] = false; stack[top++] = k - rw }
                if (y < rh - 1 && red[k + rw]) { red[k + rw] = false; stack[top++] = k + rw }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            if (bh < h * 0.0034f || bh > h * 0.013f) continue
            if (bw < w * 0.0035f || bw > w * 0.045f || bw < bh * 1.3f) continue
            if (count < bw * bh * 0.72f) continue
            val cx = x0 + (minX + maxX) / 2
            val gap = max(3, (h * 0.004f).toInt())
            if (!isDark(bmp, cx, y0 + minY - gap) || !isDark(bmp, cx, y0 + maxY + 1 + gap)) continue
            val dx = cx - charX
            val dy = (y0 + maxY + h * 0.06f) - charY
            val d = sqrt(dx * dx + dy * dy)
            if (d < best) { best = d; bestDx = dx; bestDy = dy }
        }
        val now = System.currentTimeMillis()
        if (best < Float.MAX_VALUE) {
            seenFrames++
            lastSeenMs = now
            val len = best.coerceAtLeast(1f)
            AppState.enemyDirX = bestDx / len
            AppState.enemyDirY = bestDy / len
            AppState.enemyDist = best / h
            if (seenFrames >= 1) AppState.enemyFound = true
        } else if (now - lastSeenMs > 700L) {
            seenFrames = 0
            AppState.enemyFound = false
        }
    }

    // จุดสีขาว (กำแพง/รั้ว) บนมินิแมพ ใช้เช็กว่าตัวละครขยับจริงไหม
    @Volatile var mapSignature = BooleanArray(0)
    @Volatile private var mapCols = 0
    @Volatile private var mapCenterX = 0
    @Volatile private var mapCenterY = 0

    // มีกำแพงใกล้ ๆ ในทิศนี้ไหม (0=ขวา วนตามเข็ม ทีละ 45 องศา)
    fun wallAhead(dir: Int): Boolean {
        val map = mapSignature
        val cols = mapCols
        if (cols == 0 || map.isEmpty()) return false
        val angle = dir * Math.PI / 4
        val dx = kotlin.math.cos(angle)
        val dy = kotlin.math.sin(angle)
        var hits = 0
        for (dist in 4..13) for (side in -2..2) {
            val x = Math.round(mapCenterX + dx * dist - dy * side).toInt()
            val y = Math.round(mapCenterY + dy * dist + dx * side).toInt()
            if (x in 0 until cols && y >= 0 && y * cols + x < map.size && map[y * cols + x]) hits++
        }
        return hits >= 3
    }

    fun updateMap(bmp: Bitmap, w: Int, h: Int) {
        val left = (w * 0.872f).toInt()
        val top = (h * 0.02f).toInt()
        val cols = ((w * 0.118f).toInt()) / 2
        val rows = ((h * 0.19f).toInt()) / 2
        mapCols = cols
        mapCenterX = ((w * 0.9305f).toInt() - left) / 2
        mapCenterY = ((h * 0.115f).toInt() - top) / 2
        mapSignature = BooleanArray(cols * rows) { i ->
            val p = bmp.getPixel(left + (i % cols) * 2, top + (i / cols) * 2)
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            minOf(r, g, b) > 120 && maxOf(r, g, b) - minOf(r, g, b) < 40
        }
    }

    // null = กำแพงบนแมพน้อยเกินไป ตัดสินไม่ได้
    fun mapUnchanged(before: BooleanArray, after: BooleanArray): Boolean? {
        if (before.size != after.size) return null
        var any = 0
        var diff = 0
        for (i in before.indices) {
            if (before[i] || after[i]) any++
            if (before[i] != after[i]) diff++
        }
        return if (any < 40) null else diff < any * 0.2f
    }

    // ปุ่มตีตอนนี้เป็นรูปดาบ หรือกลายเป็นปุ่มเก็บของ (ถุงมือ/หีบ)
    fun isSwordButton(bmp: Bitmap, w: Int, h: Int): Boolean {
        var bright = 0
        var total = 0
        for (y in (h * 0.765f).toInt() until (h * 0.83f).toInt() step 2) {
            for (x in (w * 0.925f).toInt() until (w * 0.958f).toInt() step 2) {
                if (((bmp.getPixel(x, y) shr 16) and 255) > 170) bright++
                total++
            }
        }
        return total > 0 && bright > total * 0.15f
    }

    private fun isDark(bmp: Bitmap, x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x >= bmp.width || y >= bmp.height) return false
        val p = bmp.getPixel(x, y)
        return ((p shr 16) and 255) < 100 && ((p shr 8) and 255) < 100 && (p and 255) < 100
    }
}
