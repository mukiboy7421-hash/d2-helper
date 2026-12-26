package com.example.d2helper

import android.content.Context
import org.json.JSONObject

data class MonsterEntry(val name: String, val note: String = "")
data class AreaData(val id: String, val name: String, val npcs: List<String>, val monsters: List<MonsterEntry>)

object MonsterDatabase {
    var allNpcs: Set<String> = emptySet()
        private set
    var areas: List<AreaData> = emptyList()
        private set

    fun load(context: Context) {
        if (areas.isNotEmpty()) return
        try {
            val root = JSONObject(context.assets.open("monsters.json").bufferedReader().use { it.readText() })
            val npcSet = mutableSetOf<String>()
            root.optJSONArray("npcs")?.let { arr -> for (i in 0 until arr.length()) npcSet.add(arr.optString(i)) }
            allNpcs = npcSet

            val list = mutableListOf<AreaData>()
            val acts = root.optJSONArray("acts")
            if (acts != null) for (a in 0 until acts.length()) {
                val arr = acts.optJSONObject(a)?.optJSONArray("areas") ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val npcs = mutableListOf<String>()
                    o.optJSONArray("npcs")?.let { l -> for (n in 0 until l.length()) npcs.add(l.optString(n)) }
                    val mons = mutableListOf<MonsterEntry>()
                    o.optJSONArray("monsters")?.let { m ->
                        for (j in 0 until m.length()) {
                            val mo = m.optJSONObject(j) ?: continue
                            val mn = mo.optString("name", "")
                            if (mn.isNotBlank()) mons.add(MonsterEntry(mn, mo.optString("note", "")))
                        }
                    }
                    val id = o.optString("id", ""); val name = o.optString("name", "")
                    if (id.isNotBlank() && name.isNotBlank()) list.add(AreaData(id, name, npcs, mons))
                }
            }
            areas = list
        } catch (_: Exception) { areas = emptyList() }
    }
}

object AppState {
        @Volatile var enemyFound: Boolean = false
    @Volatile var enemyDist: Float = 99f
    @Volatile var enemyDirX: Float = 0f
    @Volatile var enemyDirY: Float = 0f
    
    const val PREFS_NAME = "d2_helper_prefs_v31"

    @Volatile var isRunning = false
    @Volatile var captureActive = false
    @Volatile var captureLost = false // ระบบตัดการจับภาพกลางคัน
    @Volatile var currentAreaId = "blood_moor"
    @Volatile var lastDetectedText = ""
    @Volatile var lastStatus = "พร้อมใช้งาน"
    @Volatile var debugLine = "รอภาพหน้าจอ..."
    @Volatile var lastHpPercent = 100
    @Volatile var enemyBarVisible = false

    @Volatile var wallScores = IntArray(8)
    @Volatile var bestOpenDir = 0
    @Volatile var lootTriggerReason = ""
    @Volatile var lastLootTriggerMs = 0L

    @Volatile var hpThreshold = 60
    @Volatile var potionCooldownMs = 1500L
    @Volatile var autoMapOcrEnabled = true
    @Volatile var walkDir = 0 // 0=อัตโนมัติ(หลบกำแพง), 1=ขวา, 2=ลง, 3=ซ้าย, 4=ขึ้น

    @Volatile var bossNames = "" // ชื่อมอนที่ให้เตือน คั่นด้วย ,
    // ค่าที่ปรับได้ในแอป
    @Volatile var attackRange = 45  // % ของความสูงจอ
    @Volatile var scanSeconds = 2   // หามอนที่ขยับทุกกี่วินาที
    @Volatile var sensitivity = 3   // 1-5 ยิ่งมากยิ่งไว
    @Volatile var lootGear = false // ปุ่ม "ของ" บนแถบลอย
    @Volatile var attackIsSword = true

    // ฟิลเตอร์เก็บของละเอียด
    @Volatile var lootGold = true
    @Volatile var lootPotions = false
    @Volatile var lootItems = true
    @Volatile var lootMagicBlue = false
    @Volatile var lootRareYellow = true
    @Volatile var lootUniqueGold = true
    @Volatile var lootSetGreen = true
        var walkAndAttack: Boolean = true
    

    fun loadPrefs(context: Context) {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        currentAreaId = p.getString("area", "blood_moor") ?: "blood_moor"
        hpThreshold = p.getInt("hp", 60).coerceIn(10, 95)
        autoMapOcrEnabled = p.getBoolean("autoMap", true)
        walkDir = p.getInt("walkDir", 0).coerceIn(0, 4)
        bossNames = p.getString("boss", "") ?: ""
        attackRange = p.getInt("atkRange", 45).coerceIn(20, 60)
        scanSeconds = p.getInt("scanSec", 2).coerceIn(1, 8)
        sensitivity = p.getInt("sens", 3).coerceIn(1, 5)
        lootGear = p.getBoolean("bGear", false)
        lootGold = p.getBoolean("bGold", true)
        lootPotions = p.getBoolean("bPot", false)
        lootItems = p.getBoolean("lItem", true)
        lootMagicBlue = p.getBoolean("lBlue", false)
        lootRareYellow = p.getBoolean("lYel", true)
        lootUniqueGold = p.getBoolean("lUniq", true)
        lootSetGreen = p.getBoolean("lSet", true)
    }

    fun savePrefs(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("area", currentAreaId).putInt("hp", hpThreshold)
            .putBoolean("autoMap", autoMapOcrEnabled).putInt("walkDir", walkDir)
            .putString("boss", bossNames).putInt("atkRange", attackRange).putInt("scanSec", scanSeconds).putInt("sens", sensitivity).putBoolean("bGear", lootGear).putBoolean("bGold", lootGold).putBoolean("bPot", lootPotions).putBoolean("lItem", lootItems)
            .putBoolean("lBlue", lootMagicBlue).putBoolean("lYel", lootRareYellow)
            .putBoolean("lUniq", lootUniqueGold).putBoolean("lSet", lootSetGreen).apply()
    }

    fun getSelectedMonsters(context: Context, areaId: String): MutableSet<String> {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = "sel_$areaId"
        if (!p.contains(key)) return MonsterDatabase.areas.find { it.id == areaId }?.monsters?.map { it.name }?.toMutableSet() ?: mutableSetOf()
        return (p.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()
    }

    fun saveSelectedMonsters(context: Context, areaId: String, selected: Set<String>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putStringSet("sel_$areaId", selected).apply()
    }
}
