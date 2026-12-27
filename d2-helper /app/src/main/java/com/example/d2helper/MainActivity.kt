package com.example.d2helper

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.SeekBar
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private companion object {
        const val BG = "#0B0C10"
        const val CARD = "#171920"
        const val LINE = "#2C2F3A"
        const val GOLD = "#D4A24C"
        const val WHITE = "#ECECEC"
        const val GRAY = "#8B8F9C"
    }

    private var statusView: TextView? = null

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                try {
                    val svcIntent = Intent(this, ScreenMonitorService::class.java).apply {
                        putExtra(ScreenMonitorService.EXTRA_RESULT_CODE, result.resultCode)
                        putExtra(ScreenMonitorService.EXTRA_DATA, result.data)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svcIntent)
                    else startService(svcIntent)
                } catch (e: Exception) {
                    Toast.makeText(this, "เริ่มจับภาพหน้าจอไม่สำเร็จ: ${e.message}", Toast.LENGTH_LONG).show()
                }
                startOverlaySafe()
            } else {
                Toast.makeText(this, "ต้องกดอนุญาตจับภาพหน้าจอเพื่อให้บอทดูเลือดและแถบเลือดมอน", Toast.LENGTH_LONG).show()
            }
        }

    private var bossInput: EditText? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)

        supportActionBar?.hide()
        window.statusBarColor = Color.parseColor(BG)
        window.navigationBarColor = Color.parseColor(BG)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor(BG))
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(24))
        }
        scroll.addView(root)

        root.addView(label("D2 HELPER", 30f, GOLD, true).apply { gravity = Gravity.CENTER; letterSpacing = 0.15f })
        root.addView(label("ผู้ช่วยเดินตีมอน • Diablo x TH", 13f, GRAY, false).apply { gravity = Gravity.CENTER })

        val statusCard = card()
        val statusTv = label("", 14f, WHITE, false).apply { setLineSpacing(dp(4).toFloat(), 1f) }
        statusView = statusTv
        statusCard.addView(statusTv)
        root.addView(statusCard)

        val settings = card()
        settings.addView(label("ปั้มเลือดเมื่อ HP ต่ำกว่า (%)", 13f, GRAY, false))
        val hpInput = EditText(this).apply {
            setText(AppState.hpThreshold.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.parseColor(WHITE))
            textSize = 22f
            backgroundTintList = ColorStateList.valueOf(Color.parseColor(GOLD))
        }
        settings.addView(hpInput)
        val cbMap = CheckBox(this).apply {
            text = "เปลี่ยนชื่อแมพอัตโนมัติ (OCR)"
            isChecked = AppState.autoMapOcrEnabled
            setTextColor(Color.parseColor(WHITE))
            buttonTintList = ColorStateList.valueOf(Color.parseColor(GOLD))
        }
        settings.addView(cbMap)
        settings.addView(label("ชื่อมอนที่ให้เตือน (คั่นด้วย , ตามที่ขึ้นแถบบนจอ)", 13f, GRAY, false))
        bossInput = EditText(this).apply {
            setText(AppState.bossNames)
            hint = "เช่น Rakanishu, Bishibosh"
            setTextColor(Color.parseColor(WHITE))
            setHintTextColor(Color.parseColor(GRAY))
            textSize = 16f
            backgroundTintList = ColorStateList.valueOf(Color.parseColor(GOLD))
        }
        settings.addView(bossInput)
        root.addView(settings)

        val tune = card()
        tune.addView(label("ปรับค่าบอท (มีผลทันที)", 14f, GOLD, true))
        val range = slider(tune, "ระยะเริ่มตี", 20, 60, AppState.attackRange, "%") { AppState.attackRange = it }
        val scan = slider(tune, "หามอนที่ขยับทุก", 1, 8, AppState.scanSeconds, " วินาที") { AppState.scanSeconds = it }
        val sens = slider(tune, "ความไวการจับมอน", 1, 5, AppState.sensitivity, "") { AppState.sensitivity = it }
        tune.addView(actionButton("คืนค่าเดิม", BG, GRAY) {
            range.progress = 45 - 20
            scan.progress = 2 - 1
            sens.progress = 3 - 1
        })
        root.addView(tune)

        root.addView(actionButton("📋  สถานะและ log", CARD, GOLD) { showLog() })
        root.addView(actionButton("1  เปิดสิทธิ์แสดงทับแอปอื่น", CARD, WHITE) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(actionButton("2  เปิดสิทธิ์การเข้าถึง", CARD, WHITE) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(actionButton("3  เริ่มทำงานเต็มระบบ", GOLD, BG) {
            saveInputs(hpInput, cbMap)
            if (checkPermissions()) {
                try {
                    val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    captureLauncher.launch(mgr.createScreenCaptureIntent())
                } catch (e: Exception) {
                    Toast.makeText(this, "เปิดตัวจับภาพไม่ได้: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        })
        root.addView(actionButton("เปิดแถบลอยอย่างเดียว (ไม่จับภาพ)", BG, GRAY) {
            saveInputs(hpInput, cbMap)
            if (checkPermissions()) startOverlaySafe()
        })
        root.addView(actionButton("■  หยุดทำงานและปิดแถบลอย", "#5C1A1A", WHITE) {
            AppState.isRunning = false
            HelperAccessibilityService.instance?.hideOverlay()
            try { stopService(Intent(this, ScreenMonitorService::class.java)) } catch (_: Exception) {}
            refreshStatus()
        })

        setContentView(scroll)
        refreshStatus()
    }

    private fun showLog() {
        val report = "จับภาพ: ${if (AppState.captureActive) "ทำงาน" else "หยุด"}\n" +
            "บอท: ${if (AppState.isRunning) "กำลังเดิน" else "พัก"}\n" +
            "ล่าสุด: ${AppState.lastStatus}\n" +
            "ภาพ: ${AppState.debugLine}\n" +
            "${Stats.text()}\n\n${BotLog.text()}"
        val view = ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = report
                textSize = 12f
                setTextIsSelectable(true)
                setPadding(dp(18), dp(12), dp(18), dp(12))
            })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("สถานะและ log")
            .setView(view)
            .setPositiveButton("คัดลอก") { _, _ ->
                val clip = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clip.setPrimaryClip(android.content.ClipData.newPlainText("D2 Helper log", report))
                Toast.makeText(this, "คัดลอกแล้ว", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("ล้าง log") { _, _ -> BotLog.clear() }
            .setNegativeButton("ปิด", null)
            .show()
        view.post { view.fullScroll(android.view.View.FOCUS_DOWN) }
    }

    private fun slider(
        parent: LinearLayout, name: String, min: Int, max: Int, value: Int, unit: String,
        set: (Int) -> Unit
    ): SeekBar {
        val title = label("$name: $value$unit", 13f, WHITE, false).apply { setPadding(0, dp(10), 0, 0) }
        val bar = SeekBar(this).apply {
            this.max = max - min
            progress = value - min
            progressTintList = ColorStateList.valueOf(Color.parseColor(GOLD))
            thumbTintList = ColorStateList.valueOf(Color.parseColor(GOLD))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = progress + min
                    set(v)
                    title.text = "$name: $v$unit"
                    AppState.savePrefs(this@MainActivity)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        parent.addView(title)
        parent.addView(bar)
        return bar
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: String, stroke: String) = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat()
        setColor(Color.parseColor(color))
        setStroke(dp(1), Color.parseColor(stroke))
    }

    private fun label(value: String, size: Float, color: String, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(Color.parseColor(color))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun spaced() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(14) }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, LINE)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = spaced()
    }

    private fun actionButton(value: String, color: String, textColor: String, action: () -> Unit) =
        label(value, 16f, textColor, true).apply {
            gravity = Gravity.CENTER
            background = rounded(color, if (color == GOLD) GOLD else LINE)
            setPadding(dp(12), dp(16), dp(12), dp(16))
            layoutParams = spaced()
            isClickable = true
            isFocusable = true
            setOnClickListener {
                alpha = 0.6f
                postDelayed({ alpha = 1f }, 120L)
                action()
            }
        }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun saveInputs(hpInput: EditText, cbMap: CheckBox) {
        AppState.hpThreshold = hpInput.text.toString().toIntOrNull()?.coerceIn(10, 95) ?: 60
        AppState.autoMapOcrEnabled = cbMap.isChecked
        AppState.bossNames = bossInput?.text?.toString() ?: AppState.bossNames
        AppState.savePrefs(this)
    }

    private fun checkPermissions(): Boolean {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "กรุณาเปิดสิทธิ์ Overlay ก่อนครับ", Toast.LENGTH_SHORT).show()
            return false
        }
        if (HelperAccessibilityService.instance == null) {
            Toast.makeText(this, "กรุณาเปิดสวิตช์หลัก D2 Helper ใน Accessibility ก่อนครับ", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun startOverlaySafe() {
        val svc = HelperAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(this, "ยังไม่พบบริการ Accessibility ของ D2 Helper", Toast.LENGTH_SHORT).show()
            return
        }
        svc.showOverlay()
        moveTaskToBack(true)
    }

    private fun refreshStatus() {
        val ov = if (Settings.canDrawOverlays(this)) "✅" else "❌"
        val ac = if (HelperAccessibilityService.instance != null) "✅" else "❌"
        statusView?.text = "สิทธิ์ Overlay   $ov\nสิทธิ์ Accessibility   $ac\nเวอร์ชัน v3.0"
    }
}
