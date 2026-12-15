package com.vstretch.app.gyro

import android.hardware.Sensor
import android.hardware.SensorManager

/** Một mẫu gyroscope thô (rad/s). [tsNs] là SensorEvent.timestamp (ns) — thời điểm đo, không phải lúc giao sự kiện. */
class GyroSample(
    @JvmField val tsNs: Long,
    @JvmField val x: Float,
    @JvmField val y: Float,
    @JvmField val z: Float,
    @JvmField val accuracy: Int
)

class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun get(i: Int): Double = when (i) { 0 -> x; 1 -> y; else -> z }
}

/** Thông tin cảm biến đọc từ [Sensor] tại runtime — không hardcode. */
class GyroSensorInfo(
    val name: String,
    val vendor: String,
    val version: Int,
    val resolution: Float,      // rad/s
    val maxRange: Float,        // rad/s
    val powerMa: Float,
    val minDelayUs: Int,        // 0 = on-change / không xác định
    val maxDelayUs: Int,
    val reportingMode: Int,
    val fifoMax: Int,
    val fifoReserved: Int,
    val wakeUp: Boolean,
    val dynamic: Boolean,
    val id: Int
) {
    val reportingModeName: String
        get() = when (reportingMode) {
            Sensor.REPORTING_MODE_CONTINUOUS -> "Continuous"
            Sensor.REPORTING_MODE_ON_CHANGE -> "On-change"
            Sensor.REPORTING_MODE_ONE_SHOT -> "One-shot"
            Sensor.REPORTING_MODE_SPECIAL_TRIGGER -> "Special trigger"
            else -> "Không rõ ($reportingMode)"
        }

    /** Tần số tối đa theo khai báo của cảm biến (từ minDelay), null nếu cảm biến không khai báo. */
    val declaredMaxRateHz: Double? get() = if (minDelayUs > 0) 1_000_000.0 / minDelayUs else null
}

/** Tốc độ lấy mẫu yêu cầu. Tốc độ THỰC được đo từ timestamp, không giả định bằng giá trị yêu cầu. */
enum class RateMode(val key: Int, val label: String, val rateArg: Int, val needsHighRatePerm: Boolean) {
    GAME(0, "Game (~50 Hz)", SensorManager.SENSOR_DELAY_GAME, false),
    HZ200(1, "200 Hz", 5_000, false),
    MAX(2, "Tối đa", SensorManager.SENSOR_DELAY_FASTEST, true);

    companion object {
        fun of(k: Int): RateMode = values().firstOrNull { it.key == k } ?: HZ200
    }
}

/**
 * Kết quả calibration. Đây là **bias** (độ lệch trung bình khi đứng yên) — KHÔNG phải độ nghiêng thiết bị.
 * [stable] = false nghĩa là dữ liệu không đủ ổn định, kết quả KHÔNG được áp dụng tự động.
 */
class CalibrationResult(
    val bias: Vec3,
    val std: Vec3,                 // noise (dao động ngẫu nhiên) theo từng trục
    val halfDelta: Vec3,           // |mean nửa đầu − mean nửa sau|: chỉ báo drift trong lúc đo
    val peakMagRadS: Double,
    val samples: Long,
    val durationS: Double,
    val targetS: Int,
    val rateHz: Double,
    val stable: Boolean,
    val reasons: List<String>,
    val sensorName: String,
    val savedAtMs: Long
)

/** ---- Chuẩn bị cho Sensitivity Finder (CHƯA triển khai suy luận; chỉ chứa dữ liệu thật hoặc do người dùng nhập) ---- */
class DeviceProfile(
    val sensorName: String?,
    val vendor: String?,
    val resolutionRadS: Float?,
    val measuredRateHz: Double?,
    val bias: Vec3?,
    val noiseStd: Vec3?
)

/** Thói quen xoay thiết bị của người chơi — để dành cho phiên bản sau, hiện chưa có dữ liệu. */
class PlayerProfile(val notes: String? = null)

/** Thông số game do NGƯỜI DÙNG tự nhập/xác nhận. Không được suy ra từ cảm biến. */
class GameProfile(
    val game: String,
    val sensitivity: Double?,
    val adsGyroSensitivity: Double?,
    val notes: String?
)

class RecordResult(
    val file: java.io.File,
    val samples: Long,
    val dropped: Long,
    val bytes: Long,
    val durationMs: Double,
    val error: String?,
    val limitHit: Boolean,
    val interrupted: Boolean = false,
    /** -1 means unknown (for example, after process death). */
    val sensorGaps: Long = 0L
)
