package com.vstretch.app.gyro

import kotlin.math.sqrt

/**
 * Calibration bias khi đứng yên. Thu dữ liệu [targetS] giây (30–60 s) rồi tính mean/std từng trục.
 *  - Bias  = mean khi đứng yên (độ lệch trung bình).
 *  - Noise = std (dao động ngẫu nhiên).
 *  - Drift = sai số cộng dồn khi tích phân (không đo ở đây trực tiếp; xem halfDelta + thống kê tích phân).
 * Tiến độ dựa trên timestamp thật của cảm biến, không giả lập.
 */
class GyroCalibration {
    enum class Phase { IDLE, COLLECTING, DONE }

    private val lock = Any()
    private val all = Array(3) { RunningStat() }
    private val h1 = Array(3) { RunningStat() }
    private val h2 = Array(3) { RunningStat() }
    private val dt = RunningStat()
    private var targetNs = 0L
    private var targetS = 0
    private var firstTs = -1L
    private var lastTs = -1L
    private var peak = 0.0
    private var gaps = 0
    private var reached = false      // đã đủ thời gian: chỉ báo hoàn tất MỘT lần, ngừng nhận mẫu

    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    @Volatile
    var result: CalibrationResult? = null
        private set

    fun begin(seconds: Int) {
        synchronized(lock) {
            all.forEach { it.reset() }; h1.forEach { it.reset() }; h2.forEach { it.reset() }; dt.reset()
            targetS = seconds
            targetNs = seconds * 1_000_000_000L
            firstTs = -1L; lastTs = -1L; peak = 0.0; gaps = 0; reached = false
            result = null
            phase = Phase.COLLECTING
        }
    }

    fun cancel() {
        synchronized(lock) { if (phase == Phase.COLLECTING) phase = Phase.IDLE }
    }

    /** Trả về true khi vừa đủ thời gian thu thập (gọi [build] để lấy kết quả). */
    fun onSample(tsNs: Long, x: Float, y: Float, z: Float): Boolean = synchronized(lock) {
        run {
            if (phase != Phase.COLLECTING || reached) return@synchronized false
            if (firstTs < 0) firstTs = tsNs
            if (lastTs >= 0) {
                val d = (tsNs - lastTs) / 1e9
                if (d > GyroAccumulator.MAX_GAP_S) gaps++ else if (d > 0.0) dt.add(d * 1000.0)
            }
            lastTs = tsNs
            val half = (tsNs - firstTs) < targetNs / 2
            val tgt = if (half) h1 else h2
            val v = doubleArrayOf(x.toDouble(), y.toDouble(), z.toDouble())
            for (i in 0..2) { all[i].add(v[i]); tgt[i].add(v[i]) }
            val mag = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (mag > peak) peak = mag
            if ((tsNs - firstTs) >= targetNs) reached = true
            reached
        }
    }

    /** Tiến độ 0..1 theo timestamp thật. */
    fun progress(): Float = synchronized(lock) {
        if (phase == Phase.IDLE || firstTs < 0 || targetNs <= 0) 0f
        else ((lastTs - firstTs).toDouble() / targetNs).toFloat().coerceIn(0f, 1f)
    }

    val elapsedS: Double get() = synchronized(lock) { if (firstTs < 0) 0.0 else (lastTs - firstTs) / 1e9 }
    val targetSeconds: Int get() = synchronized(lock) { targetS }
    val peakSoFar: Double get() = synchronized(lock) { peak }

    /** Tạo kết quả + đánh giá độ ổn định. Chuyển sang DONE. */
    fun build(sensorName: String, nowMs: Long): CalibrationResult? = synchronized(lock) {
        run {
            if (all[0].n < 2) { phase = Phase.IDLE; return@synchronized null }
            val bias = Vec3(all[0].mean, all[1].mean, all[2].mean)
            val std = Vec3(all[0].std, all[1].std, all[2].std)
            val half = Vec3(
                Math.abs(h1[0].mean - h2[0].mean), Math.abs(h1[1].mean - h2[1].mean), Math.abs(h1[2].mean - h2[2].mean)
            )
            val dur = if (firstTs < 0) 0.0 else (lastTs - firstTs) / 1e9
            val rate = if (dt.mean > 0.0) 1000.0 / dt.mean else 0.0
            val ev = GyroAnalysisEngine.evaluate(std, half, peak, dur, targetS, rate, gaps)
            val r = CalibrationResult(bias, std, half, peak, all[0].n, dur, targetS, rate, ev.stable, ev.reasons, sensorName, nowMs)
            result = r
            phase = Phase.DONE
            r
        }
    }

    fun clearResult() {
        synchronized(lock) { result = null; if (phase == Phase.DONE) phase = Phase.IDLE }
    }
}
