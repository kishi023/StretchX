package com.vstretch.app.gyro

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Thống kê trực tuyến (Welford) cho một đại lượng — không lưu toàn bộ mẫu. */
class RunningStat {
    var n: Long = 0L
        private set
    var mean: Double = 0.0
        private set
    private var m2 = 0.0
    private var sumSq = 0.0
    var min: Double = Double.POSITIVE_INFINITY
        private set
    var max: Double = Double.NEGATIVE_INFINITY
        private set

    fun add(v: Double) {
        n++
        val d = v - mean
        mean += d / n
        m2 += d * (v - mean)
        sumSq += v * v
        if (v < min) min = v
        if (v > max) max = v
    }

    /** Độ lệch chuẩn mẫu (n−1). */
    val std: Double get() = if (n > 1) sqrt(m2 / (n - 1)) else 0.0
    val rms: Double get() = if (n > 0) sqrt(sumSq / n) else 0.0

    fun reset() {
        n = 0; mean = 0.0; m2 = 0.0; sumSq = 0.0
        min = Double.POSITIVE_INFINITY; max = Double.NEGATIVE_INFINITY
    }
}

/** Ảnh chụp thống kê. Mọi trường tính từ dữ liệu cảm biến thực (timestamp của SensorEvent). */
class GyroStats(
    val n: Long,
    val activeS: Double,            // tổng thời gian có mẫu liên tục (loại các khoảng đứt)
    val rateHz: Double,             // tốc độ THỰC = 1 / khoảng cách mẫu trung bình
    val meanDtMs: Double,
    val stdDtMs: Double,
    val minDtMs: Double,
    val maxDtMs: Double,
    val p50DtMs: Double,
    val p95DtMs: Double,
    val p99DtMs: Double,
    val mean: DoubleArray,
    val std: DoubleArray,
    val min: DoubleArray,
    val max: DoubleArray,
    val rms: DoubleArray,
    val peakMag: Double,
    val angleRad: DoubleArray,      // góc tích phân ƯỚC LƯỢNG
    val driftDegPerMin: DoubleArray,
    val gaps: Int,
    val histEdgesMs: DoubleArray,
    val hist: IntArray
) {
    companion object {
        fun empty() = GyroStats(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            DoubleArray(3), DoubleArray(3), DoubleArray(3), DoubleArray(3), DoubleArray(3),
            0.0, DoubleArray(3), DoubleArray(3), 0, DoubleArray(0), IntArray(0))
    }
}

/**
 * Bộ tích luỹ thống kê gyro — KHÔNG phụ thuộc giao diện. Gọi [add] từ luồng cảm biến, [snapshot] từ luồng bất kỳ.
 *
 * Tích phân góc: `angle += ω × Δt` (Δt lấy từ timestamp). Đây chỉ là ƯỚC LƯỢNG, KHÔNG phải góc tuyệt đối:
 * bias còn dư sẽ cộng dồn thành drift. Nếu [bias] được đặt, nó được trừ khỏi ω trước khi tích phân.
 */
class GyroAccumulator {
    private val lock = Any()
    private val axes = Array(3) { RunningStat() }
    private val dt = RunningStat()
    private val ring = DoubleArray(RESERVOIR)
    private var ringCount = 0
    private var ringHead = 0
    private var firstTs = -1L
    private var lastTs = -1L
    private var peak = 0.0
    private val angle = DoubleArray(3)
    private var integratedS = 0.0
    private var gaps = 0

    @Volatile
    var bias: Vec3? = null

    fun add(tsNs: Long, x: Float, y: Float, z: Float) {
        synchronized(lock) {
            if (firstTs < 0) firstTs = tsNs
            axes[0].add(x.toDouble()); axes[1].add(y.toDouble()); axes[2].add(z.toDouble())
            val mag = sqrt((x * x + y * y + z * z).toDouble())
            if (mag > peak) peak = mag
            if (lastTs >= 0) {
                val d = (tsNs - lastTs) / 1e9
                if (d > 0.0) {
                    if (d <= MAX_GAP_S) {
                        val ms = d * 1000.0
                        dt.add(ms)
                        ring[ringHead] = ms
                        ringHead = (ringHead + 1) % RESERVOIR
                        if (ringCount < RESERVOIR) ringCount++
                        val b = bias
                        angle[0] += (x - (b?.x ?: 0.0)) * d
                        angle[1] += (y - (b?.y ?: 0.0)) * d
                        angle[2] += (z - (b?.z ?: 0.0)) * d
                        integratedS += d
                    } else {
                        gaps++       // đứt mẫu (tạm dừng / khởi động lại): không tính vào Δt hay tích phân
                    }
                }
            }
            lastTs = tsNs
        }
    }

    /** Đánh dấu đứt mẫu (khi đăng ký lại cảm biến) để không tính Δt/tích phân xuyên khoảng trống. */
    fun markGap() {
        synchronized(lock) { lastTs = -1L }
    }

    fun reset() {
        synchronized(lock) {
            axes.forEach { it.reset() }
            dt.reset()
            ringCount = 0; ringHead = 0
            firstTs = -1L; lastTs = -1L
            peak = 0.0
            angle.fill(0.0)
            integratedS = 0.0
            gaps = 0
        }
    }

    fun snapshot(): GyroStats = synchronized(lock) {
        if (axes[0].n == 0L) return@synchronized GyroStats.empty()
        run {
            val sorted = DoubleArray(ringCount)
            val start = if (ringCount < RESERVOIR) 0 else ringHead
            for (i in 0 until ringCount) sorted[i] = ring[(start + i) % RESERVOIR]
            sorted.sort()
            fun pct(p: Double): Double = if (sorted.isEmpty()) 0.0 else sorted[min(sorted.size - 1, (p * (sorted.size - 1)).toInt())]
            val p50 = pct(0.50)
            val bins = 8
            val edges = DoubleArray(bins + 1)
            val hist = IntArray(bins)
            if (sorted.isNotEmpty() && p50 > 0.0) {
                val lo = p50 * 0.5
                val hi = p50 * 1.5
                for (i in 0..bins) edges[i] = lo + (hi - lo) * i / bins
                for (v in sorted) {
                    val idx = (((v - lo) / (hi - lo)) * bins).toInt().coerceIn(0, bins - 1)
                    hist[idx]++
                }
            }
            val meanDt = dt.mean
            val driftMin = DoubleArray(3) { i -> if (integratedS > 0.0) Math.toDegrees(angle[i]) / (integratedS / 60.0) else 0.0 }
            GyroStats(
                n = axes[0].n,
                activeS = integratedS,
                rateHz = if (meanDt > 0.0) 1000.0 / meanDt else 0.0,
                meanDtMs = meanDt, stdDtMs = dt.std,
                minDtMs = if (dt.n > 0) dt.min else 0.0, maxDtMs = if (dt.n > 0) dt.max else 0.0,
                p50DtMs = p50, p95DtMs = pct(0.95), p99DtMs = pct(0.99),
                mean = DoubleArray(3) { axes[it].mean }, std = DoubleArray(3) { axes[it].std },
                min = DoubleArray(3) { axes[it].min }, max = DoubleArray(3) { axes[it].max },
                rms = DoubleArray(3) { axes[it].rms },
                peakMag = peak, angleRad = angle.copyOf(), driftDegPerMin = driftMin, gaps = gaps,
                histEdgesMs = edges, hist = hist
            )
        }
    }

    companion object {
        const val RESERVOIR = 8192
        /** Khoảng cách mẫu lớn hơn ngưỡng này coi là đứt mẫu, không phải nhịp lấy mẫu. */
        const val MAX_GAP_S = 0.25
    }
}

/**
 * Đánh giá độ ổn định của phép đo calibration. Các ngưỡng là THAM SỐ PHÂN TÍCH (heuristic), không phải thông số cảm biến;
 * kết quả luôn kèm số đo thật để người dùng tự đánh giá.
 */
object GyroAnalysisEngine {
    /** Noise tối đa chấp nhận theo trục khi đứng yên (rad/s) ≈ 0,23 °/s. */
    const val STD_MAX = 0.004
    /** Chênh lệch mean giữa nửa đầu và nửa sau (rad/s) ≈ 0,11 °/s — chỉ báo trôi trong lúc đo. */
    const val HALF_DELTA_MAX = 0.002
    /** Tốc độ góc đỉnh tối đa khi "đứng yên" (rad/s) ≈ 2,9 °/s — vượt là có chuyển động. */
    const val PEAK_MAX = 0.05
    const val MIN_RATE_HZ = 20.0
    const val MIN_COVERAGE = 0.9

    class Evaluation(val stable: Boolean, val reasons: List<String>)

    fun evaluate(
        std: Vec3, halfDelta: Vec3, peakMag: Double,
        durationS: Double, targetS: Int, rateHz: Double, gaps: Int
    ): Evaluation {
        val r = ArrayList<String>()
        val axisName = arrayOf("X", "Y", "Z")
        for (i in 0..2) {
            if (std[i] > STD_MAX) r.add("Noise trục ${axisName[i]} = ${fmt(Math.toDegrees(std[i]))} °/s vượt ${fmt(Math.toDegrees(STD_MAX))} °/s (rung / chuyển động?)")
            if (halfDelta[i] > HALF_DELTA_MAX) r.add("Mean trục ${axisName[i]} đổi ${fmt(Math.toDegrees(halfDelta[i]))} °/s giữa nửa đầu và nửa sau (đang trôi)")
        }
        if (peakMag > PEAK_MAX) r.add("Có chuyển động: tốc độ góc đỉnh ${fmt(Math.toDegrees(peakMag))} °/s vượt ${fmt(Math.toDegrees(PEAK_MAX))} °/s")
        if (durationS < targetS * MIN_COVERAGE) r.add("Thiếu dữ liệu: chỉ ${fmt(durationS)} s / ${targetS} s")
        if (rateHz < MIN_RATE_HZ) r.add("Tốc độ lấy mẫu thực quá thấp (${fmt(rateHz)} Hz)")
        if (gaps > 0) r.add("Bị đứt mẫu $gaps lần trong lúc đo")
        return Evaluation(r.isEmpty(), r)
    }

    private fun fmt(v: Double) = String.format(java.util.Locale.US, "%.3f", v)

    fun clampPositive(v: Double) = max(0.0, v)
}
