package com.vstretch.app.gyro

import android.content.Context

/** Lưu trữ RIÊNG của Gyro Lab ("stretchx_gyro") — không đụng vào Prefs hay AudioPrefs. */
class GyroPrefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("stretchx_gyro", Context.MODE_PRIVATE)

    var rateKey: Int
        get() = sp.getInt("rate", RateMode.HZ200.key)
        set(v) { sp.edit().putInt("rate", v).apply() }

    var applyBias: Boolean
        get() = sp.getBoolean("applyBias", false)
        set(v) { sp.edit().putBoolean("applyBias", v).apply() }

    var calibSeconds: Int
        get() = sp.getInt("calibS", 30)
        set(v) { sp.edit().putInt("calibS", v).apply() }

    fun saveCalibration(r: CalibrationResult) {
        sp.edit()
            .putString("c_bias", "${r.bias.x},${r.bias.y},${r.bias.z}")
            .putString("c_std", "${r.std.x},${r.std.y},${r.std.z}")
            .putString("c_half", "${r.halfDelta.x},${r.halfDelta.y},${r.halfDelta.z}")
            .putString("c_peak", r.peakMagRadS.toString())
            .putLong("c_n", r.samples)
            .putString("c_dur", r.durationS.toString())
            .putInt("c_target", r.targetS)
            .putString("c_rate", r.rateHz.toString())
            .putString("c_sensor", r.sensorName)
            .putLong("c_at", r.savedAtMs)
            .putBoolean("c_has", true)
            .apply()
    }

    fun clearCalibration() {
        sp.edit().remove("c_has").apply()
    }

    private fun vec(key: String): Vec3? {
        val p = (sp.getString(key, null) ?: return null).split(",").mapNotNull { it.toDoubleOrNull() }
        return if (p.size == 3) Vec3(p[0], p[1], p[2]) else null
    }

    /** Calibration đã lưu (chỉ lưu khi ổn định). null nếu chưa có. */
    fun loadCalibration(): CalibrationResult? {
        if (!sp.getBoolean("c_has", false)) return null
        val b = vec("c_bias") ?: return null
        return CalibrationResult(
            bias = b, std = vec("c_std") ?: Vec3(0.0, 0.0, 0.0), halfDelta = vec("c_half") ?: Vec3(0.0, 0.0, 0.0),
            peakMagRadS = sp.getString("c_peak", "0")?.toDoubleOrNull() ?: 0.0,
            samples = sp.getLong("c_n", 0L), durationS = sp.getString("c_dur", "0")?.toDoubleOrNull() ?: 0.0,
            targetS = sp.getInt("c_target", 0), rateHz = sp.getString("c_rate", "0")?.toDoubleOrNull() ?: 0.0,
            stable = true, reasons = emptyList(), sensorName = sp.getString("c_sensor", "") ?: "",
            savedAtMs = sp.getLong("c_at", 0L)
        )
    }

    // ---- Game Profile: CHỈ giá trị do người dùng nhập ----
    fun loadGameProfile(): GameProfile = GameProfile(
        game = "VALORANT Mobile",
        sensitivity = sp.getString("gp_sens", null)?.toDoubleOrNull(),
        adsGyroSensitivity = sp.getString("gp_ads", null)?.toDoubleOrNull(),
        notes = sp.getString("gp_notes", null)
    )

    fun saveGameProfile(sens: Double?, ads: Double?, notes: String?) {
        val e = sp.edit()
        if (sens != null) e.putString("gp_sens", sens.toString()) else e.remove("gp_sens")
        if (ads != null) e.putString("gp_ads", ads.toString()) else e.remove("gp_ads")
        if (!notes.isNullOrBlank()) e.putString("gp_notes", notes) else e.remove("gp_notes")
        e.apply()
    }
}
