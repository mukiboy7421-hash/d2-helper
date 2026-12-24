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
        const val APP_VERSION = "v3.0"
        const val JOY_CENTER_X = 0.115f
        const val JOY_CENTER_Y = 0.835f
        const val ATTACK_BTN_X = 0.92f
        const val ATTACK_BTN_Y = 0.84f
        const val POTION_BTN_X = 0.35f
        const val POTION_BTN_Y = 0.92f
        const val PICKUP_BTN_X = 0.965f
        const val PICKUP_BTN_Y = 0.34f

        private val COORD_REGEX = Regex("""(\d{2,3})\s*,\s*(\d{2,3})""")
        private val GOLD_KW = listOf("ทอง", "gold", "coin", "gp", "g0ld", "c0in")
        private val ITEM_KW = listOf("potion", "scroll", "ring", "amulet", "rune", "gem", "charm", "sword", "axe", "bow", "helm", "armor", "shield", "boots", "gloves", "belt", "wand", "staff", "cap", "sash", "key", "tome")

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
    private var listBox: LinearLayout? = null

    private var botMode = BotMode.WALKING
    private var busy = false
    private var busySinceMs = 0L
    private var dirIdx = 0
    private var walkSteps = 0
    private var burstLeft = 0
    private var lastPotionMs = 0L
    private var lastPickupMs = 0L
    private var lastHp = 100
    private var monsterSeenMs = 0L
    private var lastCoord: Pair<Int, Int>? = null
    private var stuckHits = 0
    private var lastOcrSnapshot = ""
    private var lootAfterFight = false

    private val patrolDirs = listOf(1f to 0f, 0.7f to 0.7f, 0f to 1f, -0.7f to 0.7f, -1f to 0f, -0.7f to -0.7f, 0f to -1f, 0.7f to -0.7f)
    private val patrolLabels = listOf("→ ขวา", "↘ ขวาล่าง", "↓ ลง", "↙ ซ้ายล่าง", "← ซ้าย", "↖ ซ้ายบน", "↑ บน", "↗ ขวาบน")

    private val autoLoop = object : Runnable {
        override fun run() {
            try {
                if (!AppState.isRunning) { updateToggleUi(); handler.postDelayed(this, 300L); return }
                val now = System.currentTimeMillis()
                // Watchdog: กันค้างถ้าระบบไม่ส่งผล gesture กลับมา
                if (busy && now - busySinceMs > 2500L) busy = false
                if (busy) { handler.postDelayed(this, 100L); return }

                val hpNow = AppState.lastHpPercent
                if (hpNow < lastHp && hpNow > 0) {
                    monsterSeenMs = now; botMode = BotMode.FIGHTING; burstLeft = 4; lootAfterFight = true
                }
                lastHp = hpNow

                if (AppState.enemyBarVisible) { monsterSeenMs = now; lootAfterFight = true }
                if (hpNow in 1 until AppState.hpThreshold && now - lastPotionMs >= AppState.potionCooldownMs) {
                    lastPotionMs = now; tapNormalized(POTION_BTN_X, POTION_BTN_Y, 60L)
                    setStatus("HP $hpNow% • ปั้มเลือด"); handler.postDelayed(this, 220L); return
                }

                val lootHit = AppState.lootGold && AppState.goldLabelVisible || shouldLoot(AppState.lastDetectedText)
                if ((lootAfterFight && (AppState.lootGold || AppState.lootItems) && now - lastPickupMs > 850L) ||
                    (lootHit && now - lastPickupMs > 1200L)) {
                    lootAfterFight = false; lastPickupMs = now
                    tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y, 85L)
                    setStatus("HP $hpNow% • เก็บของ/ทอง"); handler.postDelayed(this, 220L); return
                }

                val ocrText = AppState.lastDetectedText
                if (matchMonster(ocrText)) { monsterSeenMs = now; lootAfterFight = true }
                val fighting = (now - monsterSeenMs) < 2200L || AppState.enemyBarVisible
                val (sw, sh) = getScreenSize()
                val jx = sw * JOY_CENTER_X; val jy = sh * JOY_CENTER_Y

                when (botMode) {
                    BotMode.WALKING -> {
                        if (fighting) {
                            botMode = BotMode.FIGHTING; burstLeft = 4
                            setStatus("HP $hpNow% • เจอมอน! ตีรัว"); handler.postDelayed(this, 80L); return
                        }
                        if (AppState.walkDir == 0 && ocrText != lastOcrSnapshot) {
                            lastOcrSnapshot = ocrText
                            val cur = parseCoord(ocrText)
                            if (cur != null && lastCoord != null) {
                                val moved = abs(cur.first - lastCoord!!.first) + abs(cur.second - lastCoord!!.second)
                                if (moved <= 1) {
                                    stuckHits++
                                    if (stuckHits >= 2) { stuckHits = 0; walkSteps = 0; dirIdx = (dirIdx + 3) % 8 }
                                } else stuckHits = 0
                            }
                            if (cur != null) lastCoord = cur
                        }
                        val d = when (AppState.walkDir) { 1 -> 0; 2 -> 2; 3 -> 4; 4 -> 6; else -> dirIdx % 8 }
                        val (dx, dy) = patrolDirs[d]
                        val r = (minOf(sw, sh) * 0.16f).coerceAtLeast(130f)
                        setStatus("HP $hpNow% • ${patrolLabels[d]}")
                        longWalk(jx, jy, jx + dx * r, jy + dy * r, 1500L)
                        walkSteps++
                        if (AppState.walkDir == 0 && walkSteps >= 2) { walkSteps = 0; dirIdx = (dirIdx + 1) % 8 }
                        handler.postDelayed(this, 1550L)
                    }
                    BotMode.FIGHTING -> {
                        if (burstLeft > 0) {
                            setStatus("HP $hpNow% • ตีรัว ($burstLeft)")
                            quickTap(sw * ATTACK_BTN_X, sh * ATTACK_BTN_Y, 60L)
                            burstLeft--; handler.postDelayed(this, 180L)
                        } else if (fighting) {
                            burstLeft = 3; handler.postDelayed(this, 150L)
                        } else {
                            botMode = BotMode.WALKING; lootAfterFight = AppState.lootGold
                            setStatus("HP $hpNow% • เดินวนหามอน"); handler.postDelayed(this, 150L)
                        }
                    }
                }
            } catch (_: Exception) {
                busy = false; handler.postDelayed(this, 400L)
            }
        }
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

    fun notifyMonsterMatched() { monsterSeenMs = System.currentTimeMillis(); botMode = BotMode.FIGHTING; burstLeft = 4; lootAfterFight = true }
    fun tapPotion() { val now = System.currentTimeMillis(); if (now - lastPotionMs < AppState.potionCooldownMs) return; lastPotionMs = now; tapNormalized(POTION_BTN_X, POTION_BTN_Y, 60L) }
    fun tapAttack() { notifyMonsterMatched(); tapNormalized(ATTACK_BTN_X, ATTACK_BTN_Y, 60L) }
    fun tapNormalized(nx: Float, ny: Float, durationMs: Long = 60L) { val (sw, sh) = getScreenSize(); quickTap(sw * nx, sh * ny, durationMs) }

    private fun parseCoord(raw: String): Pair<Int, Int>? {
        val m = COORD_REGEX.find(raw) ?: return null
        val x = m.groupValues[1].toIntOrNull() ?: return null
        val y = m.groupValues[2].toIntOrNull() ?: return null
        return x to y
    }
    private fun shouldLoot(raw: String): Boolean {
        val s = raw.lowercase(); if (s.isBlank()) return false
        return (AppState.lootGold && GOLD_KW.any { s.contains(it) }) || (AppState.lootItems && ITEM_KW.any { s.contains(it) })
    }
    private fun matchMonster(raw: String): Boolean {
        val s = raw.lowercase(); if (s.isBlank()) return false
        val sel = AppState.getSelectedMonsters(this, AppState.currentAreaId)
        return sel.any { n -> val c = n.trim().lowercase(); c.isNotEmpty() && s.contains(c) && MonsterDatabase.allNpcs.none { it.equals(n, true) } }
    }
    private fun getScreenSize(): Pair<Int, Int> {
        val m = wm ?: (getSystemService(WINDOW_SERVICE) as WindowManager)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = m.currentWindowMetrics.bounds; b.width() to b.height()
        } else {
            val pt = Point(); @Suppress("DEPRECATION") m.defaultDisplay.getRealSize(pt); pt.x to pt.y
        }
    }
    private fun longWalk(sx: Float, sy: Float, ex: Float, ey: Float, ms: Long) {
        val p = Path().apply { moveTo(sx, sy); lineTo(ex, ey); lineTo(ex, ey) }
        runGesture(GestureDescription.StrokeDescription(p, 0L, ms))
    }
    private fun quickTap(x: Float, y: Float, ms: Long) {
        runGesture(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, ms))
    }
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
    private fun iconBtn(ctx: ContextThemeWrapper, sym: String, bg: String, sz: Int, circle: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        text = sym; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        gravity = Gravity.CENTER; includeFontPadding = false; setPadding(0, 0, 0, 0)
        background = if (circle) oval(bg) else pill(bg, 10)
        layoutParams = LinearLayout.LayoutParams(dp(sz), dp(sz)).apply { rightMargin = dp(6) }
        setOnClickListener { onClick() }
    }
    private fun secLabel(ctx: ContextThemeWrapper, t: String) = TextView(ctx).apply {
        text = t; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#90CAF9")); setPadding(dp(2), dp(8), 0, dp(2))
    }
    private fun spinnerAdp(ctx: ContextThemeWrapper, items: List<String>) = object : ArrayAdapter<String>(ctx, android.R.layout.simple_spinner_item, items) {
        override fun getView(pos: Int, cv: View?, parent: ViewGroup): View = (super.getView(pos, cv, parent) as TextView).apply {
            setTextColor(Color.WHITE); textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(8), dp(6), dp(20), dp(6))
        }
        override fun getDropDownView(pos: Int, cv: View?, parent: ViewGroup): View = (super.getDropDownView(pos, cv, parent) as TextView).apply {
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#263238")); textSize = 12f; setPadding(dp(10), dp(10), dp(10), dp(10))
        }
    }
    private fun updateToggleUi() {
        handler.post { val r = AppState.isRunning; toggleBtn?.apply { text = if (r) "■" else "▶"; background = oval(if (r) "#EF6C00" else "#2E7D32") } }
    }

    fun showOverlay() {
        handler.post {
            if (overlayRoot != null) return@post
            try {
                val m = wm ?: (getSystemService(WINDOW_SERVICE) as WindowManager); wm = m
                val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
                val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = pill("#E61C1F26", 24); setPadding(dp(6), dp(5), dp(6), dp(5)) }

                val btnStart = iconBtn(ctx, if (AppState.isRunning) "■" else "▶", if (AppState.isRunning) "#EF6C00" else "#2E7D32", 40, true) {
                    AppState.isRunning = !AppState.isRunning
                    if (AppState.isRunning) { botMode = BotMode.WALKING; lastHp = AppState.lastHpPercent; stuckHits = 0; setStatus("เริ่มเดินวน 8 ทิศ...") }
                    else setStatus("หยุดชั่วคราว")
                    updateToggleUi()
                }
                toggleBtn = btnStart
                val ver = TextView(ctx).apply { text = APP_VERSION; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#E0E0E0")); setPadding(dp(2), 0, dp(8), 0) }
                val btnMenu = iconBtn(ctx, "⚙", "#455A64", 34, false) {
                    val pv = panelView ?: return@iconBtn
                    pv.visibility = if (pv.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    if (pv.visibility == View.VISIBLE) refreshMonsters(ctx)
                }
                val btnClose = iconBtn(ctx, "✕", "#B71C1C", 34, false) { AppState.isRunning = false; hideOverlay() }.apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = 0 }
                bar.addView(btnStart); bar.addView(ver); bar.addView(btnMenu); bar.addView(btnClose)

                val panel = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL; background = pill("#F0181C24", 12); setPadding(dp(12), dp(10), dp(12), dp(10))
                    visibility = View.GONE; layoutParams = LinearLayout.LayoutParams(dp(250), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
                }
                panelView = panel
                val st = TextView(ctx).apply { text = AppState.lastStatus; textSize = 12f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#FFD54F")); background = pill("#253042", 8); setPadding(dp(8), dp(6), dp(8), dp(6)) }
                statusText = st; panel.addView(st)

                panel.addView(secLabel(ctx, "เก็บของอัตโนมัติ"))
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(CheckBox(ctx).apply { text = "ของ (Items)"; textSize = 12f; setTextColor(Color.WHITE); isChecked = AppState.lootItems; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); setOnCheckedChangeListener { _, c -> AppState.lootItems = c; AppState.savePrefs(this@HelperAccessibilityService) } })
                row.addView(CheckBox(ctx).apply { text = "ทอง (Gold)"; textSize = 12f; setTextColor(Color.WHITE); isChecked = AppState.lootGold; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); setOnCheckedChangeListener { _, c -> AppState.lootGold = c; AppState.savePrefs(this@HelperAccessibilityService) } })
                panel.addView(row)

                panel.addView(secLabel(ctx, "โหมดเดิน"))
                val dirs = listOf("อัตโนมัติ (วน 8 ทิศ)", "เดินขวา", "เดินลง", "เดินซ้าย", "เดินขึ้น")
                panel.addView(Spinner(ctx).apply {
                    background = pill("#263238", 8); adapter = spinnerAdp(ctx, dirs); setSelection(AppState.walkDir.coerceIn(0, 4))
                    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { AppState.walkDir = pos; walkSteps = 0; AppState.savePrefs(this@HelperAccessibilityService) }
                        override fun onNothingSelected(p: AdapterView<*>?) {}
                    }
                })

                panel.addView(secLabel(ctx, "แผนที่"))
                val areas = MonsterDatabase.areas
                if (areas.isNotEmpty()) {
                    panel.addView(Spinner(ctx).apply {
                        background = pill("#263238", 8); adapter = spinnerAdp(ctx, areas.map { it.name })
                        setSelection(areas.indexOfFirst { it.id == AppState.currentAreaId }.coerceAtLeast(0))
                        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { AppState.currentAreaId = areas[pos].id; AppState.savePrefs(this@HelperAccessibilityService); refreshMonsters(ctx) }
                            override fun onNothingSelected(p: AdapterView<*>?) {}
                        }
                    })
                }

                panel.addView(secLabel(ctx, "มอนสเตอร์ที่ต้องการตี"))
                val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }; listBox = box
                panel.addView(ScrollView(ctx).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(115)); addView(box) })
                root.addView(bar); root.addView(panel)

                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
                val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = dp(12); y = dp(8) }
                var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
                bar.setOnTouchListener { _, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = ev.rawX; ty = ev.rawY; false }
                        MotionEvent.ACTION_MOVE -> { params.x = ix + (ev.rawX - tx).toInt(); params.y = iy + (ev.rawY - ty).toInt(); try { m.updateViewLayout(root, params) } catch (_: Exception) {}; false }
                        else -> false
                    }
                }
                try { m.addView(root, params) } catch (_: Exception) { params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY; m.addView(root, params) }
                                overlayRoot = root; refreshMonsters(ctx)
            } catch (e: Exception) {
                Toast.makeText(this, "เปิดแถบลอยไม่สำเร็จ: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshMonsters(ctx: ContextThemeWrapper) {
        val box = listBox ?: return
        box.removeAllViews()
        val area = MonsterDatabase.areas.find { it.id == AppState.currentAreaId } ?: return
        val sel = AppState.getSelectedMonsters(this, area.id)
        area.monsters.forEach { mon ->
            box.addView(CheckBox(ctx).apply {
                text = mon.name
                textSize = 12f
                setTextColor(Color.WHITE)
                isChecked = sel.contains(mon.name)
                setOnCheckedChangeListener { _, c ->
                    if (c) sel.add(mon.name) else sel.remove(mon.name)
                    AppState.saveSelectedMonsters(this@HelperAccessibilityService, area.id, sel)
                }
            })
        }
    }

    fun hideOverlay() {
        handler.post {
            try { overlayRoot?.let { wm?.removeView(it) } } catch (_: Exception) {}
            overlayRoot = null; panelView = null; toggleBtn = null; statusText = null; listBox = null
        }
    }
}

