package com.vstretch.app.response

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.net.Uri
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Rect
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

data class CameraTrackingResult(val points: List<CameraPoint>, val status: String, val decodedFrames: Int, val rejectedFrames: Int, val frameIntervalNs: Long? = null)
object CameraMotionEstimator {
    /** Uses MP4 track presentation timestamps; SensorEvent timestamps stay on their elapsed-realtime clock. */
    fun estimate(context: Context, uri: Uri, offsetNs: Long, fov: CameraFov?): CameraTrackingResult {
        if (!OpenCVLoader.initLocal()) return CameraTrackingResult(emptyList(), "INSUFFICIENT_VISUAL_DATA: OpenCV unavailable", 0, 0)
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        val orb = ORB.create(1200)
        val matcher = BFMatcher.create(Core.NORM_HAMMING, false)
        val result = mutableListOf<CameraPoint>()
        var decoded = 0; var rejected = 0
        var usedTimestamps = emptyList<Long>()
        var cameraYaw: Double? = if (fov != null) 0.0 else null
        var cameraPitch: Double? = if (fov != null) 0.0 else null
        var cumulativePixelX = 0.0; var cumulativePixelY = 0.0
        var cumulativeNormalizedX = 0.0; var cumulativeNormalizedY = 0.0
        var previous: Mat? = null
        try {
            retriever.setDataSource(context, uri)
            extractor.setDataSource(context, uri, null)
            var videoTrack = -1
            for (track in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(track).getString(android.media.MediaFormat.KEY_MIME)
                if (mime?.startsWith("video/") == true) { videoTrack = track; break }
            }
            if (videoTrack < 0) return CameraTrackingResult(emptyList(), "INSUFFICIENT_VISUAL_DATA: no video track", 0, 0)
            extractor.selectTrack(videoTrack)
            val presentationTimes = ArrayList<Long>()
            while (presentationTimes.size < 100_000) {
                val pts = extractor.sampleTime
                if (pts < 0L) break
                presentationTimes += pts
                if (!extractor.advance()) break
            }
            val sortedPts = presentationTimes.distinct().sorted()
            if (sortedPts.size < 2) return CameraTrackingResult(emptyList(), "INSUFFICIENT_VISUAL_DATA: missing video presentation timestamps", 0, 0)
            val stride = kotlin.math.ceil(sortedPts.size / 1800.0).toInt().coerceAtLeast(1)
            val selectedPts = sortedPts.filterIndexed { index, _ -> index % stride == 0 }.take(1800)
            usedTimestamps = selectedPts
            for (timeUs in selectedPts) {
                val bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                if (bitmap != null) {
                    decoded++
                    val gray = Mat(); Utils.bitmapToMat(bitmap, gray); Imgproc.cvtColor(gray, gray, Imgproc.COLOR_RGBA2GRAY)
                    val w = gray.cols(); val h = gray.rows()
                    // Remove HUD edges where fixed UI dominates feature matches.
                    val safe = gray.submat(Rect((w * .12).toInt(), (h * .12).toInt(), max(1, (w * .76).toInt()), max(1, (h * .76).toInt())))
                    val kp = MatOfKeyPoint(); val desc = Mat()
                    orb.detectAndCompute(safe, Mat(), kp, desc)
                    val old = previous
                    if (old != null && !old.empty() && !desc.empty()) {
                        val matches = MatOfDMatch(); matcher.match(old, desc, matches)
                        val sorted = matches.toArray().sortedBy { it.distance }
                        val chosen = sorted.take((sorted.size * .65).toInt().coerceAtLeast(0))
                        val oldPts = previousPoints
                        val nowPts = kp.toArray()
                        val src = MatOfPoint2f(*chosen.mapNotNull { m -> oldPts.getOrNull(m.queryIdx)?.pt }.toTypedArray())
                        val dst = MatOfPoint2f(*chosen.mapNotNull { m -> nowPts.getOrNull(m.trainIdx)?.pt }.toTypedArray())
                        if (src.total() >= 8 && dst.total() == src.total()) {
                            val mask = Mat(); val homography = Calib3d.findHomography(src, dst, Calib3d.RANSAC, 3.0, mask)
                            val inliers = Core.countNonZero(mask); val ratio = inliers.toDouble() / src.total()
                            if (!homography.empty() && inliers >= 12 && ratio >= .35) {
                                val dx = homography.get(0, 2)[0]; val dy = homography.get(1, 2)[0]
                                val cropW = safe.cols().toDouble(); val cropH = safe.rows().toDouble()
                                val normalizedDx = dx / cropW; val normalizedDy = dy / cropH
                                cumulativePixelX += dx; cumulativePixelY += dy
                                cumulativeNormalizedX += normalizedDx; cumulativeNormalizedY += normalizedDy
                                if (fov != null) {
                                    val focalX = cropW / (2.0 * kotlin.math.tan(Math.toRadians(fov.horizontalDeg) / 2.0))
                                    val focalY = cropH / (2.0 * kotlin.math.tan(Math.toRadians(fov.verticalDeg) / 2.0))
                                    // Optical flow opposes camera rotation; only a marked calibration enables angles.
                                    cameraYaw = cameraYaw!! - atan2(dx, focalX)
                                    cameraPitch = cameraPitch!! - atan2(dy, focalY)
                                }
                                result += CameraPoint(timeUs * 1000 + offsetNs, dx, dy, normalizedDx, normalizedDy,
                                    cumulativePixelX, cumulativePixelY, cumulativeNormalizedX, cumulativeNormalizedY,
                                    cameraYaw, cameraPitch, ratio, inliers, timeUs * 1000)
                            } else rejected++
                            mask.release(); homography.release()
                        } else rejected++
                        src.release(); dst.release(); matches.release()
                    }
                    previous?.release(); previous = desc.clone(); previousPoints = kp.toArray()
                    gray.release(); safe.release(); kp.release(); desc.release(); bitmap.recycle()
                } else rejected++
            }
        } catch (_: Exception) {
            return CameraTrackingResult(emptyList(), "INSUFFICIENT_VISUAL_DATA: video decode or tracking failed", decoded, rejected)
        } finally { previous?.release(); retriever.release(); extractor.release(); orb.clear(); matcher.clear() }
        val quality = if (decoded == 0) 0.0 else result.size.toDouble() / max(1, decoded - 1)
        val status = if (result.size < 10 || quality < .2) "INSUFFICIENT_VISUAL_DATA" else "TRACKING_AVAILABLE"
        val frameInterval = usedTimestamps.zipWithNext().map { (a,b) -> b-a }.takeIf { it.isNotEmpty() }?.sorted()?.let { it[it.size/2] * 1000L }
        return CameraTrackingResult(if (status == "TRACKING_AVAILABLE") result else emptyList(), status, decoded, rejected, frameInterval)
    }
    private var previousPoints: Array<org.opencv.core.KeyPoint> = emptyArray()
}

data class AxisResponse(val gain: Double?, val delayMs: Double?, val angularErrorRad: Double?, val repeatability: Double?)
enum class MetricValidity { VALID, ESTIMATED, INVALID, UNAVAILABLE }
enum class MetricSource { MEASURED, DERIVED, ESTIMATED }

data class MetricResult(
    val key: String,
    val value: Double?,
    val unit: String,
    val validity: MetricValidity,
    /** Quality is an observed quality indicator (0..1), not a statistical confidence interval. */
    val quality: Double?,
    val qualityLabel: String,
    val source: MetricSource,
    val calibrationDependencies: List<String>,
    val reason: String? = null
)

data class AnalysisReport(
    val horizontal: AxisResponse,
    val vertical: AxisResponse,
    val trackingQuality: Double?,
    val uncertainty: String?,
    val status: String,
    val reasons: List<String>,
    val fovCalibration: FovCalibrationState,
    val metrics: List<MetricResult>,
    val synchronization: SyncResult
)

object ResponseAnalyzer {
    private fun unavailable(key: String, unit: String, reason: String, dependencies: List<String> = emptyList()) =
        MetricResult(key, null, unit, MetricValidity.UNAVAILABLE, null, "not assessed", MetricSource.ESTIMATED, dependencies, reason)

    fun analyze(session: Session): AnalysisReport {
        val gyro = session.gyro
        val camera = session.camera
        val depsSync = listOf("valid timestamp synchronization (uncertainty ≤ 20 ms)")
        val effectiveFov = session.manifest.profile.fov.takeIf {
            session.manifest.profile.fovCalibration == FovCalibrationState.CALIBRATED
        }
        val fovState = if (effectiveFov != null) FovCalibrationState.CALIBRATED else FovCalibrationState.UNCALIBRATED
        val metrics = mutableListOf<MetricResult>()
        val reasons = mutableListOf<String>()

        val transitions = gyro.zipWithNext().map { (a, b) -> b.timestampNs - a.timestampNs }
        val increasing = transitions.count { it > 0L }
        val timestampIntegrity = if (transitions.isEmpty()) null else increasing.toDouble() / transitions.size
        if (timestampIntegrity == null) {
            metrics += unavailable("gyro_timestamp_integrity", "fraction", "At least two gyroscope samples are required")
        } else {
            metrics += MetricResult("gyro_timestamp_integrity", timestampIntegrity, "fraction",
                if (increasing == transitions.size) MetricValidity.VALID else MetricValidity.INVALID,
                timestampIntegrity, "monotonic transition fraction", MetricSource.MEASURED,
                listOf("SensorEvent.timestamp in nanoseconds"), if (increasing == transitions.size) null else "Non-monotonic timestamps found")
        }
        val positive = transitions.filter { it > 0L }
        if (positive.isEmpty()) {
            metrics += unavailable("gyro_sample_rate", "Hz", "No positive timestamp intervals")
        } else {
            val rate = 1e9 / positive.average()
            metrics += MetricResult("gyro_sample_rate", rate, "Hz",
                if (positive.size == transitions.size) MetricValidity.VALID else MetricValidity.ESTIMATED,
                timestampIntegrity, "timestamp integrity", MetricSource.DERIVED,
                listOf("SensorEvent.timestamp nanoseconds"), if (positive.size == transitions.size) null else "Rate uses only positive intervals")
        }

        if (camera.isEmpty()) {
            metrics += unavailable("camera_pixel_displacement", "px/frame", "No accepted camera-motion frames")
            metrics += unavailable("normalized_screen_displacement", "screen fractions", "No accepted camera-motion frames")
            metrics += unavailable("tracking_consistency", "fraction", "No accepted camera-motion frames")
        } else {
            val trackQ = camera.map { it.inlierRatio.coerceIn(0.0, 1.0) }.average()
            val pixelStep = camera.map { kotlin.math.hypot(it.pixelDx, it.pixelDy) }.average()
            val normalizedPath = camera.sumOf { kotlin.math.hypot(it.normalizedDx, it.normalizedDy) }
            val inlierStd = sqrt(camera.sumOf { (it.inlierRatio - trackQ) * (it.inlierRatio - trackQ) } / camera.size)
            metrics += MetricResult("camera_pixel_displacement", pixelStep, "px/frame", MetricValidity.ESTIMATED,
                trackQ, "mean RANSAC inlier ratio", MetricSource.ESTIMATED,
                listOf("decoded video frames", "ORB feature flow", "RANSAC inlier quality"))
            metrics += MetricResult("normalized_screen_displacement", normalizedPath, "screen fractions", MetricValidity.ESTIMATED,
                trackQ, "mean RANSAC inlier ratio", MetricSource.ESTIMATED,
                listOf("decoded video frames", "frame crop dimensions", "RANSAC inlier quality"))
            metrics += MetricResult("tracking_consistency", (1.0 - inlierStd).coerceIn(0.0, 1.0), "fraction",
                MetricValidity.ESTIMATED, trackQ, "mean inlier ratio", MetricSource.ESTIMATED,
                listOf("RANSAC inlier ratios across accepted frames"))
        }

        val syncOffset = session.manifest.syncOffsetNs
        val syncUncertainty = session.manifest.syncUncertaintyNs
        val syncMethod = session.manifest.syncMethod
        val syncValid = syncOffset != null && syncUncertainty != null && syncUncertainty <= 20_000_000L &&
            syncMethod in setOf("manual", "markers", "motion_correlation")
        val synchronization = SyncResult(syncOffset.takeIf { syncValid }, syncUncertainty,
            syncMethod ?: "none", syncValid, session.manifest.syncConfidence,
            session.manifest.syncEvidence, if (syncValid) null else session.manifest.syncReason ?: "Synchronization is missing or measured uncertainty exceeds 20 ms")
        val cameraQuality = camera.map { it.inlierRatio.coerceIn(0.0, 1.0) }.average().takeIf { camera.isNotEmpty() }
        if (!syncValid) {
            val why = "Temporal pairing unavailable: synchronization is missing or uncertainty exceeds 20 ms"
            metrics += unavailable("sensor_camera_temporal_correlation", "correlation coefficient", why, depsSync)
            metrics += unavailable("repeatability", "coefficient of variation", "Needs valid synchronization and three marked repetitions", depsSync + "three valid repetition intervals")
            reasons += why
        } else {
            val pairedRates = camera.zipWithNext().mapNotNull { (a, b) ->
                val dtNs = b.timestampNs - a.timestampNs
                if (dtNs <= 0L) return@mapNotNull null
                val midpoint = a.timestampNs + dtNs / 2
                val sample = gyro.minByOrNull { kotlin.math.abs(it.timestampNs - midpoint) } ?: return@mapNotNull null
                if (kotlin.math.abs(sample.timestampNs - midpoint) > 50_000_000L) return@mapNotNull null
                val cameraSpeed = kotlin.math.hypot(b.normalizedDx, b.normalizedDy) / (dtNs / 1e9)
                val gyroSpeed = sqrt(sample.xRadS * sample.xRadS + sample.yRadS * sample.yRadS + sample.zRadS * sample.zRadS)
                cameraSpeed to gyroSpeed
            }
            val correlation = pearson(pairedRates.map { it.first }, pairedRates.map { it.second })
            if (correlation == null) metrics += unavailable("sensor_camera_temporal_correlation", "correlation coefficient",
                "At least three valid paired frame intervals are required", depsSync)
            else {
                val pairQuality = minOf(1.0, pairedRates.size / 30.0) * (cameraQuality ?: 0.0)
                metrics += MetricResult("sensor_camera_temporal_correlation", correlation, "correlation coefficient",
                    MetricValidity.ESTIMATED, pairQuality, "pair count × camera tracking quality", MetricSource.ESTIMATED,
                    depsSync + "gyro angular-speed samples" + "camera normalized-motion samples")
            }
            val repetitionPaths = session.manifest.markersNs.chunked(2).takeIf {
                session.manifest.markersNs.size >= 6 && session.manifest.markersNs.size % 2 == 0
            }?.mapNotNull { interval ->
                val start = interval[0]; val end = interval[1]
                if (end <= start) return@mapNotNull null
                val frames = camera.filter { it.timestampNs in start..end }
                if (frames.size < 3) null else frames.sumOf { kotlin.math.hypot(it.normalizedDx, it.normalizedDy) }
            } ?: emptyList()
            if (repetitionPaths.size < 3) metrics += unavailable("repeatability", "coefficient of variation",
                "At least three synchronized repetition intervals with adequate visual data are required",
                depsSync + "three valid repetition intervals")
            else {
                val mean = repetitionPaths.average()
                val cv = if (mean > 0.0) sqrt(repetitionPaths.sumOf { (it - mean) * (it - mean) } / repetitionPaths.size) / mean else null
                if (cv == null) metrics += unavailable("repeatability", "coefficient of variation", "Repeated displacement is zero")
                else metrics += MetricResult("repeatability", cv, "coefficient of variation", MetricValidity.ESTIMATED,
                    (cameraQuality ?: 0.0) * minOf(1.0, repetitionPaths.size / 3.0), "tracking quality across repetitions",
                    MetricSource.ESTIMATED, depsSync + "three marked repetition intervals")
            }
        }

        val angleDeps = listOf("CALIBRATED FOV for selected game profile", "stable gyro bias calibration", "valid timestamp synchronization", "three valid repetitions")
        val angularCamera = fovState == FovCalibrationState.CALIBRATED && camera.all { it.yawRad != null && it.pitchRad != null }
        val stableBias = session.calibration?.stable == true
        val hasRepetitions = session.manifest.markersNs.size >= 6 && session.manifest.markersNs.size % 2 == 0
        val canAngular = angularCamera && stableBias && syncValid && hasRepetitions && camera.isNotEmpty()
        if (!canAngular) {
            val why = when {
                fovState != FovCalibrationState.CALIBRATED -> "FOV is UNCALIBRATED for ${session.manifest.profile.displayName}"
                !stableBias -> "Stable gyro bias calibration is required"
                !syncValid -> "Valid synchronization is required"
                !hasRepetitions -> "Three valid marked repetitions are required"
                else -> "Camera angular series unavailable"
            }
            metrics += unavailable("camera_angle", "rad", why, angleDeps)
            metrics += unavailable("horizontal_angular_gain", "rad/rad", why, angleDeps)
            metrics += unavailable("vertical_angular_gain", "rad/rad", why, angleDeps)
            reasons += why
        } else {
            metrics += MetricResult("camera_angle", camera.last().yawRad, "rad", MetricValidity.ESTIMATED,
                cameraQuality, "RANSAC tracking quality", MetricSource.ESTIMATED, angleDeps)
            val fitH = fitAngular(session, horizontal = true)
            val fitV = fitAngular(session, horizontal = false)
            metrics += if (fitH.first == null) unavailable("horizontal_angular_gain", "rad/rad", "Insufficient angular variation", angleDeps)
                else MetricResult("horizontal_angular_gain", fitH.first, "rad/rad", MetricValidity.ESTIMATED, cameraQuality,
                    "RANSAC tracking quality", MetricSource.ESTIMATED, angleDeps)
            metrics += if (fitV.first == null) unavailable("vertical_angular_gain", "rad/rad", "Insufficient angular variation", angleDeps)
                else MetricResult("vertical_angular_gain", fitV.first, "rad/rad", MetricValidity.ESTIMATED, cameraQuality,
                    "RANSAC tracking quality", MetricSource.ESTIMATED, angleDeps)
            metrics += if (fitH.second == null) unavailable("horizontal_angular_error", "rad", "Insufficient angular observations", angleDeps)
                else MetricResult("horizontal_angular_error", fitH.second, "rad", MetricValidity.ESTIMATED, cameraQuality,
                    "RANSAC tracking quality", MetricSource.ESTIMATED, angleDeps)
            metrics += if (fitV.second == null) unavailable("vertical_angular_error", "rad", "Insufficient angular observations", angleDeps)
                else MetricResult("vertical_angular_error", fitV.second, "rad", MetricValidity.ESTIMATED, cameraQuality,
                    "RANSAC tracking quality", MetricSource.ESTIMATED, angleDeps)
        }

        val legacyH = metrics.firstOrNull { it.key == "horizontal_angular_gain" }?.value
        val legacyV = metrics.firstOrNull { it.key == "vertical_angular_gain" }?.value
        val errorH = metrics.firstOrNull { it.key == "horizontal_angular_error" }?.value
        val errorV = metrics.firstOrNull { it.key == "vertical_angular_error" }?.value
        val reportStatus = when {
            gyro.size < 2 -> "INVALID"
            camera.isEmpty() -> "INSUFFICIENT_VISUAL_DATA"
            metrics.any { it.validity == MetricValidity.INVALID } -> "PARTIAL_INVALID"
            else -> "PARTIAL"
        }
        if (cameraQuality != null && cameraQuality < .35) reasons += "Low camera tracking quality"
        return AnalysisReport(AxisResponse(legacyH, null, errorH, null), AxisResponse(legacyV, null, errorV, null),
            cameraQuality, session.manifest.syncUncertaintyNs?.let { "timestamp synchronization uncertainty: ${it / 1e6} ms" },
            reportStatus, reasons.distinct(), fovState, metrics, synchronization)
    }

    private fun pearson(a: List<Double>, b: List<Double>): Double? {
        if (a.size < 3 || a.size != b.size) return null
        val ma = a.average(); val mb = b.average()
        val cov = a.indices.sumOf { (a[it] - ma) * (b[it] - mb) }
        val va = a.sumOf { (it - ma) * (it - ma) }
        val vb = b.sumOf { (it - mb) * (it - mb) }
        if (va <= 1e-12 || vb <= 1e-12) return null
        return (cov / sqrt(va * vb)).coerceIn(-1.0, 1.0)
    }

    private fun fitAngular(session: Session, horizontal: Boolean): Pair<Double?, Double?> {
        val bias = session.calibration?.takeIf { it.stable }?.bias ?: return null to null
        var physical = 0.0
        val integrated = mutableListOf<Pair<Long, Double>>()
        session.gyro.zipWithNext().forEach { (a, b) ->
            val dt = (b.timestampNs - a.timestampNs) / 1e9
            if (dt > 0.0 && dt <= .1) {
                val wa = if (horizontal) a.zRadS - bias.z else a.xRadS - bias.x
                val wb = if (horizontal) b.zRadS - bias.z else b.xRadS - bias.x
                physical += (wa + wb) * dt / 2.0
            }
            integrated += b.timestampNs to physical
        }
        val points = session.camera.mapNotNull { c ->
            val cameraAngle = if (horizontal) c.yawRad else c.pitchRad
            val gyroPoint = integrated.minByOrNull { kotlin.math.abs(it.first - c.timestampNs) }
            if (cameraAngle == null || gyroPoint == null || kotlin.math.abs(gyroPoint.first - c.timestampNs) > 50_000_000L) null
            else gyroPoint.second to cameraAngle
        }
        if (points.size < 10) return null to null
        val mx = points.map { it.first }.average(); val my = points.map { it.second }.average()
        val den = points.sumOf { (it.first - mx) * (it.first - mx) }
        if (den <= 1e-9) return null to null
        val gain = points.sumOf { (it.first - mx) * (it.second - my) } / den
        val intercept = my - gain * mx
        val error = sqrt(points.sumOf { (it.second - (intercept + gain * it.first)) * (it.second - (intercept + gain * it.first)) } / points.size)
        return gain to error
    }
}

object MeasurementValidator {
    fun validate(session: Session): Pair<Boolean, List<String>> {
        val errors = mutableListOf<String>()
        val g = session.gyro
        if (g.size < 3) errors += "Too few gyro samples"
        if (session.manifest.syncOffsetNs == null || session.manifest.syncUncertaintyNs == null || session.manifest.syncMethod !in setOf("manual", "markers", "motion_correlation")) errors += "Invalid synchronization"
        else if (session.manifest.syncUncertaintyNs > 20_000_000L) errors += "Synchronization uncertainty exceeds 20 ms"
        if (session.manifest.sensorInterrupted) errors += "Sensor interruption detected"
        if (session.manifest.markersNs.size < 6) errors += "At least three explicitly marked repetitions are required"
        if (session.manifest.markersNs.zipWithNext().any { it.second <= it.first }) errors += "Repetition markers must be strictly increasing"
        if (g.isNotEmpty() && session.manifest.markersNs.any { it < g.first().timestampNs || it > g.last().timestampNs }) errors += "Repetition markers fall outside the gyro recording"
        if (session.manifest.droppedFrames > max(2, session.camera.size / 10)) errors += "Excessive frame loss"
        if (g.zipWithNext().any { it.second.timestampNs - it.first.timestampNs > 100_000_000L }) errors += "Gyro timestamp gap exceeds 100 ms"
        if (g.any { it.accuracy <= 0 }) errors += "Low sensor accuracy samples present"
        if (session.camera.size < 10 || session.camera.any { it.inlierRatio < .35 || it.trackedFeatures < 12 }) errors += "Poor visual tracking"
        if (session.manifest.touchInterference) errors += "Touch-screen interference flagged"
        return errors.isEmpty() to errors
    }
}
