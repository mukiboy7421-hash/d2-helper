package com.example.d2helper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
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
import kotlin.math.cos
import kotlin.math.sin

class HelperAccessibilityService : AccessibilityService() {

    companion object {
        const val APP_VERSION = "v1.3"
        private const val PICKUP_BTN_X = 0.95f
        private const val PICKUP_BTN_Y = 0.34f

        var instance: HelperAccessibilityService? = null
        @Volatile var autoWalkEnabled: Boolean = true
        @Volatile var lootItemsEnabled: Boolean = false
        @Volatile var lootGoldEnabled: Boolean = true
        @Volatile var blockAttackUntil: Long = 0L
        @Volatile var sawGoldRecentlyUntil: Long = 0L
        @Volatile var stuckCount: Int = 0
    }

    private var windowManager: WindowManager? = null
    private var overlayRoot: LinearLayout? = null
    private var expandedPanel: LinearLayout? = null
    private var statusText: TextView? = null
    private var badgeText: TextView? = null
    private var toggleBtn: Button? = null
    private var monsterListLayout: LinearLayout? = null
    private var areaLevelText: TextView? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private var isExpanded = false

    private var lastPickupTime = 0L
    private var stepCounter = 0
    private var walkAngleIndex = 0
    private val walkAngles = doubleArrayOf(
        0.0,
        Math.PI * 0.25,
        Math.PI * 0.5,
        Math.PI * 0.75,
        Math.PI,
        Math.PI * 1.25,
        Math.PI * 1.5,
        Math.PI * 1.75
    )

    private val autoLoop = object : Runnable {
        override fun run() {
            if (AppState.isRunning) {
                runStep()
            }
            uiHandler.postDelayed(this, 1000L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        AppState.isRunning = false
        uiHandler.removeCallbacks(autoLoop)
    }

    override fun onDestroy() {
        hideOverlay()
        instance = null
        super.onDestroy()
    }

    private fun runStep() {
        val now = System.currentTimeMillis()
        val sawGold = now < sawGoldRecentlyUntil

        if (now - lastPickupTime > 2400L) {
            if (sawGold && lootGoldEnabled) {
                lastPickupTime = now
                tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y)
                AppState.lastStatus = "เก็บเงิน!"
                updateHud()
                return
            } else if (!sawGold && lootItemsEnabled) {
                lastPickupTime = now
                tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y)
                AppState.lastStatus = "เก็บของ!"
                updateHud()
                return
            }
        }

        val blocked = now < blockAttackUntil
        stepCounter++

        if (autoWalkEnabled && (blocked || stepCounter % 2 == 0)) {
            val angle = walkAngles[walkAngleIndex % walkAngles.size]
            if (stuckCount >= 2) {
                walkAngleIndex += 3
                stuckCount = 0
                AppState.lastStatus = "หลบกำแพง!"
            } else {
                AppState.lastStatus = if (blocked) "เลี่ยง NPC/มอน" else "กำลังเดิน"
                if (stepCounter % 6 == 0) walkAngleIndex++
            }
            dragJoystick(angle, 750L)
            updateHud()
            return
        }

        if (!blocked) {
            tapNormalized(AppState.attackBtnX, AppState.attackBtnY)
            AppState.lastStatus = "กดตี!"
            updateHud()
        }
    }

    fun tapNormalized(nx: Float, ny: Float) {
        val dm = resources.displayMetrics
        val x = (nx.coerceIn(0.01f, 0.99f)) * dm.widthPixels
        val y = (ny.coerceIn(0.01f, 0.99f)) * dm.heightPixels
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun dragJoystick(angleRad: Double, durationMs: Long = 750L) {
        val dm = resources.displayMetrics
        val sx = AppState.joyCenterX * dm.widthPixels
        val sy = AppState.joyCenterY * dm.heightPixels
        val radiusX = 0.06f * dm.widthPixels
        val radiusY = 0.11f * dm.heightPixels
        val ex = (sx + (cos(angleRad) * radiusX).toFloat()).coerceIn(10f, dm.widthPixels - 10f)
        val ey = (sy + (sin(angleRad) * radiusY).toFloat()).coerceIn(10f, dm.heightPixels - 10f)

        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun updateHud() {
        uiHandler.post {
            val icon = if (AppState.isRunning) "■" else "▶"
            toggleBtn?.text = icon
            toggleBtn?.setBackgroundColor(
                if (AppState.isRunning) Color.argb(230, 200, 120, 20)
                else Color.argb(230, 40, 160, 80)
            )
            badgeText?.text = "$APP_VERSION | HP:${AppState.lastHpPercent}% | ${AppState.lastStatus}"
            statusText?.text = "D2 Helper $APP_VERSION\nเป้าหมายล่าสุด: ${AppState.lastDetectedText}\nสถานะ: ${AppState.lastStatus}"
        }
    }

    fun refreshMonsterList() {
        uiHandler.post {
            val container = monsterListLayout ?: return@post
            container.removeAllViews()
            val area = MonsterDatabase.areas.find { it.id == AppState.currentAreaId } ?: return@post
            val lv = area.levelFor(AppState.difficulty)
            areaLevelText?.text = "แมพ: ${area.name} | Lv.$lv (${AppState.difficulty})"

            if (area.npcs.isNotEmpty()) {
                val npcView = TextView(this).apply {
                    text = "NPC (ห้ามตี): ${area.npcs.joinToString(", ")}"
                    setTextColor(Color.rgb(255, 215, 100))
                    textSize = 12f
                    setPadding(0, 4, 0, 8)
                }
                container.addView(npcView)
            }

            if (area.monsters.isEmpty()) {
                val empty = TextView(this).apply {
                    text = "เมืองปลอดภัย (ไม่มีมอนสเตอร์)"
                    setTextColor(Color.LTGRAY)
                    textSize = 12f
                }
                container.addView(empty)
                return@post
            }

            val selected = AppState.getSelectedMonsters(this, area.id)
            area.monsters.forEach { m ->
                val cb = CheckBox(this).apply {
                    text = "${m.name} (Lv.$lv) ${if (m.note.isNotEmpty()) "- ${m.note}" else ""}"
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    isChecked = selected.contains(m.name)
                    setOnCheckedChangeListener { _, checked ->
                        val updated = AppState.getSelectedMonsters(this@HelperAccessibilityService, area.id)
                        if (checked) updated.add(m.name) else updated.remove(m.name)
                        AppState.saveSelectedMonsters(this@HelperAccessibilityService, area.id, updated)
                    }
                }
                container.addView(cb)
            }
        }
    }

    fun showOverlay() {
        if (overlayRoot != null) return
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(215, 22, 22, 28))
            setPadding(12, 10, 12, 10)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val toggle = Button(this).apply {
            text = "▶"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(230, 40, 160, 80))
            setPadding(20, 4, 20, 4)
            setOnClickListener {
                AppState.isRunning = !AppState.isRunning
                uiHandler.removeCallbacks(autoLoop)
                if (AppState.isRunning) {
                    AppState.lastStatus = "เริ่มเดินตี"
                    uiHandler.post(autoLoop)
                } else {
                    AppState.lastStatus = "หยุดพัก"
                }
                updateHud()
            }
        }

        val badge = TextView(this).apply {
            text = "$APP_VERSION | HP:100% | พร้อม"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(14, 4, 14, 4)
        }

        val expandBtn = Button(this).apply {
            text = "เมนู/มอน"
            setTextColor(Color.WHITE)
            textSize = 11f
            setBackgroundColor(Color.argb(230, 60, 100, 180))
            setOnClickListener {
                isExpanded = !isExpanded
                expandedPanel?.visibility = if (isExpanded) View.VISIBLE else View.GONE
                if (isExpanded) refreshMonsterList()
            }
        }

        val closeBtn = Button(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(220, 120, 50, 50))
            setOnClickListener { hideOverlay() }
        }

        bar.addView(toggle)
        bar.addView(badge)
        bar.addView(expandBtn)
        bar.addView(closeBtn)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(8, 12, 8, 8)
        }

        val status = TextView(this).apply {
            text = "D2 Helper $APP_VERSION"
            setTextColor(Color.CYAN)
            textSize = 12f
        }

        val walkSwitch = CheckBox(this).apply {
            text = "เดินวนอัตโนมัติ (หลบกำแพง)"
            setTextColor(Color.YELLOW)
            textSize = 12f
            isChecked = autoWalkEnabled
            setOnCheckedChangeListener { _, checked -> autoWalkEnabled = checked }
        }

        val lootRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val cbItems = CheckBox(this).apply {
            text = "เก็บของ (Items)"
            setTextColor(Color.rgb(180, 230, 255))
            textSize = 12f
            isChecked = lootItemsEnabled
            setOnCheckedChangeListener { _, checked -> lootItemsEnabled = checked }
        }

        val cbGold = CheckBox(this).apply {
            text = "เก็บเงิน (Gold)"
            setTextColor(Color.rgb(255, 220, 100))
            textSize = 12f
            isChecked = lootGoldEnabled
            setOnCheckedChangeListener { _, checked -> lootGoldEnabled = checked }
        }

        lootRow.addView(cbItems)
        lootRow.addView(cbGold)

        val areaLv = TextView(this).apply {
            text = ""
            setTextColor(Color.GREEN)
            textSize = 13f
            setPadding(0, 6, 0, 6)
        }

        val areaNames = MonsterDatabase.areas.map { it.name }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@HelperAccessibilityService,
                android.R.layout.simple_spinner_dropdown_item,
                areaNames
            )
            val idx = MonsterDatabase.areas.indexOfFirst { it.id == AppState.currentAreaId }.coerceAtLeast(0)
            setSelection(idx)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    AppState.currentAreaId = MonsterDatabase.areas[position].id
                    AppState.savePrefs(this@HelperAccessibilityService)
                    refreshMonsterList()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                300
            )
            addView(listContainer)
        }

        panel.addView(status)
        panel.addView(walkSwitch)
        panel.addView(lootRow)
        panel.addView(areaLv)
        panel.addView(spinner)
        panel.addView(scroll)

        root.addView(bar)
        root.addView(panel)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 120
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f

        badge.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - touchX).toInt()
                    params.y = startY + (event.rawY - touchY).toInt()
                    windowManager?.updateViewLayout(root, params)
                    true
                }
                else -> false
            }
        }

        overlayRoot = root
        expandedPanel = panel
        statusText = status
        badgeText = badge
        toggleBtn = toggle
        monsterListLayout = listContainer
        areaLevelText = areaLv

        windowManager?.addView(root, params)
        refreshMonsterList()
        updateHud()
    }

    fun hideOverlay() {
        AppState.isRunning = false
        uiHandler.removeCallbacks(autoLoop)
        overlayRoot?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {}
        }
        overlayRoot = null
        expandedPanel = null
    }
}
