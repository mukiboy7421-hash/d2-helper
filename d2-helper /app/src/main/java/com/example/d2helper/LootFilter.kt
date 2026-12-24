package com.example.d2helper

import android.graphics.Bitmap
import android.graphics.Color

data class LootMatch(
    val shouldPickup: Boolean,
    val reason: String
)

object LootFilter {
    private val GOLD_KW = listOf("ทอง", "gold", "coin", "ทoง", "ท0ง")
    private val POTION_KW = listOf("ขวดยา", "ยาฟื้น", "ยามานา", "ยาเลือด", "potion", "heal", "mana")
    private val MISC_GOOD_KW = listOf("rune", "รูน", "charm", "เครื่องราง", "gem", "อัญมณี", "ring", "แหวน", "amulet", "สร้อย")

    fun checkText(
        rawText: String,
        wantGold: Boolean,
        wantPotions: Boolean,
        wantItems: Boolean
    ): LootMatch {
        if (rawText.isBlank()) return LootMatch(false, "")
        val lower = rawText.lowercase()
        if (wantGold && GOLD_KW.any { lower.contains(it) }) return LootMatch(true, "เจอทอง")
        if (wantPotions && POTION_KW.any { lower.contains(it) }) return LootMatch(true, "เจอขวดยา")
        if (wantItems && MISC_GOOD_KW.any { lower.contains(it) }) return LootMatch(true, "เจอของสำคัญ")
        return LootMatch(false, "")
    }

    // ตรวจสีตัวหนังสือบนป้ายไอเทมบริเวณรอบตัวละคร (ROI กลางจอ)
    fun checkRarityColors(
        bmp: Bitmap,
        screenW: Int,
        screenH: Int,
        wantMagicBlue: Boolean,
        wantRareYellow: Boolean,
        wantUniqueGold: Boolean,
        wantSetGreen: Boolean
    ): LootMatch {
        val x0 = (screenW * 0.25f).toInt().coerceIn(0, bmp.width - 1)
        val x1 = (screenW * 0.75f).toInt().coerceIn(x0 + 1, bmp.width - 1)
        val y0 = (screenH * 0.22f).toInt().coerceIn(0, bmp.height - 1)
        val y1 = (screenH * 0.68f).toInt().coerceIn(y0 + 1, bmp.height - 1)

        var blue = 0; var yellow = 0; var gold = 0; var green = 0
        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val px = bmp.getPixel(x, y)
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                if (wantMagicBlue && b > 175 && r < 130 && g in 95..170) blue++
                else if (wantRareYellow && r > 220 && g > 215 && b < 110) yellow++
                else if (wantUniqueGold && r in 175..225 && g in 145..185 && b in 90..135) gold++
                else if (wantSetGreen && g > 205 && r < 75 && b < 75) green++
                x += 8
            }
            y += 8
        }
        return when {
            wantUniqueGold && gold >= 6 -> LootMatch(true, "ของทอง(Unique)")
            wantSetGreen && green >= 6 -> LootMatch(true, "ของเขียว(Set)")
            wantRareYellow && yellow >= 6 -> LootMatch(true, "ของเหลือง(Rare)")
            wantMagicBlue && blue >= 8 -> LootMatch(true, "ของฟ้า(Magic)")
            else -> LootMatch(false, "")
        }
    }
}
