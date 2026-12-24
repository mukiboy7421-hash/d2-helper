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
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MonsterDatabase.load(this)
        AppState.loadPrefs(this)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 48)
        }
        scroll.addView(root)

        root.addView(TextView(this).apply {
            text = "D2 Helper v3.0"
            textSize = 22f
            setTextColor(Color.parseColor("#1E293B"))
        })

        val statusTv = TextView(this).apply {
            textSize = 14f
            setPadding(0, 12, 0, 20)
        }
        statusView = statusTv
        root.addView(statusTv)

        root.addView(TextView(this).apply { text = "ปั้มเลือดเมื่อ HP ต่ำกว่า (%):" })
        val hpInput = EditText(this).apply {
            setText(AppState.hpThreshold.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        root.addView(hpInput)

        val cbMap = CheckBox(this).apply {
            text = "เปลี่ยนชื่อแมพอัตโนมัติ (OCR)"
            isChecked = AppState.autoMapOcrEnabled
        }
        root.addView(cbMap)

        root.addView(Button(this).apply {
            text = "1. เปิดสิทธิ์แสดงทับแอปอื่น (Overlay)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        })

        root.addView(Button(this).apply {
            text = "2. เปิดสิทธิ์การเข้าถึง (Accessibility)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        root.addView(Button(this).apply {
            text = "3. เริ่มทำงานเต็มระบบ (จับภาพ + แถบลอย)"
            setOnClickListener {
                saveInputs(hpInput, cbMap)
                if (!checkPermissions()) return@setOnClickListener
                try {
                    val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    captureLauncher.launch(mgr.createScreenCaptureIntent())
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "เปิดตัวจับภาพไม่ได้: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        })

        root.addView(Button(this).apply {
            text = "▶ เปิดแถบลอยทันที (ทดสอบเดินตีเลย)"
            setOnClickListener {
                saveInputs(hpInput, cbMap)
                if (!checkPermissions()) return@setOnClickListener
                startOverlaySafe()
            }
        })

        root.addView(Button(this).apply {
            text = "หยุดทำงานและปิดแถบลอย"
            setOnClickListener {
                AppState.isRunning = false
                HelperAccessibilityService.instance?.hideOverlay()
                try { stopService(Intent(this@MainActivity, ScreenMonitorService::class.java)) } catch (_: Exception) {}
                refreshStatus()
            }
        })

        setContentView(scroll)
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun saveInputs(hpInput: EditText, cbMap: CheckBox) {
        AppState.hpThreshold = hpInput.text.toString().toIntOrNull()?.coerceIn(10, 95) ?: 60
        AppState.autoMapOcrEnabled = cbMap.isChecked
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
        statusView?.text = "เวอร์ชัน: v3.0\nสิทธิ์ Overlay: $ov   |   สิทธิ์ Accessibility: $ac"
    }
}
