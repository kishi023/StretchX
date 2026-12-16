package com.vstretch.app.response

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Estimates sensor-clock minus MP4-track-clock offset from shared rotational motion. */
object MotionSynchronizationEstimator {
    private const val GRID_NS = 20_000_000L
    private const val SEARCH_STEP_NS = 10_000_000L
    private const val MAX_SENSOR_GAP_NS = 100_000_000L
    private const val MIN_MATCHES = 100
    private const val MIN_CORRELATION = .55
    private const val MIN_PEAK_MARGIN = .05

    private data class V(val t: Long, val x: Double, val y: Double)
    private data class Candidate(val shift: Double, val score: Double, val count: Int)

    fun estimate(gyro: List<GyroPoint>, camera: List<CameraPoint>, videoFrameIntervalNs: Long? = null): SyncResult {
        if (gyro.size < 3 || camera.size < 3) return rejected("Missing timestamps or too few motion samples")
        if (gyro.zipWithNext().any { it.second.timestampNs <= it.first.timestampNs }) return rejected("Gyroscope timestamps are missing or non-monotonic")
        val video = camera.map { it.videoTimestampNs ?: it.timestampNs }
        if (video.zipWithNext().any { it.second <= it.first }) return rejected("Video presentation timestamps are missing or non-monotonic")

        val gyroIntervals = gyro.zipWithNext().map { it.second.timestampNs - it.first.timestampNs }
        val medianGyro = median(gyroIntervals)
        val maxGyroGap = gyroIntervals.maxOrNull() ?: 0L
        val frameIntervals = video.zipWithNext().map { it.second - it.first }
        val encodedFrameInterval = videoFrameIntervalNs?.takeIf { it > 0L } ?: median(frameIntervals)
        val frameInterval = max(encodedFrameInterval, median(frameIntervals))
        val baseEvidence = SyncEvidence(videoFrameIntervalNs=frameInterval, medianGyroIntervalNs=medianGyro,
            maximumGyroGapNs=maxGyroGap, gridStepNs=GRID_NS)
        if (maxGyroGap > MAX_SENSOR_GAP_NS) return rejected("Gyroscope gap exceeds 100 ms", baseEvidence)
        if (frameIntervals.any { it > max(150_000_000L, frameInterval * 4) }) return rejected("Video tracking has timestamp gaps", baseEvidence)

        val visual = ArrayList<V>(camera.size - 1)
        for (i in 1 until camera.size) {
            val dt = video[i] - video[i - 1]
            if (dt <= 0L) return rejected("Video timestamps are non-monotonic", baseEvidence)
            val current = camera[i]
            visual += V(video[i - 1] + dt / 2,
                current.normalizedDx / (dt / 1e9), current.normalizedDy / (dt / 1e9))
        }
        if (visual.size < 2) return rejected("Insufficient visual motion samples", baseEvidence)

        val gyroStart = gyro.first().timestampNs
        val visualStart = visual.first().t
        val gyroDuration = gyro.last().timestampNs - gyroStart
        val visualDuration = visual.last().t - visualStart
        val gyroCount = (gyroDuration / GRID_NS).toInt() + 1
        val visualCount = (visualDuration / GRID_NS).toInt() + 1
        if (gyroCount < MIN_MATCHES || visualCount < MIN_MATCHES) return rejected("At least two seconds of overlapping motion data are required", baseEvidence)

        val gX = DoubleArray(gyroCount) { Double.NaN }
        val gY = DoubleArray(gyroCount) { Double.NaN }
        val gZ = DoubleArray(gyroCount) { Double.NaN }
        val gyroTimes = gyro.map { it.timestampNs }
        for (i in 0 until gyroCount) {
            val sample = interpolateGyro(gyro, gyroTimes, gyroStart + i * GRID_NS) ?: continue
            gX[i] = sample.first
            gY[i] = sample.second
            gZ[i] = sample.third
        }
        val vX = DoubleArray(visualCount) { Double.NaN }
        val vY = DoubleArray(visualCount) { Double.NaN }
        val visualTimes = visual.map { it.t }
        for (i in 0 until visualCount) {
            val value = interpolateVisual(visual, visualTimes, visualStart + i * GRID_NS) ?: continue
            vX[i] = value.first
            vY[i] = value.second
        }
        if (rms(gX) < .01 && rms(gY) < .01 && rms(gZ) < .01) return rejected("Gyroscope motion is too low for synchronization", baseEvidence)
        if (rms(vX) < .0005 && rms(vY) < .0005) return rejected("Visual motion is too low for synchronization", baseEvidence)

        val minOverlap = max(MIN_MATCHES, minOf(gyroCount, visualCount) / 3)
        val minShift = -(visualCount - minOverlap).toDouble()
        val maxShift = (gyroCount - minOverlap).toDouble()
        if (minShift > maxShift) return rejected("Insufficient possible timestamp overlap", baseEvidence)
        val step = SEARCH_STEP_NS.toDouble() / GRID_NS
        val candidates = ArrayList<Candidate>()
        var shift = minShift
        while (shift <= maxShift + 1e-8) {
            val c = correlate(vX, vY, gX, gY, gZ, shift)
            if (c != null && c.count >= minOverlap) candidates += Candidate(shift, c.score, c.count)
            shift += step
        }
        val best = candidates.maxByOrNull { it.score } ?: return rejected("No valid overlapping motion pairs", baseEvidence)
        val frameSeparation = max(250_000_000L, frameInterval * 4).toDouble() / GRID_NS
        val competing = candidates.asSequence().filter { abs(it.shift - best.shift) >= frameSeparation }.maxByOrNull { it.score }
        val secondScore = competing?.score ?: 0.0
        val margin = best.score - secondScore
        val offset = gyroStart - visualStart + (best.shift * GRID_NS).toLong()
        val threshold = max(best.score * .92, best.score - .05)
        val near = candidates.filter { abs(it.shift - best.shift) < frameSeparation && it.score >= threshold }
        val peakWidthNs = ((near.maxOfOrNull { it.shift } ?: best.shift) - (near.minOfOrNull { it.shift } ?: best.shift)).let { (it * GRID_NS).toLong() }
        val temporalFloor = max(frameInterval / 2.0, peakWidthNs / 2.0)
        val uncertainty = sqrt(temporalFloor * temporalFloor + (medianGyro / 2.0).let { it * it } + (GRID_NS / 2.0).let { it * it }).toLong()
        val quality = best.score.coerceIn(0.0, 1.0)
        val evidence = baseEvidence.copy(bestCorrelation=best.score, competingPeakCorrelation=secondScore,
            matchedSamples=best.count, peakWidthNs=peakWidthNs,
            detail="Absolute axis correlation; peak margin=${"%.3f".format(java.util.Locale.US, margin)}")

        val reason = when {
            best.score < MIN_CORRELATION -> "Shared-motion correlation is below confidence threshold"
            margin < MIN_PEAK_MARGIN -> "Motion alignment is ambiguous (competing peak is too close)"
            uncertainty > 20_000_000L -> "Measured synchronization uncertainty exceeds 20 ms"
            else -> null
        }
        return if (reason == null) SyncResult(offset, uncertainty, "motion_correlation", true, quality, evidence, null)
        else SyncResult(null, uncertainty, "motion_correlation", false, quality, evidence, reason)
    }

    private fun rejected(reason: String, evidence: SyncEvidence? = null) =
        SyncResult(null, null, "motion_correlation", false, null, evidence, reason)

    private fun correlate(vx: DoubleArray, vy: DoubleArray, gx: DoubleArray, gy: DoubleArray, gz: DoubleArray, shift: Double): PairScore? {
        val sensorAxes=arrayOf(gx,gy,gz)
        val nx=IntArray(3); val sx=DoubleArray(3); val sxx=DoubleArray(3); val sgx=DoubleArray(3); val sggx=DoubleArray(3); val sxgx=DoubleArray(3)
        val ny=IntArray(3); val sy=DoubleArray(3); val syy=DoubleArray(3); val sgy=DoubleArray(3); val sggy=DoubleArray(3); val sygy=DoubleArray(3)
        for (i in vx.indices) {
            val gi = i + shift
            if (gi < 0.0 || gi >= gx.lastIndex) continue
            val lo = gi.toInt(); val f = gi - lo
            val ax = vx[i]; val ay = vy[i]
            if (!ax.isFinite() && !ay.isFinite()) continue
            for(axis in 0..2) {
                val series=sensorAxes[axis]; val a=series[lo]; val b=series[lo+1]
                if(!a.isFinite() || !b.isFinite()) continue
                val g=a*(1.0-f)+b*f
                if(ax.isFinite()) { nx[axis]++; sx[axis]+=ax; sxx[axis]+=ax*ax; sgx[axis]+=g; sggx[axis]+=g*g; sxgx[axis]+=ax*g }
                if(ay.isFinite()) { ny[axis]++; sy[axis]+=ay; syy[axis]+=ay*ay; sgy[axis]+=g; sggy[axis]+=g*g; sygy[axis]+=ay*g }
            }
        }
        val cx=bestAxisCorrelation(nx,sx,sxx,sgx,sggx,sxgx)
        val cy=bestAxisCorrelation(ny,sy,syy,sgy,sggy,sygy)
        if(cx==null && cy==null) return null
        val sum=(cx?.first?.let { it*cx.second } ?: 0.0)+(cy?.first?.let { it*cy.second } ?: 0.0)
        val weight=(cx?.second ?: 0.0)+(cy?.second ?: 0.0)
        if (weight <= 1e-12) return null
        return PairScore((sum / weight).coerceIn(0.0,1.0),max(cx?.third ?: 0,cy?.third ?: 0))
    }

    private data class PairScore(val score: Double, val count: Int)
    private fun bestAxisCorrelation(n:IntArray,sv:DoubleArray,svv:DoubleArray,sg:DoubleArray,sgg:DoubleArray,svg:DoubleArray):Triple<Double,Double,Int>? {
        var best:Triple<Double,Double,Int>?=null
        for(i in 0..2) {
            if(n[i]<MIN_MATCHES) continue
            val variance=svv[i]/n[i]-(sv[i]/n[i])*(sv[i]/n[i])
            val gyroVariance=sgg[i]/n[i]-(sg[i]/n[i])*(sg[i]/n[i])
            val covariance=svg[i]/n[i]-(sv[i]/n[i])*(sg[i]/n[i])
            if(variance<=1e-12 || gyroVariance<=1e-12) continue
            val corr=abs(covariance/sqrt(variance*gyroVariance)).coerceIn(0.0,1.0)
            if(best==null || corr>best.first) best=Triple(corr,variance,n[i])
        }
        return best
    }
    private fun rms(a: DoubleArray): Double { val values = a.filter(Double::isFinite); return if (values.isEmpty()) 0.0 else sqrt(values.sumOf { it * it } / values.size) }
    private fun median(values: List<Long>): Long { val s = values.sorted(); return if (s.isEmpty()) 0 else s[s.size / 2] }

    private fun interpolateGyro(points: List<GyroPoint>, times: List<Long>, t: Long): Triple<Double, Double, Double>? {
        val i = times.binarySearch(t).let { if (it >= 0) it else -it - 1 }
        if (i <= 0 || i >= points.size) return null
        val a = points[i - 1]; val b = points[i]; val dt = b.timestampNs - a.timestampNs
        if (dt <= 0L || dt > MAX_SENSOR_GAP_NS) return null
        val f = (t - a.timestampNs).toDouble() / dt
        return Triple(a.xRadS * (1.0 - f) + b.xRadS * f,
            a.yRadS * (1.0 - f) + b.yRadS * f,
            a.zRadS * (1.0 - f) + b.zRadS * f)
    }
    private fun interpolateVisual(points: List<V>, times: List<Long>, t: Long): Pair<Double, Double>? {
        val i = times.binarySearch(t).let { if (it >= 0) it else -it - 1 }
        if (i <= 0 || i >= points.size) return null
        val a = points[i - 1]; val b = points[i]; val dt = b.t - a.t
        if (dt <= 0L || dt > 150_000_000L) return null
        val f = (t - a.t).toDouble() / dt
        return (a.x * (1.0 - f) + b.x * f) to (a.y * (1.0 - f) + b.y * f)
    }
}
