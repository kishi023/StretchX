package com.vstretch.app.gyro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread

/**
 * Bọc SensorManager cho TYPE_GYROSCOPE. Chỉ giữ applicationContext (không giữ Activity).
 * Sự kiện chạy trên HandlerThread riêng để không ảnh hưởng UI; giá trị được sao chép ngay (SensorEvent được tái sử dụng).
 * Timestamp = SensorEvent.timestamp (ns). Tốc độ thực không được giả định — được đo từ timestamp ở nơi khác.
 */
class GyroSensorManager(ctx: Context) {
    enum class Status { OK, NO_SENSOR, FAILED }

    class StartResult(val status: Status, val effective: RateMode?, val note: String?)

    private val sm: SensorManager? =
        ctx.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    /** Gyroscope mặc định của hệ thống (null nếu máy không có). */
    val sensor: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private var thread: HandlerThread? = null
    private var registered = false

    /** Nhận mẫu trên luồng cảm biến. Đặt null để ngừng nhận. */
    @Volatile
    var sink: ((tsNs: Long, x: Float, y: Float, z: Float, accuracy: Int) -> Unit)? = null

    @Volatile
    var lastAccuracy: Int = -1
        private set

    val active: Boolean get() = registered

    fun info(): GyroSensorInfo? {
        val s = sensor ?: return null
        return GyroSensorInfo(
            name = s.name ?: "?", vendor = s.vendor ?: "?", version = s.version,
            resolution = s.resolution, maxRange = s.maximumRange, powerMa = s.power,
            minDelayUs = s.minDelay, maxDelayUs = s.maxDelay, reportingMode = s.reportingMode,
            fifoMax = s.fifoMaxEventCount, fifoReserved = s.fifoReservedEventCount,
            wakeUp = s.isWakeUpSensor, dynamic = s.isDynamicSensor, id = s.id
        )
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values
            if (v.size < 3) return
            sink?.invoke(e.timestamp, v[0], v[1], v[2], e.accuracy)
        }

        override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {
            lastAccuracy = accuracy
        }
    }

    /** Đăng ký listener theo [mode]. Nếu thiếu quyền tốc độ cao thì hạ về 200 Hz và báo rõ. */
    @Synchronized
    fun start(mode: RateMode): StartResult {
        val m = sm ?: return StartResult(Status.NO_SENSOR, null, "Không có SensorManager")
        val s = sensor ?: return StartResult(Status.NO_SENSOR, null, "Máy không có gyroscope")
        if (registered) return StartResult(Status.OK, mode, null)
        val t = HandlerThread("GyroLab-sensor").also { it.start() }
        val h = Handler(t.looper)
        var used = mode
        var note: String? = null
        var ok = try {
            m.registerListener(listener, s, mode.rateArg, h)
        } catch (e: SecurityException) {
            if (mode.needsHighRatePerm) {
                used = RateMode.HZ200
                note = "Thiếu quyền HIGH_SAMPLING_RATE_SENSORS — hạ về 200 Hz"
                try { m.registerListener(listener, s, used.rateArg, h) } catch (e2: SecurityException) { false }
            } else false
        }
        if (!ok) {
            t.quitSafely()
            return StartResult(Status.FAILED, null, note ?: "registerListener thất bại")
        }
        thread = t
        registered = true
        return StartResult(Status.OK, used, note)
    }

    @Synchronized
    fun stop() {
        if (!registered) return
        try { sm?.unregisterListener(listener) } catch (_: Throwable) {}
        registered = false
        sink = null
        thread?.quitSafely()
        thread = null
    }
}
