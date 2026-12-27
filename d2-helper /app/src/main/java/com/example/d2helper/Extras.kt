package com.example.d2helper

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator

// แจ้งเตือนด้วยการสั่นอย่างเดียว (เรื่องเดิมไม่เตือนซ้ำภายใน 60 วินาที)
object Alerts {
    private val last = HashMap<String, Long>()

    @Synchronized fun fire(context: Context, key: String, message: String) {
        val now = System.currentTimeMillis()
        if (now - (last[key] ?: 0L) < 60_000L) return
        last[key] = now
        Stats.lastAlert = message // ดูได้ในเมนู ⚙ ว่าสั่นเพราะอะไร
        try {
            @Suppress("DEPRECATION")
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(600L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION") vibrator.vibrate(600L)
            }
        } catch (_: Exception) {
        }
    }
}

// สรุปผลการฟาร์มตั้งแต่เปิดแอป
object Stats {
    @Volatile var lastAlert = ""
    private var runMs = 0L
    private var lastTick = 0L
    private var gold = 0L
    private var goldPiles = 0
    private var potions = 0
    private var lastGold = 0L
    private var lastGoldMs = 0L

    fun tick(running: Boolean) {
        val now = System.currentTimeMillis()
        if (running && lastTick != 0L) runMs += now - lastTick
        lastTick = if (running) now else 0L
    }

    fun potion() { potions++ }

    // reason เช่น "ทอง ทอง1829" (ยอดเดิมภายใน 15 วิ = กองเดิม ไม่นับซ้ำ)
    fun goldTapped(reason: String) {
        val amount = Regex("ทอง([0-9]+)").find(reason)?.groupValues?.get(1)?.toLongOrNull() ?: return
        val now = System.currentTimeMillis()
        if (amount == lastGold && now - lastGoldMs < 15_000L) return
        lastGold = amount
        lastGoldMs = now
        gold += amount
        goldPiles++
    }

    fun text(): String {
        val seconds = runMs / 1000
        val time = "%d:%02d".format(seconds / 60, seconds % 60)
        val alert = if (lastAlert.isEmpty()) "" else "\nเตือนล่าสุด: $lastAlert"
        return "⏱ เวลาฟาร์ม $time\n💰 ทองที่กดเก็บ ~$gold ($goldPiles กอง)\n🧪 กดยา $potions ครั้ง$alert"
    }
}

// บันทึกว่าบอททำอะไร ตอนไหน (เก็บ 600 บรรทัดล่าสุด จนกว่าแอปจะถูกปิด)
object BotLog {
    private val lines = ArrayDeque<String>()
    private var lastKey = ""
    private val clock = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)

    // key เดิมติดกันไม่บันทึกซ้ำ
    @Synchronized fun add(message: String, key: String = message) {
        if (key == lastKey) return
        lastKey = key
        lines.addLast("${clock.format(java.util.Date())} $message")
        while (lines.size > 600) lines.removeFirst()
    }

    @Synchronized fun text(): String =
        if (lines.isEmpty()) "ยังไม่มีบันทึก" else lines.joinToString("\n")

    @Synchronized fun clear() {
        lines.clear()
        lastKey = ""
    }
}
