package com.example.d2helper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class HelperAccessibilityService : AccessibilityService() {

    companion object {
        const val APP_VERSION = "v1.8"

        // พิกัดปุ่มจากภาพหน้าจอแนวนอนของเกม
        const val JOY_CENTER_X = 0.11f
        const val JOY_CENTER_Y = 0.82f
        const val ATTACK_BTN_X = 0.92f
        const val ATTACK_BTN_Y = 0.84f
        const val POTION_BTN_X = 0.35f
        const val POTION_BTN_Y = 0.92f
        const val PICKUP_BTN_X = 0.95f
        const val PICKUP_BTN_Y = 0.34f

        private val GOLD_KEYWORDS = listOf("gold", "coin", "ทอง")
        private val ITEM_KEYWORDS = listOf(
            "potion", "scroll", "ring", "amulet", "rune", "gem", "charm",
            "sword", "axe", "bow", "helm", "armor", "shield", "boots",
            "gloves", "belt", "wand", "staff", "cap", "sash", "key", "tome"
        )

        @Volatile
        var instance: HelperAccessibilityService? = null
            private set
    }

    private enum class BotMode { WALKING, FIGHTING }

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var overlayRoot: LinearLayout? = null
    private var panelView: LinearLayout? = null
    private var toggleBtn: Button? = null
    private var statusText: TextView? = null
    private var monsterListContainer: LinearLayout? = null

    private var botMode = BotMode.WALKING
    private var isGestureBusy = false
    private var walkDirection = 0 // 0=อัตโนมัติ, 1=ขวา, 2=ลง, 3=ซ้าย, 4=ขึ้น
    private var currentDirIndex = 0
    private var walkStepsInDir = 0
    private var combatBurstLeft = 0
    private var lastPotionMs = 0L
    private var lastPickupMs = 0L
    private var lastSeenHp = 100
    private var monsterSeenAtMs = 0L
    private var lootItemsEnabled = true
    private var lootGoldEnabled = true

    private val autoLoop = object : Runnable {
        override fun run() {
            if (!AppState.isRunning) {
                updateToggleUi()
                handler.postDelayed(this, 300L)
                return
            }

            if (isGestureBusy) {
                handler.postDelayed(this, 100L)
                return
            }

            val now = System.currentTimeMillis()
            val hpNow = AppState.lastHpPercent

            // ตรวจว่าโดนมอนตี (เลือดลด) -> หยุดเดินแล้วสวนกลับทันที
            if (hpNow < lastSeenHp && hpNow > 0) {
                monsterSeenAtMs = now
                botMode = BotMode.FIGHTING
                combatBurstLeft = 4
            }
            lastSeenHp = hpNow

            // ปั้มเลือดอัตโนมัติเมื่อเลือดต่ำ
            if (hpNow in 1 until AppState.hpThreshold && (now - lastPotionMs) >= AppState.potionCooldownMs) {
                lastPotionMs = now
                tapNormalized(POTION_BTN_X, POTION_BTN_Y, 60L)
                setStatus("ปั้มเลือด (${hpNow}%)")
                handler.postDelayed(this, 220L)
                return
            }

            // เก็บของ/เงินเฉพาะเมื่อ OCR อ่านเจอคำตรงเงื่อนไข
            if ((now - lastPickupMs) > 1200L && shouldTapLoot(AppState.lastDetectedText)) {
                lastPickupMs = now
                tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y, 60L)
                setStatus("เก็บของตามเงื่อนไข")
                handler.postDelayed(this, 220L)
                return
            }

            // ตรวจชื่อมอนจาก OCR เทียบกับตัวที่ติ๊กไว้
            if (hasSelectedMonsterInOcr(AppState.lastDetectedText)) {
                monsterSeenAtMs = now
            }

            val recentlySawMonster = (now - monsterSeenAtMs) < 2200L
            val (sw, sh) = getScreenSize()
            val joyX = sw * JOY_CENTER_X
            val joyY = sh * JOY_CENTER_Y
            val atkX = sw * ATTACK_BTN_X
            val atkY = sh * ATTACK_BTN_Y

            when (botMode) {
                BotMode.WALKING -> {
                    if (recentlySawMonster) {
                        botMode = BotMode.FIGHTING
                        combatBurstLeft = 4
                        setStatus("เจอมอน! หยุดตีรัว")
                        handler.postDelayed(this, 80L)
                        return
                    }

                    val dir = if (walkDirection in 1..4) walkDirection - 1 else currentDirIndex
                    val dx = when (dir) { 0 -> 1f; 2 -> -1f; else -> 0f }
                    val dy = when (dir) { 1 -> 1f; 3 -> -1f; else -> 0f }
                    val radius = (minOf(sw, sh) * 0.14f).coerceAtLeast(110f)
                    val dirLabel = when (dir) { 0 -> "ขวา"; 1 -> "ลง"; 2 -> "ซ้าย"; else -> "ขึ้น" }

                    setStatus("เดินยาวไปทาง$dirLabel...")
                    performLongWalk(
                        startX = joyX,
                        startY = joyY,
                        endX = joyX + dx * radius,
                        endY = joyY + dy * radius,
                        durationMs = 1800L
                    )

                    walkStepsInDir++
                    if (walkDirection == 0 && walkStepsInDir >= 4) {
                        walkStepsInDir = 0
                        currentDirIndex = (currentDirIndex + 1) % 4
                    }
                    handler.postDelayed(this, 1850L)
                }

                BotMode.FIGHTING -> {
                    if (combatBurstLeft > 0) {
                        setStatus("กำลังตีรัว (${combatBurstLeft})")
                        performQuickTap(atkX, atkY, 60L)
                        combatBurstLeft--
                        handler.postDelayed(this, 180L)
                    } else if (recentlySawMonster) {
                        combatBurstLeft = 3
                        handler.postDelayed(this, 150L)
                    } else {
                        botMode = BotMode.WALKING
                        setStatus("เดินหามอนต่อ...")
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
        walkDirection = p.getInt("walk_dir_v18", 0)
        lootItemsEnabled = p.getBoolean("loot_items_v18", true)
        lootGoldEnabled = p.getBoolean("loot_gold_v18", true)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        handler.post(autoLoop)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // ใช้ลูปจับจังหวะจาก autoLoop และ OCR จาก ScreenMonitorService
    }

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
        monsterSeenAtMs = System.currentTimeMillis()
        botMode = BotMode.FIGHTING
        combatBurstLeft = 4
    }

    fun tapPotion() {
        val now = System.currentTimeMillis()
        if ((now - lastPotionMs) < AppState.potionCooldownMs) return
        lastPotionMs = now
        tapNormalized(POTION_BTN_X, POTION_BTN_Y, 60L)
    }

    fun tapAttack() {
        notifyMonsterMatched()
        tapNormalized(ATTACK_BTN_X, ATTACK_BTN_Y, 60L)
    }

    fun tapNormalized(nx: Float, ny: Float, durationMs: Long = 60L) {
        val (sw, sh) = getScreenSize()
        performQuickTap(sw * nx, sh * ny, durationMs)
    }

    private fun shouldTapLoot(rawText: String): Boolean {
        val lower = rawText.lowercase()
        if (lower.isBlank() || lower == "-") return false
        val hitGold = lootGoldEnabled && GOLD_KEYWORDS.any { lower.contains(it) }
        val hitItem = lootItemsEnabled && ITEM_KEYWORDS.any { lower.contains(it) }
        return hitGold || hitItem
    }

    private fun hasSelectedMonsterInOcr(rawText: String): Boolean {
        val lower = rawText.lowercase()
        if (lower.isBlank() || lower == "-") return false
        val selected = AppState.getSelectedMonsters(this, AppState.currentAreaId)
        if (selected.isEmpty()) return false
        return selected.any { name ->
            val clean = name.trim().lowercase()
            clean.isNotEmpty() && lower.contains(clean) && !MonsterDatabase.allNpcs.any { it.equals(name, true) }
        }
    }

    private fun getScreenSize(): Pair<Int, Int> {
        val wm = windowManager ?: (getSystemService(WINDOW_SERVICE) as WindowManager)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val p = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(p)
            p.x to p.y
        }
    }

    private fun performLongWalk(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ) {
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        isGestureBusy = true
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                isGestureBusy = false
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                isGestureBusy = false
            }
        }, null)
    }

    private fun performQuickTap(x: Float, y: Float, durationMs: Long) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        isGestureBusy = true
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                isGestureBusy = false
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                isGestureBusy = false
            }
        }, null)
    }

    private fun saveExtraPrefs() {
        getSharedPreferences(AppState.PREFS_NAME, MODE_PRIVATE).edit()
            .putInt("walk_dir_v18", walkDirection)
            .putBoolean("loot_items_v18", lootItemsEnabled)
            .putBoolean("loot_gold_v18", lootGoldEnabled)
            .apply()
    }

    private fun setStatus(msg: String) {
        AppState.lastStatus = msg
        handler.post { statusText?.text = "สถานะ: $msg" }
    }

    private fun circleBg(colorHex: String): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(colorHex))
        }
    }

    private fun pillBg(colorHex: String, radiusPx: Float = 48f): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(colorHex))
        }
    }

    private fun updateToggleUi() {
        handler.post {
            val running = AppState.isRunning
            toggleBtn?.apply {
                text = if (running) "■" else "▶"
                background = circleBg(if (running) "#EF6C00" else "#2E7D32")
            }
        }
    }

    fun showOverlay() {
        handler.post {
            if (overlayRoot != null) return@post
            try {
                val wm = windowManager ?: (getSystemService(WINDOW_SERVICE) as WindowManager)
                windowManager = wm
                val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)

                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(8, 8, 8, 8)
                }

                val bar = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = pillBg("#CC1E1E1E", 60f)
                    setPadding(16, 10, 16, 10)
                }

                val btnStartStop = Button(ctx).apply {
                    text = if (AppState.isRunning) "■" else "▶"
                    textSize = 20f
                    setTextColor(Color.WHITE)
                    background = circleBg(if (AppState.isRunning) "#EF6C00" else "#2E7D32")
                    layoutParams = LinearLayout.LayoutParams(104, 104).apply { rightMargin = 12 }
                    setOnClickListener {
                        AppState.isRunning = !AppState.isRunning
                        if (AppState.isRunning) {
                            botMode = BotMode.WALKING
                            lastSeenHp = AppState.lastHpPercent
                            setStatus("เริ่มเดินยาวหามอน...")
                        } else {
                            setStatus("หยุดชั่วคราว")
                        }
                        updateToggleUi()
                    }
                }
                toggleBtn = btnStartStop

                val verLabel = TextView(ctx).apply {
                    text = APP_VERSION
                    textSize = 12f
                    setTextColor(Color.LTGRAY)
                    setPadding(4, 0, 12, 0)
                }

                val btnMenu = Button(ctx).apply {
                    text = "⚙"
                    textSize = 16f
                    setTextColor(Color.WHITE)
                    background = pillBg("#444444", 32f)
                    layoutParams = LinearLayout.LayoutParams(82, 82).apply { rightMargin = 8 }
                    setOnClickListener {
                        val pv = panelView ?: return@setOnClickListener
                        pv.visibility = if (pv.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                        if (pv.visibility == View.VISIBLE) refreshMonsterList(ctx)
                    }
                }

                val btnClose = Button(ctx).apply {
                    text = "✕"
                    textSize = 15f
                    setTextColor(Color.WHITE)
                    background = pillBg("#8B2635", 32f)
                    layoutParams = LinearLayout.LayoutParams(82, 82)
                    setOnClickListener {
                        AppState.isRunning = false
                        hideOverlay()
                    }
                }

                bar.addView(btnStartStop)
                bar.addView(verLabel)
                bar.addView(btnMenu)
                bar.addView(btnClose)

                val panel = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = pillBg("#EE1A1A1A", 24f)
                    setPadding(20, 16, 20, 16)
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(520, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = 8
                    }
                }
                panelView = panel

                val status = TextView(ctx).apply {
                    text = "สถานะ: ${AppState.lastStatus}"
                    textSize = 12f
                    setTextColor(Color.YELLOW)
                    setPadding(0, 0, 0, 10)
                }
                statusText = status
                panel.addView(status)

                val cbItems = CheckBox(ctx).apply {
                    text = "เก็บของ (Items)"
                    setTextColor(Color.WHITE)
                    isChecked = lootItemsEnabled
                    setOnCheckedChangeListener { _, checked ->
                        lootItemsEnabled = checked
                        saveExtraPrefs()
                    }
                }
                val cbGold = CheckBox(ctx).apply {
                    text = "เก็บเงิน (Gold)"
                    setTextColor(Color.WHITE)
                    isChecked = lootGoldEnabled
                    setOnCheckedChangeListener { _, checked ->
                        lootGoldEnabled = checked
                        saveExtraPrefs()
                    }
                }
                panel.addView(cbItems)
                panel.addView(cbGold)

                val dirLabel = TextView(ctx).apply {
                    text = "ทิศทางเดิน:"
                    textSize = 12f
                    setTextColor(Color.LTGRAY)
                    setPadding(0, 8, 0, 2)
                }
                panel.addView(dirLabel)

                val dirNames = listOf("อัตโนมัติ (วน 4 ทิศ)", "เดินขวา", "เดินลง", "เดินซ้าย", "เดินขึ้น")
                val dirSpinner = Spinner(ctx).apply {
                    adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, dirNames)
                    setSelection(walkDirection.coerceIn(0, 4))
                    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                            walkDirection = position
                            saveExtraPrefs()
                        }
                        override fun onNothingSelected(parent: AdapterView<*>?) {}
                    }
                }
                panel.addView(dirSpinner)

                val areaLabel = TextView(ctx).apply {
                    text = "แผนที่ (${AppState.difficulty}):"
                    textSize = 12f
                    setTextColor(Color.LTGRAY)
                    setPadding(0, 8, 0, 2)
                }
                panel.addView(areaLabel)

                val areas = MonsterDatabase.areas
                if (areas.isNotEmpty()) {
                    val areaNames = areas.map { "${it.name} (lv.${it.levelFor(AppState.difficulty)})" }
                    val areaSpinner = Spinner(ctx).apply {
                        adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, areaNames)
                        val idx = areas.indexOfFirst { it.id == AppState.currentAreaId }.coerceAtLeast(0)
                        setSelection(idx)
                        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                                AppState.currentAreaId = areas[position].id
                                AppState.savePrefs(this@HelperAccessibilityService)
                                refreshMonsterList(ctx)
                            }
                                                    }
                    }
                    panel.addView(areaSpinner)
                }

                val listContainer = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                }
                monsterListContainer = listContainer

                val scroll = ScrollView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        240
                    )
                    addView(listContainer)
                }
                panel.addView(scroll)

                root.addView(bar)
                root.addView(panel)

                val overlayType = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    } else {
                        @Suppress("DEPRECATION")
                        WindowManager.LayoutParams.TYPE_PHONE
                    }
                } catch (_: Exception) {
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                }

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 24
                    y = 140
                }

                var initX = 0
                var initY = 0
                var touchX = 0f
                var touchY = 0f
                bar.setOnTouchListener { _, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            initX = params.x
                            initY = params.y
                            touchX = event.rawX
                            touchY = event.rawY
                            false
                        }
                        MotionEvent.ACTION_MOVE -> {
                            params.x = initX + (event.rawX - touchX).toInt()
                            params.y = initY + (event.rawY - touchY).toInt()
                            try {
                                wm.updateViewLayout(root, params)
                            } catch (_: Exception) {}
                            false
                        }
                        else -> false
                    }
                }

                try {
                    wm.addView(root, params)
                } catch (_: Exception) {
                    params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    wm.addView(root, params)
                }

                overlayRoot = root
                refreshMonsterList(ctx)
            } catch (e: Exception) {
                Toast.makeText(this, "เปิดแถบลอยไม่สำเร็จ: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshMonsterList(ctx: ContextThemeWrapper) {
        val container = monsterListContainer ?: return
        container.removeAllViews()
        val area = MonsterDatabase.areas.find { it.id == AppState.currentAreaId } ?: return
        val selected = AppState.getSelectedMonsters(this, area.id)

        area.monsters.forEach { m ->
            val cb = CheckBox(ctx).apply {
                text = m.name
                textSize = 12f
                setTextColor(Color.WHITE)
                isChecked = selected.contains(m.name)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(m.name) else selected.remove(m.name)
                    AppState.saveSelectedMonsters(this@HelperAccessibilityService, area.id, selected)
                }
            }
            container.addView(cb)
        }
    }

    fun hideOverlay() {
        handler.post {
            try {
                overlayRoot?.let { windowManager?.removeView(it) }
            } catch (_: Exception) {}
            overlayRoot = null
            panelView = null
            toggleBtn = null
            statusText = null
            monsterListContainer = null
        }
    }
}
