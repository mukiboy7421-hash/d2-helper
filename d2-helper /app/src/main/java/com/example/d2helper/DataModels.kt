package com.example.d2helper

import android.content.Context
import org.json.JSONObject

data class MonsterEntry(
    val name: String,
    val note: String
)

data class AreaData(
    val id: String,
    val name: String,
    val alvlNormal: Int,
    val alvlNightmare: Int,
    val alvlHell: Int,
    val npcs: List<String>,
    val monsters: List<MonsterEntry>
) {
    fun levelFor(difficulty: String): Int = when (difficulty) {
        "Nightmare" -> alvlNightmare
        "Hell" -> alvlHell
        else -> alvlNormal
    }
}

object MonsterDatabase {
    var allNpcs: Set<String> = emptySet()
        private set
    var areas: List<AreaData> = emptyList()
        private set

    fun load(context: Context) {
        if (areas.isNotEmpty()) return
        val jsonStr = context.assets.open("monsters.json").bufferedReader().use { it.readText() }
        val root = JSONObject(jsonStr)

        val npcArr = root.getJSONArray("npcs")
        val npcSet = mutableSetOf<String>()
        for (i in 0 until npcArr.length()) {
            npcSet.add(npcArr.getString(i))
        }
        allNpcs = npcSet

        val areaList = mutableListOf<AreaData>()
        val actsArr = root.getJSONArray("acts")
        for (a in 0 until actsArr.length()) {
            val areasArr = actsArr.getJSONObject(a).getJSONArray("areas")
            for (i in 0 until areasArr.length()) {
                val obj = areasArr.getJSONObject(i)
                val alvlObj = obj.getJSONObject("alvl")
                val localNpcs = mutableListOf<String>()
                val lNpcArr = obj.getJSONArray("npcs")
                for (n in 0 until lNpcArr.length()) {
                    localNpcs.add(lNpcArr.getString(n))
                }
                val monsters = mutableListOf<MonsterEntry>()
                val mArr = obj.getJSONArray("monsters")
                for (m in 0 until mArr.length()) {
                    val mObj = mArr.getJSONObject(m)
                    monsters.add(
                        MonsterEntry(
                            name = mObj.getString("name"),
                            note = mObj.optString("note", "")
                        )
                    )
                }
                areaList.add(
                    AreaData(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        alvlNormal = alvlObj.optInt("Normal", 0),
                        alvlNightmare = alvlObj.optInt("Nightmare", 0),
                        alvlHell = alvlObj.optInt("Hell", 0),
                        npcs = localNpcs,
                        monsters = monsters
                    )
                )
            }
        }
        areas = areaList
    }
}

object AppState {
    const val PREFS_NAME = "d2_helper_prefs"

    @Volatile var isRunning = false
    @Volatile var difficulty = "Normal"
    @Volatile var currentAreaId = "blood_moor"
    @Volatile var lastDetectedText = "-"
    @Volatile var lastStatus = "พร้อมใช้งาน"
    @Volatile var lastHpPercent = 100

    // Normalized screen coordinates (0.0 - 1.0)
    @Volatile var hpOrbX = 0.08f
    @Volatile var hpOrbY = 0.88f
    @Volatile var hpThreshold = 55
    @Volatile var potionBtnX = 0.25f
    @Volatile var potionBtnY = 0.90f
    @Volatile var attackBtnX = 0.85f
    @Volatile var attackBtnY = 0.78f
    @Volatile var potionCooldownMs = 1500L
    @Volatile var autoAttackEnabled = false
    @Volatile var autoMapOcrEnabled = true

    fun loadPrefs(context: Context) {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        difficulty = p.getString("difficulty", "Normal") ?: "Normal"
        currentAreaId = p.getString("currentAreaId", "blood_moor") ?: "blood_moor"
        hpThreshold = p.getInt("hpThreshold", 55)
        hpOrbX = p.getFloat("hpOrbX", 0.08f)
        hpOrbY = p.getFloat("hpOrbY", 0.88f)
        potionBtnX = p.getFloat("potionBtnX", 0.25f)
        potionBtnY = p.getFloat("potionBtnY", 0.90f)
        attackBtnX = p.getFloat("attackBtnX", 0.85f)
        attackBtnY = p.getFloat("attackBtnY", 0.78f)
        autoAttackEnabled = p.getBoolean("autoAttackEnabled", false)
        autoMapOcrEnabled = p.getBoolean("autoMapOcrEnabled", true)
    }

    fun savePrefs(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("difficulty", difficulty)
            .putString("currentAreaId", currentAreaId)
            .putInt("hpThreshold", hpThreshold)
            .putFloat("hpOrbX", hpOrbX)
            .putFloat("hpOrbY", hpOrbY)
            .putFloat("potionBtnX", potionBtnX)
            .putFloat("potionBtnY", potionBtnY)
            .putFloat("attackBtnX", attackBtnX)
            .putFloat("attackBtnY", attackBtnY)
            .putBoolean("autoAttackEnabled", autoAttackEnabled)
            .putBoolean("autoMapOcrEnabled", autoMapOcrEnabled)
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
