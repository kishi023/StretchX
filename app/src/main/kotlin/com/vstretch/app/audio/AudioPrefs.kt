package com.vstretch.app.audio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Lưu trữ RIÊNG của Gaming Audio Studio (không đụng vào Prefs hiện có của StretchX). */
class AudioPrefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("stretchx_audio", Context.MODE_PRIVATE)

    var controlCap: String
        get() = sp.getString("controlCap", ControlCap.UNVERIFIED.name) ?: ControlCap.UNVERIFIED.name
        set(v) { sp.edit().putString("controlCap", v).apply() }
    var controlNote: String
        get() = sp.getString("controlNote", "") ?: ""
        set(v) { sp.edit().putString("controlNote", v).apply() }
    var controlAt: Long
        get() = sp.getLong("controlAt", 0L)
        set(v) { sp.edit().putLong("controlAt", v).apply() }
    /** Kiểu requestId đã thấy DTS phản hồi: "int" hoặc "str". */
    var reqIdMode: String
        get() = sp.getString("reqIdMode", "int") ?: "int"
        set(v) { sp.edit().putString("reqIdMode", v).apply() }

    var editGains: IntArray
        get() = decode(sp.getString("editGains", "") ?: "")
        set(v) { sp.edit().putString("editGains", v.joinToString(",")).apply() }
    var previewOn: Boolean
        get() = sp.getBoolean("previewOn", true)
        set(v) { sp.edit().putBoolean("previewOn", v).apply() }

    fun userPresets(): List<AudioPreset> {
        val raw = sp.getString("userPresets", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                AudioPreset(o.getString("id"), o.getString("name"), "Preset do bạn lưu", 0,
                    Eq.normalize(decode(o.getString("g"))), builtin = false)
            }
        } catch (_: Exception) { emptyList() }
    }

    fun saveUserPresets(list: List<AudioPreset>) {
        val a = JSONArray()
        list.forEach { p -> a.put(JSONObject().put("id", p.id).put("name", p.name).put("g", p.gains.joinToString(","))) }
        sp.edit().putString("userPresets", a.toString()).apply()
    }

    private fun decode(s: String): IntArray =
        Eq.normalize(s.split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray())
}
