package com.vstretch.app.response

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfByte
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

data class CameraTrackingResult(val points: List<CameraPoint>, val status: String, val decodedFrames: Int, val rejectedFrames: Int)
object CameraMotionEstimator {
    /** ORB correspondences + RANSAC homography. Converts screen displacement to angular motion using FOV. */
    fun estimate(context: Context, uri: Uri, offsetNs: Long, horizontalFovDeg: Double, verticalFovDeg: Double): CameraTrackingResult {
        if (!OpenCVLoader.initLocal()) return CameraTrackingResult(emptyList(), "INSUFFICIENT_VISUAL_DATA: OpenCV unavailable", 0, 0)
        if (horizontalFovDeg <= 0.0 || horizontalFovDeg >= 180.0 || verticalFovDeg <= 0.0 || verticalFovDeg >= 180.0)
            return CameraTrackingResult(emptyList(), "INSUFFICIENT_VISUAL_DATA: valid FOV required", 0, 0)
        val retriever = MediaMetadataRetriever()
        val orb = ORB.create(1200)
        val matcher = BFMatcher.create(Core.NORM_HAMMING, false)
        val result = mutableListOf<CameraPoint>()
        var decoded = 0; var rejected = 0
        var cameraYaw = 0.0; var cameraPitch = 0.0
        var previous: Mat? = null
        var previousNs = 0L
        try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frameStepUs = 100_000L
            var timeUs = 0L
            while (timeUs <= durationMs * 1000 && decoded < 1800) {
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
                                val focalX = (w * .76) / (2.0 * kotlin.math.tan(Math.toRadians(horizontalFovDeg) / 2.0))
                                val focalY = (h * .76) / (2.0 * kotlin.math.tan(Math.toRadians(verticalFovDeg) / 2.0))
                                // Background feature flow opposes camera rotation; accumulate angular increments.
                                cameraYaw -= atan2(dx, focalX); cameraPitch -= atan2(dy, focalY)
                                result += CameraPoint(timeUs * 1000 + offsetNs, cameraYaw, cameraPitch, ratio, inliers)
                            } else rejected++
                            mask.release(); homography.release()
                        } else rejected++
                        src.release(); dst.release(); matches.release()
                    }
                    previous?.release(); previous = desc.clone(); previousPoints = kp.toArray()
                    gray.release(); safe.release(); kp.release(); desc.release(); bitmap.recycle()
                } else rejected++
                timeUs += frameStepUs
            }
        } catch (_: Exception) {
            return CameraTrackingResult(emptyList(), "INSUFFICIENT_VISUAL_DATA: video decode or tracking failed", decoded, rejected)
        } finally { previous?.release(); retriever.release(); orb.clear() }
        val quality = if (decoded == 0) 0.0 else result.size.toDouble() / max(1, decoded - 1)
        val status = if (result.size < 10 || quality < .2) "INSUFFICIENT_VISUAL_DATA" else "TRACKING_AVAILABLE"
        matcher.clear()
        return CameraTrackingResult(if (status == "TRACKING_AVAILABLE") result else emptyList(), status, decoded, rejected)
    }
    private var previousPoints: Array<org.opencv.core.KeyPoint> = emptyArray()
}

data class AxisResponse(val gain: Double?, val delayMs: Double?, val angularErrorRad: Double?, val repeatability: Double?)
data class AnalysisReport(val horizontal: AxisResponse, val vertical: AxisResponse, val trackingQuality: Double?, val uncertainty: String?, val status: String, val reasons: List<String>)
object ResponseAnalyzer {
    fun analyze(session: Session): AnalysisReport {
        val validation = MeasurementValidator.validate(session)
        if (!validation.first) return AnalysisReport(AxisResponse(null,null,null,null), AxisResponse(null,null,null,null), null, null, "INVALID", validation.second)
        if (session.camera.size < 10) return AnalysisReport(AxisResponse(null,null,null,null), AxisResponse(null,null,null,null), null, null, "INSUFFICIENT_VISUAL_DATA", listOf("Camera motion series unavailable"))
        // Rotation integration uses sensor event timestamps and subtracts only an explicitly stable calibration bias.
        val bias = session.calibration?.takeIf { it.stable }?.bias
            ?: return AnalysisReport(AxisResponse(null,null,null,null), AxisResponse(null,null,null,null), null, "Uncalibrated sensor bias", "INVALID", listOf("Stable calibration is required"))
        val integrated = mutableListOf<GyroPoint>(); var yaw=0.0; var pitch=0.0
        session.gyro.zipWithNext().forEach { (a,b) ->
            val dt=(b.timestampNs-a.timestampNs)/1e9
            if (dt in 0.0..0.1) { yaw += ((a.zRadS-bias.z)+(b.zRadS-bias.z))*dt/2; pitch += ((a.xRadS-bias.x)+(b.xRadS-bias.x))*dt/2 }
            integrated += GyroPoint(b.timestampNs,yaw,pitch,0.0,b.accuracy)
        }
        val paired = session.camera.mapNotNull { c ->
            val g=integrated.minByOrNull { kotlin.math.abs(it.timestampNs - c.timestampNs) } ?: return@mapNotNull null
            if (kotlin.math.abs(g.timestampNs - c.timestampNs) > 50_000_000L) null else g to c
        }
        if (paired.size < 10) return AnalysisReport(AxisResponse(null,null,null,null), AxisResponse(null,null,null,null), null, "Frame pairing uncertainty > 50 ms", "INVALID", listOf("Insufficient timestamp-paired observations"))
        fun fit(index: Int): AxisResponse {
            val x=paired.map { if(index==0) it.first.xRadS else it.first.yRadS }
            val y=paired.map { if(index==0) it.second.yawRad else it.second.pitchRad }
            val mx=x.average(); val my=y.average(); val den=x.sumOf { (it-mx)*(it-mx) }
            if (den <= 1e-9) return AxisResponse(null,null,null,null)
            val gain=x.indices.sumOf { (x[it]-mx)*(y[it]-my) }/den
            val err=sqrt(x.indices.sumOf { val d=y[it]-(mx.let { _ -> my }+gain*(x[it]-mx)); d*d }/x.size)
            return AxisResponse(gain, null, err, null)
        }
        val quality=paired.map { it.second.inlierRatio }.average()
        return AnalysisReport(fit(0), fit(1), quality, "Frame timing and camera FOV contribute; repeatability requires >=3 marked repetitions", "PRELIMINARY", listOf("Delay and repeatability are withheld until validated repetitions are identified"))
    }
}
object MeasurementValidator {
    fun validate(session: Session): Pair<Boolean,List<String>> {
        val errors=mutableListOf<String>(); val g=session.gyro
        if(g.size<3) errors += "Too few gyro samples"
        if(session.manifest.syncOffsetNs==null || session.manifest.syncUncertaintyNs==null) errors += "Invalid synchronization"
        else if(session.manifest.syncUncertaintyNs>20_000_000L) errors += "Synchronization uncertainty exceeds 20 ms"
        if(session.manifest.sensorInterrupted) errors += "Sensor interruption detected"
        if(session.manifest.markersNs.size < 6) errors += "At least three explicitly marked repetitions are required"
        if(session.manifest.markersNs.zipWithNext().any { it.second <= it.first }) errors += "Repetition markers must be strictly increasing"
        if(g.isNotEmpty() && session.manifest.markersNs.any { it < g.first().timestampNs || it > g.last().timestampNs }) errors += "Repetition markers fall outside the gyro recording"
        if(session.manifest.droppedFrames>max(2,session.camera.size/10)) errors += "Excessive frame loss"
        if(g.zipWithNext().any { it.second.timestampNs-it.first.timestampNs>100_000_000L }) errors += "Gyro timestamp gap exceeds 100 ms"
        if(g.any { it.accuracy <= 0 }) errors += "Low sensor accuracy samples present"
        if(session.camera.size<10 || session.camera.any { it.inlierRatio<.35 || it.trackedFeatures<12 }) errors += "Poor visual tracking"
        if(session.manifest.touchInterference) errors += "Touch-screen interference flagged"
        return errors.isEmpty() to errors
    }
}
