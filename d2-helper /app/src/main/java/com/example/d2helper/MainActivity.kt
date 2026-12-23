package com.example.d2helper

import android.app.Activity
import android.content.Context
import android.content.Intent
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

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val svcIntent = Intent(this, ScreenMonitorService::class.java).apply {
                    putExtra(ScreenMonitorService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(ScreenMonitorService.EXTRA_DATA, result.data)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svcIntent)
                } else {
                    startService(svcIntent)
                }
                HelperAccessibilityService.instance?.showOverlay()
                moveTaskToBack(true)
            } else {
                Toast.makeText(this, "ต้องอนุญาตจับภาพหน้าจอเพื่อเช็กเลือดและอ่านชื่อมอน", Toast.LENGTH_LONG).show()
            }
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
            text = "D2 Helper (Offline Companion)"
            textSize = 20f
        }

        val guide = TextView(this).apply {
            text = "ขั้นตอนก่อนเข้าเกม:\n1. เปิดสิทธิ์แสดงทับแอปอื่น\n2. เปิดสิทธิ์ Accessibility\n3. ตั้งค่าความยาก & % ปั้มเลือด\n4. กด 'เริ่มแถบลอย' แล้วสลับเข้าเกมได้เลย"
            textSize = 14f
            setPadding(0, 12, 0, 20)
        }

        val diffLabel = TextView(this).apply { text = "ระดับความยาก:" }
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
            text = "เปลี่ยนแมพอัตโนมัติจากข้อความมุมบนจอ (OCR)"
            isChecked = AppState.autoMapOcrEnabled
        }

        val cbAutoAtk = CheckBox(this).apply {
            text = "กดปุ่มโจมตีให้อัตโนมัติเมื่อชื่อตรงกับมอนที่ติ๊ก"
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

        val btnStart = Button(this).apply {
            text = "3. เริ่มแถบลอยและเข้าเกม (Start)"
            setOnClickListener {
                AppState.hpThreshold = hpInput.text.toString().toIntOrNull()?.coerceIn(10, 95) ?: 55
                AppState.autoMapOcrEnabled = cbAutoMap.isChecked
                AppState.autoAttackEnabled = cbAutoAtk.isChecked
                AppState.savePrefs(this@MainActivity)

                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "กรุณาเปิดสิทธิ์ Overlay ก่อน", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (HelperAccessibilityService.instance == null) {
                    Toast.makeText(this@MainActivity, "กรุณาเปิดสิทธิ์ Accessibility ก่อน", Toast.LENGTH_SHORT).show()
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
            }
        }

        layout.addView(title)
        layout.addView(guide)
        layout.addView(diffLabel)
        layout.addView(diffSpinner)
        layout.addView(hpLabel)
        layout.addView(hpInput)
        layout.addView(cbAutoMap)
        layout.addView(cbAutoAtk)
        layout.addView(btnOverlay)
        layout.addView(btnAccess)
        layout.addView(btnStart)
        layout.addView(btnStop)

        setContentView(scroll)
    }
}
