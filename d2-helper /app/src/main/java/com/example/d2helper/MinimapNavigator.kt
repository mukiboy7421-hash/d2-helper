package com.example.d2helper

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

data class MinimapScanResult(
    val wallScores: IntArray,   // 8 ทิศ: 0=ขวา, 1=ขวาล่าง, 2=ลง, 3=ซ้ายล่าง, 4=ซ้าย, 5=ซ้ายบน, 6=บน, 7=ขวาบน
    val bestDir: Int,
    val blockedSummary: String
)

object MinimapNavigator {
    // กรอบมินิแมพมุมขวาบนจากภาพหน้าจอจริง (0.87..0.99, 0.01..0.21)
    private const val MAP_LEFT = 0.87f
    private const val MAP_RIGHT = 0.99f
    private const val MAP_TOP = 0.01f
    private const val MAP_BOTTOM = 0.21f

    private val DIRS = arrayOf(
        1f to 0f, 0.7f to 0.7f, 0f to 1f, -0.7f to 0.7f,
        -1f to 0f, -0.7f to -0.7f, 0f to -1f, 0.7f to -0.7f
    )
    private val SHORT_LABELS = arrayOf("ขวา", "ขวาล่าง", "ลง", "ซ้ายล่าง", "ซ้าย", "ซ้ายบน", "บน", "ขวาบน")

    fun scan(bmp: Bitmap, screenW: Int, screenH: Int): MinimapScanResult {
        val x0 = (screenW * MAP_LEFT).toInt().coerceIn(0, bmp.width - 1)
        val x1 = (screenW * MAP_RIGHT).toInt().coerceIn(x0 + 1, bmp.width - 1)
        val y0 = (screenH * MAP_TOP).toInt().coerceIn(0, bmp.height - 1)
        val y1 = (screenH * MAP_BOTTOM).toInt().coerceIn(y0 + 1, bmp.height - 1)

        // หาจุดศูนย์กลาง (× สีเหลือง หรือกึ่งกลางกรอบถ้าไม่เจอ)
        var sumX = 0L; var sumY = 0L; var yellowCount = 0
        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val px = bmp.getPixel(x, y)
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                if (r > 190 && g > 170 && b < 85) { sumX += x; sumY += y; yellowCount++ }
                x += 2
            }
            y += 2
        }
        val cx = if (yellowCount >= 3) (sumX / yellowCount).toInt() else (x0 + x1) / 2
        val cy = if (yellowCount >= 3) (sumY / yellowCount).toInt() else (y0 + y1) / 2
        val maxDist = (minOf(x1 - x0, y1 - y0) * 0.42f).toInt().coerceAtLeast(18)

        val scores = IntArray(8)
        for (d in 0 until 8) {
            val (dx, dy) = DIRS[d]
            var hits = 0
            // ตรวจแนวเส้นออกไปข้างหน้า 3 แนวขนานกัน เพื่อไม่พลาดกำแพงบางๆ
            for (dist in 10..maxDist step 3) {
                val baseX = cx + (dx * dist).toInt()
                val baseY = cy + (dy * dist).toInt()
                for (side in -1..1) {
                    val pxX = (baseX + (-dy * side * 3).toInt()).coerceIn(x0, x1)
                    val pxY = (baseY + (dx * side * 3).toInt()).coerceIn(y0, y1)
                    if (isWallWhite(bmp.getPixel(pxX, pxY))) hits++
                }
            }
            scores[d] = hits
        }

        val best = (0 until 8).minByOrNull { scores[it] } ?: 0
        val blocked = (0 until 8).filter { scores[it] >= 4 }.map { SHORT_LABELS[it] }
        val summary = if (blocked.isEmpty()) "โล่งทุกทิศ" else "กำแพง: ${blocked.joinToString(",")}"
        return MinimapScanResult(scores, best, summary)
    }

    // เส้นกำแพงในมินิแมพจะเป็นสีขาว/เทาสว่าง (ไม่นับจุดสีเขียวผู้ติดตาม)
    private fun isWallWhite(px: Int): Boolean {
        val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
        val isNeutral = abs(r - g) < 28 && abs(g - b) < 28 && abs(r - b) < 28
        return isNeutral && r > 120 && g > 120 && b > 120
    }
}
