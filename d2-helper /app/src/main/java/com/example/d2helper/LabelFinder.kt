package com.example.d2helper

import android.graphics.Bitmap

// color: 0=ขาว 1=ฟ้า 2=เหลือง 3=ทอง(Unique) 4=เขียว
class Label(val left: Int, val top: Int, val width: Int, val height: Int, val color: Int)

object LabelFinder {
    @Volatile var x = 0f
    @Volatile var y = 0f
    @Volatile var seenMs = 0L

    private fun colorOf(p: Int): Int {
        val r = (p shr 16) and 255
        val g = (p shr 8) and 255
        val b = p and 255
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        return when {
            mn > 150 && mx - mn < 35 -> 0
            b > 180 && r < 150 && g < 150 && b - r > 60 -> 1
            r > 190 && g > 180 && b < 120 -> 2
            r in 156..224 && g in 131..194 && b in 76..144 && r - b > 50 -> 3
            g > 180 && r < 90 && b < 90 -> 4
            else -> -1
        }
    }

    // ข้อความสีแดง "กระเป๋าไม่มีที่ว่างพอ" ด้านซ้ายเหนือลูกแก้วเลือด
    fun bagFullShown(bmp: Bitmap, w: Int, h: Int): Boolean {
        val x0 = (w * 0.20f).toInt()
        val y0 = (h * 0.66f).toInt()
        val rw = (w * 0.10f).toInt()
        val rh = (h * 0.08f).toInt()
        val px = IntArray(rw * rh)
        bmp.getPixels(px, 0, rw, x0, y0, rw, rh)
        val red = px.count {
            val r = (it shr 16) and 255
            val g = (it shr 8) and 255
            val b = it and 255
            r > 160 && g in 50..120 && b in 50..125 && r - g > 70
        }
        return red > rw * rh * 0.012f && red < rw * rh * 0.40f
    }

    // หาป้ายชื่อของ = กลุ่มตัวหนังสือสว่างบนพื้นมืด
    fun find(bmp: Bitmap, w: Int, h: Int): List<Label> {
        val full = IntArray(w * h)
        bmp.getPixels(full, 0, w, 0, 0, w, h)
        val sw = w / 2
        val sh = h / 2
        val cls = IntArray(sw * sh) { -1 }
        val dark = BooleanArray(sw * sh)
        val blue = BooleanArray(sw * sh)
        for (j in 0 until sh) for (i in 0 until sw) {
            val p = full[j * 2 * w + i * 2]
            val k = j * sw + i
            val pr = (p shr 16) and 255
            val pg = (p shr 8) and 255
            val pb = p and 255
            // พื้นป้ายปกติเป็นสีมืด ป้ายที่กำลังจะเก็บเป็นสีน้ำเงิน
            blue[k] = (pb in 80..180 && pr < 70 && pg < 110 && pb - pr > 50)
            dark[k] = maxOf(pr, pg, pb) < 100 || blue[k]
            cls[k] = colorOf(p)
        }
        val rx = maxOf(3, (sw * 0.0043f).toInt())
        val ry = 1
        val out = ArrayList<Label>()
        val mask = BooleanArray(sw * sh)
        val stack = IntArray(sw * sh)
        for (c in 0..4) {
            mask.fill(false)
            for (j in (sh * 0.09f).toInt() until (sh * 0.80f).toInt()) {
                for (i in (sw * 0.02f).toInt() until (sw * 0.86f).toInt()) {
                    if (cls[j * sw + i] != c) continue
                    for (yy in maxOf(0, j - ry)..minOf(sh - 1, j + ry)) {
                        for (xx in maxOf(0, i - rx)..minOf(sw - 1, i + rx)) mask[yy * sw + xx] = true
                    }
                }
            }
            for (start in mask.indices) {
                if (!mask[start]) continue
                var top = 0
                stack[top++] = start
                mask[start] = false
                var minX = sw; var maxX = 0; var minY = sh; var maxY = 0
                while (top > 0) {
                    val k = stack[--top]
                    val px = k % sw
                    val py = k / sw
                    minX = minOf(minX, px); maxX = maxOf(maxX, px)
                    minY = minOf(minY, py); maxY = maxOf(maxY, py)
                    if (px > 0 && mask[k - 1]) { mask[k - 1] = false; stack[top++] = k - 1 }
                    if (px < sw - 1 && mask[k + 1]) { mask[k + 1] = false; stack[top++] = k + 1 }
                    if (py > 0 && mask[k - sw]) { mask[k - sw] = false; stack[top++] = k - sw }
                    if (py < sh - 1 && mask[k + sw]) { mask[k + sw] = false; stack[top++] = k + sw }
                }
                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                if (bh < sh * 0.016f || bh > sh * 0.038f || bw < sw * 0.014f || bw > sw * 0.15f) continue
                var darkCount = 0
                var textCount = 0
                var blueCount = 0
                for (yy in minY..maxY) for (xx in minX..maxX) {
                    if (dark[yy * sw + xx]) darkCount++
                    if (blue[yy * sw + xx]) blueCount++
                    if (cls[yy * sw + xx] == c) textCount++
                }
                val area = (bw * bh).toFloat()
                if (darkCount / area < (if (blueCount / area > 0.2f) 0.40f else 0.55f) || textCount / area < 0.04f || textCount / area > 0.40f) continue
                val cx = (minX + maxX) / 2f / sw
                val cy = (minY + maxY) / 2f / sh
                if (cx < 0.20f && cy < 0.17f) continue                       // ปุ่มเมนู/แถบลอย
                if (cx > 0.44f && cx < 0.56f && cy > 0.51f && cy < 0.56f) continue // ชื่อตัวละคร
                if (cx > 0.30f && cx < 0.70f && cy > 0.73f) continue          // ชื่อแมพ/แถบล่าง
                if (cx > 0.76f && cy > 0.54f) continue                       // ปุ่มสกิลและไอคอนดินสอ
                out.add(Label(minX * 2, minY * 2, bw * 2, bh * 2, c))
            }
        }
        return out.sortedBy {
            val dx = it.left + it.width / 2f - w * 0.5f
            val dy = it.top + it.height / 2f - h * 0.46f
            dx * dx + dy * dy
        }
    }
}
