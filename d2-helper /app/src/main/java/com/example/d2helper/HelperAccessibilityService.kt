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
import android.text.TextUtils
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
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class HelperAccessibilityService : AccessibilityService() {

    companion object {
        const val APP_VERSION = "v3.1"
        const val JOY_CENTER_X = 0.115f
        const val JOY_CENTER_Y = 0.835f
        const val ATTACK_BTN_X = 0.92f
        const val ATTACK_BTN_Y = 0.84f
        const val POTION_BTN_X = 0.35f
        const val POTION_BTN_Y = 0.92f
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
    private var listBox: LinearLayout? = null

    private var botMode = BotMode.WALKING
    private var busy = false
    private var busySinceMs = 0L
    private var dirIdx = 0
    private var burstLeft = 0
    private var lastPotionMs = 0L
    private var lastPickupMs = 0L
    private var lastHp = 100
    private var monsterSeenMs = 0L

    private val patrolDirs = listOf(1f to 0f, 0.7f to 0.7f, 0f to 1f, -0.7f to 0.7f, -1f to 0f, -0.7f to -0.7f, 0f to -1f, 0.7f to -0.7f)
    private val patrolLabels = listOf("→ ขวา", "↘ ขวาล่าง", "↓ ลง", "↙ ซ้ายล่าง", "← ซ้าย", "↖ ซ้ายบน", "↑ บน", "↗ ขวาบน")

    private val autoLoop = object : Runnable {
        override fun run() {
            try {
                handler.post { debugText?.text = AppState.debugLine }
                if (!AppState.isRunning) { updateToggleUi(); handler.postDelayed(this, 300L); return }
                val now = System.currentTimeMillis()
                if (busy && now - busySinceMs > 2500L) busy = false
                if (busy) { handler.postDelayed(this, 100L); return }

                val hpNow = AppState.lastHpPercent
                if (hpNow < lastHp && hpNow > 0) { monsterSeenMs = now; botMode = BotMode.FIGHTING; burstLeft = 4 }
                lastHp = hpNow
                if (AppState.enemyBarVisible) monsterSeenMs = now

                if (hpNow in 1 until AppState.hpThreshold && now - lastPotionMs >= AppState.potionCooldownMs) {
                    lastPotionMs = now; tapNormalized(POTION_BTN_X, POTION_BTN_Y, 60L)
                    setStatus("HP $hpNow% • ปั้มเลือด"); handler.postDelayed(this, 220L); return
                }

                // กดเก็บของเมื่อ Tesseract ไทยเจอ "ทอง/ขวดยา" หรือตรวจเจอสีป้ายระดับสูง
                if ((now - AppState.lastLootTriggerMs) < 1800L && now - lastPickupMs > 900L) {
                    lastPickupMs = now; tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y, 90L)
                    setStatus("เก็บ: ${AppState.lootTriggerReason}"); handler.postDelayed(this, 220L); return
                }

                val fighting = (now - monsterSeenMs) < 2200L || AppState.enemyBarVisible
                val (sw, sh) = getScreenSize()
                val jx = sw * JOY_CENTER_X; val jy = sh * JOY_CENTER_Y

                when (botMode) {
                    BotMode.WALKING -> {
                        if (fighting) {
                            botMode = BotMode.FIGHTING; burstLeft = 4
                            setStatus("HP $hpNow% • เจอมอน! ตีรัว"); handler.postDelayed(this, 80L); return
                        }
                        val d = chooseWalkDirection()
                        val (dx, dy) = patrolDirs[d]
                        val r = (minOf(sw, sh) * 0.16f).coerceAtLeast(130f)
                        setStatus("HP $hpNow% • ${patrolLabels[d]}")
                        longWalk(jx, jy, jx + dx * r, jy + dy * r, 1300L)
                        dirIdx = d
                        handler.postDelayed(this, 1350L)
                    }
                    BotMode.FIGHTING -> {
                        if (burstLeft > 0) {
                            setStatus("HP $hpNow% • ตีรัว ($burstLeft)")
                            quickTap(sw * ATTACK_BTN_X, sh * ATTACK_BTN_Y, 60L)
                            burstLeft--; handler.postDelayed(this, 180L)
                        } else if (fighting) {
                            burstLeft = 3; handler.postDelayed(this, 150L)
                        } else {
                            botMode = BotMode.WALKING; setStatus("HP $hpNow% • เดินวนหามอน")
                            handler.postDelayed(this, 150L)
                        }
                    }
                }
            } catch (_: Exception) { busy = false; handler.postDelayed(this, 400L) }
        }
    }

    // ถ้าทิศปัจจุบันเจอกำแพงเส้นขาวบนมินิแมพ -> เปลี่ยนไปทิศที่โล่งที่สุดทันที
    private fun chooseWalkDirection(): Int {
        if (AppState.walkDir in 1..4) return when (AppState.walkDir) { 1 -> 0; 2 -> 2; 3 -> 4; else -> 6 }
        val walls = AppState.wallScores
        if (walls.size == 8 && walls[dirIdx % 8] >= 4) {
            return (0 until 8).minByOrNull { walls[it] } ?: AppState.bestOpenDir
        }
        return dirIdx % 8
    }

    override fun onServiceConnected() {
        super.onServiceConnected(); instance = this
        MonsterDatabase.load(this); AppState.loadPrefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        handler.post(autoLoop)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { AppState.isRunning = false; updateToggleUi() }
    override fun onDestroy() { super.onDestroy(); handler.removeCallbacksAndMessages(null); hideOverlay(); if (instance === this) instance = null }

    fun notifyMonsterMatched() { monsterSeenMs = System.currentTimeMillis(); botMode = BotMode.FIGHTING; burstLeft = 4 }
    fun tapNormalized(nx: Float, ny: Float, durationMs: Long = 60L) { val (sw, sh) = getScreenSize(); quickTap(sw * nx, sh * ny, durationMs) }

    private fun getScreenSize(): Pair<Int, Int> {
        val m = wm ?: (getSystemService(WINDOW_SERVICE) as WindowManager)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { val b = m.currentWindowMetrics.bounds; b.width() to b.height() }
        else { val pt = Point(); @Suppress("DEPRECATION") m.defaultDisplay.getRealSize(pt); pt.x to pt.y }
    }
    private fun longWalk(sx: Float, sy: Float, ex: Float, ey: Float, ms: Long) { runGesture(GestureDescription.StrokeDescription(Path().apply { moveTo(sx, sy); lineTo(ex, ey); lineTo(ex, ey) }, 0L, ms)) }
    private fun quickTap(x: Float, y: Float, ms: Long) { runGesture(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, ms)) }
    private fun runGesture(stroke: GestureDescription.StrokeDescription) {
        try {
            busy = true; busySinceMs = System.currentTimeMillis()
            val ok = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { busy = false }
                override fun onCancelled(gestureDescription: GestureDescription?) { busy = false }
            }, null)
            if (!ok) busy = false
        } catch (_: Exception) { busy = false }
    }

    private fun setStatus(msg: String) { AppState.lastStatus = msg; handler.post { statusText?.text = msg } }
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun oval(hex: String) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(hex)) }
    private fun pill(hex: String, r: Int = 14) = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = dp(r).toFloat(); setColor(Color.parseColor(hex)) }
    private fun sec(ctx: ContextThemeWrapper, t: String) = TextView(ctx).apply { text = t; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#90CAF9")); setPadding(dp(2), dp(6), 0, dp(2)) }
    private fun updateToggleUi() { handler.post { val r = AppState.isRunning; toggleBtn?.apply { text = if (r) "■" else "▶"; background = oval(if (r) "#EF6C00" else "#2E7D32") } } }

    private fun lootCb(ctx: ContextThemeWrapper, label: String, init: Boolean, onChg: (Boolean) -> Unit) = CheckBox(ctx).apply {
        text = label; textSize = 11f; setTextColor(Color.WHITE); isChecked = init
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnCheckedChangeListener { _, c -> onChg(c); AppState.savePrefs(this@HelperAccessibilityService) }
    }

    fun showOverlay() {
        handler.post {
            if (overlayRoot != null) return@post
            try {
                val m = wm ?: (getSystemService(WINDOW_SERVICE) as WindowManager); wm = m
                val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
                val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = pill("#E61C1F26", 24); setPadding(dp(6), dp(5), dp(6), dp(5)) }

                val btnStart = TextView(ctx).apply {
                    text = if (AppState.isRunning) "■" else "▶"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE); gravity = Gravity.CENTER; includeFontPadding = false
                    background = oval(if (AppState.isRunning) "#EF6C00" else "#2E7D32")
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(6) }
                }
                toggleBtn = btnStart
                val ver = TextView(ctx).apply { text = APP_VERSION; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#E0E0E0")); setPadding(dp(2), 0, dp(6), 0) }
                val btnMenu = TextView(ctx).apply {
                    text = "⚙"; textSize = 17f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; background = pill("#455A64", 10)
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(6) }
                    setOnClickListener { val pv = panelView ?: return@setOnClickListener; pv.visibility = if (pv.visibility == View.VISIBLE) View.GONE else View.VISIBLE; if (pv.visibility == View.VISIBLE) refreshMonsters(ctx) }
                }
                val btnClose = TextView(ctx).apply {
                    text = "✕"; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; background = pill("#B71C1C", 10)
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                    setOnClickListener { AppState.isRunning = false; hideOverlay() }
                }
                bar.addView(btnStart); bar.addView(ver); bar.addView(btnMenu); bar.addView(btnClose)

                val panel = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL; background = pill("#F2181C24", 12); setPadding(dp(12), dp(10), dp(12), dp(10))
                    visibility = View.GONE; layoutParams = LinearLayout.LayoutParams(dp(255), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
                }
                panelView = panel
                val st = TextView(ctx).apply { text = AppState.lastStatus; textSize = 12f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#FFD54F")); background = pill("#253042", 8); setPadding(dp(8), dp(5), dp(8), dp(5)) }
                statusText = st; panel.addView(st)
                val dbg = TextView(ctx).apply { text = AppState.debugLine; textSize = 10f; setTextColor(Color.parseColor("#B0BEC5")); setPadding(dp(2), dp(4), 0, dp(2)) }
                debugText = dbg; panel.addView(dbg)

                panel.addView(sec(ctx, "เก็บของตามคำ & สีป้าย"))
                val r1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                r1.addView(lootCb(ctx, "ทอง", AppState.lootGold) { AppState.lootGold = it })
                r1.addView(lootCb(ctx, "ขวดยา", AppState.lootPotions) { AppState.lootPotions = it })
                r1.addView(lootCb(ctx, "ของฟ้า", AppState.lootMagicBlue) { AppState.lootMagicBlue = it })
                val r2 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                r2.addView(lootCb(ctx, "เหลือง", AppState.lootRareYellow) { AppState.lootRareYellow = it })
                r2.addView(lootCb(ctx, "ทองU", AppState.lootUniqueGold) { AppState.lootUniqueGold = it })
                r2.addView(lootCb(ctx, "เขียวSet", AppState.lootSetGreen) { AppState.lootSetGreen = it })
                panel.addView(r1); panel.addView(r2)

                panel.addView(sec(ctx, "โหมดเดิน"))
                val dirs = listOf("อัตโนมัติ (หลบกำแพง)", "เดินขวา", "เดินลง", "เดินซ้าย", "เดินขึ้น")
                panel.addView(Spinner(ctx).apply {
                    background = pill("#263238", 8); adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, dirs); setSelection(AppState.walkDir.coerceIn(0, 4))
                    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { AppState.walkDir = pos; AppState.savePrefs(this@HelperAccessibilityService) }
                        override fun onNothingSelected(p: AdapterView<*>?) {}
                    }
                })

                panel.addView(sec(ctx, "มอนสเตอร์ที่ต้องการตี"))
                val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }; listBox = box
                panel.addView(ScrollView(ctx).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(95)); addView(box) })
                root.addView(bar); root.addView(panel)

                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
                val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = dp(12); y = dp(8) }

                // แตะสั้น = เริ่ม/หยุด | กดลากที่ปุ่มเริ่ม = ขยับทั้งแถบลอย
                var ix = 0; var iy = 0; var tx = 0f; var ty = 0f; var dragged = false
                val dragListener = View.OnTouchListener { v, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = ev.rawX; ty = ev.rawY; dragged = false; true }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = ev.rawX - tx; val dy = ev.rawY - ty
                            if (abs(dx) > 12 || abs(dy) > 12) dragged = true
                            params.x = ix + dx.toInt(); params.y = iy + dy.toInt()
                            try { m.updateViewLayout(root, params) } catch (_: Exception) {}; true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!dragged && v === btnStart) {
                                AppState.isRunning = !AppState.isRunning
                                if (AppState.isRunning) { botMode = BotMode.WALKING; lastHp = AppState.lastHpPercent; setStatus("เริ่มเดินหลบกำแพง...") }
                                else setStatus("หยุดชั่วคราว")
                                updateToggleUi()
                            }
                            true
                        }
                        else -> false
                    }
                }
                btnStart.setOnTouchListener(dragListener)
                bar.setOnTouchListener(dragListener)

                try { m.addView(root, params) } catch (_: Exception) { params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY; m.addView(root, params) }
                overlayRoot = root; refreshMonsters(ctx)
            } catch (e: Exception) { Toast.makeText(this, "เปิดแถบลอยไม่สำเร็จ: ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun refreshMonsters(ctx: ContextThemeWrapper) {
        val box = listBox ?: return; box.removeAllViews()
        val area = MonsterDatabase.areas.find { it.id == AppState.currentAreaId } ?: return
        val sel = AppState.getSelectedMonsters(this, area.id)
        area.monsters.forEach { mon ->
            box.addView(CheckBox(ctx).apply {
                text = mon.name; textSize = 11f; setTextColor(Color.WHITE); isChecked = sel.contains(mon.name)
                setOnCheckedChangeListener { _, c -> if (c) sel.add(mon.name) else sel.remove(mon.name); AppState.saveSelectedMonsters(this@HelperAccessibilityService, area.id, sel) }
            })
        }
    }

    fun hideOverlay() {
        handler.post {
            try { overlayRoot?.let { wm?.removeView(it) } } catch (_: Exception) {}
            overlayRoot = null; panelView = null; toggleBtn = null; statusText = null; debugText = null; listBox = null
        }
    }
}
