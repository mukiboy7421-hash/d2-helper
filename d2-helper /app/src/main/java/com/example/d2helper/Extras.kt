package com.example.d2helper

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast

// สั่น + เสียง + ข้อความเตือน (เรื่องเดิมไม่เตือนซ้ำภายใน 60 วินาที)
object Alerts {
    private val last = HashMap<String, Long>()

    @Synchronized fun fire(context: Context, key: String, message: String) {
        val now = System.currentTimeMillis()
        if (now - (last[key] ?: 0L) < 60_000L) return
        last[key] = now
        Stats.lastAlert = message
        try {
            @Suppress("DEPRECATION")
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            val pattern = longArrayOf(0, 400, 200, 400, 200, 400)
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION") vibrator.vibrate(pattern, -1)
            }
        } catch (_: Exception) {
        }
        Handler(Looper.getMainLooper()).post {
            try {
                val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100)
                tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900)
                Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, 1200L)
            } catch (_: Exception) {
            }
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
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
