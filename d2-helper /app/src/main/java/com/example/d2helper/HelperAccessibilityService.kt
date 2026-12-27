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
    private var panelView: View? = null
    private var barView: View? = null
    private var bubbleView: TextView? = null
    private val autoFold = Runnable {
        if (AppState.isRunning && panelView?.visibility != View.VISIBLE) setFolded(true)
    }

    // พับ = เหลือปุ่มกลมเล็ก ๆ, กาง = แถบเต็ม
    private fun setFolded(folded: Boolean) {
        handler.removeCallbacks(autoFold)
        barView?.visibility = if (folded) View.GONE else View.VISIBLE
        bubbleView?.visibility = if (folded) View.VISIBLE else View.GONE
        if (folded) panelView?.visibility = View.GONE
        else handler.postDelayed(autoFold, 6000L) // บอททำงานอยู่ พับเองใน 6 วิ
        updateBubble()
    }

    private fun updateBubble() {
        val bubble = bubbleView ?: return
        val running = AppState.isRunning
        val label = if (running) "■" else "D2"
        if (bubble.text.toString() == label) return
        bubble.text = label
        bubble.alpha = if (running) 0.6f else 0.95f
        bubble.background = framed(if (running) "#E65100" else "#14161C", 23)
    }

    // พื้นสีเข้มขอบทอง
    private fun framed(fill: String, radius: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(Color.parseColor(fill))
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), Color.parseColor("#D4A24C"))
    }
    private var toggleBtn: TextView? = null
    private var statusText: TextView? = null
    private var statsText: TextView? = null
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
    private var lootReadyMs = 0L
    private var lootTries = 0
    private var potionSlot = 0
    private var mapBefore = BooleanArray(0)
    private var lastStuckMs = 0L
    private var walkActive = false
    private var watchMap = BooleanArray(0)
    private var watchMs = 0L
    private var escapeUntil = 0L
    private var lastEscapeMs = 0L
    private var escapeStep = 0
    private var escapeBase = 0
    private var lastSteerMs = 0L
    private var scanning = false
    private var scanDeadline = 0L
    private var nextScanMs = 0L
    private var engageUntil = 0L
    private var blindTaps = 0
    private var walkGeneration = 0
    private var walkX = 0f
    private var walkY = 0f
    private var headingSinceMs = 0L
    private var lastProbeMs = 0L
    private var checkMs = 0L
    private var fightStartMs = 0L
    private var ignoreEnemyUntil = 0L
    private val badDirs = HashSet<Int>()
    private var lastLootName = ""
    private var lootBlockedUntil = 0L

    private val autoLoop = object : Runnable {
        override fun run() {
            try {
                debugText?.text = AppState.debugLine
                Stats.tick(AppState.isRunning)
                statsText?.text = Stats.text()
                if (!AppState.isRunning) { stopWalk(); updateToggleUi(); handler.postDelayed(this, 300L); return }
                if (AppState.captureLost) {
                    // ไม่มีภาพ = บอทตาบอด ห้ามเดินต่อ
                    AppState.isRunning = false
                    updateToggleUi()
                    setStatus("⚠ การจับภาพหยุด กลับเข้าแอปแล้วกดปุ่ม 3 ใหม่")
                    Alerts.fire(this@HelperAccessibilityService, "capture", "⚠ การจับภาพหยุด กดปุ่ม 3 ใหม่")
                    handler.postDelayed(this, 300L)
                    return
                }
                val now = System.currentTimeMillis()
                if (busy && now - busySinceMs > 2500L) busy = false
                if (busy) { handler.postDelayed(this, 100L); return }

                val hp = AppState.lastHpPercent
                if (hp in 1 until AppState.hpThreshold && now - lastPotionMs >= AppState.potionCooldownMs) {
                    lastPotionMs = now
                    Stats.potion()
                    walkActive = false // การแตะจะยกนิ้วจากจอย เดินใหม่รอบถัดไป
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

                // เจอมอน (เห็นหลอดเลือด) ค่อยหยุดเดินแล้วตี
                if (!AppState.enemyFound) fightStartMs = 0L
                if (AppState.enemyFound && now >= ignoreEnemyUntil) {
                    scanning = false
                    MotionScan.cancel()
                    engageUntil = 0L
                    blindTaps = 0
                    nextScanMs = now + 1500L
                    if (fightStartMs == 0L) fightStartMs = now
                    // ตีนานเกินไปโดยมอนไม่ตาย (อาจอยู่หลังกำแพง) ให้เดินหนีไปก่อน
                    if (now - fightStartMs > 10000L) {
                        BotLog.add("ตีเกิน 10 วิ มอนไม่ตาย ข้ามไป 3 วิ", "skip$now")
                        ignoreEnemyUntil = now + 3000L
                        fightStartMs = 0L
                        stuckCount = 2
                        handler.postDelayed(this, 100L)
                        return
                    }
                    // ถ้าปุ่มตีกลายเป็นปุ่มเก็บของ และไม่ได้เปิด "ของ" ห้ามกด (ไม่งั้นจะเก็บของมั่ว)
                    val canAttack = AppState.attackIsSword || AppState.lootGear
                    if (AppState.enemyDist <= AppState.attackRange / 100f && canAttack) {
                        walkActive = false
                        setStatus("HP $hp% • ตีมอน")
                        tapNormalized(ATTACK_BTN_X, ATTACK_BTN_Y, 60L)
                        handler.postDelayed(this, 280L)
                        return
                    }
                    if (AppState.walkAndAttack) {
                        walkActive = false
                        setStatus("HP $hp% • เดินเข้าหามอน")
                        longWalk(jx, jy, jx + AppState.enemyDirX * r, jy + AppState.enemyDirY * r, 400L)
                        handler.postDelayed(this, 420L)
                        return
                    }
                }

                // เก็บของ: แตะที่ป้ายชื่อโดยตรง (ไม่ทำตอนเปิดเมนูบอทอยู่)
                val menuOpen = panelView?.visibility == View.VISIBLE
                if (!menuOpen && now >= lootBlockedUntil && (AppState.lootGold || AppState.lootGear || AppState.lootPotions) && now - AppState.lastLootTriggerMs < 6000L) {
                    scanning = false
                    MotionScan.cancel()
                    // ตัวละครยังเดินอยู่ (จอย หรือเดินไปหาจุดที่แตะ) ต้องหยุดก่อน ไม่งั้นตำแหน่งป้ายเลื่อน
                    if (walkActive || now < engageUntil) {
                        if (walkActive) stopWalk() else quickTap(jx, jy, 30L)
                        engageUntil = 0L
                        lootReadyMs = now + 500L
                    }
                    nextScanMs = maxOf(nextScanMs, now + 1500L) // เก็บของให้เสร็จก่อนค่อยหามอน
                    if (LabelFinder.seenMs < lootReadyMs) {
                        handler.postDelayed(this, 150L) // รอภาพใหม่หลังตัวละครหยุด
                        return
                    }
                    setStatus("เก็บ: ${AppState.lootTriggerReason}")
                    tapNormalized(LabelFinder.x, LabelFinder.y, 60L)
                    Stats.goldTapped(AppState.lootTriggerReason)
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

                // ตัวกันติด: ทุก 3 วิ ถ้ามินิแมพไม่เปลี่ยนเลย บังคับเดินออก ไม่ให้ระบบอื่นมาแทรก
                if (now < escapeUntil) {
                    setStatus("HP $hp% • ติด กำลังเดินออก")
                    handler.postDelayed(this, 150L)
                    return
                }
                if (now - watchMs >= 3000L) {
                    val fresh = now - watchMs < 6000L // ถ้าเพิ่งสู้/เก็บของมา ไม่เอาภาพเก่ามาตัดสิน
                    val same = Vision.mapUnchanged(watchMap, Vision.mapSignature)
                    watchMap = Vision.mapSignature
                    watchMs = now
                    if (fresh && same == true && AppState.walkDir == 0) {
                        escape(now, jx, jy, r)
                        handler.postDelayed(this, 150L)
                        return
                    }
                }

                // หลังแตะมอน รอให้ตัวละครเดินไปตีก่อน
                if (now < engageUntil) { handler.postDelayed(this, 150L); return }
                if (scanning) {
                    if (MotionScan.done) {
                        scanning = false
                        nextScanMs = now + AppState.scanSeconds * 1000L
                        if (MotionScan.found) {
                            setStatus("HP $hp% • เจอตัวขยับ แตะเข้าตี")
                            tapNormalized(MotionScan.x, MotionScan.y, 60L)
                            engageUntil = now + 1600L
                            nextScanMs = engageUntil + 1000L // เว้นช่วงให้อ่านป้ายของ
                            // แตะ 3 ครั้งแล้วไม่เจอหลอดเลือดเลย = น่าจะเป็นฉากที่ขยับ พักไว้ก่อน
                            if (++blindTaps >= 4) { blindTaps = 0; nextScanMs = now + 5000L }
                        } else blindTaps = 0
                    } else if (now > scanDeadline) {
                        scanning = false
                        MotionScan.cancel()
                        setStatus("HP $hp% • สแกนไม่ทัน")
                        nextScanMs = now + AppState.scanSeconds * 1000L
                    }
                    handler.postDelayed(this, 100L)
                    return
                }
                if (now >= nextScanMs && panelView?.visibility != View.VISIBLE) {
                    stopWalk()
                    MotionScan.request(now + 350L) // รอกล้องนิ่งก่อน
                    scanning = true
                    scanDeadline = now + 4500L // เผื่อมือถือประมวลผลช้า
                    setStatus("HP $hp% • หยุดมองหามอน")
                    handler.postDelayed(this, 100L)
                    return
                }

                // ระหว่างเดิน: เช็กทุก 0.7 วิ ว่าขยับจริงไหม
                if (walkActive && now - checkMs >= 700L) {
                    val motion = Vision.averageMotion()
                    val same = Vision.mapUnchanged(mapBefore, Vision.mapSignature)
                    stuckCount = if (same ?: (motion in 0f..2.5f)) stuckCount + 1 else 0
                    mapBefore = Vision.mapSignature
                    Vision.resetMotion()
                    checkMs = now
                }
                // ไปทิศเดิมนานเกินไป (เช่น ไถลตามกำแพง) ให้เปลี่ยนทาง
                if (walkActive && now - headingSinceMs > 12000L) stuckCount = 2

                var d = chooseWalkDirection(now)
                // มีกำแพงอยู่ข้างหน้าบนมินิแมพ: เบนออกก่อนชน
                // เบนหลบได้ไม่ถี่กว่า 1.2 วิ กันสลับทิศไปมาอยู่กับที่
                if (AppState.walkDir == 0 && now - lastSteerMs > 1200L && Vision.wallAhead(d)) {
                    lastSteerMs = now
                    val side = if (badDirs.size % 2 == 0) 1 else 7
                    d = intArrayOf(side, 8 - side, side * 2 % 8, (8 - side) * 2 % 8, 3, 5, 4)
                        .map { (d + it) % 8 }
                        .firstOrNull { !Vision.wallAhead(it) && it !in badDirs } ?: d
                }
                if (d != dirIdx % 8) headingSinceMs = now // หยุดแล้วเดินต่อทิศเดิม ไม่นับใหม่
                if (!walkActive || d != dirIdx % 8) {
                    mapBefore = Vision.mapSignature
                    Vision.resetMotion()
                    checkMs = now
                }
                dirIdx = d
                val (dx, dy) = patrolDirs[d]
                setStatus("HP $hp% • ${patrolLabels[d]}")
                walkX = jx + dx * r
                walkY = jy + dy * r
                if (!walkActive) startWalk(jx, jy)
                handler.postDelayed(this, 150L)
            } catch (e: Exception) {
                BotLog.add("ลูปบอทผิดพลาด: ${e.javaClass.simpleName}: ${e.message}")
                busy = false
                handler.postDelayed(this, 400L)
            }
        }
    }

    // เดินออกจากจุดติด: ถอยหลังก่อน ถ้ายังติดอีกลองมุมอื่นทีละมุม
    private fun escape(now: Long, jx: Float, jy: Float, r: Float) {
        if (now - lastEscapeMs > 15000L) {
            escapeStep = 0
            escapeBase = dirIdx % 8
        }
        lastEscapeMs = now
        val offsets = intArrayOf(4, 3, 5, 2, 6, 1, 7)
        val d = (escapeBase + offsets[escapeStep % offsets.size]) % 8
        escapeStep++
        BotLog.add("มินิแมพไม่ขยับ ลองออกทาง ${patrolLabels[d]} (ครั้งที่ $escapeStep)", "esc$now")
        dirIdx = d
        headingSinceMs = now
        stuckCount = 0
        escapeUntil = now + 1800L
        nextScanMs = escapeUntil + 1500L
        lastSteerMs = escapeUntil
        scanning = false
        engageUntil = 0L
        MotionScan.cancel()
        val (dx, dy) = patrolDirs[d]
        walkX = jx + dx * r
        walkY = jy + dy * r
        walkActive = false
        startWalk(jx, jy) // ท่ากดจอยใหม่ เผื่อท่าเดิมค้าง
    }

    // เดินทิศเดิมไปเรื่อย ๆ เปลี่ยนเมื่อติด
    private fun chooseWalkDirection(now: Long): Int {
        if (AppState.walkDir in 1..4) {
            stuckCount = 0
            return when (AppState.walkDir) { 1 -> 0; 2 -> 2; 3 -> 4; else -> 6 }
        }
        val cur = dirIdx % 8
        if (stuckCount < 2) return cur
        stuckCount = 0
        BotLog.add("เดินไม่ไป/ไปทิศเดิมนานเกิน: ${patrolLabels[cur]}", "stuck$now")
        // จำทิศที่เพิ่งติดไว้ จะได้ไม่วนกลับไปชนซ้ำ
        if (now - lastStuckMs > 8000L) badDirs.clear()
        lastStuckMs = now
        badDirs.add(cur)
        if (badDirs.size >= 7) badDirs.clear()
        val walls = AppState.wallScores
        // ลองเลี้ยวข้างก่อน แล้วค่อยถอยหลัง โดยเลือกด้านที่กำแพงน้อยกว่า
        val options = intArrayOf(2, 6, 3, 5, 4, 1, 7).map { (cur + it) % 8 }.filter { it !in badDirs }
        return options.minByOrNull { walls.getOrElse(it) { 0 } } ?: ((cur + 4) % 8)
    }

    // กดจอยค้างต่อเนื่องโดยไม่ยกนิ้ว แล้วเปลี่ยนทิศระหว่างทางได้
    private fun startWalk(jx: Float, jy: Float) {
        walkActive = true
        val generation = ++walkGeneration
        val x = walkX
        val y = walkY
        val path = Path().apply { moveTo(jx, jy); lineTo(x, y) }
        sendWalk(GestureDescription.StrokeDescription(path, 0L, 80L, true), null, x, y, generation)
    }

    private fun sendWalk(
        stroke: GestureDescription.StrokeDescription,
        tap: GestureDescription.StrokeDescription?,
        endX: Float,
        endY: Float,
        generation: Int
    ) {
        try {
            val builder = GestureDescription.Builder().addStroke(stroke)
            if (tap != null) builder.addStroke(tap)
            val ok = dispatchGesture(builder.build(), object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (!walkActive || generation != walkGeneration) return
                    val tx = walkX
                    val ty = walkY
                    val turning = kotlin.math.abs(tx - endX) > 3f || kotlin.math.abs(ty - endY) > 3f
                    // ขยับ 1 พิกเซลสลับไปมาเพื่อค้างจอยไว้
                    val nx = if (turning) tx else if (endX > tx) tx else tx + 1f
                    val path = Path().apply { moveTo(endX, endY); lineTo(nx, ty) }
                    val next = stroke.continueStroke(path, 0L, if (turning) 80L else 250L, true)
                    // แตะตีด้วยอีกนิ้วทุก 1.5 วิ เฉพาะตอนปุ่มยังเป็นรูปดาบ
                    var probe: GestureDescription.StrokeDescription? = null
                    val now = System.currentTimeMillis()
                    if (!turning && AppState.walkAndAttack && AppState.attackIsSword && now - lastProbeMs > 1500L) {
                        lastProbeMs = now
                        val (sw, sh) = getScreenSize()
                        val at = Path().apply { moveTo(sw * ATTACK_BTN_X, sh * ATTACK_BTN_Y) }
                        probe = GestureDescription.StrokeDescription(at, 0L, 60L)
                    }
                    sendWalk(next, probe, nx, ty, generation)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (generation == walkGeneration) walkActive = false
                }
            }, handler)
            if (!ok) walkActive = false
        } catch (_: Exception) {
            walkActive = false
        }
    }

    // แตะจอยเบา ๆ เพื่อยกเลิกท่าเดินที่ค้างอยู่
    private fun stopWalk() {
        if (!walkActive) return
        walkActive = false
        val (sw, sh) = getScreenSize()
        quickTap(sw * JOY_CENTER_X, sh * JOY_CENTER_Y, 30L)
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
        val action = msg.substringAfter("• ")
        val enemy = if (AppState.enemyFound) "มอน ${(AppState.enemyDist * 100).toInt()}%" else "ไม่เห็นมอน"
        BotLog.add("$action | HP ${AppState.lastHpPercent}% | $enemy", action)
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
        setTextColor(Color.parseColor("#D4A24C"))
        setPadding(dp(2), dp(6), 0, dp(2))
    }
    private fun updateToggleUi() {
        handler.post { updateBubble() }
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
                    background = framed("#F20B0C10", 24)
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
                    background = framed("#171920", 10)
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
                val btnFold = TextView(ctx).apply {
                    text = "—"; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#D4A24C")); gravity = Gravity.CENTER
                    background = framed("#171920", 10)
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(6) }
                    setOnClickListener { setFolded(true) }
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
                bar.addView(btnStart); bar.addView(ver); bar.addView(btnGold); bar.addView(btnGear); bar.addView(btnPot); bar.addView(btnMenu); bar.addView(btnFold); bar.addView(btnClose)

                val panel = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = framed("#F20F1117", 14)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                // เลื่อนได้ เผื่อเมนูยาวเกินจอแนวนอน
                val scroller = android.widget.ScrollView(ctx).apply {
                    visibility = View.GONE
                    addView(panel)
                    val screenShort = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
                    layoutParams = LinearLayout.LayoutParams(dp(270), screenShort - dp(90)).apply { topMargin = dp(6) }
                }
                panelView = scroller
                val st = TextView(ctx).apply {
                    text = AppState.lastStatus; textSize = 12f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#FFD54F"))
                    background = pill("#1D1F27", 8)
                    setPadding(dp(8), dp(5), dp(8), dp(5))
                }
                statusText = st; panel.addView(st)
                val dbg = TextView(ctx).apply {
                    text = AppState.debugLine; textSize = 10f
                    setTextColor(Color.parseColor("#B0BEC5"))
                    setPadding(dp(2), dp(4), 0, dp(2))
                }
                debugText = dbg; panel.addView(dbg)
                val stats = TextView(ctx).apply { textSize = 11f; setTextColor(Color.parseColor("#FFD54F")) }
                statsText = stats; panel.addView(stats)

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

                val bubble = TextView(ctx).apply {
                    textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#F5D089")); gravity = Gravity.CENTER; includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                    visibility = View.GONE
                }
                bubbleView = bubble
                barView = bar
                updateBubble()
                root.addView(bubble); root.addView(bar); root.addView(scroller)

                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(70); y = dp(8) }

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
                                if (AppState.isRunning) setFolded(true) // เริ่มแล้วพับให้เอง
                            } else if (!dragged && v === bubble) {
                                setFolded(false)
                            }
                            true
                        }
                        else -> false
                    }
                }
                btnStart.setOnTouchListener(dragListener)
                bar.setOnTouchListener(dragListener)
                bubble.setOnTouchListener(dragListener)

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
            handler.removeCallbacks(autoFold)
            overlayRoot = null; panelView = null; barView = null; bubbleView = null; toggleBtn = null; statusText = null; debugText = null
        }
    }
}

