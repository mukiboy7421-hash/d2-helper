package com.example.d2helper

import android.content.Context
import org.json.JSONObject

data class MonsterEntry(
    val name: String,
    val note: String = ""
)

data class AreaData(
    val id: String,
    val name: String,
    val npcs: List<String>,
    val monsters: List<MonsterEntry>
)

object MonsterDatabase {
    var allNpcs: Set<String> = emptySet()
        private set
    var areas: List<AreaData> = emptyList()
        private set

    fun load(context: Context) {
        if (areas.isNotEmpty()) return
        try {
            val jsonStr = context.assets.open("monsters.json").bufferedReader().use { it.readText() }
            val root = JSONObject(jsonStr)

            val npcSet = mutableSetOf<String>()
            val npcArr = root.optJSONArray("npcs")
            if (npcArr != null) {
                for (i in 0 until npcArr.length()) npcSet.add(npcArr.optString(i))
            }
            allNpcs = npcSet

            val areaList = mutableListOf<AreaData>()
            val actsArr = root.optJSONArray("acts")
            if (actsArr != null) {
                for (a in 0 until actsArr.length()) {
                    val areasArr = actsArr.optJSONObject(a)?.optJSONArray("areas") ?: continue
                    for (i in 0 until areasArr.length()) {
                        val obj = areasArr.optJSONObject(i) ?: continue
                        val localNpcs = mutableListOf<String>()
                        val lNpcArr = obj.optJSONArray("npcs")
                        if (lNpcArr != null) {
                            for (n in 0 until lNpcArr.length()) localNpcs.add(lNpcArr.optString(n))
                        }
                        val monsters = mutableListOf<MonsterEntry>()
                        val mArr = obj.optJSONArray("monsters")
                        if (mArr != null) {
                            for (m in 0 until mArr.length()) {
                                val mObj = mArr.optJSONObject(m) ?: continue
                                val mName = mObj.optString("name", "")
                                if (mName.isNotBlank()) {
                                    monsters.add(MonsterEntry(mName, mObj.optString("note", "")))
                                }
                            }
                        }
                        val id = obj.optString("id", "")
                        val name = obj.optString("name", "")
                        if (id.isNotBlank() && name.isNotBlank()) {
                            areaList.add(AreaData(id, name, localNpcs, monsters))
                        }
                    }
                }
            }
            areas = areaList
        } catch (_: Exception) {
            areas = emptyList()
        }
    }
}

object AppState {
    const val PREFS_NAME = "d2_helper_prefs_v3"

    @Volatile var isRunning = false
    @Volatile var currentAreaId = "blood_moor"
    @Volatile var lastDetectedText = ""
    @Volatile var lastStatus = "พร้อมใช้งาน"
    @Volatile var lastHpPercent = 100
    @Volatile var enemyBarVisible = false
    @Volatile var goldLabelVisible = false

    @Volatile var hpThreshold = 60
    @Volatile var potionCooldownMs = 1500L
    @Volatile var autoMapOcrEnabled = true
    @Volatile var lootItems = true
    @Volatile var lootGold = true
    @Volatile var walkDir = 0 // 0=วน 8 ทิศ, 1=ขวา, 2=ลง, 3=ซ้าย, 4=ขึ้น

    fun loadPrefs(context: Context) {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        currentAreaId = p.getString("currentAreaId", "blood_moor") ?: "blood_moor"
        hpThreshold = p.getInt("hpThreshold", 60).coerceIn(10, 95)
        autoMapOcrEnabled = p.getBoolean("autoMapOcrEnabled", true)
        lootItems = p.getBoolean("lootItems", true)
        lootGold = p.getBoolean("lootGold", true)
        walkDir = p.getInt("walkDir", 0).coerceIn(0, 4)
    }

    fun savePrefs(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("currentAreaId", currentAreaId)
            .putInt("hpThreshold", hpThreshold)
            .putBoolean("autoMapOcrEnabled", autoMapOcrEnabled)
            .putBoolean("lootItems", lootItems)
            .putBoolean("lootGold", lootGold)
            .putInt("walkDir", walkDir)
            .apply()
    }

    fun getSelectedMonsters(context: Context, areaId: String): MutableSet<String> {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = "area_sel_$areaId"
        if (!p.contains(key)) {
            val area = MonsterDatabase.areas.find { it.id == areaId }
            return area?.monsters?.map { it.name }?.toMutableSet() ?: mutableSetOf()
        }
        return (p.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()
    }

    fun saveSelectedMonsters(context: Context, areaId: String, selected: Set<String>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putStringSet("area_sel_$areaId", selected)
            .apply()
    }
}
