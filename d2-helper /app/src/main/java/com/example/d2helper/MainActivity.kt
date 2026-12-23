package com.example.d2helper

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private var statusView: TextView? = null

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                try {
                    val svcIntent = Intent(this, ScreenMonitorService::class.java).apply {
                        putExtra(ScreenMonitorService.EXTRA_RESULT_CODE, result.resultCode)
                        putExtra(ScreenMonitorService.EXTRA_DATA, result.data)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(svcIntent)
                    } else {
                        startService(svcIntent)
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, "เริ่มตัวจับภาพไม่ได้: ${e.message}", Toast.LENGTH_LONG).show()
                }
                openFloatingBarAndGoBack()
            } else {
                Toast.makeText(this, "ไม่ได้อนุญาตแชร์จอ — กด 'เปิดแถบลอยทันที' เพื่อทดสอบเดินตีได้เลย", Toast.LENGTH_LONG).show()
            }
        }

    private fun openFloatingBarAndGoBack() {
        val svc = HelperAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(
                this,
                "Accessibility ยังไม่เชื่อมต่อ! ลองปิดแล้วเปิดสวิตช์ D2 Helper ใหม่อีกครั้ง",
                Toast.LENGTH_LONG
            ).show()
            refreshStatus()
            return
        }
        svc.showOverlay()
        moveTaskToBack(true)
    }

    private fun refreshStatus() {
        val ovOk = Settings.canDrawOverlays(this)
        val accOk = HelperAccessibilityService.instance != null
        statusView?.text = buildString {
            appendLine("เวอร์ชัน: ${HelperAccessibilityService.APP_VERSION}")
            appendLine("Overlay (แสดงทับแอป): ${if (ovOk) "✅ เปิดแล้ว" else "❌ ยังไม่เปิด"}")
            append("Accessibility (สั่งเดิน/ตี): ${if (accOk) "✅ เชื่อมต่อแล้ว" else "❌ ยังไม่เชื่อมต่อ"}")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)

        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 48)
        }
        scroll.addView(layout)

        val title = TextView(this).apply {
            text = "D2 Helper v1.6"
            textSize = 22f
        }

        val liveStatus = TextView(this).apply {
            textSize = 14f
            setBackgroundColor(Color.rgb(235, 240, 248))
            setTextColor(Color.BLACK)
            setPadding(24, 20, 24, 20)
        }
        statusView = liveStatus

        val diffLabel = TextView(this).apply {
            text = "ระดับความยาก:"
            setPadding(0, 16, 0, 0)
        }
        val diffs = listOf("Normal", "Nightmare", "Hell")
        val diffSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, diffs)
            setSelection(diffs.indexOf(AppState.difficulty).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    AppState.difficulty = diffs[position]
                    AppState.savePrefs(this@MainActivity)
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        val hpLabel = TextView(this).apply { text = "ปั้มเลือดเมื่อ HP ต่ำกว่า (%):" }
        val hpInput = EditText(this).apply {
            setText(AppState.hpThreshold.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }

        val cbAutoMap = CheckBox(this).apply {
            text = "เปลี่ยนแมพอัตโนมัติ (OCR)"
            isChecked = AppState.autoMapOcrEnabled
        }

        val cbAutoAtk = CheckBox(this).apply {
            text = "เปิดโจมตีอัตโนมัติ"
            isChecked = AppState.autoAttackEnabled
        }

        val btnOverlay = Button(this).apply {
            text = "1. เปิดสิทธิ์แสดงทับแอปอื่น (Overlay)"
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        }

        val btnAccess = Button(this).apply {
            text = "2. เปิดสิทธิ์การเข้าถึง (Accessibility)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnQuickStart = Button(this).apply {
            text = "▶ เปิดแถบลอยทันที (ทดสอบเดินตีเลย)"
            setBackgroundColor(Color.rgb(32, 165, 90))
            setTextColor(Color.WHITE)
            setOnClickListener {
                AppState.hpThreshold = hpInput.text.toString().toIntOrNull()?.coerceIn(10, 95) ?: 60
                AppState.autoMapOcrEnabled = cbAutoMap.isChecked
                AppState.autoAttackEnabled = cbAutoAtk.isChecked
                AppState.savePrefs(this@MainActivity)

                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "กรุณาเปิดสิทธิ์ Overlay ก่อน", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                openFloatingBarAndGoBack()
            }
        }

        val btnStartFull = Button(this).apply {
            text = "3. เริ่มครบชุด (แถบลอย + ปั้มเลือด + อ่านชื่อ OCR)"
            setOnClickListener {
                AppState.hpThreshold = hpInput.text.toString().toIntOrNull()?.coerceIn(10, 95) ?: 60
                AppState.autoMapOcrEnabled = cbAutoMap.isChecked
                AppState.autoAttackEnabled = cbAutoAtk.isChecked
                AppState.savePrefs(this@MainActivity)

                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "กรุณาเปิดสิทธิ์ Overlay ก่อน", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (HelperAccessibilityService.instance == null) {
                    Toast.makeText(this@MainActivity, "Accessibility ยังไม่เชื่อมต่อ กรุณาเปิดใหม่", Toast.LENGTH_SHORT).show()
                    refreshStatus()
                    return@setOnClickListener
                }
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                captureLauncher.launch(mgr.createScreenCaptureIntent())
            }
        }

        val btnStop = Button(this).apply {
            text = "หยุดการทำงานและปิดแถบลอย"
            setOnClickListener {
                AppState.isRunning = false
                HelperAccessibilityService.instance?.hideOverlay()
                stopService(Intent(this@MainActivity, ScreenMonitorService::class.java))
                refreshStatus()
            }
        }

        layout.addView(title)
        layout.addView(liveStatus)
        layout.addView(diffLabel)
        layout.addView(diffSpinner)
        layout.addView(hpLabel)
        layout.addView(hpInput)
        layout.addView(cbAutoMap)
        layout.addView(cbAutoAtk)
        layout.addView(btnOverlay)
        layout.addView(btnAccess)
        layout.addView(btnQuickStart)
        layout.addView(btnStartFull)
        layout.addView(btnStop)

        setContentView(scroll)
        refreshStatus()
    }
}
