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
        const val APP_VERSION = "v1.9"
        const val JOY_CENTER_X = 0.11f
        const val JOY_CENTER_Y = 0.82f
        const val ATTACK_BTN_X = 0.92f
        const val ATTACK_BTN_Y = 0.84f
        const val POTION_BTN_X = 0.35f
        const val POTION_BTN_Y = 0.92f
        const val PICKUP_BTN_X = 0.95f
        const val PICKUP_BTN_Y = 0.34f

        private val COORD_REGEX = Regex("""(\d{2,3})\s*,\s*(\d{2,3})""")
        private val GOLD_KW = listOf("gold", "coin", "ทอง")
        private val ITEM_KW = listOf(
            "potion", "scroll", "ring", "amulet", "rune", "gem", "charm",
            "sword", "axe", "bow", "helm", "armor", "shield", "boots",
            "gloves", "belt", "wand", "staff", "cap", "sash", "key", "tome"
        )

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
    private var walkDir = 0 // 0=อัตโนมัติ, 1=ขวา, 2=ลง, 3=ซ้าย, 4=ขึ้น
    private var dirIdx = 0
    private var walkSteps = 0
    private var burstLeft = 0
    private var lastPotionMs = 0L
    private var lastPickupMs = 0L
    private var lastHp = 100
    private var monsterSeenMs = 0L
    private var lootItems = true
    private var lootGold = true

    // เก็บพิกัดจาก OCR เพื่อเช็กติดกำแพง/ติดบ้าน
    private var lastCoord: Pair<Int, Int>? = null
    private var stuckHits = 0

    private val autoLoop = object : Runnable {
        override fun run() {
            if (!AppState.isRunning) {
                updateToggleUi()
                handler.postDelayed(this, 300L)
                return
            }
            if (busy) {
                handler.postDelayed(this, 100L)
                return
            }

            val now = System.currentTimeMillis()
            val hpNow = AppState.lastHpPercent
            if (hpNow < lastHp && hpNow > 0) {
                monsterSeenMs = now
                botMode = BotMode.FIGHTING
                burstLeft = 4
            }
            lastHp = hpNow

            if (hpNow in 1 until AppState.hpThreshold && now - lastPotionMs >= AppState.potionCooldownMs) {
                lastPotionMs = now
                tapNormalized(POTION_BTN_X, POTION_BTN_Y, 60L)
                setStatus("ปั้มเลือด ($hpNow%)")
                handler.postDelayed(this, 220L)
                return
            }

            if (now - lastPickupMs > 1200L && shouldLoot(AppState.lastDetectedText)) {
                lastPickupMs = now
                tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y, 60L)
                setStatus("เก็บของ")
                handler.postDelayed(this, 220L)
                return
            }

            if (matchMonster(AppState.lastDetectedText)) monsterSeenMs = now
            val sawMon = (now - monsterSeenMs) < 2200L
            val (sw, sh) = getScreenSize()
            val jx = sw * JOY_CENTER_X
            val jy = sh * JOY_CENTER_Y

            when (botMode) {
                BotMode.WALKING -> {
                    if (sawMon) {
                        botMode = BotMode.FIGHTING
                        burstLeft = 4
                        setStatus("เจอมอน! หยุดตีรัว")
                        handler.postDelayed(this, 80L)
                        return
                    }

                    // เช็กพิกัดกลางจอบน ถ้าไม่ขยับ -> เลี้ยวหนีกำแพง/บ้านทันที
                    val curCoord = parseCoord(AppState.lastDetectedText)
                    if (curCoord != null && lastCoord != null) {
                        val moved = abs(curCoord.first - lastCoord!!.first) + abs(curCoord.second - lastCoord!!.second)
                        if (moved <= 2) {
                            stuckHits++
                            if (stuckHits >= 1) {
                                stuckHits = 0
                                walkSteps = 0
                                dirIdx = (dirIdx + 2) % 4 // กลับหลังหันหนีผนัง/บ้าน
                                if (walkDir != 0) dirIdx = (walkDir + 1) % 4
                            }
                        } else {
                            stuckHits = 0
                        }
                    }
                    if (curCoord != null) lastCoord = curCoord

                    val d = if (walkDir in 1..4) walkDir - 1 else dirIdx
                    val dx = when (d) { 0 -> 1f; 2 -> -1f; else -> 0f }
                    val dy = when (d) { 1 -> 1f; 3 -> -1f; else -> 0f }
                    val r = (minOf(sw, sh) * 0.14f).coerceAtLeast(110f)
                    val label = when (d) { 0 -> "ขวา"; 1 -> "ลง"; 2 -> "ซ้าย"; else -> "ขึ้น" }
                    val coordTxt = curCoord?.let { " (${it.first},${it.second})" } ?: ""
                    setStatus("เดินวนทาง$label$coordTxt")

                    longWalk(jx, jy, jx + dx * r, jy + dy * r, 1400L)
                    walkSteps++
                    if (walkDir == 0 && walkSteps >= 2) {
                        walkSteps = 0
                        dirIdx = (dirIdx + 1) % 4
                    }
                    handler.postDelayed(this, 1450L)
                }
                BotMode.FIGHTING -> {
                    if (burstLeft > 0) {
                        setStatus("กำลังตีรัว ($burstLeft)")
                        quickTap(sw * ATTACK_BTN_X, sh * ATTACK_BTN_Y, 60L)
                        burstLeft--
                        handler.postDelayed(this, 180L)
                    } else if (sawMon) {
                        burstLeft = 3
                        handler.postDelayed(this, 150L)
                    } else {
                        botMode = BotMode.WALKING
                        setStatus("เดินวนหามอนต่อ...")
                        handler.postDelayed(this, 150L)
                    }
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)
        val p = getSharedPreferences(AppState.PREFS_NAME, MODE_PRIVATE)
        walkDir = p.getInt("walk_dir_v19", 0) // รีเซ็ตเป็นอัตโนมัติ (วน 4 ทิศ)
        lootItems = p.getBoolean("loot_items_v19", true)
        lootGold = p.getBoolean("loot_gold_v19", true)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        handler.post(autoLoop)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        AppState.isRunning = false
        updateToggleUi()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        hideOverlay()
        if (instance === this) instance = null
    }

    fun notifyMonsterMatched() {
        monsterSeenMs = System.currentTimeMillis()
        botMode = BotMode.FIGHTING
        burstLeft = 4
    }

    fun tapPotion() {
        val now = System.currentTimeMillis()
        if (now - lastPotionMs < AppState.potionCooldownMs) return
        lastPotionMs = now
        tapNormalized(POTION_BTN_X, POTION_BTN_Y, 60L)
    }

    fun tapAttack() {
        notifyMonsterMatched()
        tapNormalized(ATTACK_BTN_X, ATTACK_BTN_Y, 60L)
    }

    fun tapNormalized(nx: Float, ny: Float, durationMs: Long = 60L) {
        val (sw, sh) = getScreenSize()
        quickTap(sw * nx, sh * ny, durationMs)
    }

    private fun parseCoord(raw: String): Pair<Int, Int>? {
        val m = COORD_REGEX.find(raw) ?: return null
        val x = m.groupValues[1].toIntOrNull() ?: return null
        val y = m.groupValues[2].toIntOrNull() ?: return null
        return x to y
    }

    private fun shouldLoot(raw: String): Boolean {
        val s = raw.lowercase()
        if (s.isBlank() || s == "-") return false
        return (lootGold && GOLD_KW.any { s.contains(it) }) ||
            (lootItems && ITEM_KW.any { s.contains(it) })
    }

    private fun matchMonster(raw: String): Boolean {
        val s = raw.lowercase()
        if (s.isBlank() || s == "-") return false
        val sel = AppState.getSelectedMonsters(this, AppState.currentAreaId)
        return sel.any { n ->
            val c = n.trim().lowercase()
            c.isNotEmpty() && s.contains(c) && MonsterDatabase.allNpcs.none { it.equals(n, true) }
        }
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
        val path = Path().apply { moveTo(sx, sy); lineTo(ex, ey); lineTo(ex, ey) }
        runGesture(GestureDescription.StrokeDescription(path, 0L, ms))
    }

    private fun quickTap(x: Float, y: Float, ms: Long) {
        val path = Path().apply { moveTo(x, y) }
        runGesture(GestureDescription.StrokeDescription(path, 0L, ms))
    }

    private fun runGesture(stroke: GestureDescription.StrokeDescription) {
        busy = true
        val g = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { busy = false }
            override fun onCancelled(gestureDescription: GestureDescription?) { busy = false }
        }, null)
    }

    private fun saveExtra() {
        getSharedPreferences(AppState.PREFS_NAME, MODE_PRIVATE).edit()
            .putInt("walk_dir_v19", walkDir)
            .putBoolean("loot_items_v19", lootItems)
            .putBoolean("loot_gold_v19", lootGold)
            .apply()
    }

    private fun setStatus(msg: String) {
        AppState.lastStatus = msg
        handler.post { statusText?.text = msg }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun oval(hex: String) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(Color.parseColor(hex))
    }

    private fun pill(hex: String, radiusDp: Int = 14) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(Color.parseColor(hex))
    }

    private fun iconBtn(ctx: ContextThemeWrapper, symbol: String, bgHex: String, sizeDp: Int, isCircle: Boolean, onClick: () -> Unit): TextView {
        return TextView(ctx).apply {
            text = symbol
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(0, 0, 0, 0)
            background = if (isCircle) oval(bgHex) else pill(bgHex, 10)
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { rightMargin = dp(6) }
            setOnClickListener { onClick() }
        }
    }

    private fun sectionLabel(ctx: ContextThemeWrapper, title: String) = TextView(ctx).apply {
        text = title
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#90CAF9"))
        setPadding(dp(2), dp(8), 0, dp(2))
    }

    private fun styledSpinnerAdapter(ctx: ContextThemeWrapper, items: List<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(ctx, android.R.layout.simple_spinner_item, items) {
            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(pos, convertView, parent) as TextView
                tv.setTextColor(Color.WHITE)
                tv.textSize = 12f
                tv.maxLines = 1
                tv.ellipsize = TextUtils.TruncateAt.END
                tv.setPadding(dp(8), dp(6), dp(20), dp(6))
                return tv
            }
            override fun getDropDownView(pos: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(pos, convertView, parent) as TextView
                tv.setTextColor(Color.WHITE)
                tv.setBackgroundColor(Color.parseColor("#263238"))
                tv.textSize = 12f
                tv.setPadding(dp(10), dp(10), dp(10), dp(10))
                return tv
            }
        }
    }

    private fun updateToggleUi() {
        handler.post {
            val run = AppState.isRunning
            toggleBtn?.apply {
                text = if (run) "■" else "▶"
                background = oval(if (run) "#EF6C00" else "#2E7D32")
            }
        }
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

                val btnStart = iconBtn(ctx, if (AppState.isRunning) "■" else "▶", if (AppState.isRunning) "#EF6C00" else "#2E7D32", 40, true) {
                    AppState.isRunning = !AppState.isRunning
                    if (AppState.isRunning) {
                        botMode = BotMode.WALKING
                        lastHp = AppState.lastHpPercent
                        stuckHits = 0
                        setStatus("เริ่มเดินวนหามอน...")
                    } else {
                        setStatus("หยุดชั่วคราว")
                    }
                    updateToggleUi()
                }
                toggleBtn = btnStart

                val ver = TextView(ctx).apply {
                    text = APP_VERSION
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#E0E0E0"))
                    setPadding(dp(2), 0, dp(8), 0)
                }

                val btnMenu = iconBtn(ctx, "⚙", "#455A64", 34, false) {
                    val pv = panelView ?: return@iconBtn
                    pv.visibility = if (pv.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    if (pv.visibility == View.VISIBLE) refreshMonsters(ctx)
                }

                val btnClose = iconBtn(ctx, "✕", "#B71C1C", 34, false) {
                    AppState.isRunning = false
                    hideOverlay()
                }.apply {
                    (layoutParams as LinearLayout.LayoutParams).rightMargin = 0
                }

                bar.addView(btnStart); bar.addView(ver); bar.addView(btnMenu); bar.addView(btnClose)

                val panel = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = pill("#F0181C24", 12)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(dp(250), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(6)
                    }
                }
                panelView = panel

                val status = TextView(ctx).apply {
                    text = AppState.lastStatus
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#FFD54F"))
                    background = pill("#253042", 8)
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }
                statusText = status
                panel.addView(status)

                panel.addView(sectionLabel(ctx, "เก็บของอัตโนมัติ"))
                val lootRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                lootRow.addView(CheckBox(ctx).apply {
                    text = "ของ (Items)"; textSize = 12f; setTextColor(Color.WHITE); isChecked = lootItems
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnCheckedChangeListener { _, c -> lootItems = c; saveExtra() }
                })
                lootRow.addView(CheckBox(ctx).apply {
                    text = "เงิน (Gold)"; textSize = 12f; setTextColor(Color.WHITE); isChecked = lootGold
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnCheckedChangeListener { _, c -> lootGold = c; saveExtra() }
                })
                panel.addView(lootRow)

                panel.addView(sectionLabel(ctx, "โหมดเดิน"))
                val dirs = listOf("อัตโนมัติ (วน 4 ทิศ)", "เดินขวาอย่างเดียว", "เดินลงอย่างเดียว", "เดินซ้ายอย่างเดียว", "เดินขึ้นอย่างเดียว")
                panel.addView(Spinner(ctx).apply {
                    background = pill("#263238", 8)
                    adapter = styledSpinnerAdapter(ctx, dirs)
                    setSelection(walkDir.coerceIn(0, 4))
                    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                            walkDir = pos; walkSteps = 0; saveExtra()
                        }
                        override fun onNothingSelected(p: AdapterView<*>?) {}
                    }
                })

                                panel.addView(sectionLabel(ctx, "แผนที่ (${AppState.difficulty})"))
                val areas = MonsterDatabase.areas
                if (areas.isNotEmpty()) {
                    val names = areas.map { "${it.name} (lv.${it.levelFor(AppState.difficulty)})" }
                    panel.addView(Spinner(ctx).apply {
                        background = pill("#263238", 8)
                        adapter = styledSpinnerAdapter(ctx, names)
                        setSelection(areas.indexOfFirst { it.id == AppState.currentAreaId }.coerceAtLeast(0))
                        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                                AppState.currentAreaId = areas[pos].id
                                AppState.savePrefs(this@HelperAccessibilityService)
                                refreshMonsters(ctx)
                            }
                            override fun onNothingSelected(p: AdapterView<*>?) {}
                        }
                    })
                }

                panel.addView(sectionLabel(ctx, "มอนสเตอร์ที่ต้องการตี"))
                val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                listBox = box
                panel.addView(ScrollView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(115))
                    addView(box)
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

                var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
                bar.setOnTouchListener { _, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = ev.rawX; ty = ev.rawY; false }
                        MotionEvent.ACTION_MOVE -> {
                            params.x = ix + (ev.rawX - tx).toInt()
                            params.y = iy + (ev.rawY - ty).toInt()
                            try { m.updateViewLayout(root, params) } catch (_: Exception) {}
                            false
                        }
                        else -> false
                    }
                }

                try { m.addView(root, params) } catch (_: Exception) {
                    params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    m.addView(root, params)
                }
                overlayRoot = root
                refreshMonsters(ctx)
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
                text = mon.name; textSize = 12f; setTextColor(Color.WHITE)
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
