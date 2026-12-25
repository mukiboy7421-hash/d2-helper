package com.example.d2helper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.random.Random

class HelperAccessibilityService : AccessibilityService() {

    companion object {
        const val APP_VERSION = "v3.1"
        const val JOY_CENTER_X = 0.123f
        const val JOY_CENTER_Y = 0.82f
        const val ATTACK_BTN_X = 0.92f
        const val ATTACK_BTN_Y = 0.87f
        const val POTION_BTN_X = 0.41f // ขวดยาช่องแรก (0.35 คือปุ่มแต้มสเตตัส)
        const val POTION_BTN_Y = 0.94f
        const val PICKUP_BTN_X = 0.965f
        const val PICKUP_BTN_Y = 0.34f

        @Volatile var instance: HelperAccessibilityService? = null
            private set
    }

    private enum class BotMode { WALKING, FIGHTING }

    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var overlayRoot: LinearLayout? = null
    private var panelView: LinearLayout? = null
    private var toggleBtn: TextView? = null
    private var statusText: TextView? = null
    private var debugText: TextView? = null

    private var botMode = BotMode.WALKING
    private var busy = false
    private var busySinceMs = 0L
    private var dirIdx = 0
    private var nextDirSwitchMs = 0L
    private var burstLeft = 0
    private var lastPotionMs = 0L
    private var lastPickupMs = 0L
    private var lastHp = 100
    private var monsterSeenMs = 0L

    private val patrolDirs = listOf(
        1f to 0f, 0.7f to 0.7f, 0f to 1f, -0.7f to 0.7f,
        -1f to 0f, -0.7f to -0.7f, 0f to -1f, 0.7f to -0.7f
    )
    private val patrolLabels = listOf(
        "→ ขวา", "↘ ขวาล่าง", "↓ ลง", "↙ ซ้ายล่าง",
        "← ซ้าย", "↖ ซ้ายบน", "↑ บน", "↗ ขวาบน"
    )

    private var stuckCount = 0
    private var walking = false
    private var lootReadyMs = 0L
    private var lootTries = 0
    private var potionSlot = 0
    private var mapBefore = BooleanArray(0)
    private var escaping = false
    private var escapes = 0
    private var lastStuckMs = 0L
    private var lastLootName = ""
    private var lootBlockedUntil = 0L

    private val autoLoop = object : Runnable {
        override fun run() {
            try {
                debugText?.text = AppState.debugLine
                if (!AppState.isRunning) { walking = false; updateToggleUi(); handler.postDelayed(this, 300L); return }
                if (AppState.captureLost) {
                    // ไม่มีภาพ = บอทตาบอด ห้ามเดินต่อ
                    AppState.isRunning = false
                    updateToggleUi()
                    setStatus("⚠ การจับภาพหยุด กลับเข้าแอปแล้วกดปุ่ม 3 ใหม่")
                    android.widget.Toast.makeText(this@HelperAccessibilityService, "การจับภาพหยุด: กลับเข้าแอป D2 Helper แล้วกดปุ่ม 3 ใหม่", android.widget.Toast.LENGTH_LONG).show()
                    handler.postDelayed(this, 300L)
                    return
                }
                val now = System.currentTimeMillis()
                if (busy && now - busySinceMs > 2500L) busy = false
                if (busy) { handler.postDelayed(this, 100L); return }

                val hp = AppState.lastHpPercent
                if (hp in 1 until AppState.hpThreshold && now - lastPotionMs >= AppState.potionCooldownMs) {
                    lastPotionMs = now
                    // สลับกดขวดยา 4 ช่อง เผื่อช่องใดหมด
                    tapNormalized(POTION_BTN_X + 0.06f * potionSlot, POTION_BTN_Y, 60L)
                    potionSlot = (potionSlot + 1) % 4
                    setStatus("HP $hp% • ปั้มเลือด")
                    handler.postDelayed(this, 220L)
                    return
                }

                val (sw, sh) = getScreenSize()
                val jx = sw * JOY_CENTER_X
                val jy = sh * JOY_CENTER_Y
                val r = (minOf(sw, sh) * 0.16f).coerceAtLeast(130f)

                if (AppState.enemyFound) {
                    walking = false
                    if (AppState.enemyDist <= 0.45f) {
                        setStatus("HP $hp% • ตีมอน")
                        tapNormalized(ATTACK_BTN_X, ATTACK_BTN_Y, 60L)
                        handler.postDelayed(this, 280L)
                        return
                    }
                    if (AppState.walkAndAttack) {
                        setStatus("HP $hp% • เดินเข้าหามอน")
                        longWalk(jx, jy, jx + AppState.enemyDirX * r, jy + AppState.enemyDirY * r, 400L)
                        handler.postDelayed(this, 420L)
                        return
                    }
                }

                // เก็บของ: แตะที่ป้ายชื่อโดยตรง (ไม่ทำตอนเปิดเมนูบอทอยู่)
                val menuOpen = panelView?.visibility == View.VISIBLE
                if (!menuOpen && now >= lootBlockedUntil && (AppState.lootGold || AppState.lootGear || AppState.lootPotions) && now - AppState.lastLootTriggerMs < 6000L) {
                    walking = false
                    if (LabelFinder.seenMs < lootReadyMs) {
                        handler.postDelayed(this, 150L) // รอภาพใหม่หลังตัวละครหยุด
                        return
                    }
                    setStatus("เก็บ: ${AppState.lootTriggerReason}")
                    tapNormalized(LabelFinder.x, LabelFinder.y, 60L)
                    lootReadyMs = now + 900L
                    AppState.lastLootTriggerMs = 0L // รอเจอใหม่จากภาพถัดไป
                    if (lastLootName != AppState.lootTriggerReason) { lastLootName = AppState.lootTriggerReason; lootTries = 0 }
                    lootTries++
                    if (lootTries >= 6) { lootTries = 0; lootBlockedUntil = now + 8000L }
                    handler.postDelayed(this, 900L)
                    return
                }

                if (!AppState.walkAndAttack) {
                    setStatus("HP $hp% • รอมอนใกล้ตัว")
                    handler.postDelayed(this, 250L)
                    return
                }

                val motion = Vision.averageMotion()
                if (walking && motion >= 0f) {
                    // ดูมินิแมพก่อน (แม่นกว่า) ถ้าไม่มีกำแพงให้ดูค่อยใช้การขยับของภาพ
                    val same = Vision.mapUnchanged(mapBefore, Vision.mapSignature)
                    stuckCount = if (same ?: (motion < 2.5f)) stuckCount + 1 else 0
                }

                // มอนเลือดเต็มไม่มีหลอดให้เห็น จึงกดตีหลังเดินทุกก้าว ให้เกมเล็งมอนใกล้ตัวเอง
                if (walking && AppState.attackIsSword) {
                    walking = false
                    setStatus("HP $hp% • ลองตีหามอน")
                    tapNormalized(ATTACK_BTN_X, ATTACK_BTN_Y, 60L)
                    handler.postDelayed(this, 450L)
                    return
                }

                val d = chooseWalkDirection(now)
                dirIdx = d
                val (dx, dy) = patrolDirs[d]
                setStatus("HP $hp% • ${patrolLabels[d]} (ขยับ ${"%.1f".format(motion)})")
                Vision.resetMotion()
                walking = true
                val walkMs = if (escaping) 1200L else 600L
                escaping = false
                mapBefore = Vision.mapSignature
                lootReadyMs = now + walkMs
                longWalk(jx, jy, jx + dx * r, jy + dy * r, walkMs)
                handler.postDelayed(this, walkMs + 20L)
            } catch (_: Exception) {
                busy = false
                handler.postDelayed(this, 400L)
            }
        }
    }

    // เดินทิศเดิมไปเรื่อย ๆ เปลี่ยนเมื่อติด
    private fun chooseWalkDirection(now: Long): Int {
        if (AppState.walkDir in 1..4) {
            return when (AppState.walkDir) { 1 -> 0; 2 -> 2; 3 -> 4; else -> 6 }
        }
        val cur = dirIdx % 8
        if (stuckCount < 2) return cur
        stuckCount = 0
        // ติด: ถอยเฉียง ถ้าติดซ้ำในเวลาสั้น ๆ ให้สลับข้างและหมุนมากขึ้น ไม่วนซ้ำทางเดิม
        escapes = if (now - lastStuckMs < 8000L) escapes + 1 else 0
        lastStuckMs = now
        escaping = true
        val turn = intArrayOf(3, 6, 4, 1, 5, 2)[escapes % 6]
        return (cur + turn) % 8
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        handler.post(autoLoop)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { AppState.isRunning = false; updateToggleUi() }
    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        hideOverlay()
        if (instance === this) instance = null
    }

    fun notifyMonsterMatched() {
        monsterSeenMs = System.currentTimeMillis()
        if (botMode != BotMode.FIGHTING) {
            botMode = BotMode.FIGHTING
            burstLeft = 4
        }
    }

    fun tapNormalized(nx: Float, ny: Float, durationMs: Long = 60L) {
        val (sw, sh) = getScreenSize()
        quickTap(sw * nx, sh * ny, durationMs)
    }

    private fun getScreenSize(): Pair<Int, Int> {
        val m = wm ?: (getSystemService(WINDOW_SERVICE) as WindowManager)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = m.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val pt = Point()
            @Suppress("DEPRECATION") m.defaultDisplay.getRealSize(pt)
            pt.x to pt.y
        }
    }

    private fun longWalk(sx: Float, sy: Float, ex: Float, ey: Float, ms: Long) {
        runGesture(GestureDescription.StrokeDescription(Path().apply { moveTo(sx, sy); lineTo(ex, ey); lineTo(ex, ey) }, 0L, ms))
    }

    private fun quickTap(x: Float, y: Float, ms: Long) {
        runGesture(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, ms))
    }

    private fun runGesture(stroke: GestureDescription.StrokeDescription) {
        try {
            busy = true
            busySinceMs = System.currentTimeMillis()
            val ok = dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) { busy = false }
                    override fun onCancelled(gestureDescription: GestureDescription?) { busy = false }
                },
                null
            )
            if (!ok) busy = false
        } catch (_: Exception) {
            busy = false
        }
    }

    private fun setStatus(msg: String) {
        AppState.lastStatus = msg
        handler.post { statusText?.text = msg }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun oval(hex: String) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(hex)) }
    private fun pill(hex: String, r: Int = 14) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(r).toFloat()
        setColor(Color.parseColor(hex))
    }
    private fun sec(ctx: ContextThemeWrapper, t: String) = TextView(ctx).apply {
        text = t; textSize = 11f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#90CAF9"))
        setPadding(dp(2), dp(6), 0, dp(2))
    }
    private fun updateToggleUi() {
        handler.post {
            val r = AppState.isRunning
            toggleBtn?.apply {
                text = if (r) "■" else "▶"
                background = oval(if (r) "#EF6C00" else "#2E7D32")
            }
        }
    }

    private fun lootCb(ctx: ContextThemeWrapper, label: String, init: Boolean, onChg: (Boolean) -> Unit) = CheckBox(ctx).apply {
        text = label; textSize = 11f; setTextColor(Color.WHITE); isChecked = init
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnCheckedChangeListener { _, c -> onChg(c); AppState.savePrefs(this@HelperAccessibilityService) }
    }

    fun showOverlay() {
        handler.post {
            if (overlayRoot != null) return@post
            try {
                val m = wm ?: (getSystemService(WINDOW_SERVICE) as WindowManager)
                wm = m
                val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
                val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val bar = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = pill("#E61C1F26", 24)
                    setPadding(dp(6), dp(5), dp(6), dp(5))
                }

                val btnStart = TextView(ctx).apply {
                    text = if (AppState.isRunning) "■" else "▶"
                    textSize = 18f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE); gravity = Gravity.CENTER; includeFontPadding = false
                    background = oval(if (AppState.isRunning) "#EF6C00" else "#2E7D32")
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(6) }
                }
                toggleBtn = btnStart
                val ver = TextView(ctx).apply {
                    text = APP_VERSION; textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#E0E0E0")); setPadding(dp(2), 0, dp(6), 0)
                }
                val btnMenu = TextView(ctx).apply {
                    text = "⚙"; textSize = 17f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                    background = pill("#455A64", 10)
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(6) }
                    setOnClickListener {
                        val pv = panelView ?: return@setOnClickListener
                        pv.visibility = if (pv.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    }
                }
                val btnClose = TextView(ctx).apply {
                    text = "✕"; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                    background = pill("#B71C1C", 10)
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                    setOnClickListener { AppState.isRunning = false; hideOverlay() }
                }
                // ปุ่มเก็บของแยก 3 ปุ่มบนแถบลอย (สีทอง = เปิด, สีเทา = ปิด)
                fun toggle(name: String, get: () -> Boolean, set: (Boolean) -> Unit) = TextView(ctx).apply {
                    textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE); gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(34)).apply { rightMargin = dp(5) }
                    fun show() {
                        text = if (get()) "✓$name" else name
                        background = pill(if (get()) "#8D6E1F" else "#3A3F47", 10)
                    }
                    show()
                    setOnClickListener {
                        set(!get())
                        AppState.lastLootTriggerMs = 0L
                        AppState.savePrefs(this@HelperAccessibilityService)
                        show()
                    }
                }
                val btnGold = toggle("เงิน", { AppState.lootGold }, { AppState.lootGold = it })
                val btnGear = toggle("ของ", { AppState.lootGear }, { AppState.lootGear = it })
                val btnPot = toggle("ยา", { AppState.lootPotions }, { AppState.lootPotions = it })
                bar.addView(btnStart); bar.addView(ver); bar.addView(btnGold); bar.addView(btnGear); bar.addView(btnPot); bar.addView(btnMenu); bar.addView(btnClose)

                val panel = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = pill("#F2181C24", 12)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(dp(255), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
                }
                panelView = panel
                val st = TextView(ctx).apply {
                    text = AppState.lastStatus; textSize = 12f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#FFD54F"))
                    background = pill("#253042", 8)
                    setPadding(dp(8), dp(5), dp(8), dp(5))
                }
                statusText = st; panel.addView(st)
                val dbg = TextView(ctx).apply {
                    text = AppState.debugLine; textSize = 10f
                    setTextColor(Color.parseColor("#B0BEC5"))
                    setPadding(dp(2), dp(4), 0, dp(2))
                }
                debugText = dbg; panel.addView(dbg)

                panel.addView(sec(ctx, "ปุ่ม \"ของ\" จะเก็บสีเหล่านี้"))
                val r1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                r1.addView(lootCb(ctx, "ของฟ้า", AppState.lootMagicBlue) { AppState.lootMagicBlue = it })
                val r2 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                r2.addView(lootCb(ctx, "เหลือง", AppState.lootRareYellow) { AppState.lootRareYellow = it })
                r2.addView(lootCb(ctx, "ทองU", AppState.lootUniqueGold) { AppState.lootUniqueGold = it })
                r2.addView(lootCb(ctx, "เขียวSet", AppState.lootSetGreen) { AppState.lootSetGreen = it })
                panel.addView(r1); panel.addView(r2)

                panel.addView(sec(ctx, "โหมดเดิน"))
                val dirs = listOf("อัตโนมัติ (หลบกำแพง)", "เดินขวา", "เดินลง", "เดินซ้าย", "เดินขึ้น")
                panel.addView(Spinner(ctx).apply {
                    background = pill("#263238", 8)
                    adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, dirs)
                    setSelection(AppState.walkDir.coerceIn(0, 4))
                    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                            AppState.walkDir = pos
                            AppState.savePrefs(this@HelperAccessibilityService)
                        }
                        override fun onNothingSelected(p: AdapterView<*>?) {}
                    }
                })

                panel.addView(sec(ctx, "โหมดตีมอน"))
                panel.addView(CheckBox(ctx).apply {
                    text = "เดินตีมอนอัตโนมัติ"
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    isChecked = AppState.walkAndAttack
                    setOnCheckedChangeListener { _, c ->
                        AppState.walkAndAttack = c
                        AppState.savePrefs(this@HelperAccessibilityService)
                    }
                })

                root.addView(bar); root.addView(panel)

                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(12); y = dp(8) }

                var ix = 0; var iy = 0; var tx = 0f; var ty = 0f; var dragged = false
                val dragListener = View.OnTouchListener { v, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = ev.rawX; ty = ev.rawY; dragged = false; true }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = ev.rawX - tx; val dy = ev.rawY - ty
                            if (abs(dx) > 12 || abs(dy) > 12) dragged = true
                            params.x = ix + dx.toInt(); params.y = iy + dy.toInt()
                            try { m.updateViewLayout(root, params) } catch (_: Exception) {}
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!dragged && v === btnStart) {
                                AppState.isRunning = !AppState.isRunning
                                if (AppState.isRunning) {
                                    botMode = BotMode.WALKING
                                    nextDirSwitchMs = 0L
                                    lastHp = AppState.lastHpPercent
                                                setStatus("เริ่มเดินหามอน...")
                                } else {
                                    setStatus("หยุดชั่วคราว")
                                }
                                updateToggleUi()
                            }
                            true
                        }
                        else -> false
                    }
                }
                btnStart.setOnTouchListener(dragListener)
                bar.setOnTouchListener(dragListener)

                try {
                    m.addView(root, params)
                } catch (_: Exception) {
                    params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    m.addView(root, params)
                }
                overlayRoot = root
            } catch (e: Exception) {
                Toast.makeText(this, "เปิดแถบลอยไม่สำเร็จ: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun hideOverlay() {
        handler.post {
            try { overlayRoot?.let { wm?.removeView(it) } } catch (_: Exception) {}
            overlayRoot = null; panelView = null; toggleBtn = null; statusText = null; debugText = null
        }
    }
}

