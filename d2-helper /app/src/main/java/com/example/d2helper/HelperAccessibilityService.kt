package com.example.d2helper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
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
import kotlin.math.cos
import kotlin.math.sin

class HelperAccessibilityService : AccessibilityService() {

    companion object {
        const val APP_VERSION = "v1.7"
        private const val PICKUP_BTN_X = 0.95f
        private const val PICKUP_BTN_Y = 0.34f

        var instance: HelperAccessibilityService? = null
        @Volatile var autoWalkEnabled: Boolean = true
        @Volatile var lootItemsEnabled: Boolean = false
        @Volatile var lootGoldEnabled: Boolean = true
        @Volatile var blockAttackUntil: Long = 0L
        @Volatile var sawGoldRecentlyUntil: Long = 0L
        @Volatile var sawItemRecentlyUntil: Long = 0L
        @Volatile var stuckCount: Int = 0
        @Volatile var walkDirectionMode: Int = 0 // 0=Auto sweep, 1=Right, 2=Down, 3=Left, 4=Up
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
    private var straightSteps = 0
    private var walkAngleIndex = 0
    private val walkAngles = doubleArrayOf(
        0.0,               // Right
        Math.PI * 0.5,     // Down
        Math.PI,           // Left
        Math.PI * 1.5      // Up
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

    private fun getScreenSize(): Pair<Int, Int> {
        val wm = windowManager ?: (getSystemService(WINDOW_SERVICE) as WindowManager)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            Pair(b.width(), b.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun makeCircle(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(3, Color.argb(200, 255, 255, 255))
        }
    }

    private fun makePill(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 60f
            setColor(color)
            setStroke(2, Color.argb(110, 255, 255, 255))
        }
    }

    private fun makeRoundedRect(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 28f
            setColor(color)
            setStroke(2, Color.argb(90, 255, 255, 255))
        }
    }

    private fun runStep() {
        val now = System.currentTimeMillis()
        val sawGold = now < sawGoldRecentlyUntil
        val sawItem = now < sawItemRecentlyUntil

        // Strict loot check: ONLY press pickup when OCR actually sees a matching drop
        if (now - lastPickupTime > 2000L) {
            if (sawGold && lootGoldEnabled) {
                lastPickupTime = now
                sawGoldRecentlyUntil = 0L
                tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y, "เก็บเงิน")
                return
            } else if (sawItem && lootItemsEnabled) {
                lastPickupTime = now
                sawItemRecentlyUntil = 0L
                tapNormalized(PICKUP_BTN_X, PICKUP_BTN_Y, "เก็บของ")
                return
            }
        }

        val blocked = now < blockAttackUntil
        stepCounter++

        if (autoWalkEnabled && (blocked || stepCounter % 2 == 1)) {
            if (walkDirectionMode in 1..4) {
                walkAngleIndex = walkDirectionMode - 1
            } else if (stuckCount >= 2) {
                // Hit a wall/obstacle -> turn 90 degrees and reset counter
                walkAngleIndex = (walkAngleIndex + 1) % walkAngles.size
                stuckCount = 0
                straightSteps = 0
                AppState.lastStatus = "หลบกำแพง"
            } else if (straightSteps >= 8) {
                // Walk long straight sweep before turning to cover the map
                walkAngleIndex = (walkAngleIndex + 1) % walkAngles.size
                straightSteps = 0
            }

            straightSteps++
            val angle = walkAngles[walkAngleIndex % walkAngles.size]
            val dirName = when (walkAngleIndex % walkAngles.size) {
                0 -> "ขวา"
                1 -> "ลง"
                2 -> "ซ้าย"
                else -> "ขึ้น"
            }
            AppState.lastStatus = if (blocked) "เลี่ยงNPC" else "เดิน$dirName"
            dragJoystick(angle, 780L)
            return
        }

        if (!blocked) {
            tapNormalized(AppState.attackBtnX, AppState.attackBtnY, "ตี")
            uiHandler.postDelayed({
                if (AppState.isRunning && System.currentTimeMillis() >= blockAttackUntil) {
                    tapNormalized(AppState.attackBtnX, AppState.attackBtnY, "ตี")
                }
            }, 260L)
        }
    }

    fun tapNormalized(nx: Float, ny: Float, label: String = "แตะ") {
        val (w, h) = getScreenSize()
        val x = (nx.coerceIn(0.01f, 0.99f)) * w
        val y = (ny.coerceIn(0.01f, 0.99f)) * h
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                AppState.lastStatus = "${label}OK"
                updateHud()
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                AppState.lastStatus = "${label}ถูกบล็อก"
                updateHud()
            }
        }, uiHandler)
        if (!ok) {
            AppState.lastStatus = "ส่งคำสั่งไม่สำเร็จ"
            updateHud()
        }
    }

    fun dragJoystick(angleRad: Double, durationMs: Long = 780L) {
        val (w, h) = getScreenSize()
        val sx = AppState.joyCenterX * w
        val sy = AppState.joyCenterY * h
        val radiusX = 0.065f * w
        val radiusY = 0.12f * h
        val ex = (sx + (cos(angleRad) * radiusX).toFloat()).coerceIn(10f, w - 10f)
        val ey = (sy + (sin(angleRad) * radiusY).toFloat()).coerceIn(10f, h - 10f)

        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
            lineTo(ex + 1f, ey)
            lineTo(ex, ey + 1f)
            lineTo(ex - 1f, ey)
            lineTo(ex, ey)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                updateHud()
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                AppState.lastStatus = "เดินถูกบล็อก"
                updateHud()
            }
        }, uiHandler)
    }

    fun updateHud() {
        uiHandler.post {
            val btn = toggleBtn
            if (btn != null) {
                if (AppState.isRunning) {
                    btn.text = "■"
                    btn.background = makeCircle(Color.rgb(230, 120, 20))
                } else {
                    btn.text = "▶"
                    btn.background = makeCircle(Color.rgb(32, 185, 95))
                }
            }
            badgeText?.text = "$APP_VERSION | HP:${AppState.lastHpPercent}%\n${AppState.lastStatus}"
            statusText?.text = "D2 Helper $APP_VERSION\nเป้าหมาย: ${AppState.lastDetectedText}\nสถานะ: ${AppState.lastStatus}"
        }
    }

    fun refreshMonsterList() {
        uiHandler.post {
            val container = monsterListLayout ?: return@post
            container.removeAllViews()
            val area = MonsterDatabase.areas.find { it.id == AppState.currentAreaId } ?: return@post
            val lv = area.levelFor(AppState.difficulty)
            areaLevelText?.text = "แมพ: ${area.name} | Lv.$lv (${AppState.difficulty})"

            val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)

            if (area.npcs.isNotEmpty()) {
                val npcView = TextView(ctx).apply {
                    text = "NPC (ห้ามตี): ${area.npcs.joinToString(", ")}"
                    setTextColor(Color.rgb(255, 215, 100))
                    textSize = 12f
                    setPadding(0, 4, 0, 8)
                }
                container.addView(npcView)
            }

            if (area.monsters.isEmpty()) {
                val empty = TextView(ctx).apply {
                    text = "เมืองปลอดภัย (ไม่มีมอนสเตอร์)"
                    setTextColor(Color.LTGRAY)
                    textSize = 12f
                }
                container.addView(empty)
                return@post
            }

            val selected = AppState.getSelectedMonsters(this, area.id)
            area.monsters.forEach { m ->
                val cb = CheckBox(ctx).apply {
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
        uiHandler.post {
            if (overlayRoot != null) {
                Toast.makeText(this, "แถบลอย $APP_VERSION เปิดอยู่แล้ว", Toast.LENGTH_SHORT).show()
                return@post
            }
            try {
                MonsterDatabase.load(this)
                AppState.loadPrefs(this)
                val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)

                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                }

                val bar = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = makePill(Color.argb(225, 18, 22, 32))
                    setPadding(12, 10, 14, 10)
                }

                val toggle = Button(ctx).apply {
                    text = "▶"
                    textSize = 20f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    background = makeCircle(Color.rgb(32, 185, 95))
                    layoutParams = LinearLayout.LayoutParams(108, 108)
                    setPadding(0, 0, 0, 0)
                    setOnClickListener {
                        AppState.isRunning = !AppState.isRunning
                        uiHandler.removeCallbacks(autoLoop)
                        if (AppState.isRunning) {
                            straightSteps = 0
                            AppState.lastStatus = "เริ่มทำงาน"
                            uiHandler.post(autoLoop)
                        } else {
                            AppState.lastStatus = "หยุดพัก"
                        }
                        updateHud()
                    }
                }

                val badge = TextView(ctx).apply {
                    text = "$APP_VERSION | HP:100%\nพร้อม"
                    setTextColor(Color.WHITE)
                    textSize = 11f
                    setPadding(16, 4, 16, 4)
                }

                val expandBtn = Button(ctx).apply {
                    text = "⚙"
                    textSize = 17f
                    setTextColor(Color.WHITE)
                    background = makeCircle(Color.rgb(65, 105, 195))
                    layoutParams = LinearLayout.LayoutParams(82, 82).apply {
                        marginEnd = 10
                    }
                    setPadding(0, 0, 0, 0)
                    setOnClickListener {
                        isExpanded = !isExpanded
                        expandedPanel?.visibility = if (isExpanded) View.VISIBLE else View.GONE
                        if (isExpanded) refreshMonsterList()
                    }
                }

                val closeBtn = Button(ctx).apply {
                    text = "✕"
                    textSize = 15f
                    setTextColor(Color.WHITE)
                    background = makeCircle(Color.rgb(175, 55, 55))
                    layoutParams = LinearLayout.LayoutParams(76, 76)
                    setPadding(0, 0, 0, 0)
                    setOnClickListener { hideOverlay() }
                }

                bar.addView(toggle)
                bar.addView(badge)
                bar.addView(expandBtn)
                bar.addView(closeBtn)

                val panel = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    background = makeRoundedRect(Color.argb(230, 18, 22, 32))
                    setPadding(20, 16, 20, 16)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = 10
                    }
                }

                val status = TextView(ctx).apply {
                    text = "D2 Helper $APP_VERSION"
                    setTextColor(Color.CYAN)
                    textSize = 12f
                }

                val walkSwitch = CheckBox(ctx).apply {
                    text = "เดินกวาดแมพ (หลบกำแพง)"
                    setTextColor(Color.YELLOW)
                    textSize = 12f
                    isChecked = autoWalkEnabled
                    setOnCheckedChangeListener { _, checked -> autoWalkEnabled = checked }
                }

                val dirOptions = listOf("ทิศ: อัตโนมัติ (กวาด+หลบกำแพง)", "ทิศ: ขวา", "ทิศ: ลง", "ทิศ: ซ้าย", "ทิศ: ขึ้น")
                val dirSpinner = Spinner(ctx).apply {
                    adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, dirOptions)
                    setSelection(walkDirectionMode)
                    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                            walkDirectionMode = position
                            straightSteps = 0
                        }
                        override fun onNothingSelected(parent: AdapterView<*>?) {}
                    }
                }

                val lootRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                }

                val cbItems = CheckBox(ctx).apply {
                    text = "เก็บของ (Items)"
                    setTextColor(Color.rgb(180, 230, 255))
                    textSize = 12f
                    isChecked = lootItemsEnabled
                    setOnCheckedChangeListener { _, checked ->
                        lootItemsEnabled = checked
                        if (!checked) sawItemRecentlyUntil = 0L
                    }
                }

                val cbGold = CheckBox(ctx).apply {
                    text = "เก็บเงิน (Gold)"
                    setTextColor(Color.rgb(255, 220, 100))
                    textSize = 12f
                    isChecked = lootGoldEnabled
                    setOnCheckedChangeListener { _, checked ->
                        lootGoldEnabled = checked
                        if (!checked) sawGoldRecentlyUntil = 0L
                    }
                }

                lootRow.addView(cbItems)
                lootRow.addView(cbGold)

                val areaLv = TextView(ctx).apply {
                    text = ""
                    setTextColor(Color.GREEN)
                    textSize = 13f
                    setPadding(0, 6, 0, 6)
                }

                val areaNames = MonsterDatabase.areas.map { it.name }
                val spinner = Spinner(ctx).apply {
                    adapter = ArrayAdapter(
                        ctx,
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

                val listContainer = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                }

                val scroll = ScrollView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        240
                    )
                    addView(listContainer)
                }

                                panel.addView(status)
                panel.addView(walkSwitch)
                panel.addView(dirSpinner)
                panel.addView(lootRow)
                panel.addView(areaLv)
                panel.addView(spinner)
                panel.addView(scroll)

                root.addView(bar)
                root.addView(panel)

                val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                }

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 36
                    y = 140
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

                val wm = windowManager ?: (getSystemService(WINDOW_SERVICE) as WindowManager)
                windowManager = wm
                try {
                    wm.addView(root, params)
                } catch (_: Exception) {
                    params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    wm.addView(root, params)
                }
                refreshMonsterList()
                updateHud()
                Toast.makeText(this, "เปิดแถบลอย $APP_VERSION สำเร็จ!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "เปิดแถบลอยไม่สำเร็จ: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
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

      
